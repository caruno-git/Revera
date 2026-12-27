/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.TrackInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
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
 * YouTube Music InnerTube search and player HTTP client with bounded TTL caching
 * and automatic HLS audio-playlist fallback when direct MP4 AAC formats are absent.
 */
internal class DesktopYtmAudioClient(
    private val httpClient: OkHttpClient,
    clockMs: () -> Long,
    private val searchEndpointUrl: String,
    private val playerEndpointUrl: String,
) {
    private data class HlsManifestCandidate(
        val manifestUrl: String,
        val headers: Map<String, String>,
        val durationMs: Long?,
    )

    private val videoIdCache = TimedLruCache<List<String>>(MAX_CACHE_ENTRIES, clockMs)
    private val streamCache = TimedLruCache<AudioStream>(MAX_CACHE_ENTRIES, clockMs)

    fun invalidateStream(track: TrackInfo) {
        val ids = LinkedHashSet<String>()
        DesktopYouTubeMusicParser.extractDirectVideoId(track)?.let { ids += it }
        val searchKey = videoIdCacheKey(track)
        videoIdCache.peekUnchecked(searchKey)?.let { ids.addAll(it) }
        for (vid in ids) {
            streamCache.remove("$vid:true")
            streamCache.remove("$vid:false")
        }
    }

    suspend fun resolveYouTubeMusicSongs(
        track: TrackInfo,
        directVideoId: String?,
        preferCompact: Boolean,
    ): AudioStream? {
        val candidateIds = if (directVideoId != null) {
            listOf(directVideoId)
        } else {
            findVideoIdsCached(track)
        }
        for (vid in candidateIds.take(MAX_PLAYER_CANDIDATES)) {
            val cacheKey = "$vid:$preferCompact"
            streamCache.get(cacheKey)?.let { return it }
            val stream = resolvePlayerStream(vid, preferCompact)
            if (stream != null) {
                streamCache.put(cacheKey, stream, STREAM_URL_TTL_MS)
                return stream
            }
        }
        return null
    }

    suspend fun findPrimaryYtmVideoId(track: TrackInfo): String? =
        DesktopYouTubeMusicParser.extractDirectVideoId(track) ?: findVideoIdsCached(track).firstOrNull()

    private suspend fun findVideoIdsCached(track: TrackInfo): List<String> {
        val key = videoIdCacheKey(track)
        videoIdCache.get(key)?.let { return it }
        val query = DesktopYouTubeMusicParser.buildSearchQuery(track)
        if (query.isBlank()) return emptyList()

        // Primary: strict Songs / Art Track filter. Fallback to relaxed YTM search only when Songs misses
        // (e.g. Vocaloid / Japanese / indie tracks uploaded outside the official Art Track bucket).
        val songsCandidates = searchYtm(query, songsOnly = true)
        val ranked = DesktopYouTubeMusicParser.rankCandidates(track, songsCandidates, relaxed = false)
            .ifEmpty {
                val general = searchYtm(query, songsOnly = false)
                DesktopYouTubeMusicParser.rankCandidates(track, general, relaxed = true)
            }
            .map { it.videoId }
            .distinct()
        if (ranked.isNotEmpty()) {
            videoIdCache.put(key, ranked, VIDEO_ID_TTL_MS)
        }
        return ranked
    }

    private suspend fun searchYtm(query: String, songsOnly: Boolean): List<DesktopBuiltinAudioResolver.SearchCandidate> {
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "WEB_REMIX")
                    put("clientVersion", WEB_REMIX_VERSION)
                    put("hl", "en")
                    put("gl", "US")
                }
            }
            put("query", query)
            if (songsOnly) put("params", YTM_SONGS_SEARCH_PARAMS)
        }
        val request = Request.Builder()
            .url(searchEndpointUrl)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", DESKTOP_UA)
            .header("Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", WEB_REMIX_VERSION)
            .build()
        val body = executeJson(request) ?: return emptyList()
        return DesktopYouTubeMusicParser.parseSearchCandidates(body)
    }

    private suspend fun resolvePlayerStream(videoId: String, preferCompact: Boolean): AudioStream? {
        val hlsCandidates = ArrayList<HlsManifestCandidate>(2)
        val seenHlsUrls = HashSet<String>()
        for (profile in DesktopYouTubeMusicParser.PLAYER_CLIENTS) {
            val payload = buildJsonObject {
                putJsonObject("context") {
                    putJsonObject("client") {
                        put("clientName", profile.clientName)
                        put("clientVersion", profile.clientVersion)
                        profile.deviceMake?.let { put("deviceMake", it) }
                        profile.deviceModel?.let { put("deviceModel", it) }
                        profile.osName?.let { put("osName", it) }
                        profile.osVersion?.let { put("osVersion", it) }
                        profile.androidSdkVersion?.let { put("androidSdkVersion", it) }
                        put("hl", "en")
                        put("gl", "US")
                    }
                }
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }
            val request = Request.Builder()
                .url(playerEndpointUrl)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("User-Agent", profile.userAgent)
                .header("X-YouTube-Client-Name", profile.clientId)
                .header("X-YouTube-Client-Version", profile.clientVersion)
                .build()
            val root = executeJson(request) ?: continue
            val status = (root["playabilityStatus"] as? JsonObject)?.str("status").orEmpty()
            if (status != "OK") continue
            val formats = DesktopYouTubeMusicParser.parseAudioFormats(root)
            val chosen = DesktopYouTubeMusicParser.selectSymphoniaCompatibleFormat(formats, preferCompact)
            if (chosen != null) {
                return AudioStream(
                    url = chosen.url,
                    headers = mapOf("User-Agent" to profile.userAgent),
                    mimeType = chosen.mimeType.substringBefore(';').trim(),
                    durationMs = chosen.durationMs,
                    providerId = DesktopBuiltinAudioResolver.PROVIDER_ID,
                    bitDepth = 16,
                    sampleRate = chosen.sampleRateHz ?: 44_100,
                    codec = DesktopYouTubeMusicParser.inferCodecLabel(chosen.mimeType),
                )
            }
            val hlsUrl = (root["streamingData"] as? JsonObject)
                ?.str("hlsManifestUrl")
                ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
            if (hlsUrl != null && seenHlsUrls.add(hlsUrl)) {
                val approxDurationMs = (root["videoDetails"] as? JsonObject)
                    ?.str("lengthSeconds")
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
                    ?.times(1_000L)
                hlsCandidates += HlsManifestCandidate(
                    manifestUrl = hlsUrl,
                    headers = mapOf("User-Agent" to profile.userAgent),
                    durationMs = approxDurationMs,
                )
            }
        }
        for (hls in hlsCandidates) {
            val stream = DesktopHlsAudioFetcher.extractStreamFromMaster(
                httpClient = httpClient,
                masterUrl = hls.manifestUrl,
                headers = hls.headers,
                durationMs = hls.durationMs,
                preferCompact = preferCompact,
                providerId = DesktopBuiltinAudioResolver.PROVIDER_ID,
            )
            if (stream != null) return stream
        }
        return null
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

    private fun videoIdCacheKey(track: TrackInfo): String =
        "${TrackMatchScoring.normalizeText(track.artist)}|${TrackMatchScoring.normalizeText(track.title)}|${track.durationMs / 2_000L}"

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    companion object {
        private const val WEB_REMIX_VERSION = "1.20251103.01.00"
        private const val YTM_SONGS_SEARCH_PARAMS = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"
        private const val MAX_CACHE_ENTRIES = 128
        private const val MAX_PLAYER_CANDIDATES = 2
        private const val VIDEO_ID_TTL_MS = 60 * 60_000L
        private const val STREAM_URL_TTL_MS = 20 * 60_000L

        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }
    }
}
