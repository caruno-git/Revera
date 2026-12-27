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

/**
 * Multi-source autoplay radio recommender used whenever a playlist or queue finishes:
 * 1. Spotify Seed Radio (when a Spotify account is connected and the seed is a Spotify track)
 * 2. Signed-in YouTube Music Watch-Next Radio (personalized when YTM account is connected)
 * 3. Anonymous YouTube Music Watch-Next Radio (`RDAMVM<videoId>`, zero login required)
 * 4. SoundCloud v2 Related Tracks (underground / indie artists missing from Spotify/YTM)
 * 5. Local Library fallback (same artist first, then unplayed local tracks when offline)
 */
internal class DesktopAutoplayRecommender(
    private val auth: DesktopAuthSession,
    private val library: DesktopLibraryStore,
    private val builtinAudioResolver: DesktopBuiltinAudioResolver,
    private val httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    private val ytmNextEndpointUrl: String = YTM_NEXT_URL,
) {
    suspend fun recommend(
        seedTrack: DesktopAudioTrack,
        excludeKeys: Set<String>,
        maxResults: Int = DEFAULT_MAX_RESULTS,
    ): List<DesktopAudioTrack> {
        if (seedTrack.isLive) return emptyList()
        val seedInfo = seedTrack.toTrackInfo()

        // Stage 1: Spotify seed radio (works for Free & Premium Spotify sessions too).
        if (seedTrack.uri.startsWith("spotify:track:") && auth.spotifyApi.value?.ready?.value == true) {
            val spotifyRadio = trySpotifyRadio(seedTrack, excludeKeys, maxResults)
            if (spotifyRadio.isNotEmpty()) {
                logger.debug(TAG, "Autoplay via Spotify Radio: ${spotifyRadio.size} tracks from '${seedTrack.title}'")
                return spotifyRadio
            }
        }

        // Stage 2 & 3: YouTube Music Watch-Next Radio (authenticated first, then anonymous pure HTTP).
        val videoId = runCatching { builtinAudioResolver.findPrimaryYtmVideoId(seedInfo) }.getOrNull()
        if (!videoId.isNullOrBlank()) {
            val ytmAuthRadio = trySignedInYtmRadio(videoId, excludeKeys, maxResults)
            if (ytmAuthRadio.isNotEmpty()) {
                logger.debug(TAG, "Autoplay via YTM Account Radio: ${ytmAuthRadio.size} tracks from '${seedTrack.title}'")
                return ytmAuthRadio
            }
            val ytmAnonRadio = tryAnonymousYtmRadio(videoId, excludeKeys, maxResults)
            if (ytmAnonRadio.isNotEmpty()) {
                logger.debug(TAG, "Autoplay via YTM Radio: ${ytmAnonRadio.size} tracks from '${seedTrack.title}'")
                return ytmAnonRadio
            }
        }

        // Stage 4: SoundCloud v2 related tracks (ideal for underground / SC-native artists).
        val scRelated = trySoundCloudRelated(seedInfo, excludeKeys, maxResults)
        if (scRelated.isNotEmpty()) {
            logger.debug(TAG, "Autoplay via SoundCloud Related: ${scRelated.size} tracks from '${seedTrack.title}'")
            return scRelated
        }

        // Stage 5: Local library fallback when offline or remote radio unavailable.
        return recommendFromLocalLibrary(seedTrack, excludeKeys, maxResults)
    }

    private suspend fun trySpotifyRadio(
        seedTrack: DesktopAudioTrack,
        excludeKeys: Set<String>,
        maxResults: Int,
    ): List<DesktopAudioTrack> = try {
        val page = library.startRadioFrom(seedTrack.uri) ?: return emptyList()
        filterCandidates(page.tracks, seedTrack, excludeKeys, maxResults)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.debug(TAG, "Spotify radio failed for '${seedTrack.title}': ${e.message}")
        emptyList()
    }

    private suspend fun trySignedInYtmRadio(
        videoId: String,
        excludeKeys: Set<String>,
        maxResults: Int,
    ): List<DesktopAudioTrack> {
        val ytm = auth.ytmAccount.value?.takeIf { it.signedIn.value } ?: return emptyList()
        return try {
            val page = YtmQueueRecommendations(ytm.api).load("ytmusic:track:$videoId")
            val mapped = page.tracks.map { t ->
                val base = t.toAudioTrack(DesktopTrackSource.YTMUSIC)
                base.copy(title = sanitizeVideoTitle(base.title))
            }
            filterCandidates(mapped, seedTrack = null, excludeKeys = excludeKeys, maxResults = maxResults)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(TAG, "Signed-in YTM radio failed for $videoId: ${e.message}")
            emptyList()
        }
    }

    private suspend fun tryAnonymousYtmRadio(
        videoId: String,
        excludeKeys: Set<String>,
        maxResults: Int,
    ): List<DesktopAudioTrack> {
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
        val parsed = parseYtmWatchNextTracks(root)
        return filterCandidates(parsed, seedTrack = null, excludeKeys = excludeKeys, maxResults = maxResults)
    }

    private suspend fun trySoundCloudRelated(
        seedInfo: TrackInfo,
        excludeKeys: Set<String>,
        maxResults: Int,
    ): List<DesktopAudioTrack> = try {
        val related = builtinAudioResolver.findRelatedSoundCloudTracks(seedInfo, limit = maxResults + 6)
        filterCandidates(related, seedTrack = null, excludeKeys = excludeKeys, maxResults = maxResults)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.debug(TAG, "SoundCloud related lookup failed: ${e.message}")
        emptyList()
    }

    private fun recommendFromLocalLibrary(
        seedTrack: DesktopAudioTrack,
        excludeKeys: Set<String>,
        maxResults: Int,
    ): List<DesktopAudioTrack> {
        val localTracks = library.localLibrary.value.tracks
        if (localTracks.isEmpty()) return emptyList()
        val seedArtistLower = seedTrack.artist.substringBefore(',').trim().lowercase()
        val mapped = localTracks.map { it.toAudioTrack() }
        val sameArtist = mapped.filter {
            seedArtistLower.isNotBlank() && it.artist.lowercase().contains(seedArtistLower)
        }.shuffled()
        val others = mapped.filterNot {
            seedArtistLower.isNotBlank() && it.artist.lowercase().contains(seedArtistLower)
        }.shuffled()
        return filterCandidates(sameArtist + others, seedTrack, excludeKeys, maxResults)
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
        private const val YTM_NEXT_URL = "https://music.youtube.com/youtubei/v1/next?prettyPrint=false"
        private const val WEB_REMIX_VERSION = "1.20251103.01.00"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"
        private val VIDEO_ID_REGEX = Regex("""^[A-Za-z0-9_-]{11}$""")
        private val VIDEO_SUFFIX_REGEX = Regex(
            """\s*[\(\[]\s*(official\s+(music\s+|lyric\s+|audio\s+)?video|official\s+audio|official\s+mv|music\s+video|lyric\s+video|hd|4k)\s*[\)\]]\s*$""",
            RegexOption.IGNORE_CASE,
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
            seedTrack: DesktopAudioTrack?,
            excludeKeys: Set<String>,
            maxResults: Int,
        ): List<DesktopAudioTrack> {
            if (candidates.isEmpty() || maxResults <= 0) return emptyList()
            val seedQueue = listOfNotNull(seedTrack)
            val mergedExclude = HashSet<String>(excludeKeys.size + 4).apply {
                addAll(excludeKeys)
                addAll(DesktopEngineAutoplayCoordinator.buildExcludeKeys(seedQueue))
            }
            val result = ArrayList<DesktopAudioTrack>(maxResults)
            for (cand in candidates) {
                if (result.size >= maxResults) break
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
