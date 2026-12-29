/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.canonicalUri
import app.myspoti.spotify.SpotifyApi
import app.myspoti.ytmusic.YtmAccount
import app.revera.desktop.audio.DesktopBuiltinAudioResolver
import app.revera.desktop.audio.DesktopEngineAutoplayCoordinator
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopLibraryStore
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale

/**
 * Parallel multi-source endless autoplay orchestrator combining Spotify Radio Apollo,
 * Playlist Extender, Internal Link Recommender, YouTube Music Watch-Next (with video-type
 * classification), SoundCloud v2 Related, and related-artist affinity graphs through
 * [DesktopAutoplayFusionRanker].
 */
internal class DesktopAutoplayRecommender(
    private val auth: DesktopAuthSession,
    private val library: DesktopLibraryStore,
    private val builtinAudioResolver: DesktopBuiltinAudioResolver,
    private val httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    private val contextUriProvider: () -> String? = { null },
    private val ytmNextEndpointUrl: String = YTM_NEXT_URL,
    private val spotifySources: DesktopAutoplaySpotifySources = DesktopAutoplaySpotifySources(),
    private val fusionRanker: DesktopAutoplayFusionRanker = DesktopAutoplayFusionRanker(),
    private val hiddenTrackUrisProvider: () -> Set<String> = { emptySet() },
    private val signedInYtmNextFetcher: suspend (YtmAccount, String) -> JsonObject? = { ytm, vid -> ytm.api.next(vid) },
) {
    private data class SourceHarvest(
        val candidates: List<RawAutoplayCandidate>,
        val relatedBySeed: Map<String, Set<String>> = emptyMap(),
    )

    suspend fun recommend(
        seedTracks: List<DesktopAudioTrack>,
        excludeKeys: Set<String>,
        maxResults: Int = DEFAULT_MAX_RESULTS,
    ): List<DesktopAudioTrack> = recommendBatch(
        seedTrack = seedTracks.firstOrNull(),
        contextUri = contextUriProvider(),
        extraExcludeKeys = excludeKeys,
        fallbackSeeds = seedTracks,
        limit = maxResults,
    )

    suspend fun recommend(
        seedTrack: DesktopAudioTrack?,
        contextUri: String? = contextUriProvider(),
        excludeKeys: Set<String> = emptySet(),
        seedTracks: List<DesktopAudioTrack> = listOfNotNull(seedTrack),
        limit: Int = DEFAULT_MAX_RESULTS,
    ): List<DesktopAudioTrack> = recommendBatch(
        seedTrack = seedTrack,
        contextUri = contextUri,
        extraExcludeKeys = excludeKeys,
        fallbackSeeds = seedTracks,
        limit = limit,
    )

    suspend fun recommendBatch(
        seedTrack: DesktopAudioTrack? = null,
        contextUri: String? = contextUriProvider(),
        sessionState: DesktopAutoplaySessionState? = null,
        extraExcludeKeys: Set<String> = emptySet(),
        fallbackSeeds: List<DesktopAudioTrack> = listOfNotNull(seedTrack),
        queueTail: List<DesktopAudioTrack> = emptyList(),
        limit: Int = DEFAULT_BATCH_LIMIT,
        requireSpotifyUris: Boolean = false,
    ): List<DesktopAudioTrack> {
        if (limit <= 0) return emptyList()
        val seeds = (sessionState?.selectSlidingSeeds(seedTrack, fallbackSeeds, MAX_SLIDING_SEEDS)
            ?.takeIf { it.isNotEmpty() }
            ?: fallbackSeeds.filter(DesktopAutoplaySessionState::isEligibleTrack).take(MAX_SLIDING_SEEDS))
            .filter(DesktopAutoplaySessionState::isEligibleTrack)
        if (seeds.isEmpty()) return emptyList()

        val excludeKeys = HashSet<String>(extraExcludeKeys.size + 64).apply {
            addAll(extraExcludeKeys)
            sessionState?.let { addAll(it.excludeKeysSnapshot(seeds)) }
            seeds.forEach { addAll(DesktopAutoplaySessionState.trackKeys(it)) }
            queueTail.forEach { addAll(DesktopAutoplaySessionState.trackKeys(it)) }
        }
        val recentSpotifyIds = collectRecentSpotifyIds(sessionState, seeds, queueTail)
        val hiddenUris = hiddenTrackUrisProvider()
        val spotify = auth.spotifyApi.value?.takeIf { it.ready.value }
        val resolvedContext = contextUri?.trim()?.takeIf { it.isNotEmpty() }?.let(::canonicalUri)
        val (candidates, relatedBySeed) = gatherRemoteCandidates(spotify, seeds, resolvedContext, recentSpotifyIds)

        val rankLimit = if (requireSpotifyUris) limit + SPOTIFY_BACKFILL_BUFFER else limit
        var ranked = fusionRanker.rank(
            candidates, seeds, excludeKeys, hiddenUris, relatedBySeed, sessionState, queueTail, rankLimit,
        )
        if (ranked.isEmpty()) {
            ranked = fusionRanker.rank(
                buildLocalCandidates(seeds), seeds, excludeKeys, hiddenUris, relatedBySeed, sessionState, queueTail, rankLimit,
            )
        }
        if (ranked.isEmpty()) return emptyList()

        val finalized = finalizeRankedPicks(ranked, spotify, excludeKeys, limit, requireSpotifyUris)
        finalized.forEach { (track, seedKey) -> if (seedKey.isNotEmpty()) sessionState?.recordProvenance(track, seedKey) }
        val tracks = finalized.map { it.first }
        logger.debug(TAG, "Autoplay fusion (${seeds.size} seeds, ${candidates.size} raw): ${tracks.size} tracks")
        return tracks
    }

    private suspend fun gatherRemoteCandidates(
        spotify: SpotifyApi?,
        seeds: List<DesktopAudioTrack>,
        contextUri: String?,
        recentSpotifyIds: List<String>,
    ): Pair<List<RawAutoplayCandidate>, Map<String, Set<String>>> = coroutineScope {
        val jobs = ArrayList<Deferred<SourceHarvest>>()
        val primarySeedKey = DesktopAutoplaySessionState.canonicalSeedKey(seeds.first())
        fun launchTracks(
            timeoutMs: Long,
            source: AutoplayRecSource,
            seedKey: String,
            block: suspend () -> List<DesktopAudioTrack>,
        ) {
            jobs += async {
                val list = withTimeoutOrNull(timeoutMs) { block() }.orEmpty()
                SourceHarvest(list.mapIndexed { i, t -> RawAutoplayCandidate(t, source, seedKey, i) })
            }
        }

        if (spotify != null) {
            for (seed in seeds.take(MAX_SLIDING_SEEDS)) {
                val seedUri = resolveSpotifySeedUri(seed) ?: continue
                val seedKey = DesktopAutoplaySessionState.canonicalSeedKey(seed)
                jobs += async {
                    val res = withTimeoutOrNull(TIMEOUT_RADIO_APOLLO_MS) {
                        spotifySources.fetchRadioApollo(spotify, seedUri, recentSpotifyIds, APOLLO_PER_SEED_COUNT)
                    } ?: RadioApolloResult(emptyList(), emptySet())
                    SourceHarvest(
                        res.tracks.mapIndexed { i, t -> RawAutoplayCandidate(t, AutoplayRecSource.SPOTIFY_RADIO_APOLLO, seedKey, i) },
                        if (res.relatedArtistNames.isNotEmpty()) mapOf(seedKey to res.relatedArtistNames) else emptyMap(),
                    )
                }
            }
            if (contextUri != null && contextUri.startsWith("spotify:playlist:")) {
                launchTracks(TIMEOUT_PLAYLIST_EXTENDER_MS, AutoplayRecSource.SPOTIFY_PLAYLIST_EXTENDER, primarySeedKey) {
                    spotifySources.fetchPlaylistExtender(spotify, contextUri, recentSpotifyIds, EXTENDER_LIMIT)
                }
            }
            for (seed in seeds.filter { it.uri.startsWith("spotify:track:") }.take(MAX_INTERNAL_REC_SEEDS)) {
                val seedKey = DesktopAutoplaySessionState.canonicalSeedKey(seed)
                launchTracks(TIMEOUT_INTERNAL_REC_MS, AutoplayRecSource.SPOTIFY_INTERNAL_RECOMMENDER, seedKey) {
                    spotifySources.fetchInternalRecommender(spotify, seed.uri)
                }
            }
            if (contextUri != null && (contextUri.startsWith("spotify:playlist:") || contextUri.startsWith("spotify:album:"))) {
                launchTracks(TIMEOUT_INSPIRED_MIX_MS, AutoplayRecSource.SPOTIFY_INSPIRED_MIX, primarySeedKey) {
                    fetchInspiredMixSafe(contextUri)
                }
            }
            for (seed in seeds.take(MAX_CROSS_PLATFORM_SEEDS_WITH_SPOTIFY)) {
                val seedKey = DesktopAutoplaySessionState.canonicalSeedKey(seed)
                jobs += async { SourceHarvest(withTimeoutOrNull(TIMEOUT_YTM_MS) { fetchYtmWatchNext(seed, seedKey) }.orEmpty()) }
                jobs += async { SourceHarvest(withTimeoutOrNull(TIMEOUT_SOUNDCLOUD_MS) { fetchSoundCloudRelated(seed, seedKey) }.orEmpty()) }
            }
            seeds.mapNotNull { seed ->
                seed.primaryArtistUri?.takeIf { it.startsWith("spotify:artist:") }
                    ?.let { DesktopAutoplaySessionState.canonicalSeedKey(seed) to it }
            }.distinctBy { it.second }.forEach { (seedKey, artistUri) ->
                jobs += async {
                    val names = withTimeoutOrNull(TIMEOUT_RELATED_ARTISTS_MS) {
                        spotifySources.fetchRelatedArtistNames(spotify, artistUri)
                    }.orEmpty()
                    if (names.isEmpty()) SourceHarvest(emptyList()) else SourceHarvest(emptyList(), mapOf(seedKey to names))
                }
            }
        } else {
            for (seed in seeds.take(MAX_NO_SPOTIFY_SEEDS)) {
                val seedKey = DesktopAutoplaySessionState.canonicalSeedKey(seed)
                jobs += async { SourceHarvest(withTimeoutOrNull(TIMEOUT_YTM_MS) { fetchYtmWatchNext(seed, seedKey) }.orEmpty()) }
                jobs += async { SourceHarvest(withTimeoutOrNull(TIMEOUT_SOUNDCLOUD_MS) { fetchSoundCloudRelated(seed, seedKey) }.orEmpty()) }
            }
        }

        val allCandidates = ArrayList<RawAutoplayCandidate>()
        val relatedMerged = HashMap<String, MutableSet<String>>()
        for (h in jobs.awaitAll()) {
            allCandidates.addAll(h.candidates)
            h.relatedBySeed.forEach { (k, v) -> relatedMerged.getOrPut(k) { HashSet() }.addAll(v) }
        }
        allCandidates to relatedMerged
    }

    private suspend fun finalizeRankedPicks(
        picks: List<RankedAutoplayPick>,
        spotify: SpotifyApi?,
        excludeKeys: Set<String>,
        limit: Int,
        requireSpotifyUris: Boolean,
    ): List<Pair<DesktopAudioTrack, String>> {
        if (spotify == null) {
            val eligible = if (requireSpotifyUris) picks.filter { it.track.uri.startsWith("spotify:track:") } else picks
            return eligible.take(limit).map { it.track to it.primarySeedKey }
        }
        if (!requireSpotifyUris) {
            val top = picks.take(limit)
            val tracks = top.map { it.track }
            val hydrated = withTimeoutOrNull(TIMEOUT_HYDRATE_MS) { spotifySources.hydrateDurations(spotify, tracks) } ?: tracks
            return hydrated.zip(top.map { it.primarySeedKey })
        }
        val resolved = coroutineScope {
            picks.map { pick ->
                async {
                    if (pick.track.uri.startsWith("spotify:track:")) {
                        pick.track to pick.primarySeedKey
                    } else {
                        withTimeoutOrNull(TIMEOUT_RESOLVE_SPOTIFY_MS) {
                            spotifySources.resolveToSpotifyTrack(spotify, pick.track)
                        }?.let { it to pick.primarySeedKey }
                    }
                }
            }.awaitAll().filterNotNull()
        }
        val seen = excludeKeys.toMutableSet()
        val deduped = ArrayList<Pair<DesktopAudioTrack, String>>(limit)
        for (pair in resolved) {
            if (deduped.size >= limit) break
            if (!pair.first.uri.startsWith("spotify:track:")) continue
            val keys = DesktopAutoplaySessionState.trackKeys(pair.first)
            if (keys.any { it in seen }) continue
            seen.addAll(keys)
            deduped += pair
        }
        val hydrated = withTimeoutOrNull(TIMEOUT_HYDRATE_MS) {
            spotifySources.hydrateDurations(spotify, deduped.map { it.first })
        } ?: deduped.map { it.first }
        return hydrated.zip(deduped.map { it.second })
    }

    private suspend fun fetchInspiredMixSafe(contextUri: String): List<DesktopAudioTrack> =
        safeCall("Spotify inspired mix failed for $contextUri", emptyList()) {
            library.startRadioFrom(contextUri)?.tracks.orEmpty()
        }

    private suspend fun fetchYtmWatchNext(seed: DesktopAudioTrack, seedKey: String): List<RawAutoplayCandidate> {
        val videoId = safeCall("YTM video lookup failed", null) {
            builtinAudioResolver.findPrimaryYtmVideoId(DesktopPlaybackAdapters.toExtensionTrackInfo(seed))
        } ?: return emptyList()
        return trySignedInYtmRadio(videoId, seedKey).ifEmpty { tryAnonymousYtmRadio(videoId, seedKey) }
    }

    private suspend fun trySignedInYtmRadio(videoId: String, seedKey: String): List<RawAutoplayCandidate> {
        val ytm = auth.ytmAccount.value?.takeIf { it.signedIn.value } ?: return emptyList()
        return safeCall("Signed-in YTM radio failed for $videoId", emptyList()) {
            val root = signedInYtmNextFetcher(ytm, videoId) ?: return@safeCall emptyList()
            parseYtmWatchNextCandidates(root, seedKey).filter { it.track.id != videoId }
        }
    }

    private suspend fun tryAnonymousYtmRadio(videoId: String, seedKey: String): List<RawAutoplayCandidate> {
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "WEB_REMIX")
                    put("clientVersion", WEB_REMIX_VERSION)
                    put("hl", "en")
                    put("gl", "US")
                }
            }
            put("videoId", videoId)
            put("playlistId", "RDAMVM$videoId")
            put("isAudioOnly", true)
        }
        val request = Request.Builder().url(ytmNextEndpointUrl)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", DESKTOP_UA)
            .header("Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", WEB_REMIX_VERSION)
            .build()
        return executeJson(request)?.let { parseYtmWatchNextCandidates(it, seedKey) }.orEmpty()
    }

    private suspend fun fetchSoundCloudRelated(seed: DesktopAudioTrack, seedKey: String): List<RawAutoplayCandidate> =
        safeCall("SoundCloud related lookup failed for '${seed.title}'", emptyList()) {
            builtinAudioResolver.findRelatedSoundCloudTracks(
                DesktopPlaybackAdapters.toExtensionTrackInfo(seed),
                limit = SOUNDCLOUD_PER_SEED_LIMIT,
            ).mapIndexed { idx, track ->
                RawAutoplayCandidate(track, AutoplayRecSource.SOUNDCLOUD_RELATED, seedKey, idx)
            }
        }

    private inline fun <T> safeCall(label: String, fallback: T, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.debug(TAG, "$label: ${e.message}")
        fallback
    }

    private fun buildLocalCandidates(seeds: List<DesktopAudioTrack>): List<RawAutoplayCandidate> {
        val localTracks = library.localLibrary.value.tracks
        if (localTracks.isEmpty()) return emptyList()
        val seedKey = DesktopAutoplaySessionState.canonicalSeedKey(seeds.first())
        return localTracks.shuffled().mapIndexed { idx, local ->
            RawAutoplayCandidate(local.toAudioTrack(), AutoplayRecSource.LOCAL_LIBRARY, seedKey, idx)
        }
    }

    private fun resolveSpotifySeedUri(seed: DesktopAudioTrack): String? = when {
        seed.uri.startsWith("spotify:track:") -> seed.uri
        seed.primaryArtistUri?.startsWith("spotify:artist:") == true -> seed.primaryArtistUri
        else -> null
    }

    private fun collectRecentSpotifyIds(
        sessionState: DesktopAutoplaySessionState?,
        seeds: List<DesktopAudioTrack>,
        queueTail: List<DesktopAudioTrack>,
    ): List<String> {
        val ordered = LinkedHashSet<String>(MAX_PREV_SPOTIFY_IDS)
        sessionState?.recentSpotifyTrackIds(MAX_PREV_SPOTIFY_IDS)?.let { ordered.addAll(it) }
        seeds.mapNotNull { DesktopAutoplaySessionState.extractSpotifyTrackId(it.uri) }.forEach { ordered += it }
        queueTail.mapNotNull { DesktopAutoplaySessionState.extractSpotifyTrackId(it.uri) }.forEach { ordered += it }
        return ordered.toList().takeLast(MAX_PREV_SPOTIFY_IDS)
    }

    private suspend fun executeJson(request: Request): JsonObject? = withContext(Dispatchers.IO) {
        try {
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                runCatching { json.parseToJsonElement(resp.body.string()) as? JsonObject }.getOrNull()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val TAG = "DesktopAutoplay"
        private const val DEFAULT_MAX_RESULTS = 15
        private const val DEFAULT_BATCH_LIMIT = 12
        private const val MAX_SLIDING_SEEDS = 4
        private const val MAX_INTERNAL_REC_SEEDS = 3
        private const val MAX_CROSS_PLATFORM_SEEDS_WITH_SPOTIFY = 2
        private const val MAX_NO_SPOTIFY_SEEDS = 3
        private const val MAX_PREV_SPOTIFY_IDS = 40
        private const val APOLLO_PER_SEED_COUNT = 20
        private const val EXTENDER_LIMIT = 15
        private const val SOUNDCLOUD_PER_SEED_LIMIT = 12
        private const val SPOTIFY_BACKFILL_BUFFER = 8
        private const val TIMEOUT_RADIO_APOLLO_MS = 2_200L
        private const val TIMEOUT_PLAYLIST_EXTENDER_MS = 1_800L
        private const val TIMEOUT_INTERNAL_REC_MS = 1_800L
        private const val TIMEOUT_INSPIRED_MIX_MS = 1_800L
        private const val TIMEOUT_YTM_MS = 2_500L
        private const val TIMEOUT_SOUNDCLOUD_MS = 2_200L
        private const val TIMEOUT_RELATED_ARTISTS_MS = 1_200L
        private const val TIMEOUT_RESOLVE_SPOTIFY_MS = 1_800L
        private const val TIMEOUT_HYDRATE_MS = 1_200L

        private const val YTM_NEXT_URL = "https://music.youtube.com/youtubei/v1/next?prettyPrint=false"
        private const val WEB_REMIX_VERSION = "1.20251103.01.00"
        private const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        internal fun sanitizeVideoTitle(rawTitle: String): String =
            DesktopAutoplayYtmParser.sanitizeVideoTitle(rawTitle)

        internal fun interleaveRoundRobin(lists: List<List<DesktopAudioTrack>>): List<DesktopAudioTrack> {
            val nonEmpty = lists.filter { it.isNotEmpty() }
            if (nonEmpty.size <= 1) return nonEmpty.firstOrNull().orEmpty()
            val maxLen = nonEmpty.maxOf { it.size }
            return buildList(nonEmpty.sumOf { it.size }) {
                for (i in 0 until maxLen) for (bucket in nonEmpty) if (i < bucket.size) add(bucket[i])
            }
        }

        internal fun isAutoplayJunk(track: DesktopAudioTrack, allowedNoise: Set<String> = emptySet()): Boolean {
            val lowered = allowedNoise.map { it.trim().lowercase(Locale.ROOT) }.toSet()
            val ctx = DesktopAutoplayFusionRanker.JunkFilterContext(
                allowedAlwaysJunk = lowered,
                allowedModifiers = lowered,
                allowUnreleased = "unreleased" in lowered || "throwaway" in lowered,
            )
            return DesktopAutoplayFusionRanker.isAutoplayJunk(track, ctx)
        }

        internal fun parseYtmWatchNextCandidates(root: JsonObject, seedKey: String = ""): List<RawAutoplayCandidate> =
            DesktopAutoplayYtmParser.parseWatchNextCandidates(root, seedKey)

        internal fun parseYtmWatchNextTracks(root: JsonObject): List<DesktopAudioTrack> =
            DesktopAutoplayYtmParser.parseWatchNextTracks(root)

        internal fun filterCandidates(
            candidates: List<DesktopAudioTrack>,
            seedTracks: List<DesktopAudioTrack>,
            excludeKeys: Set<String>,
            allowedNoise: Set<String> = emptySet(),
            maxResults: Int = DEFAULT_MAX_RESULTS,
        ): List<DesktopAudioTrack> {
            if (candidates.isEmpty() || maxResults <= 0) return emptyList()
            val mergedExclude = HashSet<String>(excludeKeys.size + seedTracks.size * 4).apply {
                addAll(excludeKeys)
                addAll(DesktopEngineAutoplayCoordinator.buildExcludeKeys(seedTracks))
            }
            val seedCtx = DesktopAutoplayFusionRanker.buildJunkContext(seedTracks)
            val lowered = allowedNoise.map { it.trim().lowercase(Locale.ROOT) }.toSet()
            val ctx = seedCtx.copy(
                allowedAlwaysJunk = seedCtx.allowedAlwaysJunk + lowered,
                allowedModifiers = seedCtx.allowedModifiers + lowered,
                allowUnreleased = seedCtx.allowUnreleased || "unreleased" in lowered || "throwaway" in lowered,
            )
            val result = ArrayList<DesktopAudioTrack>(maxResults)
            for (cand in candidates) {
                if (result.size >= maxResults) break
                if (DesktopAutoplayFusionRanker.isAutoplayJunk(cand, ctx)) continue
                val fresh = DesktopEngineAutoplayCoordinator.filterFresh(listOf(cand), emptyList()).firstOrNull() ?: continue
                val candKeys = DesktopEngineAutoplayCoordinator.buildExcludeKeys(listOf(fresh))
                if (candKeys.any { it in mergedExclude }) continue
                mergedExclude.addAll(candKeys)
                result += fresh
            }
            return result
        }
    }
}
