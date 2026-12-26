/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.TrackInfo
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import kotlin.math.abs

/**
 * Shared title/artist/duration scoring used by both YouTube Music and SoundCloud built-in resolvers.
 */
internal object TrackMatchScoring {
    private val PAREN_BRACKET_REGEX = Regex("""\([^)]*\)|\[[^\]]*]""")
    private val NON_WORD_REGEX = Regex("""[^a-z0-9\u0400-\u04ff]+""")
    private val BASE_VARIANT_PENALTIES = listOf(
        "remix", "slowed", "reverb", "nightcore", "sped up", "sped-up",
        "karaoke", "instrumental", "cover", "8d", "bass boosted", "live", "acoustic",
    )

    fun normalizeText(raw: String): String =
        raw.lowercase(Locale.ROOT)
            .replace(PAREN_BRACKET_REGEX, " ")
            .replace(NON_WORD_REGEX, " ")
            .trim()

    fun scoreCandidate(
        track: TrackInfo,
        candTitle: String,
        candSubtitleOrArtist: String,
        candDurationMs: Long,
        extraPenaltyWords: List<String> = emptyList(),
    ): Int {
        val wantTitle = normalizeText(track.title)
        val wantTitleTokens = wantTitle.split(' ').filter { it.length > 1 }.toSet()
        val wantArtist = normalizeText(track.artists.firstOrNull() ?: track.artist.substringBefore(','))
        val rawLowerTitle = track.title.lowercase(Locale.ROOT)

        var score = 0
        val normTitle = normalizeText(candTitle)
        val normSub = normalizeText(candSubtitleOrArtist)
        val candAllLower = "$candTitle $candSubtitleOrArtist".lowercase(Locale.ROOT)

        if (wantTitle.isNotEmpty() && normTitle.isNotEmpty()) {
            when {
                normTitle == wantTitle -> score += 60
                normTitle.contains(wantTitle) || wantTitle.contains(normTitle) -> score += 40
                wantTitleTokens.isNotEmpty() -> {
                    val candTokens = normTitle.split(' ').toSet()
                    val matched = wantTitleTokens.count { it in candTokens }
                    score += (matched * 35) / wantTitleTokens.size
                }
            }
        }
        if (wantArtist.isNotEmpty() && (normSub.contains(wantArtist) || normTitle.contains(wantArtist))) {
            score += 35
        }
        if (track.durationMs > 0L && candDurationMs > 0L) {
            val diffMs = abs(track.durationMs - candDurationMs)
            score += when {
                diffMs <= 3_500L -> 35
                diffMs <= 8_000L -> 22
                diffMs <= 18_000L -> 10
                diffMs <= 35_000L -> -10
                else -> -45
            }
        }
        for (word in BASE_VARIANT_PENALTIES) {
            if (word in candAllLower && word !in rawLowerTitle) {
                score -= 30
            }
        }
        for (word in extraPenaltyWords) {
            if (word in candAllLower && word !in rawLowerTitle) {
                score -= 30
            }
        }
        return score
    }
}

/**
 * Pure-JVM SoundCloud v2 public audio fallback resolver.
 *
 * Auto-discovers a fresh public `client_id` from SoundCloud's homepage JS bundles (cached 12h),
 * searches `/search/tracks`, rejects 30s preview/SNIP tracks, prefers Symphonia-compatible
 * progressive MP3 streams, and falls back cleanly to HLS AAC playlists playable by [HlsLiveDecoder].
 */
class DesktopSoundCloudAudioFallback(
    private val httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val clientIdOverride: String? = null,
    private val homeUrl: String = DEFAULT_HOME_URL,
    private val apiBaseUrl: String = DEFAULT_API_BASE_URL,
) {
    private data class CachedValue<T>(val value: T, val expiresAtMs: Long)

    internal data class Transcoding(
        val url: String,
        val protocol: String,
        val mimeType: String,
        val snipped: Boolean,
        val preset: String,
    )

    internal data class SearchTrack(
        val id: Long,
        val title: String,
        val artist: String,
        val durationMs: Long,
        val fullDurationMs: Long,
        val policy: String,
        val trackAuthorization: String?,
        val transcodings: List<Transcoding>,
    )

    private val lock = Any()
    private var cachedClientId: CachedValue<String>? = null
    private val streamCache = object : LinkedHashMap<String, CachedValue<AudioStream>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedValue<AudioStream>>): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    fun invalidateStream(track: TrackInfo) {
        val baseKey = trackCacheKey(track)
        synchronized(lock) {
            streamCache.remove("$baseKey:true")
            streamCache.remove("$baseKey:false")
        }
    }

    suspend fun resolve(track: TrackInfo, preferCompact: Boolean = false): AudioStream? {
        val cacheKey = "${trackCacheKey(track)}:$preferCompact"
        peekCachedStream(cacheKey)?.let { return it }

        val query = DesktopBuiltinAudioResolver.buildSearchQuery(track)
        if (query.isBlank()) return null

        var clientId = obtainClientId(forceRefresh = false) ?: return null
        var searchResult = searchTracks(query, clientId)
        if ((searchResult.statusCode == 401 || searchResult.statusCode == 403) && clientIdOverride.isNullOrBlank()) {
            clientId = obtainClientId(forceRefresh = true) ?: return null
            searchResult = searchTracks(query, clientId)
        }
        val body = searchResult.json ?: return null
        val candidates = parseSearchTracks(body)
        val ranked = filterAndRankTracks(track, candidates, preferCompact)
        if (ranked.isEmpty()) return null

        for (candidate in ranked.take(MAX_CANDIDATES_TO_TRY)) {
            val transcodings = selectPlayableTranscodings(candidate.transcodings, preferCompact)
            for (tc in transcodings) {
                val mediaUrl = resolveTranscodingMediaUrl(tc.url, clientId, candidate.trackAuthorization)
                    ?: continue
                val stream = buildAudioStream(candidate, tc, mediaUrl, track)
                putCachedStream(cacheKey, stream)
                return stream
            }
        }
        return null
    }

    private suspend fun obtainClientId(forceRefresh: Boolean): String? {
        val override = clientIdOverride?.trim().orEmpty()
        if (override.isNotEmpty()) return override

        val now = clockMs()
        if (!forceRefresh) {
            synchronized(lock) {
                val hit = cachedClientId
                if (hit != null && now < hit.expiresAtMs) return hit.value
                cachedClientId = null
            }
        } else {
            synchronized(lock) { cachedClientId = null }
        }

        val discovered = discoverClientId() ?: return null
        synchronized(lock) {
            cachedClientId = CachedValue(discovered, clockMs() + CLIENT_ID_TTL_MS)
        }
        return discovered
    }

    private suspend fun discoverClientId(): String? {
        val html = fetchText(homeUrl) ?: return null
        val scriptUrls = extractAssetScriptUrls(html, homeUrl)
        for (scriptUrl in scriptUrls.asReversed().take(MAX_SCRIPTS_TO_SCAN)) {
            val js = fetchText(scriptUrl) ?: continue
            val found = extractClientIdFromJs(js)
            if (found != null) return found
        }
        logger.debug(TAG, "Unable to extract public SoundCloud client_id from ${scriptUrls.size} scripts")
        return null
    }

    private data class JsonResponse(val statusCode: Int, val json: JsonObject?)

    private suspend fun searchTracks(query: String, clientId: String): JsonResponse {
        val base = "${apiBaseUrl.trimEnd('/')}/search/tracks".toHttpUrlOrNull()
            ?: return JsonResponse(0, null)
        val url = base.newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("limit", SEARCH_LIMIT.toString())
            .build()
        return executeJson(url.toString())
    }

    private suspend fun resolveTranscodingMediaUrl(
        transcodingUrl: String,
        clientId: String,
        trackAuthorization: String?,
    ): String? {
        val parsed = transcodingUrl.toHttpUrlOrNull() ?: return null
        val builder = parsed.newBuilder().setQueryParameter("client_id", clientId)
        if (!trackAuthorization.isNullOrBlank()) {
            builder.setQueryParameter("track_authorization", trackAuthorization)
        }
        val resp = executeJson(builder.build().toString()).json ?: return null
        return resp.str("url")?.takeIf {
            it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
        }
    }

    private fun buildAudioStream(
        candidate: SearchTrack,
        transcoding: Transcoding,
        mediaUrl: String,
        requested: TrackInfo,
    ): AudioStream {
        val lowerMime = transcoding.mimeType.lowercase(Locale.ROOT)
        val isProgressiveMp3 = transcoding.protocol.equals("progressive", ignoreCase = true) &&
            lowerMime.contains("mpeg")
        val resolvedDuration = candidate.durationMs.takeIf { it > 0L }
            ?: requested.durationMs.takeIf { it > 0L }
        return if (isProgressiveMp3) {
            AudioStream(
                url = mediaUrl,
                headers = mapOf("User-Agent" to USER_AGENT),
                mimeType = "audio/mpeg",
                durationMs = resolvedDuration,
                providerId = PROVIDER_ID,
                bitDepth = 16,
                sampleRate = 44_100,
                codec = "mp3",
            )
        } else {
            val codec = if (lowerMime.contains("mp4") || lowerMime.contains("aac")) "aac" else "mp3"
            AudioStream(
                url = mediaUrl,
                headers = mapOf("User-Agent" to USER_AGENT),
                mimeType = DesktopHlsAudioFetcher.HLS_MIME_TYPE,
                durationMs = resolvedDuration,
                providerId = PROVIDER_ID,
                bitDepth = 16,
                sampleRate = 44_100,
                codec = codec,
            )
        }
    }

    private suspend fun fetchText(url: String): String? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()
        try {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body.string()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun executeJson(url: String): JsonResponse = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()
        try {
            httpClient.newCall(req).execute().use { resp ->
                val code = resp.code
                if (!resp.isSuccessful) return@use JsonResponse(code, null)
                val raw = resp.body.string()
                val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                JsonResponse(code, obj)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            JsonResponse(0, null)
        }
    }

    private fun peekCachedStream(key: String): AudioStream? {
        val now = clockMs()
        return synchronized(lock) {
            val hit = streamCache[key] ?: return@synchronized null
            if (now < hit.expiresAtMs) hit.value else {
                streamCache.remove(key)
                null
            }
        }
    }

    private fun putCachedStream(key: String, stream: AudioStream) {
        synchronized(lock) {
            streamCache[key] = CachedValue(stream, clockMs() + STREAM_CACHE_TTL_MS)
        }
    }

    private fun trackCacheKey(track: TrackInfo): String =
        "${TrackMatchScoring.normalizeText(track.artist)}|${TrackMatchScoring.normalizeText(track.title)}|${track.durationMs / 2_000L}"

    companion object {
        const val PROVIDER_ID = "revera.builtin.soundcloud"
        private const val TAG = "SoundCloudFallback"
        private const val DEFAULT_HOME_URL = "https://soundcloud.com"
        private const val DEFAULT_API_BASE_URL = "https://api-v2.soundcloud.com"
        private const val CLIENT_ID_TTL_MS = 12 * 60 * 60_000L
        private const val STREAM_CACHE_TTL_MS = 15 * 60_000L
        private const val MAX_CACHE_ENTRIES = 64
        private const val MAX_CANDIDATES_TO_TRY = 3
        private const val MAX_SCRIPTS_TO_SCAN = 16
        private const val SEARCH_LIMIT = 10
        private const val MIN_FULL_DURATION_MS = 45_000L
        private const val USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"

        private val json = Json { ignoreUnknownKeys = true }
        private val ASSET_URL_REGEX = Regex("""https?://[^"'\s<>]+/assets/[^"'\s<>]+\.js""")
        private val SCRIPT_SRC_REGEX = Regex("""<script[^>]+src=["']([^"']+\.js(?:\?[^"']*)?)["']""", RegexOption.IGNORE_CASE)
        private val CLIENT_ID_REGEX = Regex("""client_id\s*[:=]\s*["']([A-Za-z0-9_-]{16,64})["']""")
        private val PRESET_KBPS_REGEX = Regex("""(\d+)k""", RegexOption.IGNORE_CASE)
        private val EXTRA_SC_PENALTIES = listOf("mashup", "bootleg", "remake", "extended")

        internal fun extractAssetScriptUrls(html: String, baseUrl: String): List<String> {
            val ordered = LinkedHashSet<String>()
            for (m in ASSET_URL_REGEX.findAll(html)) {
                ordered += m.value
            }
            for (m in SCRIPT_SRC_REGEX.findAll(html)) {
                val resolved = DesktopHlsAudioFetcher.resolveUrl(baseUrl, m.groupValues[1])
                if (resolved.contains("/assets/", ignoreCase = true) || ordered.isEmpty()) {
                    ordered += resolved
                }
            }
            return ordered.toList()
        }

        internal fun extractClientIdFromJs(js: String): String? =
            CLIENT_ID_REGEX.find(js)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }

        internal fun parseSearchTracks(root: JsonObject): List<SearchTrack> {
            val collection = (root["collection"] as? JsonArray).orEmpty()
            val out = ArrayList<SearchTrack>(collection.size)
            for (elem in collection) {
                val obj = elem as? JsonObject ?: continue
                val id = (obj["id"] as? JsonPrimitive)?.longOrNull ?: continue
                val title = obj.str("title").orEmpty()
                if (title.isBlank()) continue
                val userObj = obj["user"] as? JsonObject
                val artist = userObj?.str("username").orEmpty()
                val durationMs = (obj["duration"] as? JsonPrimitive)?.longOrNull ?: 0L
                val fullDurationMs = (obj["full_duration"] as? JsonPrimitive)?.longOrNull ?: durationMs
                val policy = obj.str("policy").orEmpty()
                val trackAuth = obj.str("track_authorization")
                val transcodingsArr = ((obj["media"] as? JsonObject)?.get("transcodings") as? JsonArray).orEmpty()
                val transcodings = transcodingsArr.mapNotNull { tElem ->
                    val tObj = tElem as? JsonObject ?: return@mapNotNull null
                    val url = tObj.str("url")?.takeIf {
                        it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
                    } ?: return@mapNotNull null
                    val fmt = tObj["format"] as? JsonObject
                    val protocol = fmt?.str("protocol").orEmpty()
                    val mimeType = fmt?.str("mime_type").orEmpty()
                    val snipped = (tObj["snipped"] as? JsonPrimitive)?.booleanOrNull ?: false
                    val preset = tObj.str("preset").orEmpty()
                    Transcoding(
                        url = url,
                        protocol = protocol,
                        mimeType = mimeType,
                        snipped = snipped,
                        preset = preset,
                    )
                }
                out += SearchTrack(
                    id = id,
                    title = title,
                    artist = artist,
                    durationMs = durationMs,
                    fullDurationMs = fullDurationMs,
                    policy = policy,
                    trackAuthorization = trackAuth,
                    transcodings = transcodings,
                )
            }
            return out
        }

        internal fun filterAndRankTracks(
            track: TrackInfo,
            candidates: List<SearchTrack>,
            preferCompact: Boolean = false,
        ): List<SearchTrack> {
            val eligible = candidates.filter { cand ->
                if (cand.policy.equals("SNIP", ignoreCase = true) ||
                    cand.policy.equals("BLOCK", ignoreCase = true)
                ) {
                    return@filter false
                }
                val isPreviewByRequest = track.durationMs > MIN_FULL_DURATION_MS &&
                    cand.durationMs in 1L until MIN_FULL_DURATION_MS
                val isTruncatedPreview = cand.fullDurationMs >= MIN_FULL_DURATION_MS &&
                    cand.durationMs in 1L until MIN_FULL_DURATION_MS
                if (isPreviewByRequest || isTruncatedPreview) {
                    return@filter false
                }
                selectPlayableTranscodings(cand.transcodings, preferCompact).isNotEmpty()
            }
            if (eligible.size <= 1) return eligible
            return eligible.sortedByDescending { cand ->
                val baseScore = TrackMatchScoring.scoreCandidate(
                    track = track,
                    candTitle = cand.title,
                    candSubtitleOrArtist = cand.artist,
                    candDurationMs = cand.durationMs,
                    extraPenaltyWords = EXTRA_SC_PENALTIES,
                )
                val hasProgressiveMp3 = cand.transcodings.any { isProgressiveMp3(it) }
                baseScore + if (hasProgressiveMp3) 10 else 0
            }
        }

        internal fun selectPlayableTranscodings(
            transcodings: List<Transcoding>,
            preferCompact: Boolean = false,
        ): List<Transcoding> {
            val usable = transcodings.filter { !it.snipped }
            if (usable.isEmpty()) return emptyList()

            val progressiveMp3 = usable.filter { isProgressiveMp3(it) }
            val hlsAac = usable.filter { isHlsAac(it) }.sortedByDescending { tc ->
                val kbps = extractPresetKbps(tc.preset)
                if (preferCompact) -kbps else kbps
            }
            val hlsMp3 = usable.filter { isHlsMp3(it) }
            return progressiveMp3 + hlsAac + hlsMp3
        }

        private fun isProgressiveMp3(tc: Transcoding): Boolean =
            !tc.snipped &&
                tc.protocol.equals("progressive", ignoreCase = true) &&
                tc.mimeType.lowercase(Locale.ROOT).contains("mpeg")

        private fun isHlsAac(tc: Transcoding): Boolean {
            if (tc.snipped || !tc.protocol.equals("hls", ignoreCase = true)) return false
            val m = tc.mimeType.lowercase(Locale.ROOT)
            return m.contains("mp4") || m.contains("aac")
        }

        private fun isHlsMp3(tc: Transcoding): Boolean {
            if (tc.snipped || !tc.protocol.equals("hls", ignoreCase = true)) return false
            val m = tc.mimeType.lowercase(Locale.ROOT)
            return m.contains("mpeg") && !m.contains("mpegurl")
        }

        private fun extractPresetKbps(preset: String): Int =
            PRESET_KBPS_REGEX.find(preset)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 128

        private fun JsonObject.str(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull
    }
}
