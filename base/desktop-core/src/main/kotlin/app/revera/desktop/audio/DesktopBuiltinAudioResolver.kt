/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.TrackInfo
import app.myspoti.spotify.SpotifyApi
import app.revera.desktop.contracts.DesktopAudioQuality
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale

/**
 * Built-in pure-HTTP audio stream resolver powered by YouTube Music InnerTube search + player APIs
 * (plus clear Spotify podcast passthrough URLs).
 *
 * Ensures Spotify, YouTube Music, and catalog tracks play out-of-the-box through Revera Desktop's
 * native Rust Symphonia + 32-bit DSP audio engine with zero Chromium processes and zero mandatory
 * third-party extensions. User-installed audio extensions (e.g. Qobuz, Tidal) take priority ahead
 * of this built-in fallback.
 */
class DesktopBuiltinAudioResolver(
    private val httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    private val spotifyApiProvider: () -> SpotifyApi? = { null },
    private val debugMonitor: DesktopDebugMonitorImpl? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val searchEndpointUrl: String = YTM_SEARCH_URL,
    private val playerEndpointUrl: String = YT_PLAYER_URL,
    private val soundCloudFallback: DesktopSoundCloudAudioFallback =
        DesktopSoundCloudAudioFallback(httpClient = httpClient, logger = logger, clockMs = clockMs),
) {
    private data class CachedEntry<T>(val value: T, val expiresAtMs: Long)

    private data class HlsManifestCandidate(
        val manifestUrl: String,
        val headers: Map<String, String>,
        val durationMs: Long?,
    )

    internal data class SearchCandidate(
        val videoId: String,
        val title: String,
        val subtitle: String,
        val durationMs: Long,
    )

    internal data class AudioFormatCandidate(
        val itag: Int,
        val url: String,
        val mimeType: String,
        val bitrate: Int,
        val sampleRateHz: Int?,
        val durationMs: Long?,
    )

    private val cacheLock = Any()
    private val videoIdCache = object : LinkedHashMap<String, CachedEntry<List<String>>>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedEntry<List<String>>>): Boolean =
            size > MAX_CACHE_ENTRIES
    }
    private val streamCache = object : LinkedHashMap<String, CachedEntry<AudioStream>>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedEntry<AudioStream>>): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    fun invalidateStream(track: TrackInfo) {
        val ids = LinkedHashSet<String>()
        extractDirectVideoId(track)?.let { ids += it }
        val searchKey = videoIdCacheKey(track)
        synchronized(cacheLock) {
            videoIdCache[searchKey]?.value?.let { ids.addAll(it) }
            for (vid in ids) {
                streamCache.remove("$vid:true")
                streamCache.remove("$vid:false")
            }
        }
        soundCloudFallback.invalidateStream(track)
    }

    suspend fun resolve(
        track: TrackInfo,
        quality: DesktopAudioQuality = DesktopAudioQuality.AUTO,
        dataSaver: Boolean = false,
    ): AudioStream? {
        val startedMs = clockMs()
        val eventId = debugMonitor?.beginEvent(
            kind = DesktopDebugEventKind.HOOK,
            source = PROVIDER_ID,
            summary = "Resolve ${track.title}",
            detail = "${track.artist} (${track.uri})",
        ) ?: -1L

        try {
            if (track.uri.startsWith("spotify:episode:")) {
                resolveSpotifyEpisodePassthrough(track)?.let { episodeStream ->
                    finishDebug(eventId, DesktopDebugEventStatus.OK, "Podcast passthrough", clockMs() - startedMs)
                    return episodeStream
                }
            }

            val preferCompact = dataSaver || quality == DesktopAudioQuality.LOW
            val directVideoId = extractDirectVideoId(track)
            val candidateIds = if (directVideoId != null) {
                listOf(directVideoId)
            } else {
                findVideoIdsCached(track)
            }

            for (vid in candidateIds.take(MAX_PLAYER_CANDIDATES)) {
                val cacheKey = "$vid:$preferCompact"
                peekCachedStream(cacheKey)?.let { cached ->
                    finishDebug(eventId, DesktopDebugEventStatus.CACHE_HIT, "vid=$vid (${cached.codec})", clockMs() - startedMs)
                    return cached
                }
                val stream = resolvePlayerStream(vid, preferCompact)
                if (stream != null) {
                    putCachedStream(cacheKey, stream)
                    finishDebug(
                        eventId,
                        DesktopDebugEventStatus.OK,
                        "vid=$vid ${stream.codec ?: "aac"} ${stream.sampleRate ?: 44100}Hz",
                        clockMs() - startedMs,
                    )
                    return stream
                }
            }

            soundCloudFallback.resolve(track, preferCompact)?.let { scStream ->
                finishDebug(
                    eventId,
                    DesktopDebugEventStatus.OK,
                    "soundcloud ${scStream.codec ?: "mp3"} ${scStream.sampleRate ?: 44100}Hz",
                    clockMs() - startedMs,
                )
                return scStream
            }

            val detail = if (candidateIds.isEmpty()) "No YouTube Music or SoundCloud match" else "No playable audio stream"
            finishDebug(eventId, DesktopDebugEventStatus.ERROR, detail, clockMs() - startedMs)
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(TAG, "Built-in audio resolve failed for '${track.title}': ${e.message}")
            finishDebug(eventId, DesktopDebugEventStatus.ERROR, e.message ?: e.javaClass.simpleName, clockMs() - startedMs)
            return null
        }
    }

    private suspend fun resolveSpotifyEpisodePassthrough(track: TrackInfo): AudioStream? {
        val sp = spotifyApiProvider()?.takeIf { it.ready.value } ?: return null
        val audio = runCatching { sp.podcasts.audioUrl(track.uri) }.getOrNull() ?: return null
        val url = audio.url?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return null
        return AudioStream(
            url = url,
            headers = emptyMap(),
            mimeType = "audio/mpeg",
            durationMs = track.durationMs.takeIf { it > 0L },
            providerId = PROVIDER_ID,
            codec = audio.format.ifBlank { "mp3" },
        )
    }

    private fun videoIdCacheKey(track: TrackInfo): String =
        "${normalizeText(track.artist)}|${normalizeText(track.title)}|${track.durationMs / 2_000L}"

    private suspend fun findVideoIdsCached(track: TrackInfo): List<String> {
        val key = videoIdCacheKey(track)
        val now = clockMs()
        synchronized(cacheLock) {
            val hit = videoIdCache[key]
            if (hit != null) {
                if (now < hit.expiresAtMs) return hit.value
                videoIdCache.remove(key)
            }
        }
        val query = buildSearchQuery(track)
        if (query.isBlank()) return emptyList()

        var candidates = searchYtm(query, songsOnly = true)
        if (candidates.isEmpty()) {
            candidates = searchYtm(query, songsOnly = false)
        }
        val ranked = rankCandidates(track, candidates).map { it.videoId }.distinct()
        if (ranked.isNotEmpty()) {
            synchronized(cacheLock) {
                videoIdCache[key] = CachedEntry(ranked, clockMs() + VIDEO_ID_TTL_MS)
            }
        }
        return ranked
    }

    private suspend fun searchYtm(query: String, songsOnly: Boolean): List<SearchCandidate> {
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
        return parseSearchCandidates(body)
    }

    private suspend fun resolvePlayerStream(videoId: String, preferCompact: Boolean): AudioStream? {
        val hlsCandidates = ArrayList<HlsManifestCandidate>(2)
        val seenHlsUrls = HashSet<String>()
        for (profile in PLAYER_CLIENTS) {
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
            val formats = parseAudioFormats(root)
            val chosen = selectSymphoniaCompatibleFormat(formats, preferCompact)
            if (chosen != null) {
                return AudioStream(
                    url = chosen.url,
                    headers = mapOf("User-Agent" to profile.userAgent),
                    mimeType = chosen.mimeType.substringBefore(';').trim(),
                    durationMs = chosen.durationMs,
                    providerId = PROVIDER_ID,
                    bitDepth = 16,
                    sampleRate = chosen.sampleRateHz ?: 44_100,
                    codec = inferCodecLabel(chosen.mimeType),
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
                providerId = PROVIDER_ID,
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

    private fun peekCachedStream(key: String): AudioStream? {
        val now = clockMs()
        return synchronized(cacheLock) {
            val hit = streamCache[key] ?: return@synchronized null
            if (now < hit.expiresAtMs) hit.value else {
                streamCache.remove(key)
                null
            }
        }
    }

    private fun putCachedStream(key: String, stream: AudioStream) {
        synchronized(cacheLock) {
            streamCache[key] = CachedEntry(stream, clockMs() + STREAM_URL_TTL_MS)
        }
    }

    private fun finishDebug(id: Long, status: DesktopDebugEventStatus, detail: String, durationMs: Long) {
        if (id > 0L) {
            debugMonitor?.finishEvent(id, status, detail = detail, durationMs = durationMs.coerceAtLeast(0L))
        }
    }

    private data class InnerTubePlayerClient(
        val clientName: String,
        val clientVersion: String,
        val clientId: String,
        val userAgent: String,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val osName: String? = null,
        val osVersion: String? = null,
        val androidSdkVersion: Int? = null,
    )

    companion object {
        const val PROVIDER_ID = "revera.builtin.ytmusic"
        private const val TAG = "BuiltinAudioResolver"
        private const val YTM_SEARCH_URL = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false"
        private const val YT_PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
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
        private val VIDEO_ID_REGEX = Regex("""^[A-Za-z0-9_-]{11}$""")
        private val DURATION_REGEX = Regex("""(\d+):(\d{2})(?::(\d{2}))?""")

        private fun clientProfile(
            name: String,
            version: String,
            id: String,
            ua: String,
            make: String,
            model: String,
            osName: String,
            osVersion: String,
            sdk: Int? = null,
        ) = InnerTubePlayerClient(name, version, id, ua, make, model, osName, osVersion, sdk)

        private val PLAYER_CLIENTS = listOf(
            clientProfile(
                "IOS_PRODUCER", "0.147.945", "92",
                "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                "Apple", "iPhone16,2", "iPhone", "18.3.2.22D82",
            ),
            clientProfile(
                "VISIONOS", "1.02", "101",
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
                "Apple", "RealityDevice17,1", "visionOS", "26.5.23O471",
            ),
            clientProfile(
                "IOS", "21.26.4", "5",
                "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                "Apple", "iPhone16,2", "iPhone", "18.3.2.22D82",
            ),
            clientProfile(
                "ANDROID_VR", "1.65.10", "28",
                "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                "Oculus", "Quest 3", "Android", "12L", sdk = 32,
            ),
        )

        internal fun extractDirectVideoId(track: TrackInfo): String? {
            if (track.uri.startsWith("ytmusic:track:")) {
                val id = track.uri.removePrefix("ytmusic:track:").trim()
                if (VIDEO_ID_REGEX.matches(id)) return id
            }
            if (track.uri.startsWith("https://music.youtube.com/watch") || track.uri.startsWith("https://www.youtube.com/watch")) {
                val v = track.uri.substringAfter("v=", "").substringBefore('&').trim()
                if (VIDEO_ID_REGEX.matches(v)) return v
            }
            return null
        }

        internal fun buildSearchQuery(track: TrackInfo): String {
            val primaryArtist = track.artists.firstOrNull()?.trim().orEmpty()
                .ifBlank { track.artist.substringBefore(',').trim() }
            val title = track.title.trim()
            return listOf(primaryArtist, title).filter { it.isNotBlank() }.joinToString(" ")
        }

        internal fun parseSearchCandidates(root: JsonObject): List<SearchCandidate> {
            val out = ArrayList<SearchCandidate>()
            val seen = HashSet<String>()
            fun walk(node: JsonElement) {
                when (node) {
                    is JsonArray -> node.forEach(::walk)
                    is JsonObject -> {
                        val renderer = node["musicResponsiveListItemRenderer"] as? JsonObject
                        if (renderer != null) {
                            extractRendererCandidate(renderer)?.let { cand ->
                                if (seen.add(cand.videoId)) out += cand
                            }
                        }
                        node.values.forEach(::walk)
                    }
                    else -> Unit
                }
            }
            walk(root)
            return out
        }

        private fun extractRendererCandidate(renderer: JsonObject): SearchCandidate? {
            val videoId = findFirstVideoId(renderer) ?: return null
            val columns = (renderer["flexColumns"] as? JsonArray).orEmpty()
            val colTexts = columns.mapNotNull { col ->
                val textObj = ((col as? JsonObject)
                    ?.get("musicResponsiveListItemFlexColumnRenderer") as? JsonObject)
                    ?.get("text") as? JsonObject
                runsText(textObj).takeIf { it.isNotBlank() }
            }
            val title = colTexts.firstOrNull().orEmpty()
            val subtitle = colTexts.drop(1).joinToString(" · ")
            val durationMs = parseDurationMs(subtitle)
            return SearchCandidate(videoId = videoId, title = title, subtitle = subtitle, durationMs = durationMs)
        }

        private fun findFirstVideoId(node: JsonElement): String? {
            when (node) {
                is JsonArray -> node.forEach { findFirstVideoId(it)?.let { id -> return id } }
                is JsonObject -> {
                    val direct = node.str("videoId")
                    if (direct != null && VIDEO_ID_REGEX.matches(direct)) return direct
                    node.values.forEach { findFirstVideoId(it)?.let { id -> return id } }
                }
                else -> Unit
            }
            return null
        }

        internal fun rankCandidates(track: TrackInfo, candidates: List<SearchCandidate>): List<SearchCandidate> {
            if (candidates.size <= 1) return candidates
            return candidates.sortedByDescending { cand ->
                TrackMatchScoring.scoreCandidate(
                    track = track,
                    candTitle = cand.title,
                    candSubtitleOrArtist = cand.subtitle,
                    candDurationMs = cand.durationMs,
                )
            }
        }

        internal fun parseAudioFormats(root: JsonObject): List<AudioFormatCandidate> {
            val adaptive = ((root["streamingData"] as? JsonObject)?.get("adaptiveFormats") as? JsonArray).orEmpty()
            val out = ArrayList<AudioFormatCandidate>(adaptive.size)
            for (elem in adaptive) {
                val obj = elem as? JsonObject ?: continue
                val mime = obj.str("mimeType").orEmpty()
                if (!mime.startsWith("audio/", ignoreCase = true)) continue
                val url = obj.str("url")?.takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: continue
                val itag = (obj["itag"] as? JsonPrimitive)?.intOrNull ?: 0
                val bitrate = (obj["averageBitrate"] as? JsonPrimitive)?.intOrNull
                    ?: (obj["bitrate"] as? JsonPrimitive)?.intOrNull ?: 0
                out += AudioFormatCandidate(
                    itag = itag,
                    url = url,
                    mimeType = mime,
                    bitrate = bitrate,
                    sampleRateHz = obj.str("audioSampleRate")?.toIntOrNull(),
                    durationMs = obj.str("approxDurationMs")?.toLongOrNull(),
                )
            }
            return out
        }

        /**
         * Rust Symphonia decodes MP4/AAC (`mp4a.*`) and Ogg Vorbis natively, while Opus is not
         * compiled into `orpheon_audio`. Prefer `audio/mp4` AAC streams (itag 141/140/139).
         */
        internal fun selectSymphoniaCompatibleFormat(
            formats: List<AudioFormatCandidate>,
            preferCompact: Boolean,
        ): AudioFormatCandidate? {
            if (formats.isEmpty()) return null
            val mp4Aac = formats.filter {
                val m = it.mimeType.lowercase(Locale.ROOT)
                m.contains("audio/mp4") || m.contains("mp4a")
            }
            if (mp4Aac.isNotEmpty()) {
                return if (preferCompact) {
                    mp4Aac.firstOrNull { it.itag == 139 } ?: mp4Aac.minByOrNull { it.bitrate }
                } else {
                    mp4Aac.maxByOrNull { it.bitrate }
                }
            }
            val vorbis = formats.filter { it.mimeType.lowercase(Locale.ROOT).contains("vorbis") }
            if (vorbis.isNotEmpty()) {
                return if (preferCompact) vorbis.minByOrNull { it.bitrate } else vorbis.maxByOrNull { it.bitrate }
            }
            return null
        }

        internal fun inferCodecLabel(mimeType: String): String {
            val m = mimeType.lowercase(Locale.ROOT)
            return when {
                m.contains("mp4a") || m.contains("aac") || m.contains("audio/mp4") -> "aac"
                m.contains("vorbis") -> "vorbis"
                m.contains("flac") -> "flac"
                else -> "audio"
            }
        }

        internal fun parseDurationMs(text: String): Long {
            val m = DURATION_REGEX.find(text) ?: return 0L
            val a = m.groupValues[1].toLongOrNull() ?: return 0L
            val b = m.groupValues[2].toLongOrNull() ?: return 0L
            val c = m.groupValues[3].toLongOrNull()
            return if (c != null) (a * 3600L + b * 60L + c) * 1000L else (a * 60L + b) * 1000L
        }

        internal fun normalizeText(raw: String): String = TrackMatchScoring.normalizeText(raw)

        private fun runsText(obj: JsonObject?): String {
            if (obj == null) return ""
            obj.str("simpleText")?.let { return it }
            val runs = (obj["runs"] as? JsonArray).orEmpty()
            return runs.mapNotNull { (it as? JsonObject)?.str("text") }.joinToString("")
        }

        private fun JsonObject.str(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull
    }
}
