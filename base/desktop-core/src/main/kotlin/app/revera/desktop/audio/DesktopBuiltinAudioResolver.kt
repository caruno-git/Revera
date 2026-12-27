/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.TrackInfo
import app.myspoti.spotify.SpotifyApi
import app.revera.desktop.contracts.DesktopAudioQuality
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
 * Built-in pure-HTTP smart audio cascade for Free users (and fallback when extensions/Premium are unavailable):
 * 1. Lossless Hi-Fi via ISRC / strict match (Qobuz FLAC / 320 kbps)
 * 2. SoundCloud v2 (underground / indie originals, strictly filtered against previews & variants)
 * 3. YouTube Music Songs-only (Art Tracks only, no music videos, strict duration tolerance)
 *
 * Direct `ytmusic:track:` URIs resolve immediately via YouTube Music, and Spotify podcasts use clear passthrough.
 */
class DesktopBuiltinAudioResolver(
    private val httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    private val spotifyApiProvider: () -> SpotifyApi? = { null },
    private val debugMonitor: DesktopDebugMonitorImpl? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val searchEndpointUrl: String = YTM_SEARCH_URL,
    private val playerEndpointUrl: String = YT_PLAYER_URL,
    private val losslessResolver: DesktopLosslessAudioResolver? =
        DesktopLosslessAudioResolver(httpClient = httpClient, logger = logger, clockMs = clockMs),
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
        losslessResolver?.invalidateStream(track)
        soundCloudFallback.invalidateStream(track)
    }

    suspend fun resolve(
        track: TrackInfo,
        quality: DesktopAudioQuality = DesktopAudioQuality.AUTO,
        dataSaver: Boolean = false,
        preferredProviderId: String? = null,
    ): AudioStream? {
        val startedMs = clockMs()
        val eventId = debugMonitor?.beginEvent(
            kind = DesktopDebugEventKind.HOOK,
            source = preferredProviderId ?: PROVIDER_ID,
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

            if (preferredProviderId == DesktopLosslessAudioResolver.PROVIDER_ID) {
                val stream = losslessResolver?.resolve(track, quality, dataSaver)
                finishCascadeResult(eventId, stream, "lossless", "No Lossless Hi-Fi match", startedMs)
                return stream
            }
            if (preferredProviderId == DesktopSoundCloudAudioFallback.PROVIDER_ID) {
                val stream = soundCloudFallback.resolve(track, preferCompact)
                finishCascadeResult(eventId, stream, "soundcloud", "No SoundCloud match", startedMs)
                return stream
            }
            if (preferredProviderId == PROVIDER_ID) {
                val stream = resolveYouTubeMusicSongs(track, directVideoId, preferCompact)
                finishCascadeResult(eventId, stream, "ytmusic", "No YouTube Music Song match", startedMs)
                return stream
            }

            // Staggered hedged smart cascade:
            // Give Qobuz Lossless a brief head start; if it misses or takes >350ms, run SoundCloud
            // and YouTube Music concurrently so misses/underground tracks resolve 3-4x faster while
            // strictly preserving priority (Lossless > SoundCloud > YouTube Music).
            val winning = resolveSmartCascadeHedged(track, directVideoId, quality, dataSaver, preferCompact)
            if (winning != null) {
                finishDebug(eventId, DesktopDebugEventStatus.OK, winning.second, clockMs() - startedMs)
                return winning.first
            }

            finishDebug(eventId, DesktopDebugEventStatus.ERROR, "No Lossless, SoundCloud, or YT Music Song match", clockMs() - startedMs)
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(TAG, "Built-in audio resolve failed for '${track.title}': ${e.message}")
            finishDebug(eventId, DesktopDebugEventStatus.ERROR, e.message ?: e.javaClass.simpleName, clockMs() - startedMs)
            return null
        }
    }

    private suspend inline fun <T> safeResolve(block: () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun resolveSmartCascadeHedged(
        track: TrackInfo,
        directVideoId: String?,
        quality: DesktopAudioQuality,
        dataSaver: Boolean,
        preferCompact: Boolean,
    ): Pair<AudioStream, String>? = coroutineScope {
        val losslessJob = losslessResolver?.let { lr ->
            async { safeResolve { lr.resolve(track, quality, dataSaver) } }
        }
        if (losslessJob != null) {
            val fastHit = withTimeoutOrNull(LOSSLESS_HEAD_START_MS) { losslessJob.await() }
            if (fastHit != null) {
                return@coroutineScope fastHit to
                    "lossless ${fastHit.codec ?: "flac"} ${fastHit.bitDepth ?: 16}bit/${fastHit.sampleRate ?: 44100}Hz"
            }
        }
        // Start SoundCloud; give it a brief head start so fast SC hits skip YTM completely.
        val scJob = async { safeResolve { soundCloudFallback.resolve(track, preferCompact) } }
        val fastSc = withTimeoutOrNull(SC_HEAD_START_MS) { scJob.await() }
        if (fastSc != null) {
            val earlyHifi = losslessJob?.let { job ->
                if (job.isActive) withTimeoutOrNull(LOSSLESS_MAX_WAIT_MS) { job.await() } else job.await()
            }
            if (earlyHifi != null) {
                return@coroutineScope earlyHifi to
                    "lossless ${earlyHifi.codec ?: "flac"} ${earlyHifi.bitDepth ?: 16}bit/${earlyHifi.sampleRate ?: 44100}Hz"
            }
            losslessJob?.cancel()
            return@coroutineScope fastSc to
                "soundcloud ${fastSc.codec ?: "mp3"} ${fastSc.sampleRate ?: 44100}Hz"
        }
        // Launch YouTube Music concurrently right away so all 3 stages race in parallel.
        val ytmJob = async {
            safeResolve { resolveYouTubeMusicSongs(track, directVideoId = directVideoId, preferCompact = preferCompact) }
        }
        if (losslessJob != null) {
            val hifi = if (losslessJob.isActive) withTimeoutOrNull(LOSSLESS_MAX_WAIT_MS) { losslessJob.await() } else losslessJob.await()
            if (hifi != null) {
                scJob.cancel()
                ytmJob.cancel()
                return@coroutineScope hifi to
                    "lossless ${hifi.codec ?: "flac"} ${hifi.bitDepth ?: 16}bit/${hifi.sampleRate ?: 44100}Hz"
            }
        }
        val scStream = if (scJob.isActive) withTimeoutOrNull(SC_MAX_WAIT_MS) { scJob.await() } else scJob.await()
        if (scStream != null) {
            losslessJob?.cancel()
            ytmJob.cancel()
            return@coroutineScope scStream to
                "soundcloud ${scStream.codec ?: "mp3"} ${scStream.sampleRate ?: 44100}Hz"
        }
        val ytStream = ytmJob.await()
        if (ytStream != null) {
            losslessJob?.cancel()
            scJob.cancel()
            return@coroutineScope ytStream to
                "ytmusic-song ${ytStream.codec ?: "aac"} ${ytStream.sampleRate ?: 44100}Hz"
        }
        val lateLossless = losslessJob?.let { if (it.isActive) withTimeoutOrNull(1_500L) { it.await() } else it.await() }
        if (lateLossless != null) {
            scJob.cancel()
            return@coroutineScope lateLossless to
                "lossless ${lateLossless.codec ?: "flac"} ${lateLossless.bitDepth ?: 16}bit/${lateLossless.sampleRate ?: 44100}Hz"
        }
        val lateSc = if (scJob.isActive) withTimeoutOrNull(1_500L) { scJob.await() } else null
        if (lateSc != null) {
            return@coroutineScope lateSc to
                "soundcloud ${lateSc.codec ?: "mp3"} ${lateSc.sampleRate ?: 44100}Hz"
        }
        null
    }

    private fun finishCascadeResult(
        eventId: Long,
        stream: AudioStream?,
        tag: String,
        errorDetail: String,
        startedMs: Long,
    ) {
        if (stream != null) {
            finishDebug(
                eventId,
                DesktopDebugEventStatus.OK,
                "$tag ${stream.codec ?: "audio"} ${stream.sampleRate ?: 44100}Hz",
                clockMs() - startedMs,
            )
        } else {
            finishDebug(eventId, DesktopDebugEventStatus.ERROR, errorDetail, clockMs() - startedMs)
        }
    }

    private suspend fun resolveYouTubeMusicSongs(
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
            peekCachedStream(cacheKey)?.let { return it }
            val stream = resolvePlayerStream(vid, preferCompact)
            if (stream != null) {
                putCachedStream(cacheKey, stream)
                return stream
            }
        }
        return null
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

    internal suspend fun findPrimaryYtmVideoId(track: TrackInfo): String? =
        extractDirectVideoId(track) ?: findVideoIdsCached(track).firstOrNull()

    internal suspend fun findRelatedSoundCloudTracks(track: TrackInfo, limit: Int = 15): List<DesktopAudioTrack> =
        soundCloudFallback.findRelatedTracks(track, limit)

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

        // Primary: strict Songs / Art Track filter. Fallback to relaxed YTM search only when Songs misses
        // (e.g. Vocaloid / Japanese / indie tracks uploaded outside the official Art Track bucket).
        val songsCandidates = searchYtm(query, songsOnly = true)
        val ranked = rankCandidates(track, songsCandidates, relaxed = false)
            .ifEmpty {
                val general = searchYtm(query, songsOnly = false)
                rankCandidates(track, general, relaxed = true)
            }
            .map { it.videoId }
            .distinct()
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
        private const val LOSSLESS_HEAD_START_MS = 350L
        private const val LOSSLESS_MAX_WAIT_MS = 1_100L
        private const val SC_HEAD_START_MS = 350L
        private const val SC_MAX_WAIT_MS = 1_100L

        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        fun isBuiltinProviderId(providerId: String?): Boolean =
            providerId == PROVIDER_ID ||
                providerId == DesktopSoundCloudAudioFallback.PROVIDER_ID ||
                providerId == DesktopLosslessAudioResolver.PROVIDER_ID

        internal fun extractDirectVideoId(track: TrackInfo): String? =
            DesktopYouTubeMusicParser.extractDirectVideoId(track)

        internal fun buildSearchQuery(track: TrackInfo): String =
            DesktopYouTubeMusicParser.buildSearchQuery(track)

        internal fun parseSearchCandidates(root: JsonObject): List<SearchCandidate> =
            DesktopYouTubeMusicParser.parseSearchCandidates(root)

        internal fun rankCandidates(
            track: TrackInfo,
            candidates: List<SearchCandidate>,
            relaxed: Boolean = false,
        ): List<SearchCandidate> =
            DesktopYouTubeMusicParser.rankCandidates(track, candidates, relaxed)

        internal fun parseAudioFormats(root: JsonObject): List<AudioFormatCandidate> =
            DesktopYouTubeMusicParser.parseAudioFormats(root)

        internal fun selectSymphoniaCompatibleFormat(
            formats: List<AudioFormatCandidate>,
            preferCompact: Boolean,
        ): AudioFormatCandidate? = DesktopYouTubeMusicParser.selectSymphoniaCompatibleFormat(formats, preferCompact)

        internal fun inferCodecLabel(mimeType: String): String =
            DesktopYouTubeMusicParser.inferCodecLabel(mimeType)

        internal fun parseDurationMs(text: String): Long =
            DesktopYouTubeMusicParser.parseDurationMs(text)

        internal fun normalizeText(raw: String): String = TrackMatchScoring.normalizeText(raw)

        private fun JsonObject.str(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull
    }
}
