/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.radio

import app.revera.desktop.contracts.DesktopRadioStation
import app.revera.desktop.contracts.DesktopRadioTag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Pure-JVM client for the community-hosted radio-browser.info directory.
 * Discovers mirrors via round-robin DNS reverse-PTR lookup with static fallback hosts.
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
            "/json/stations/byuuid?uuids=${encodeQueryParam(uuidQuery)}"
        } else {
            // Request double the limit without is_https=true so unplayable non-HTTPS matches are counted accurately.
            buildString {
                append("/json/stations/search?hidebroken=true&limit=")
                append(safeLimit * 2)
                append("&order=votes&reverse=true")
                if (trimmedQuery.isNotEmpty()) {
                    append("&name=")
                    append(encodeQueryParam(trimmedQuery))
                }
                if (trimmedTag.isNotEmpty()) {
                    append("&tag=")
                    append(encodeQueryParam(trimmedTag))
                }
            }
        }
        val raw = getJsonArrayRaw(path)
        parseStationsJson(raw, limit = if (uuidQuery != null) 1 else safeLimit)
    }

    open suspend fun topStations(limit: Int = DEFAULT_TOP_LIMIT): Pair<List<DesktopRadioStation>, Int> =
        searchStations(query = "", tag = null, limit = limit)

    open suspend fun popularTags(limit: Int = DEFAULT_TAG_LIMIT): List<DesktopRadioTag> =
        withContext(Dispatchers.IO) {
            val safeLimit = limit.coerceAtLeast(1)
            val raw = getJsonArrayRaw("/json/tags?order=stationcount&reverse=true&limit=$safeLimit")
            parseTagsJson(raw, limit = safeLimit)
        }

    open suspend fun randomStation(): DesktopRadioStation? = withContext(Dispatchers.IO) {
        val tried = HashSet<String>()
        var attemptsLeft = SHUFFLE_ATTEMPTS
        repeat(SHUFFLE_DRAWS) {
            val path = randomDrawPath(SHUFFLE_POOL)
            val (drawn, _) = parseStationsJson(getJsonArrayRaw(path))
            val candidates = drawn
                .filter { it.uuid !in tried }
                .shuffled()
                .sortedByDescending { it.votes >= SHUFFLE_MIN_VOTES }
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
        if (trimmed.isEmpty() || trimmed.startsWith(CURATED_PREFIX)) return
        withContext(Dispatchers.IO) {
            try {
                getRawBody("/json/url/${encodeQueryParam(trimmed)}", requireArray = false)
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
            // Round-robin DNS returns bare IPs whose TLS certs match canonical mirror hostnames, not IPs.
            val discovered = runCatching { InetAddress.getAllByName(DISCOVERY_HOST) }
                .getOrNull()
                ?.mapNotNull { addr ->
                    val canonical = addr.canonicalHostName.trimEnd('.')
                    if (canonical.endsWith(MIRROR_SUFFIX, ignoreCase = true) && canonical != addr.hostAddress) {
                        "https://$canonical"
                    } else {
                        null
                    }
                }
                ?.distinct()
                ?.shuffled()
            val chosen = discovered?.firstOrNull() ?: FALLBACK_HOSTS.random()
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
        repeat(MIRROR_ATTEMPTS) {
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
                    val parsed = json.parseToJsonElement(body)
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

    private fun randomDrawPath(limit: Int): String {
        val offset = Random.nextInt(0, RANDOM_OFFSET_MAX)
        return "/json/stations/search?hidebroken=true&is_https=true&order=random&limit=$limit&offset=$offset"
    }

    private fun encodeQueryParam(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8)

    companion object {
        private const val DISCOVERY_HOST = "all.api.radio-browser.info"
        private const val MIRROR_SUFFIX = ".api.radio-browser.info"
        private const val CURATED_PREFIX = "curated-"
        private const val API_TIMEOUT_SECONDS = 12L
        private const val PROBE_TIMEOUT_SECONDS = 6L
        private const val MIRROR_ATTEMPTS = 2
        private const val RANDOM_OFFSET_MAX = 3_000
        private const val SHUFFLE_ATTEMPTS = 5
        private const val SHUFFLE_DRAWS = 2
        private const val SHUFFLE_POOL = 30
        private const val SHUFFLE_MIN_VOTES = 5
        private const val DEFAULT_SEARCH_LIMIT = 50
        private const val DEFAULT_TOP_LIMIT = 40
        private const val DEFAULT_TAG_LIMIT = 24

        const val USER_AGENT: String =
            "Revera/1.0 (Desktop Live Radio; +https://github.com/caruno-git/Revera)"

        val FALLBACK_HOSTS: List<String> = listOf(
            "https://de1.api.radio-browser.info",
            "https://nl1.api.radio-browser.info",
            "https://at1.api.radio-browser.info",
        )

        private val UUID_REGEX = Regex(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}",
        )

        private val json = Json { ignoreUnknownKeys = true }

        fun asStationUuid(query: String): String? =
            query.trim().takeIf { UUID_REGEX.matches(it) }

        fun isPlayableUrl(streamUrl: String): Boolean {
            val trimmed = streamUrl.trim()
            if (trimmed.isEmpty()) return false
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
            return uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
        }

        fun looksHls(streamUrl: String): Boolean =
            runCatching { URI(streamUrl.trim()).path.orEmpty() }
                .getOrDefault("")
                .endsWith(".m3u8", ignoreCase = true)

        fun isAudioContentType(contentType: String?): Boolean {
            val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: return false
            return mime.startsWith("audio/") ||
                mime == "application/ogg" ||
                mime == "application/vnd.apple.mpegurl" ||
                mime == "application/x-mpegurl" ||
                mime == "application/octet-stream" ||
                mime == "binary/octet-stream"
        }

        fun parseStationsJson(
            raw: String,
            limit: Int = Int.MAX_VALUE,
        ): Pair<List<DesktopRadioStation>, Int> {
            val array = runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull()
                ?: return emptyList<DesktopRadioStation>() to 0
            val kept = ArrayList<DesktopRadioStation>(array.size)
            val seenUuids = HashSet<String>()
            val seenUrls = HashSet<String>()
            var unplayableCount = 0

            for (element in array) {
                val obj = element as? JsonObject ?: continue
                val lastCheckOk = obj.bool("lastcheckok") ?: true
                val streamUrl = (obj.str("url_resolved")?.takeIf { it.isNotBlank() }
                    ?: obj.str("url").orEmpty()).trim()
                if (!lastCheckOk || !isPlayableUrl(streamUrl)) {
                    unplayableCount++
                    continue
                }
                val uuid = obj.str("stationuuid").orEmpty().trim()
                val normalizedUrl = streamUrl.lowercase(Locale.ROOT)
                if ((uuid.isNotEmpty() && !seenUuids.add(uuid)) || !seenUrls.add(normalizedUrl)) {
                    continue
                }
                val resolvedUuid = uuid.ifEmpty { normalizedUrl.hashCode().toUInt().toString(16) }
                val tags = obj.str("tags").orEmpty()
                    .split(',')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                kept += DesktopRadioStation(
                    uuid = resolvedUuid,
                    name = obj.str("name").orEmpty().trim().ifBlank { "Unnamed Station" },
                    streamUrl = streamUrl,
                    homepage = obj.str("homepage").orEmpty().trim(),
                    favicon = obj.str("favicon").orEmpty().trim(),
                    tags = tags,
                    country = obj.str("country").orEmpty().trim(),
                    countryCode = obj.str("countrycode").orEmpty().trim().uppercase(Locale.ROOT),
                    language = obj.str("language").orEmpty().trim(),
                    codec = obj.str("codec").orEmpty().trim().uppercase(Locale.ROOT),
                    bitrateKbps = (obj.int("bitrate") ?: 0).coerceAtLeast(0),
                    votes = (obj.int("votes") ?: 0).coerceAtLeast(0),
                    hls = obj.bool("hls") == true || looksHls(streamUrl),
                )
            }
            val resultList = if (limit >= 0 && kept.size > limit) kept.take(limit) else kept
            return resultList to unplayableCount
        }

        fun parseTagsJson(
            raw: String,
            limit: Int = Int.MAX_VALUE,
        ): List<DesktopRadioTag> {
            val array = runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull()
                ?: return emptyList()
            val seen = HashSet<String>()
            val tags = ArrayList<DesktopRadioTag>(array.size)
            for (element in array) {
                val obj = element as? JsonObject ?: continue
                val name = obj.str("name").orEmpty().trim()
                if (name.isEmpty()) continue
                if (!seen.add(name.lowercase(Locale.ROOT))) continue
                val count = (obj.int("stationcount") ?: 0).coerceAtLeast(0)
                tags += DesktopRadioTag(name = name, stationCount = count)
                if (limit >= 0 && tags.size >= limit) break
            }
            return tags
        }

        private fun JsonObject.str(name: String): String? =
            (this[name] as? JsonPrimitive)?.contentOrNull

        private fun JsonObject.int(name: String): Int? =
            (this[name] as? JsonPrimitive)?.let { primitive ->
                primitive.intOrNull ?: primitive.contentOrNull?.trim()?.toIntOrNull()
            }

        private fun JsonObject.bool(name: String): Boolean? =
            (this[name] as? JsonPrimitive)?.let { primitive ->
                primitive.booleanOrNull ?: when (primitive.contentOrNull?.trim()?.lowercase(Locale.ROOT)) {
                    "1", "true" -> true
                    "0", "false" -> false
                    else -> null
                }
            }
    }
}
