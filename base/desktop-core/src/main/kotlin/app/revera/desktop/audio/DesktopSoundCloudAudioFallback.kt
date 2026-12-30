/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.TrackInfo
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopTrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale

/**
 * Pure-JVM SoundCloud v2 public audio fallback resolver (Stage 2 of smart cascade for underground/indie).
 *
 * Auto-discovers a fresh public `client_id` from SoundCloud's homepage JS bundles (cached 12h),
 * searches `/search/tracks`, rejects 30s preview/SNIP tracks and off-duration/variant reuploads,
 * prefers Symphonia-compatible progressive MP3 streams, and falls back cleanly to HLS AAC playlists.
 */
class DesktopSoundCloudAudioFallback(
    private val httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val clientIdOverride: String? = null,
    private val homeUrl: String = DEFAULT_HOME_URL,
    private val apiBaseUrl: String = DEFAULT_API_BASE_URL,
) {
    private data class CachedClientId(val value: String, val expiresAtMs: Long)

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
        val artworkUrl: String? = null,
        val isrc: String? = null,
        val album: String = "",
        val rawTitle: String = title,
        val uploader: String = artist,
        val verifiedUploader: Boolean = false,
        val hasPublisherMetadata: Boolean = false,
        val playbackCount: Long = 0L,
        val likesCount: Long = 0L,
        val tagList: String = "",
        val genre: String = "",
    )

    private val clientIdLock = Any()
    private var cachedClientId: CachedClientId? = null
    private val streamCache = TimedLruCache<AudioStream>(MAX_CACHE_ENTRIES, clockMs)

    fun invalidateStream(track: TrackInfo) {
        val baseKey = trackCacheKey(track)
        streamCache.remove("$baseKey:true")
        streamCache.remove("$baseKey:false")
    }

    suspend fun resolve(track: TrackInfo, preferCompact: Boolean = false): AudioStream? {
        val cacheKey = "${trackCacheKey(track)}:$preferCompact"
        streamCache.get(cacheKey)?.let { return it }

        var clientId = obtainClientId(forceRefresh = false) ?: return null
        val directTrackId = extractDirectTrackId(track)
        val ranked: List<SearchTrack> = if (directTrackId != null) {
            val (updatedId, directResp) = executeWithClientIdRefresh(clientId) { cid ->
                fetchTrackById(directTrackId, cid)
            } ?: return null
            clientId = updatedId
            listOfNotNull(directResp.json?.let(::parseTrackObject)).ifEmpty { emptyList() }
        } else {
            val query = DesktopBuiltinAudioResolver.buildSearchQuery(track)
            if (query.isBlank()) return null
            val (updatedId, searchResult) = executeWithClientIdRefresh(clientId) { cid ->
                searchTracks(query, cid)
            } ?: return null
            clientId = updatedId
            val body = searchResult.json ?: return null
            filterAndRankTracks(track, parseSearchTracks(body), preferCompact)
        }
        if (ranked.isEmpty()) return null

        for (candidate in ranked.take(MAX_CANDIDATES_TO_TRY)) {
            val transcodings = selectPlayableTranscodings(candidate.transcodings, preferCompact)
            for (tc in transcodings) {
                val mediaUrl = resolveTranscodingMediaUrl(tc.url, clientId, candidate.trackAuthorization)
                    ?: continue
                val stream = buildAudioStream(candidate, tc, mediaUrl, track)
                streamCache.put(cacheKey, stream, STREAM_CACHE_TTL_MS)
                return stream
            }
        }
        return null
    }

    /**
     * Queries SoundCloud v2 related tracks for [track] so underground/indie playlists
     * continue playing similar tracks even when Spotify/YouTube Music lack recommendations.
     */
    suspend fun findRelatedTracks(track: TrackInfo, limit: Int = 15): List<DesktopAudioTrack> {
        var clientId = obtainClientId(forceRefresh = false) ?: return emptyList()
        val directId = extractDirectTrackId(track)
        val seedId = if (directId != null) {
            directId
        } else {
            val query = DesktopBuiltinAudioResolver.buildSearchQuery(track)
            if (query.isBlank()) return emptyList()
            val (updatedId, searchResult) = executeWithClientIdRefresh(clientId) { cid ->
                searchTracks(query, cid)
            } ?: return emptyList()
            clientId = updatedId
            val body = searchResult.json ?: return emptyList()
            filterAndRankTracks(track, parseSearchTracks(body), preferCompact = false).firstOrNull()?.id
                ?: return emptyList()
        }

        val (_, relResp) = executeWithClientIdRefresh(clientId) { cid ->
            fetchRelatedByTrackId(seedId, cid, limit)
        } ?: return emptyList()
        val relJson = relResp.json ?: return emptyList()
        val related = parseSearchTracks(relJson)
        return related.asSequence()
            .filter { cand ->
                !cand.policy.equals("SNIP", ignoreCase = true) &&
                    !cand.policy.equals("BLOCK", ignoreCase = true) &&
                    cand.durationMs >= DesktopSoundCloudParser.MIN_FULL_DURATION_MS &&
                    cand.title.isNotBlank() &&
                    selectPlayableTranscodings(cand.transcodings, preferCompact = false).isNotEmpty()
            }
            .take(limit)
            .map { cand ->
                val cleanArtist = cand.artist.ifBlank { track.artist }
                DesktopAudioTrack(
                    id = "sc_${cand.id}",
                    uri = "soundcloud:track:${cand.id}",
                    title = cand.title,
                    artist = cleanArtist,
                    artists = listOfNotNull(cleanArtist.takeIf { it.isNotBlank() }),
                    album = cand.album,
                    durationMs = cand.fullDurationMs.takeIf { it > 0L } ?: cand.durationMs,
                    coverUrl = cand.artworkUrl,
                    source = DesktopTrackSource.EXTENSION,
                    isrc = cand.isrc,
                )
            }
            .toList()
    }

    private suspend fun executeWithClientIdRefresh(
        initialClientId: String,
        call: suspend (String) -> JsonResponse,
    ): Pair<String, JsonResponse>? {
        var activeId = initialClientId
        var response = call(activeId)
        if ((response.statusCode == 401 || response.statusCode == 403) && clientIdOverride.isNullOrBlank()) {
            activeId = obtainClientId(forceRefresh = true) ?: return null
            response = call(activeId)
        }
        return activeId to response
    }

    private suspend fun obtainClientId(forceRefresh: Boolean): String? {
        val override = clientIdOverride?.trim().orEmpty()
        if (override.isNotEmpty()) return override

        val now = clockMs()
        if (!forceRefresh) {
            synchronized(clientIdLock) {
                val hit = cachedClientId
                if (hit != null && now < hit.expiresAtMs) return hit.value
                cachedClientId = null
            }
        } else {
            synchronized(clientIdLock) { cachedClientId = null }
        }

        val discovered = discoverClientId() ?: return null
        synchronized(clientIdLock) {
            cachedClientId = CachedClientId(discovered, clockMs() + CLIENT_ID_TTL_MS)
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

    private suspend fun fetchTrackById(trackId: Long, clientId: String): JsonResponse {
        val base = "${apiBaseUrl.trimEnd('/')}/tracks/$trackId".toHttpUrlOrNull()
            ?: return JsonResponse(0, null)
        val url = base.newBuilder().addQueryParameter("client_id", clientId).build()
        return executeJson(url.toString())
    }

    private suspend fun fetchRelatedByTrackId(trackId: Long, clientId: String, limit: Int): JsonResponse {
        val base = "${apiBaseUrl.trimEnd('/')}/tracks/$trackId/related".toHttpUrlOrNull()
            ?: return JsonResponse(0, null)
        val url = base.newBuilder()
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("limit", limit.coerceIn(5, 30).toString())
            .build()
        return executeJson(url.toString())
    }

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
        return (resp["url"] as? JsonPrimitive)?.contentOrNull?.takeIf {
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
        private const val SEARCH_LIMIT = 25
        private const val USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"

        private val json = Json { ignoreUnknownKeys = true }

        internal fun extractAssetScriptUrls(html: String, baseUrl: String): List<String> =
            DesktopSoundCloudParser.extractAssetScriptUrls(html, baseUrl)

        internal fun extractClientIdFromJs(js: String): String? =
            DesktopSoundCloudParser.extractClientIdFromJs(js)

        internal fun extractDirectTrackId(track: TrackInfo): Long? =
            DesktopSoundCloudParser.extractDirectTrackId(track)

        internal fun parseSearchTracks(root: JsonObject): List<SearchTrack> =
            DesktopSoundCloudParser.parseSearchTracks(root)

        internal fun resolveTrackTitleAndArtist(
            rawTitle: String,
            uploader: String,
            pubArtist: String?,
        ): Pair<String, String> = DesktopSoundCloudParser.resolveTrackTitleAndArtist(rawTitle, uploader, pubArtist)

        internal fun parseTrackObject(obj: JsonObject): SearchTrack? =
            DesktopSoundCloudParser.parseTrackObject(obj)

        internal fun filterAndRankTracks(
            track: TrackInfo,
            candidates: List<SearchTrack>,
            preferCompact: Boolean = false,
        ): List<SearchTrack> = DesktopSoundCloudParser.filterAndRankTracks(track, candidates, preferCompact)

        internal fun selectPlayableTranscodings(
            transcodings: List<Transcoding>,
            preferCompact: Boolean = false,
        ): List<Transcoding> = DesktopSoundCloudParser.selectPlayableTranscodings(transcodings, preferCompact)
    }
}
