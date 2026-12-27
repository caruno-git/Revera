/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.best
import app.myspoti.extensions.TrackInfo
import app.myspoti.ytmusic.YtmParse
import app.myspoti.ytmusic.YtmQueueRecommendations
import app.revera.desktop.audio.DesktopBuiltinAudioResolver
import app.revera.desktop.audio.DesktopEngineAutoplayCoordinator
import app.revera.desktop.audio.DesktopYouTubeMusicParser
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopLibraryStore
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.runtime.DesktopLibraryMappers.toAudioTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale

/**
 * Multi-source, whole-playlist autoplay radio recommender:
 * 1. Spotify Playlist/Context Radio (`spotify:playlist:` / `spotify:album:`) or parallel multi-seed Spotify Radio
 * 2. Parallel multi-seed YouTube Music Watch-Next Radio (authenticated first, then anonymous pure HTTP)
 * 3. Parallel multi-seed SoundCloud v2 Related Tracks (underground / SC-native artists)
 * 4. Local Library fallback (matching playlist artists first when offline)
 *
 * Interleaves tracks round-robin across seeds so recommendations mirror the entire playlist rather
 * than only the final played track, and filters out non-music clutter (YTPMV, memes, nightcore, etc.).
 */
internal class DesktopAutoplayRecommender(
    private val auth: DesktopAuthSession,
    private val library: DesktopLibraryStore,
    private val builtinAudioResolver: DesktopBuiltinAudioResolver,
    private val httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    private val contextUriProvider: () -> String? = { null },
    private val ytmNextEndpointUrl: String = YTM_NEXT_URL,
) {
    suspend fun recommend(
        seedTracks: List<DesktopAudioTrack>,
        excludeKeys: Set<String>,
        maxResults: Int = DEFAULT_MAX_RESULTS,
    ): List<DesktopAudioTrack> {
        val validSeeds = seedTracks.filterNot { it.isLive }
        if (validSeeds.isEmpty()) return emptyList()
        val allowedNoise = extractSeedNoiseTerms(validSeeds)

        // Stage 1: Spotify whole-playlist radio first, then parallel multi-seed Spotify track radio.
        if (auth.spotifyApi.value?.ready?.value == true) {
            val spotifyTracks = trySpotifyPlaylistAndMultiSeedRadio(validSeeds, excludeKeys, allowedNoise, maxResults)
            if (spotifyTracks.isNotEmpty()) {
                logger.debug(TAG, "Autoplay via Spotify Radio (${validSeeds.size} seeds): ${spotifyTracks.size} tracks")
                return spotifyTracks
            }
        }

        // Stage 2 & 3: Parallel multi-seed YouTube Music Watch-Next Radio (authenticated or anonymous).
        val ytmTracks = tryMultiSeedYtmRadio(validSeeds, excludeKeys, allowedNoise, maxResults)
        if (ytmTracks.isNotEmpty()) {
            logger.debug(TAG, "Autoplay via YTM Multi-Seed Radio (${validSeeds.size} seeds): ${ytmTracks.size} tracks")
            return ytmTracks
        }

        // Stage 4: Parallel multi-seed SoundCloud v2 related tracks (underground / SC-native playlists).
        val scTracks = tryMultiSeedSoundCloudRelated(validSeeds, excludeKeys, allowedNoise, maxResults)
        if (scTracks.isNotEmpty()) {
            logger.debug(TAG, "Autoplay via SoundCloud Multi-Seed Related (${validSeeds.size} seeds): ${scTracks.size} tracks")
            return scTracks
        }

        // Stage 5: Local library fallback when offline or remote radio unavailable.
        return recommendFromLocalLibrary(validSeeds, excludeKeys, maxResults)
    }

    private suspend fun trySpotifyPlaylistAndMultiSeedRadio(
        seeds: List<DesktopAudioTrack>,
        excludeKeys: Set<String>,
        allowedNoise: Set<String>,
        maxResults: Int,
    ): List<DesktopAudioTrack> {
        val contextUri = contextUriProvider()?.trim().orEmpty()
        if (contextUri.startsWith("spotify:playlist:") || contextUri.startsWith("spotify:album:")) {
            val playlistRadio = try {
                library.startRadioFrom(contextUri)?.tracks.orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.debug(TAG, "Spotify playlist radio failed for $contextUri: ${e.message}")
                emptyList()
            }
            val filtered = filterCandidates(playlistRadio, seeds, excludeKeys, allowedNoise, maxResults)
            if (filtered.isNotEmpty()) return filtered
        }

        val spotifySeeds = seeds.filter { it.uri.startsWith("spotify:track:") }.take(MAX_REMOTE_SEEDS)
        if (spotifySeeds.isEmpty()) return emptyList()
        val perSeedLists = coroutineScope {
            spotifySeeds.map { seed ->
                async {
                    try {
                        library.startRadioFrom(seed.uri)?.tracks.orEmpty()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.debug(TAG, "Spotify track radio failed for '${seed.title}': ${e.message}")
                        emptyList()
                    }
                }
            }.awaitAll()
        }
        val interleaved = interleaveRoundRobin(perSeedLists)
        return filterCandidates(interleaved, seeds, excludeKeys, allowedNoise, maxResults)
    }

    private suspend fun tryMultiSeedYtmRadio(
        seeds: List<DesktopAudioTrack>,
        excludeKeys: Set<String>,
        allowedNoise: Set<String>,
        maxResults: Int,
    ): List<DesktopAudioTrack> {
        val chosen = seeds.take(MAX_REMOTE_SEEDS)
        val perSeedLists = coroutineScope {
            chosen.map { seed ->
                async {
                    val videoId = runCatching { builtinAudioResolver.findPrimaryYtmVideoId(seed.toTrackInfo()) }
                        .getOrNull()
                        ?: return@async emptyList<DesktopAudioTrack>()
                    val signedIn = trySignedInYtmRadio(videoId)
                    signedIn.ifEmpty { tryAnonymousYtmRadio(videoId) }
                }
            }.awaitAll()
        }
        val interleaved = interleaveRoundRobin(perSeedLists)
        return filterCandidates(interleaved, seeds, excludeKeys, allowedNoise, maxResults)
    }

    private suspend fun trySignedInYtmRadio(videoId: String): List<DesktopAudioTrack> {
        val ytm = auth.ytmAccount.value?.takeIf { it.signedIn.value } ?: return emptyList()
        return try {
            val page = YtmQueueRecommendations(ytm.api).load("ytmusic:track:$videoId")
            page.tracks.map { t ->
                val base = t.toAudioTrack(DesktopTrackSource.YTMUSIC)
                base.copy(title = sanitizeVideoTitle(base.title))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(TAG, "Signed-in YTM radio failed for $videoId: ${e.message}")
            emptyList()
        }
    }

    private suspend fun tryAnonymousYtmRadio(videoId: String): List<DesktopAudioTrack> {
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
        val request = Request.Builder()
            .url(ytmNextEndpointUrl)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", DESKTOP_UA)
            .header("Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", WEB_REMIX_VERSION)
            .build()
        val root = executeJson(request) ?: return emptyList()
        return parseYtmWatchNextTracks(root)
    }

    private suspend fun tryMultiSeedSoundCloudRelated(
        seeds: List<DesktopAudioTrack>,
        excludeKeys: Set<String>,
        allowedNoise: Set<String>,
        maxResults: Int,
    ): List<DesktopAudioTrack> {
        val chosen = seeds.take(MAX_REMOTE_SEEDS)
        val perSeedLimit = ((maxResults / chosen.size.coerceAtLeast(1)) + 5).coerceAtLeast(8)
        val perSeedLists = coroutineScope {
            chosen.map { seed ->
                async {
                    try {
                        builtinAudioResolver.findRelatedSoundCloudTracks(seed.toTrackInfo(), limit = perSeedLimit)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.debug(TAG, "SoundCloud related lookup failed for '${seed.title}': ${e.message}")
                        emptyList()
                    }
                }
            }.awaitAll()
        }
        val interleaved = interleaveRoundRobin(perSeedLists)
        return filterCandidates(interleaved, seeds, excludeKeys, allowedNoise, maxResults)
    }

    private fun recommendFromLocalLibrary(
        seeds: List<DesktopAudioTrack>,
        excludeKeys: Set<String>,
        maxResults: Int,
    ): List<DesktopAudioTrack> {
        val localTracks = library.localLibrary.value.tracks
        if (localTracks.isEmpty()) return emptyList()
        val seedArtists = seeds.mapNotNull {
            it.artist.substringBefore(',').trim().lowercase(Locale.ROOT).takeIf { name -> name.isNotEmpty() }
        }.toSet()
        val mapped = localTracks.map { it.toAudioTrack() }
        val sameArtist = mapped.filter { t ->
            val low = t.artist.lowercase(Locale.ROOT)
            seedArtists.any { low.contains(it) }
        }.shuffled()
        val others = mapped.filterNot { it in sameArtist }.shuffled()
        return filterCandidates(sameArtist + others, seeds, excludeKeys, emptySet(), maxResults)
    }

    private suspend fun executeJson(request: Request): JsonObject? = withContext(Dispatchers.IO) {
        try {
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val raw = resp.body.string()
                runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun DesktopAudioTrack.toTrackInfo(): TrackInfo = TrackInfo(
        id = id,
        uri = uri,
        title = title,
        artist = artist,
        artists = artists,
        album = album,
        durationMs = durationMs,
        isrc = isrc,
        cover = coverUrl,
    )

    companion object {
        private const val TAG = "DesktopAutoplay"
        private const val DEFAULT_MAX_RESULTS = 15
        private const val MAX_REMOTE_SEEDS = 3
        private const val MIN_AUTOPLAY_DURATION_MS = 50_000L
        private const val MAX_AUTOPLAY_DURATION_MS = 12 * 60_000L
        private const val YTM_NEXT_URL = "https://music.youtube.com/youtubei/v1/next?prettyPrint=false"
        private const val WEB_REMIX_VERSION = "1.20251103.01.00"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"
        private val VIDEO_ID_REGEX = Regex("""^[A-Za-z0-9_-]{11}$""")
        private val VIDEO_SUFFIX_REGEX = Regex(
            """\s*[\(\[]\s*(official\s+(music\s+|lyric\s+|audio\s+)?video|official\s+audio|official\s+mv|music\s+video|lyric\s+video|hd|4k)\s*[\)\]]\s*$""",
            RegexOption.IGNORE_CASE,
        )
        private val AUTOPLAY_JUNK_TERMS = listOf(
            "ytpmv", "ytp ", "meme", "parody", "earrape", "1 hour", "10 hours", "10 hour",
            "looped", "nightcore", "daycore", "slowed", "sped up", "sped-up", "8d audio",
            "reaction", "tutorial", "gameplay", "full album", "compilation", "mashup",
            "amv", "mmd", "shorts", "tiktok", "karaoke", "cover by", "piano cover",
            "guitar cover", "live at ", "animated", "cartoon", "cartoons",
        )
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        internal fun sanitizeVideoTitle(rawTitle: String): String {
            var current = rawTitle.trim()
            repeat(2) {
                val stripped = VIDEO_SUFFIX_REGEX.replace(current, "").trim()
                if (stripped.isNotBlank() && stripped != current) {
                    current = stripped
                }
            }
            return current
        }

        internal fun interleaveRoundRobin(lists: List<List<DesktopAudioTrack>>): List<DesktopAudioTrack> {
            val nonEmpty = lists.filter { it.isNotEmpty() }
            if (nonEmpty.isEmpty()) return emptyList()
            if (nonEmpty.size == 1) return nonEmpty.first()
            val maxLen = nonEmpty.maxOf { it.size }
            val out = ArrayList<DesktopAudioTrack>(nonEmpty.sumOf { it.size })
            for (i in 0 until maxLen) {
                for (bucket in nonEmpty) {
                    if (i < bucket.size) out += bucket[i]
                }
            }
            return out
        }

        internal fun isAutoplayJunk(track: DesktopAudioTrack, allowedNoise: Set<String> = emptySet()): Boolean {
            if (track.durationMs in 1L until MIN_AUTOPLAY_DURATION_MS) return true
            if (track.durationMs > MAX_AUTOPLAY_DURATION_MS) return true
            val combined = "${track.title} ${track.artist}".lowercase(Locale.ROOT)
            return AUTOPLAY_JUNK_TERMS.any { term -> term !in allowedNoise && combined.contains(term) }
        }

        private fun extractSeedNoiseTerms(seeds: List<DesktopAudioTrack>): Set<String> {
            val combined = seeds.joinToString(" ") { "${it.title} ${it.artist}" }.lowercase(Locale.ROOT)
            return AUTOPLAY_JUNK_TERMS.filter { combined.contains(it) }.toSet()
        }

        internal fun parseYtmWatchNextTracks(root: JsonObject): List<DesktopAudioTrack> {
            val renderers = YtmParse.deep(root, "playlistPanelVideoRenderer")
            val out = ArrayList<DesktopAudioTrack>(renderers.size)
            val seenIds = HashSet<String>()
            for (row in renderers) {
                val videoId = row.str("videoId")?.trim() ?: continue
                if (!VIDEO_ID_REGEX.matches(videoId) || !seenIds.add(videoId)) continue
                val rawTitle = YtmParse.text(row["title"] as? JsonObject)?.trim().orEmpty()
                if (rawTitle.isBlank()) continue
                val title = sanitizeVideoTitle(rawTitle)
                val durationMs = DesktopYouTubeMusicParser.parseDurationMs(
                    YtmParse.text(row["lengthText"] as? JsonObject).orEmpty(),
                )
                val (artists, album) = parseByline(row["longBylineText"] as? JsonObject)
                val coverUrl = extractBestThumbnailUrl(row["thumbnail"] as? JsonObject)
                out += DesktopAudioTrack(
                    id = videoId,
                    uri = "ytmusic:track:$videoId",
                    title = title,
                    artist = artists.joinToString(", "),
                    artists = artists,
                    album = album,
                    durationMs = durationMs,
                    coverUrl = coverUrl,
                    source = DesktopTrackSource.YTMUSIC,
                )
            }
            return out
        }

        internal fun filterCandidates(
            candidates: List<DesktopAudioTrack>,
            seedTracks: List<DesktopAudioTrack>,
            excludeKeys: Set<String>,
            allowedNoise: Set<String> = emptySet(),
            maxResults: Int = DEFAULT_MAX_RESULTS,
        ): List<DesktopAudioTrack> {
            if (candidates.isEmpty() || maxResults <= 0) return emptyList()
            val mergedExclude = HashSet<String>(excludeKeys.size + seedTracks.size * 3).apply {
                addAll(excludeKeys)
                addAll(DesktopEngineAutoplayCoordinator.buildExcludeKeys(seedTracks))
            }
            val result = ArrayList<DesktopAudioTrack>(maxResults)
            for (cand in candidates) {
                if (result.size >= maxResults) break
                if (isAutoplayJunk(cand, allowedNoise)) continue
                val fresh = DesktopEngineAutoplayCoordinator.filterFresh(listOf(cand), emptyList())
                    .firstOrNull() ?: continue
                val candKeys = DesktopEngineAutoplayCoordinator.buildExcludeKeys(listOf(fresh))
                if (candKeys.any { it in mergedExclude }) continue
                mergedExclude.addAll(candKeys)
                result += fresh
            }
            return result
        }

        private fun parseByline(bylineObj: JsonObject?): Pair<List<String>, String> {
            val runs = (bylineObj?.get("runs") as? JsonArray).orEmpty()
            val artists = ArrayList<String>()
            var album = ""
            for (elem in runs) {
                val run = elem as? JsonObject ?: continue
                val text = run.str("text")?.trim().orEmpty()
                if (text.isEmpty() || text == "•" || text == "·" || text == "&" || text == ",") continue
                val pageType = (((run["navigationEndpoint"] as? JsonObject)
                    ?.get("browseEndpoint") as? JsonObject)
                    ?.get("browseEndpointContextSupportedConfigs") as? JsonObject)
                    ?.let { it["browseEndpointContextMusicConfig"] as? JsonObject }
                    ?.str("pageType")
                    .orEmpty()
                when {
                    pageType.contains("ARTIST", ignoreCase = true) -> artists += text
                    pageType.contains("ALBUM", ignoreCase = true) -> if (album.isEmpty()) album = text
                }
            }
            if (artists.isEmpty()) {
                val fallback = YtmParse.text(bylineObj).orEmpty()
                    .substringBefore("•")
                    .substringBefore("·")
                    .trim()
                if (fallback.isNotEmpty()) artists += fallback
            }
            return artists.distinct() to album
        }

        private fun extractBestThumbnailUrl(thumbObj: JsonObject?): String? {
            val arr = (thumbObj?.get("thumbnails") as? JsonArray).orEmpty()
            val images = arr.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val url = obj.str("url")?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                    ?: return@mapNotNull null
                val w = (obj["width"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
                val h = (obj["height"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
                app.myspoti.api.Image(url = url, width = w, height = h)
            }
            return images.best(544)?.url
        }

        private fun JsonObject.str(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull
    }
}
