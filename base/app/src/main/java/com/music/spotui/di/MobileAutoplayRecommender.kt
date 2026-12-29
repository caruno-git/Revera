/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import app.myspoti.api.canonicalUri
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.spotify.SpotifyApi
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.HiddenSongs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong

/**
 * Parallel multi-source recommendation orchestrator for Android mobile combining Spotify Radio Apollo
 * (with `prev_tracks`), Playlist Extender, Internal Link Recommender, Related Artists affinity, and
 * demoted secondary `inspiredby-mix` through [MobileAutoplayFusionRanker] with Liked-Songs flood protection.
 */
internal class MobileAutoplayRecommender(
    private val spotifySources: MobileAutoplaySpotifySources = MobileAutoplaySpotifySources(),
    private val fusionRanker: MobileAutoplayFusionRanker = MobileAutoplayFusionRanker(),
    private val hiddenTrackIdsProvider: () -> Set<String> = { HiddenSongs.songs.mapTo(HashSet()) { it.id } },
    private val likedTrackIdsProvider: () -> Set<String> = ::collectKnownLikedIds,
) {
    private data class SourceHarvest(
        val candidates: List<MobileRawAutoplayCandidate>,
        val relatedBySeed: Map<String, Set<String>> = emptyMap(),
    )

    suspend fun recommendBatch(
        spotify: SpotifyApi,
        seedTrack: SongsModel? = null,
        contextUri: String? = null,
        sessionState: MobileAutoplaySessionState? = null,
        extraExcludeKeys: Set<String> = emptySet(),
        fallbackSeeds: List<SongsModel> = listOfNotNull(seedTrack),
        queueTail: List<SongsModel> = emptyList(),
        limit: Int = DEFAULT_BATCH_LIMIT,
    ): List<SongsModel> = withContext(Dispatchers.IO) {
        if (limit <= 0) return@withContext emptyList()
        val seeds = (sessionState?.selectSlidingSeeds(seedTrack, fallbackSeeds, MAX_SLIDING_SEEDS)
            ?.takeIf { it.isNotEmpty() }
            ?: fallbackSeeds.filter(MobileAutoplayKeys::isEligibleTrack).take(MAX_SLIDING_SEEDS))
            .filter(MobileAutoplayKeys::isEligibleTrack)
        if (seeds.isEmpty()) return@withContext emptyList()

        val excludeKeys = HashSet<String>(extraExcludeKeys.size + 64).apply {
            addAll(extraExcludeKeys)
            sessionState?.let { addAll(it.excludeKeysSnapshot(seeds)) }
            seeds.forEach { addAll(MobileAutoplayKeys.trackKeys(it)) }
            queueTail.forEach { addAll(MobileAutoplayKeys.trackKeys(it)) }
        }
        val recentSpotifyIds = collectRecentSpotifyIds(sessionState, seeds, queueTail)
        val resolvedContext = contextUri?.trim()
            ?.takeIf { it.isNotEmpty() && !it.startsWith("spotify:station:") }
            ?.let(::canonicalUri)
        val isLikedContext = resolvedContext == SongPlayerConst.LIKED_CONTEXT ||
            sessionState?.activeContextUri() == SongPlayerConst.LIKED_CONTEXT

        val (candidates, relatedBySeed) = gatherCandidates(spotify, seeds, resolvedContext, recentSpotifyIds)
        val ranked = fusionRanker.rank(
            candidates = candidates,
            seeds = seeds,
            excludeKeys = excludeKeys,
            hiddenTrackIds = hiddenTrackIdsProvider(),
            likedTrackIds = if (isLikedContext) emptySet() else likedTrackIdsProvider(),
            penalizeLikedFlood = !isLikedContext,
            relatedArtistsBySeed = relatedBySeed,
            sessionState = sessionState,
            queueTail = queueTail,
            limit = limit,
        )
        if (ranked.isEmpty()) return@withContext emptyList()

        val tracks = ranked.map { it.track }
        val hydrated = withTimeoutOrNull(TIMEOUT_HYDRATE_MS) {
            spotifySources.hydrateDurations(spotify, tracks)
        } ?: tracks
        hydrated.zip(ranked.map { it.primarySeedKey }).forEach { (track, seedKey) ->
            if (seedKey.isNotEmpty()) sessionState?.recordProvenance(track, seedKey)
        }
        AppLog.d("autoplay fusion (${seeds.size} seeds, ${candidates.size} raw, ctx=${resolvedContext ?: "none"}): ${hydrated.size} tracks")
        hydrated
    }

    private suspend fun gatherCandidates(
        spotify: SpotifyApi,
        seeds: List<SongsModel>,
        contextUri: String?,
        recentSpotifyIds: List<String>,
    ): Pair<List<MobileRawAutoplayCandidate>, Map<String, Set<String>>> = coroutineScope {
        val jobs = ArrayList<Deferred<SourceHarvest>>()
        val primarySeedKey = MobileAutoplayKeys.canonicalSeedKey(seeds.first())

        fun launchTracks(
            timeoutMs: Long,
            source: MobileAutoplaySource,
            seedKey: String,
            block: suspend () -> List<SongsModel>,
        ) {
            jobs += async {
                val list = withTimeoutOrNull(timeoutMs) { block() }.orEmpty()
                SourceHarvest(list.mapIndexed { i, t -> MobileRawAutoplayCandidate(t, source, seedKey, i) })
            }
        }

        for (seed in seeds.take(MAX_SLIDING_SEEDS)) {
            val seedUri = MobileAutoplayKeys.spotifyUriOf(seed) ?: continue
            val seedKey = MobileAutoplayKeys.canonicalSeedKey(seed)
            jobs += async {
                val res = withTimeoutOrNull(TIMEOUT_RADIO_APOLLO_MS) {
                    spotifySources.fetchRadioApollo(spotify, seedUri, recentSpotifyIds, APOLLO_PER_SEED_COUNT)
                } ?: MobileRadioApolloResult(emptyList(), emptySet())
                SourceHarvest(
                    candidates = res.tracks.mapIndexed { i, t ->
                        MobileRawAutoplayCandidate(t, MobileAutoplaySource.SPOTIFY_RADIO_APOLLO, seedKey, i)
                    },
                    relatedBySeed = if (res.relatedArtistNames.isNotEmpty()) mapOf(seedKey to res.relatedArtistNames) else emptyMap(),
                )
            }
        }

        if (contextUri != null && contextUri.startsWith("spotify:playlist:")) {
            launchTracks(TIMEOUT_PLAYLIST_EXTENDER_MS, MobileAutoplaySource.SPOTIFY_PLAYLIST_EXTENDER, primarySeedKey) {
                spotifySources.fetchPlaylistExtender(spotify, contextUri, recentSpotifyIds, EXTENDER_LIMIT)
            }
        }

        for (seed in seeds.take(MAX_INTERNAL_REC_SEEDS)) {
            val seedUri = MobileAutoplayKeys.spotifyUriOf(seed) ?: continue
            val seedKey = MobileAutoplayKeys.canonicalSeedKey(seed)
            launchTracks(TIMEOUT_INTERNAL_REC_MS, MobileAutoplaySource.SPOTIFY_INTERNAL_RECOMMENDER, seedKey) {
                spotifySources.fetchInternalRecommender(spotify, seedUri)
            }
        }

        val mixSeed = contextUri?.takeIf {
            it.startsWith("spotify:playlist:") || it.startsWith("spotify:album:")
        } ?: MobileAutoplayKeys.spotifyUriOf(seeds.first())
        if (mixSeed != null) {
            launchTracks(TIMEOUT_INSPIRED_MIX_MS, MobileAutoplaySource.SPOTIFY_INSPIRED_MIX, primarySeedKey) {
                spotifySources.fetchInspiredMix(spotify, mixSeed)
            }
        }

        seeds.mapNotNull { seed ->
            MobileAutoplayKeys.primaryArtistUriOf(seed)?.let { MobileAutoplayKeys.canonicalSeedKey(seed) to it }
        }.distinctBy { it.second }.forEach { (seedKey, artistUri) ->
            jobs += async {
                val names = withTimeoutOrNull(TIMEOUT_RELATED_ARTISTS_MS) {
                    spotifySources.fetchRelatedArtistNames(spotify, artistUri)
                }.orEmpty()
                if (names.isEmpty()) SourceHarvest(emptyList()) else SourceHarvest(emptyList(), mapOf(seedKey to names))
            }
        }

        val allCandidates = ArrayList<MobileRawAutoplayCandidate>()
        val relatedMerged = HashMap<String, MutableSet<String>>()
        for (h in jobs.awaitAll()) {
            allCandidates.addAll(h.candidates)
            h.relatedBySeed.forEach { (k, v) -> relatedMerged.getOrPut(k) { HashSet() }.addAll(v) }
        }
        allCandidates to relatedMerged
    }

    private fun collectRecentSpotifyIds(
        sessionState: MobileAutoplaySessionState?,
        seeds: List<SongsModel>,
        queueTail: List<SongsModel>,
    ): List<String> {
        val ordered = LinkedHashSet<String>(MobileAutoplaySessionState.MAX_RECENT_SPOTIFY_IDS)
        sessionState?.recentSpotifyTrackIds(MobileAutoplaySessionState.MAX_RECENT_SPOTIFY_IDS)?.let { ordered.addAll(it) }
        seeds.mapNotNull(MobileAutoplayKeys::spotifyIdOf).forEach { ordered += it }
        queueTail.mapNotNull(MobileAutoplayKeys::spotifyIdOf).forEach { ordered += it }
        return ordered.toList().takeLast(MobileAutoplaySessionState.MAX_RECENT_SPOTIFY_IDS)
    }

    fun clearCaches() = spotifySources.clearCache()

    companion object {
        private const val DEFAULT_BATCH_LIMIT = 15
        private const val MAX_SLIDING_SEEDS = 4
        private const val MAX_INTERNAL_REC_SEEDS = 3
        private const val APOLLO_PER_SEED_COUNT = 20
        private const val EXTENDER_LIMIT = 15
        private const val TIMEOUT_RADIO_APOLLO_MS = 2_800L
        private const val TIMEOUT_PLAYLIST_EXTENDER_MS = 2_200L
        private const val TIMEOUT_INTERNAL_REC_MS = 2_200L
        private const val TIMEOUT_INSPIRED_MIX_MS = 2_000L
        private const val TIMEOUT_RELATED_ARTISTS_MS = 1_500L
        private const val TIMEOUT_HYDRATE_MS = 1_500L

        internal fun collectKnownLikedIds(): Set<String> {
            val out = HashSet<String>(256)
            Api.LikedCache.tracks?.forEach { song ->
                if (song.spotifyTrackId.isNotBlank()) out += song.spotifyTrackId
            }
            for ((uri, saved) in SongPlayer.library) {
                if (saved && uri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX)) {
                    out += uri.removePrefix(SongPlayerConst.SPOTIFY_TRACK_PREFIX)
                }
            }
            return out
        }
    }
}

/**
 * Process-wide mobile autoplay coordinator shared across [LocalPlayerQueue], [SongPlayerSkipController],
 * [NativeAudioStepQueue], [NativeAudioRecovery], [MixedPlaylistQueue], and [com.music.spotui.data.api.ApiHome].
 */
internal object MobileAutoplay {
    private const val PREWARM_COOLDOWN_MS = 10_000L
    private const val DEFAULT_BATCH_SIZE = 15

    val session = MobileAutoplaySessionState()
    private val recommender = MobileAutoplayRecommender()
    private val generation = AtomicLong(0L)
    private val prewarmLock = Any()

    private var prewarmedTracks: List<SongsModel> = emptyList()
    private var prewarmedGeneration = -1L
    private var prewarmJob: Job? = null
    private var lastPrewarmKey: String? = null
    private var lastPrewarmAtMs = 0L

    fun onContextStarted(contextUri: String?, anchorTracks: List<SongsModel>, startIndex: Int = 0) {
        val clean = contextUri?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("spotify:station:") }
        cancelPrewarm(bumpGeneration = true)
        session.resetForContext(clean, anchorTracks, startIndex)
    }

    fun mergeContextAnchors(contextUri: String?, anchorTracks: List<SongsModel>, startIndex: Int = 0) {
        val clean = contextUri?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("spotify:station:") }
        session.mergeContextAnchorsIfActive(clean, anchorTracks, startIndex)
    }

    fun onPlaybackObserved(track: SongsModel?, isPlaying: Boolean, isBuffering: Boolean, positionMs: Long, durationMs: Long) {
        session.onPlaybackObserved(track, isPlaying, isBuffering, positionMs, durationMs)
    }

    fun onManualSkip(track: SongsModel?, positionMs: Long, durationMs: Long) {
        session.onManualSkip(track, positionMs, durationMs)
    }

    fun registerPlayedOrQueued(tracks: List<SongsModel>) {
        session.registerPlayedOrQueued(tracks)
    }

    fun clearSession() {
        cancelPrewarm(bumpGeneration = true)
        session.clear()
        recommender.clearCaches()
    }

    /** Proactive pre-warm for Spotify Web / Native DRM when 0–1 non-autoplay tracks remain. */
    fun prewarmForTail(seedTrack: SongsModel?, contextUri: String?, queueTail: List<SongsModel>) {
        val seed = seedTrack?.takeIf(MobileAutoplayKeys::isEligibleTrack) ?: return
        if (!MyspotiRuntime.isStarted || !MyspotiRuntime.spotify.ready.value) return
        val expectedGen = generation.get()
        val key = "$expectedGen|${MobileAutoplayKeys.canonicalSeedKey(seed)}"
        val now = System.currentTimeMillis()
        synchronized(prewarmLock) {
            if (prewarmedGeneration == expectedGen && prewarmedTracks.isNotEmpty()) return
            if (prewarmJob?.isActive == true) return
            if (lastPrewarmKey == key && now - lastPrewarmAtMs < PREWARM_COOLDOWN_MS) return
            lastPrewarmKey = key
            lastPrewarmAtMs = now
            prewarmJob = MyspotiRuntime.scope.launch {
                val batch = try {
                    recommender.recommendBatch(
                        spotify = MyspotiRuntime.spotify,
                        seedTrack = seed,
                        contextUri = contextUri ?: session.activeContextUri(),
                        sessionState = session,
                        queueTail = queueTail,
                        limit = DEFAULT_BATCH_SIZE,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLog.d("autoplay prewarm failed: ${e.message}")
                    emptyList()
                }
                synchronized(prewarmLock) {
                    if (generation.get() == expectedGen && batch.isNotEmpty()) {
                        prewarmedTracks = batch
                        prewarmedGeneration = expectedGen
                        AppLog.d("autoplay prewarmed ${batch.size} tracks for ${seed.title}")
                    }
                }
            }
        }
    }

    /**
     * Returns a fresh Fusion batch (consuming any valid pre-warmed batch first) and registers it
     * into session history so subsequent batches never repeat tracks.
     */
    suspend fun nextBatch(
        seedTrack: SongsModel?,
        contextUri: String? = null,
        extraExcludeIds: Collection<String> = emptyList(),
        fallbackSeeds: List<SongsModel> = listOfNotNull(seedTrack),
        queueTail: List<SongsModel> = emptyList(),
        limit: Int = DEFAULT_BATCH_SIZE,
    ): List<SongsModel> {
        val excludeKeys = HashSet<String>(extraExcludeIds.size * 2 + 16).apply {
            extraExcludeIds.mapNotNull(MobileAutoplayKeys::extractSpotifyTrackId).forEach { id ->
                val low = id.lowercase()
                add("i:$low")
                add("u:spotify:track:$low")
            }
            seedTrack?.let { addAll(MobileAutoplayKeys.trackKeys(it)) }
            queueTail.forEach { addAll(MobileAutoplayKeys.trackKeys(it)) }
        }
        val expectedGen = generation.get()
        val cached = consumePrewarmed(expectedGen)
            .filter { cand -> MobileAutoplayKeys.trackKeys(cand).none { it in excludeKeys } }
        if (cached.isNotEmpty()) {
            val picked = cached.take(limit)
            session.registerPlayedOrQueued(picked)
            return picked
        }
        if (!MyspotiRuntime.isStarted) return emptyList()
        val fetched = recommender.recommendBatch(
            spotify = MyspotiRuntime.spotify,
            seedTrack = seedTrack,
            contextUri = contextUri ?: session.activeContextUri(),
            sessionState = session,
            extraExcludeKeys = excludeKeys,
            fallbackSeeds = fallbackSeeds,
            queueTail = queueTail,
            limit = limit,
        )
        if (fetched.isNotEmpty()) session.registerPlayedOrQueued(fetched)
        return fetched
    }

    /** Stateless recommendation helper for [com.music.spotui.data.api.ApiHome.getRecommendations] and SmartShuffle. */
    suspend fun recommendForSeeds(
        seedTrackIds: List<String>,
        contextUri: String? = null,
        limit: Int = 25,
    ): List<SongsModel> {
        if (!MyspotiRuntime.isStarted) return emptyList()
        val seeds = seedTrackIds
            .mapNotNull(MobileAutoplayKeys::extractSpotifyTrackId)
            .distinct()
            .takeLast(4)
            .map { id ->
                SongsModel(
                    id = MobileAutoplaySpotifySources.stableTrackId(id),
                    title = id,
                    album = "",
                    singer = "",
                    coverUri = "",
                    url = "spotify:track:$id",
                    spotifyTrackId = id,
                )
            }
        if (seeds.isEmpty()) return emptyList()
        return recommender.recommendBatch(
            spotify = MyspotiRuntime.spotify,
            seedTrack = seeds.last(),
            contextUri = contextUri,
            sessionState = null,
            fallbackSeeds = seeds.asReversed(),
            limit = limit,
        )
    }

    /** Resolves a station URI + explicit ordered track URIs for Spotify Web / Native DRM continuation. */
    suspend fun resolveRadioBatch(
        seedUri: String,
        seedTrack: SongsModel?,
        fallbackContextUri: String?,
        queueTail: List<SongsModel> = emptyList(),
        limit: Int = DEFAULT_BATCH_SIZE,
    ): Pair<String, List<SongsModel>>? {
        val seedId = MobileAutoplayKeys.extractSpotifyTrackId(seedUri) ?: return null
        val effectiveSeed = seedTrack?.takeIf { MobileAutoplayKeys.spotifyIdOf(it) == seedId }
            ?: SongsModel(
                id = MobileAutoplaySpotifySources.stableTrackId(seedId),
                title = seedId,
                album = "",
                singer = "",
                coverUri = "",
                url = "spotify:track:$seedId",
                spotifyTrackId = seedId,
            )
        val batch = nextBatch(
            seedTrack = effectiveSeed,
            contextUri = fallbackContextUri,
            extraExcludeIds = listOf(seedId),
            queueTail = queueTail,
            limit = limit,
        )
        if (batch.isEmpty()) return null
        return "spotify:station:track:$seedId" to batch
    }

    private fun consumePrewarmed(expectedGen: Long): List<SongsModel> = synchronized(prewarmLock) {
        if (prewarmedGeneration == expectedGen && prewarmedTracks.isNotEmpty()) {
            val snap = prewarmedTracks
            prewarmedTracks = emptyList()
            prewarmedGeneration = -1L
            snap
        } else {
            emptyList()
        }
    }

    private fun cancelPrewarm(bumpGeneration: Boolean) {
        val toCancel = synchronized(prewarmLock) {
            if (bumpGeneration) generation.incrementAndGet()
            prewarmedTracks = emptyList()
            prewarmedGeneration = -1L
            lastPrewarmKey = null
            lastPrewarmAtMs = 0L
            prewarmJob.also { prewarmJob = null }
        }
        toCancel?.cancel()
    }
}
