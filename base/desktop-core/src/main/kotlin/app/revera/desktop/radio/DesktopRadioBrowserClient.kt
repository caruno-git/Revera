/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.radio

import app.myspoti.catalog.shared.SharedRadioBrowser
import app.myspoti.catalog.shared.SharedRadioStation
import app.revera.desktop.contracts.DesktopRadioStation
import app.revera.desktop.contracts.DesktopRadioTag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Pure-JVM client for the community-hosted radio-browser.info directory.
 * Delegates mirror discovery, query path construction, stream checks, and JSON parsing to
 * [SharedRadioBrowser].
 */
open class DesktopRadioBrowserClient(
    httpClient: OkHttpClient,
) {
    private val apiClient: OkHttpClient = httpClient.newBuilder()
        .callTimeout(API_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    private val probeClient: OkHttpClient = httpClient.newBuilder()
        .callTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var resolvedHost: String? = null
    private val hostLock = Any()

    open suspend fun searchStations(
        query: String,
        tag: String? = null,
        limit: Int = DEFAULT_SEARCH_LIMIT,
    ): Pair<List<DesktopRadioStation>, Int> = withContext(Dispatchers.IO) {
        val safeLimit = limit.coerceAtLeast(1)
        val trimmedQuery = query.trim()
        val trimmedTag = tag?.trim().orEmpty()
        val uuidQuery = if (trimmedTag.isEmpty()) asStationUuid(trimmedQuery) else null
        val path = if (uuidQuery != null) {
            SharedRadioBrowser.byUuidPath(uuidQuery)
        } else {
            SharedRadioBrowser.searchPath(query = trimmedQuery, tag = trimmedTag, limit = safeLimit)
        }
        val raw = getJsonArrayRaw(path)
        parseStationsJson(raw, limit = if (uuidQuery != null) 1 else safeLimit)
    }

    open suspend fun topStations(limit: Int = DEFAULT_TOP_LIMIT): Pair<List<DesktopRadioStation>, Int> =
        searchStations(query = "", tag = null, limit = limit)

    open suspend fun popularTags(limit: Int = DEFAULT_TAG_LIMIT): List<DesktopRadioTag> =
        withContext(Dispatchers.IO) {
            val safeLimit = limit.coerceAtLeast(1)
            val raw = getJsonArrayRaw(SharedRadioBrowser.tagsPath(safeLimit))
            parseTagsJson(raw, limit = safeLimit)
        }

    open suspend fun randomStation(): DesktopRadioStation? = withContext(Dispatchers.IO) {
        val tried = HashSet<String>()
        var attemptsLeft = SharedRadioBrowser.SHUFFLE_ATTEMPTS
        repeat(SharedRadioBrowser.SHUFFLE_DRAWS) {
            val path = SharedRadioBrowser.randomDrawPath(SharedRadioBrowser.SHUFFLE_POOL)
            val (drawn, _) = parseStationsJson(getJsonArrayRaw(path))
            val candidates = drawn
                .filter { it.uuid !in tried }
                .shuffled()
                .sortedByDescending { it.votes >= SharedRadioBrowser.SHUFFLE_MIN_VOTES }
            for (station in candidates) {
                if (attemptsLeft <= 0) return@withContext null
                attemptsLeft--
                tried += station.uuid
                if (isReachable(station.streamUrl)) {
                    return@withContext station
                }
            }
        }
        null
    }

    open suspend fun reportClick(stationUuid: String) {
        val trimmed = stationUuid.trim()
        if (trimmed.isEmpty() || trimmed.startsWith(SharedRadioBrowser.CURATED_PREFIX)) return
        withContext(Dispatchers.IO) {
            try {
                getRawBody(SharedRadioBrowser.clickPath(trimmed), requireArray = false)
            } catch (_: IOException) {
                // Best-effort directory click reporting.
            }
        }
    }

    fun parseStationsJson(
        raw: String,
        limit: Int = Int.MAX_VALUE,
    ): Pair<List<DesktopRadioStation>, Int> = Companion.parseStationsJson(raw, limit)

    fun parseTagsJson(
        raw: String,
        limit: Int = Int.MAX_VALUE,
    ): List<DesktopRadioTag> = Companion.parseTagsJson(raw, limit)

    private fun resolveHost(): String {
        resolvedHost?.let { return it }
        synchronized(hostLock) {
            resolvedHost?.let { return it }
            val chosen = SharedRadioBrowser.discoverMirrorHost()
            resolvedHost = chosen
            return chosen
        }
    }

    private fun forgetHost() {
        resolvedHost = null
    }

    private fun getJsonArrayRaw(path: String): String = getRawBody(path, requireArray = true)

    private fun getRawBody(path: String, requireArray: Boolean): String {
        var lastError: Exception? = null
        repeat(SharedRadioBrowser.MIRROR_ATTEMPTS) {
            val base = resolveHost()
            val request = Request.Builder()
                .url(base + path)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build()
            try {
                apiClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("radio-browser.info HTTP ${response.code}")
                    }
                    val body = response.body.string()
                    val parsed = SharedRadioBrowser.parseJsonElement(body)
                    if (requireArray && parsed !is JsonArray) {
                        throw IOException("radio-browser.info response for $path is not a JSON array")
                    }
                    return body
                }
            } catch (e: IOException) {
                lastError = e
            } catch (e: IllegalArgumentException) {
                lastError = e
            }
            forgetHost()
        }
        throw IOException("radio-browser.info did not answer", lastError)
    }

    private fun isReachable(streamUrl: String): Boolean {
        if (!isPlayableUrl(streamUrl)) return false
        return try {
            val request = Request.Builder()
                .url(streamUrl.trim())
                .header("User-Agent", USER_AGENT)
                .header("Icy-MetaData", "0")
                .build()
            probeClient.newCall(request).execute().use { response ->
                response.isSuccessful && isAudioContentType(response.header("Content-Type"))
            }
        } catch (_: IOException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    companion object {
        private const val API_TIMEOUT_SECONDS = 12L
        private const val PROBE_TIMEOUT_SECONDS = 6L
        private const val DEFAULT_SEARCH_LIMIT = 50
        private const val DEFAULT_TOP_LIMIT = 40
        private const val DEFAULT_TAG_LIMIT = 24

        const val USER_AGENT: String =
            "Revera/1.0 (Desktop Live Radio; +https://github.com/caruno-git/Revera)"

        val FALLBACK_HOSTS: List<String> = SharedRadioBrowser.FALLBACK_HOSTS

        fun asStationUuid(query: String): String? = SharedRadioBrowser.asStationUuid(query)

        fun isPlayableUrl(streamUrl: String): Boolean = SharedRadioBrowser.isPlayableUrl(streamUrl)

        fun looksHls(streamUrl: String): Boolean = SharedRadioBrowser.looksHls(streamUrl)

        fun isAudioContentType(contentType: String?): Boolean = SharedRadioBrowser.isAudioContentType(contentType)

        fun parseStationsJson(
            raw: String,
            limit: Int = Int.MAX_VALUE,
        ): Pair<List<DesktopRadioStation>, Int> {
            val page = SharedRadioBrowser.parseStationsJson(
                raw = raw,
                limit = limit,
                requireLastCheckOk = true,
                deduplicate = true,
                fallbackName = "Unnamed Station",
                trimFields = true,
                uppercaseCodes = true,
                deduplicateTags = true,
                clampNonNegative = true,
                synthesizeEmptyUuid = true,
            )
            return page.stations.map(::toDesktopStation) to page.unplayable
        }

        fun parseTagsJson(
            raw: String,
            limit: Int = Int.MAX_VALUE,
        ): List<DesktopRadioTag> = SharedRadioBrowser.parseTagsJson(
            raw = raw,
            limit = limit,
            trimNames = true,
            deduplicate = true,
            clampNonNegative = true,
        ).map { DesktopRadioTag(name = it.name, stationCount = it.stationCount) }

        private fun toDesktopStation(s: SharedRadioStation): DesktopRadioStation = DesktopRadioStation(
            uuid = s.stationUuid,
            name = s.name,
            streamUrl = s.streamUrl,
            homepage = s.homepage,
            favicon = s.favicon,
            tags = s.tags,
            country = s.country,
            countryCode = s.countryCode,
            language = s.language,
            codec = s.codec,
            bitrateKbps = s.bitrateKbps,
            votes = s.votes,
            hls = s.hls,
        )
    }
}
