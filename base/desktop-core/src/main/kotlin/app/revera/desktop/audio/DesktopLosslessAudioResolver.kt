/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.TrackInfo
import app.revera.desktop.contracts.DesktopAudioQuality
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Stage 1 of the built-in smart cascade: Lossless FLAC / 320 kbps studio audio via Qobuz Hi-Fi API.
 *
 * Matches tracks by exact ISRC first when available, then falls back to strict title + artist +
 * duration matching so underground tracks absent from Qobuz cleanly miss and drop straight to
 * SoundCloud v2 instead of playing a wrong track.
 */
class DesktopLosslessAudioResolver(
    private val httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val apiBaseUrls: List<String> = DEFAULT_API_BASE_URLS,
) {
    private data class CachedEntry<T>(val value: T, val expiresAtMs: Long)

    internal data class QobuzTrackCandidate(
        val id: String,
        val title: String,
        val artist: String,
        val isrc: String?,
        val durationMs: Long,
        val maxBitDepth: Int?,
        val maxSampleRateHz: Int?,
    )

    internal data class ResolvedFileUrl(
        val url: String,
        val mimeType: String,
        val bitDepth: Int?,
        val sampleRateHz: Int?,
        val durationMs: Long?,
        val formatId: Int,
    )

    private val fastHttpClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .build()

    private val cacheLock = Any()
    private val cooldownUntilByBase = HashMap<String, Long>()
    private val missCache = object : LinkedHashMap<String, Long>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>): Boolean =
            size > MAX_CACHE_ENTRIES
    }
    private val trackCache = object : LinkedHashMap<String, CachedEntry<QobuzTrackCandidate>>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedEntry<QobuzTrackCandidate>>): Boolean =
            size > MAX_CACHE_ENTRIES
    }
    private val streamCache = object : LinkedHashMap<String, CachedEntry<AudioStream>>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedEntry<AudioStream>>): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    fun invalidateStream(track: TrackInfo) {
        val baseKey = trackCacheKey(track)
        synchronized(cacheLock) {
            val keysToRemove = streamCache.keys.filter { it.startsWith("$baseKey:") }
            for (k in keysToRemove) {
                streamCache.remove(k)
            }
        }
    }

    suspend fun resolve(
        track: TrackInfo,
        quality: DesktopAudioQuality = DesktopAudioQuality.AUTO,
        dataSaver: Boolean = false,
    ): AudioStream? {
        val formatOrder = selectFormatOrder(quality, dataSaver)
        val cacheKey = "${trackCacheKey(track)}:${formatOrder.first()}"
        peekCachedStream(cacheKey)?.let { return it }

        val activeBases = activeBaseUrls()
        if (activeBases.isEmpty()) return null

        for (rawBase in activeBases) {
            val base = rawBase.trimEnd('/')
            val candidate = findMatchingTrack(base, track) ?: continue
            for (fmt in formatOrder) {
                val resolved = fetchFileUrl(base, candidate, fmt) ?: continue
                val stream = AudioStream(
                    url = resolved.url,
                    headers = mapOf("User-Agent" to USER_AGENT),
                    mimeType = resolved.mimeType,
                    durationMs = resolved.durationMs ?: candidate.durationMs.takeIf { it > 0L }
                        ?: track.durationMs.takeIf { it > 0L },
                    providerId = PROVIDER_ID,
                    bitDepth = resolved.bitDepth ?: candidate.maxBitDepth ?: 16,
                    sampleRate = resolved.sampleRateHz ?: candidate.maxSampleRateHz ?: 44_100,
                    codec = if (fmt == FORMAT_MP3_320) "mp3" else "flac",
                )
                putCachedStream(cacheKey, stream)
                return stream
            }
        }
        return null
    }

    private suspend fun findMatchingTrack(baseUrl: String, track: TrackInfo): QobuzTrackCandidate? {
        val tKey = "$baseUrl|${trackCacheKey(track)}"
        peekCachedTrack(tKey)?.let { return it }
        if (isNegativeCached(tKey)) return null

        val isrc = track.isrc?.trim()?.uppercase()?.takeIf { it.length >= 10 }
        if (isrc != null) {
            val isrcHits = searchTracks(baseUrl, isrc, limit = 5)
            val exact = selectBestCandidate(track, isrcHits, requireIsrcMatch = true)
            if (exact != null) {
                putCachedTrack(tKey, exact)
                return exact
            }
        }

        val query = DesktopBuiltinAudioResolver.buildSearchQuery(track)
        if (query.isBlank()) return null
        val hits = searchTracks(baseUrl, query, limit = SEARCH_LIMIT)
        val picked = selectBestCandidate(track, hits, requireIsrcMatch = false)
        if (picked != null) {
            putCachedTrack(tKey, picked)
        } else {
            putNegativeMiss(tKey)
        }
        return picked
    }

    private suspend fun searchTracks(baseUrl: String, query: String, limit: Int): List<QobuzTrackCandidate> {
        val parsed = "$baseUrl/qobuz/search/tracks".toHttpUrlOrNull() ?: return emptyList()
        val url = parsed.newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("limit", limit.toString())
            .build()
        val jsonObj = executeJson(baseUrl, url.toString()) ?: return emptyList()
        return parseSearchTracks(jsonObj)
    }

    private suspend fun fetchFileUrl(
        baseUrl: String,
        candidate: QobuzTrackCandidate,
        formatId: Int,
    ): ResolvedFileUrl? {
        val parsed = "$baseUrl/qobuz/tracks/${candidate.id}/file-url".toHttpUrlOrNull() ?: return null
        val url = parsed.newBuilder()
            .addQueryParameter("format_id", formatId.toString())
            .build()
        val jsonObj = executeJson(baseUrl, url.toString()) ?: return null
        return parseFileUrl(jsonObj, formatId)
    }

    private suspend fun executeJson(baseUrl: String, url: String): JsonObject? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()
        try {
            fastHttpClient.newCall(req).execute().use { resp ->
                if (resp.code == 429 || resp.code >= 500) {
                    markCooldown(baseUrl)
                    return@use null
                }
                if (!resp.isSuccessful) return@use null
                val body = resp.body.string()
                runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            markCooldown(baseUrl)
            logger.debug(TAG, "Lossless lookup failed on $baseUrl: ${e.message}")
            null
        }
    }

    private fun activeBaseUrls(): List<String> {
        val now = clockMs()
        return synchronized(cacheLock) {
            apiBaseUrls.filter { base ->
                val until = cooldownUntilByBase[base.trimEnd('/')] ?: 0L
                now >= until
            }
        }
    }

    private fun markCooldown(baseUrl: String) {
        synchronized(cacheLock) {
            cooldownUntilByBase[baseUrl.trimEnd('/')] = clockMs() + FAILURE_COOLDOWN_MS
        }
    }

    private fun peekCachedTrack(key: String): QobuzTrackCandidate? {
        val now = clockMs()
        return synchronized(cacheLock) {
            val hit = trackCache[key] ?: return@synchronized null
            if (now < hit.expiresAtMs) hit.value else {
                trackCache.remove(key)
                null
            }
        }
    }

    private fun isNegativeCached(key: String): Boolean {
        val now = clockMs()
        return synchronized(cacheLock) {
            val exp = missCache[key] ?: return@synchronized false
            if (now < exp) true else {
                missCache.remove(key)
                false
            }
        }
    }

    private fun putNegativeMiss(key: String) {
        synchronized(cacheLock) { missCache[key] = clockMs() + NEGATIVE_MISS_TTL_MS }
    }

    private fun putCachedTrack(key: String, candidate: QobuzTrackCandidate) {
        synchronized(cacheLock) {
            missCache.remove(key)
            trackCache[key] = CachedEntry(candidate, clockMs() + TRACK_CACHE_TTL_MS)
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
            streamCache[key] = CachedEntry(stream, clockMs() + STREAM_CACHE_TTL_MS)
        }
    }

    private fun trackCacheKey(track: TrackInfo): String {
        val isrc = track.isrc?.trim()?.uppercase().orEmpty()
        if (isrc.isNotEmpty()) return "isrc:$isrc"
        return "${TrackMatchScoring.normalizeText(track.artist)}|${TrackMatchScoring.normalizeText(track.title)}|${track.durationMs / 2_000L}"
    }

    companion object {
        const val PROVIDER_ID = "revera.builtin.lossless"
        const val FORMAT_MP3_320 = 5
        const val FORMAT_FLAC_16 = 6
        const val FORMAT_FLAC_24 = 27

        private const val TAG = "LosslessAudioResolver"
        private const val TRACK_CACHE_TTL_MS = 60 * 60_000L
        private const val NEGATIVE_MISS_TTL_MS = 5 * 60_000L
        private const val STREAM_CACHE_TTL_MS = 4 * 60_000L
        private const val FAILURE_COOLDOWN_MS = 60_000L
        private const val MAX_CACHE_ENTRIES = 128
        private const val SEARCH_LIMIT = 6
        private const val MIN_STRICT_SCORE = 72
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"

        val DEFAULT_API_BASE_URLS: List<String> = listOf(
            "https://qbz-api.fly.dev",
        )

        private val json = Json { ignoreUnknownKeys = true }

        internal fun selectFormatOrder(quality: DesktopAudioQuality, dataSaver: Boolean): List<Int> = when {
            dataSaver || quality == DesktopAudioQuality.LOW -> listOf(FORMAT_MP3_320)
            quality == DesktopAudioQuality.LOSSLESS -> listOf(FORMAT_FLAC_24, FORMAT_FLAC_16, FORMAT_MP3_320)
            else -> listOf(FORMAT_FLAC_16, FORMAT_MP3_320)
        }

        internal fun parseSearchTracks(root: JsonObject): List<QobuzTrackCandidate> {
            val items = ((root["tracks"] as? JsonObject)?.get("items") as? JsonArray).orEmpty()
            val out = ArrayList<QobuzTrackCandidate>(items.size)
            for (elem in items) {
                val obj = elem as? JsonObject ?: continue
                val id = obj.str("id") ?: (obj["id"] as? JsonPrimitive)?.longOrNull?.toString() ?: continue
                val title = obj.str("title").orEmpty()
                if (title.isBlank()) continue
                val performer = (obj["performer"] as? JsonObject)?.str("name").orEmpty()
                val albumArtist = ((obj["album"] as? JsonObject)?.get("artist") as? JsonObject)?.str("name").orEmpty()
                val artist = performer.ifBlank { albumArtist }
                val isrc = obj.str("isrc")?.trim()?.takeIf { it.isNotEmpty() }
                val durationSec = (obj["duration"] as? JsonPrimitive)?.longOrNull ?: 0L
                val maxDepth = (obj["maximum_bit_depth"] as? JsonPrimitive)?.intOrNull
                val maxSrKhz = (obj["maximum_sampling_rate"] as? JsonPrimitive)?.doubleOrNull
                val maxSrHz = maxSrKhz?.takeIf { it > 0.0 }?.let {
                    if (it < 1_000.0) (it * 1_000.0).toInt() else it.toInt()
                }
                out += QobuzTrackCandidate(
                    id = id,
                    title = title,
                    artist = artist,
                    isrc = isrc,
                    durationMs = durationSec * 1_000L,
                    maxBitDepth = maxDepth,
                    maxSampleRateHz = maxSrHz,
                )
            }
            return out
        }

        internal fun selectBestCandidate(
            track: TrackInfo,
            candidates: List<QobuzTrackCandidate>,
            requireIsrcMatch: Boolean,
        ): QobuzTrackCandidate? {
            if (candidates.isEmpty()) return null
            val wantIsrc = track.isrc?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
            if (wantIsrc != null) {
                val isrcMatch = candidates.firstOrNull { cand ->
                    cand.isrc?.equals(wantIsrc, ignoreCase = true) == true &&
                        TrackMatchScoring.isStrictDurationMatch(track.durationMs, cand.durationMs)
                } ?: candidates.firstOrNull { cand ->
                    cand.isrc?.equals(wantIsrc, ignoreCase = true) == true
                }
                if (isrcMatch != null) return isrcMatch
            }
            if (requireIsrcMatch) return null

            var best: QobuzTrackCandidate? = null
            var bestScore = Int.MIN_VALUE
            for (cand in candidates) {
                if (!TrackMatchScoring.isStrictDurationMatch(track.durationMs, cand.durationMs)) continue
                if (!TrackMatchScoring.hasTitleOverlap(track, cand.title)) continue
                if (!TrackMatchScoring.hasArtistOverlap(track, cand.title, cand.artist)) continue
                val score = TrackMatchScoring.scoreCandidate(
                    track = track,
                    candTitle = cand.title,
                    candSubtitleOrArtist = cand.artist,
                    candDurationMs = cand.durationMs,
                )
                if (score >= MIN_STRICT_SCORE && score > bestScore) {
                    bestScore = score
                    best = cand
                }
            }
            return best
        }

        internal fun parseFileUrl(root: JsonObject, formatId: Int): ResolvedFileUrl? {
            val url = root.str("url")?.takeIf {
                it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
            } ?: return null
            val mime = root.str("mime_type")?.takeIf { it.isNotBlank() }
                ?: if (formatId == FORMAT_MP3_320) "audio/mpeg" else "audio/flac"
            val bitDepth = (root["bit_depth"] as? JsonPrimitive)?.intOrNull
            val rawSr = (root["sample_rate"] as? JsonPrimitive)?.doubleOrNull
            val srHz = rawSr?.takeIf { it > 0.0 }?.let {
                if (it < 1_000.0) (it * 1_000.0).toInt() else it.toInt()
            }
            val durationSec = (root["duration"] as? JsonPrimitive)?.longOrNull
            return ResolvedFileUrl(
                url = url,
                mimeType = mime,
                bitDepth = bitDepth,
                sampleRateHz = srHz,
                durationMs = durationSec?.takeIf { it > 0L }?.times(1_000L),
                formatId = formatId,
            )
        }

        private fun JsonObject.str(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull
    }
}
