/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.catalog.shared

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.random.Random

/** Pure-JVM station record decoded from the radio-browser.info JSON directory. */
data class SharedRadioStation(
    val stationUuid: String,
    val name: String,
    val streamUrl: String,
    val homepage: String,
    val favicon: String,
    val tags: List<String>,
    val country: String,
    val countryCode: String,
    val language: String,
    val codec: String,
    val bitrateKbps: Int,
    val votes: Int,
    val clickCount: Int,
    val lastCheckOk: Boolean,
    val hls: Boolean,
)

/** Pure-JVM tag record decoded from the radio-browser.info JSON directory. */
data class SharedRadioTag(
    val name: String,
    val stationCount: Int,
)

/** Parsed station list together with the count of unplayable stations filtered out. */
data class SharedRadioStationPage(
    val stations: List<SharedRadioStation>,
    val unplayable: Int,
)

/**
 * Pure-JVM constants, mirror discovery, query/path construction, URL/MIME filtering, and JSON
 * response parsing for radio-browser.info shared by Android `:app` and `:desktop-core`.
 */
object SharedRadioBrowser {
    const val DISCOVERY_HOST = "all.api.radio-browser.info"
    const val MIRROR_SUFFIX = ".api.radio-browser.info"
    const val CURATED_PREFIX = "curated-"
    const val RANDOM_OFFSET_MAX = 3_000
    const val SHUFFLE_ATTEMPTS = 5
    const val SHUFFLE_DRAWS = 2
    const val SHUFFLE_POOL = 30
    const val SHUFFLE_MIN_VOTES = 5
    const val MIRROR_ATTEMPTS = 2

    val FALLBACK_HOSTS: List<String> = listOf(
        "https://de1.api.radio-browser.info",
        "https://nl1.api.radio-browser.info",
        "https://at1.api.radio-browser.info",
    )

    private val UUID_REGEX = Regex(
        "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}",
    )

    private val json = Json { ignoreUnknownKeys = true }

    /** Filters resolved round-robin DNS addresses to verified HTTPS `*.api.radio-browser.info` mirror origins. */
    fun filterDiscoveredMirrors(addresses: Iterable<InetAddress>): List<String> =
        addresses.mapNotNull { addr ->
            val canonical = addr.canonicalHostName.trimEnd('.')
            if (canonical.endsWith(MIRROR_SUFFIX, ignoreCase = true) && canonical != addr.hostAddress) {
                "https://$canonical"
            } else {
                null
            }
        }.distinct()

    /**
     * Resolves a random HTTPS radio-browser.info mirror via round-robin DNS reverse-PTR lookup,
     * falling back to [FALLBACK_HOSTS] if DNS discovery fails or returns no verified mirror names.
     */
    fun discoverMirrorHost(random: Random = Random.Default): String {
        val discovered = runCatching { InetAddress.getAllByName(DISCOVERY_HOST).asIterable() }
            .getOrNull()
            ?.let(::filterDiscoveredMirrors)
            ?.shuffled(random)
        return discovered?.firstOrNull() ?: FALLBACK_HOSTS.random(random)
    }

    /** Returns trimmed [query] when it matches a radio-browser.info station UUID, or null otherwise. */
    fun asStationUuid(query: String): String? =
        query.trim().takeIf { UUID_REGEX.matches(it) }

    /** URL-encodes a query parameter using UTF-8 (API 26+ and JVM 17 compatible). */
    fun encodeQueryParam(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    /** Builds the directory station search path requesting `limit * 2` entries so unplayable streams can be counted. */
    fun searchPath(
        query: String = "",
        tag: String = "",
        limit: Int = 40,
        order: String = "votes",
    ): String {
        val safeLimit = limit.coerceAtLeast(1)
        return buildString {
            append("/json/stations/search?hidebroken=true&limit=")
            append(safeLimit * 2)
            append("&order=")
            append(encodeQueryParam(order))
            append("&reverse=true")
            if (query.isNotBlank()) {
                append("&name=")
                append(encodeQueryParam(query))
            }
            if (tag.isNotBlank()) {
                append("&tag=")
                append(encodeQueryParam(tag))
            }
        }
    }

    /** Builds the directory lookup path for a single station UUID. */
    fun byUuidPath(uuid: String): String =
        "/json/stations/byuuid?uuids=${encodeQueryParam(uuid)}"

    /** Builds the directory path listing popular tags ordered by station count. */
    fun tagsPath(limit: Int): String =
        "/json/tags?order=stationcount&reverse=true&limit=${limit.coerceAtLeast(1)}"

    /** Builds the directory click-report path for [stationUuid]. */
    fun clickPath(stationUuid: String): String =
        "/json/url/${encodeQueryParam(stationUuid)}"

    /** Builds a randomized HTTPS station draw path with a fresh offset to avoid mirror cache pinning. */
    fun randomDrawPath(limit: Int, random: Random = Random.Default): String {
        val offset = random.nextInt(0, RANDOM_OFFSET_MAX)
        return "/json/stations/search?hidebroken=true&is_https=true&order=random&limit=${limit.coerceAtLeast(1)}&offset=$offset"
    }

    /** True only for well-formed HTTPS stream URLs with a non-blank host. */
    fun isPlayableUrl(streamUrl: String): Boolean {
        val trimmed = streamUrl.trim()
        if (trimmed.isEmpty()) return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
    }

    /** True when the URL path ends with `.m3u8` (case-insensitive, ignoring query parameters). */
    fun looksHls(streamUrl: String): Boolean =
        runCatching { URI(streamUrl.trim()).path.orEmpty() }
            .getOrDefault("")
            .endsWith(".m3u8", ignoreCase = true)

    /** True when [contentType] identifies an audio stream or HLS playlist MIME type. */
    fun isAudioContentType(contentType: String?): Boolean {
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: return false
        return mime.startsWith("audio/") ||
            mime == "application/ogg" ||
            mime == "application/vnd.apple.mpegurl" ||
            mime == "application/x-mpegurl" ||
            mime == "application/octet-stream" ||
            mime == "binary/octet-stream"
    }

    /** Parses raw JSON text using the shared lenient-key [Json] parser. */
    fun parseJsonElement(raw: String): JsonElement = json.parseToJsonElement(raw)

    /** Decodes one station JSON object into [SharedRadioStation], or null when unplayable or invalid. */
    fun parseStationElement(
        element: JsonElement,
        fallbackName: String = "?",
        trimFields: Boolean = false,
        uppercaseCodes: Boolean = false,
        deduplicateTags: Boolean = false,
        clampNonNegative: Boolean = false,
        requireLastCheckOk: Boolean = false,
        synthesizeEmptyUuid: Boolean = false,
    ): SharedRadioStation? {
        val obj = element as? JsonObject ?: return null
        val lastCheckOk = obj.bool("lastcheckok") ?: true
        val rawUrl = obj.str("url_resolved")?.takeIf { it.isNotBlank() } ?: obj.str("url").orEmpty()
        val streamUrl = if (trimFields) rawUrl.trim() else rawUrl
        if ((requireLastCheckOk && !lastCheckOk) || !isPlayableUrl(streamUrl)) return null

        val rawUuid = obj.str("stationuuid").orEmpty()
        val uuid = if (trimFields) rawUuid.trim() else rawUuid
        val resolvedUuid = if (synthesizeEmptyUuid && uuid.isEmpty()) {
            streamUrl.lowercase(Locale.ROOT).hashCode().toUInt().toString(16)
        } else {
            uuid
        }
        val rawTags = obj.str("tags").orEmpty()
        val parsedTags = if (rawTags.isBlank()) {
            emptyList()
        } else {
            val split = rawTags.split(',').mapNotNull { it.trim().takeIf(String::isNotEmpty) }
            if (deduplicateTags) split.distinct() else split
        }
        fun field(key: String): String = obj.str(key).orEmpty().let { if (trimFields) it.trim() else it }
        fun codeField(key: String): String = field(key).let { if (uppercaseCodes) it.uppercase(Locale.ROOT) else it }
        fun intField(key: String): Int = (obj.int(key) ?: 0).let { if (clampNonNegative) it.coerceAtLeast(0) else it }

        return SharedRadioStation(
            stationUuid = resolvedUuid,
            name = field("name").ifBlank { fallbackName },
            streamUrl = streamUrl,
            homepage = field("homepage"),
            favicon = field("favicon"),
            tags = parsedTags,
            country = field("country"),
            countryCode = codeField("countrycode"),
            language = field("language"),
            codec = codeField("codec"),
            bitrateKbps = intField("bitrate"),
            votes = intField("votes"),
            clickCount = intField("clickcount"),
            lastCheckOk = lastCheckOk,
            hls = obj.bool("hls") == true || looksHls(streamUrl),
        )
    }

    /** Parses a JSON array of stations with configurable deduplication and playability filtering. */
    fun parseStationArray(
        array: JsonArray,
        limit: Int = Int.MAX_VALUE,
        requireLastCheckOk: Boolean = false,
        deduplicate: Boolean = false,
        fallbackName: String = "?",
        trimFields: Boolean = false,
        uppercaseCodes: Boolean = false,
        deduplicateTags: Boolean = false,
        clampNonNegative: Boolean = false,
        synthesizeEmptyUuid: Boolean = false,
    ): SharedRadioStationPage {
        val kept = ArrayList<SharedRadioStation>(array.size)
        val seenUuids = if (deduplicate) HashSet<String>() else null
        val seenUrls = if (deduplicate) HashSet<String>() else null
        var unplayable = 0

        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val station = parseStationElement(
                element = obj,
                fallbackName = fallbackName,
                trimFields = trimFields,
                uppercaseCodes = uppercaseCodes,
                deduplicateTags = deduplicateTags,
                clampNonNegative = clampNonNegative,
                requireLastCheckOk = requireLastCheckOk,
                synthesizeEmptyUuid = synthesizeEmptyUuid,
            )
            if (station == null) {
                unplayable++
                continue
            }
            if (deduplicate) {
                val rawUuid = obj.str("stationuuid").orEmpty().trim()
                val normalizedUrl = station.streamUrl.lowercase(Locale.ROOT)
                if ((rawUuid.isNotEmpty() && seenUuids?.add(rawUuid) == false) || seenUrls?.add(normalizedUrl) == false) {
                    continue
                }
            }
            kept += station
        }
        val resultList = if (limit >= 0 && kept.size > limit) kept.take(limit) else kept
        return SharedRadioStationPage(stations = resultList, unplayable = unplayable)
    }

    /** Parses a raw JSON station-array response string into [SharedRadioStationPage]. */
    fun parseStationsJson(
        raw: String,
        limit: Int = Int.MAX_VALUE,
        requireLastCheckOk: Boolean = false,
        deduplicate: Boolean = false,
        fallbackName: String = "?",
        trimFields: Boolean = false,
        uppercaseCodes: Boolean = false,
        deduplicateTags: Boolean = false,
        clampNonNegative: Boolean = false,
        synthesizeEmptyUuid: Boolean = false,
    ): SharedRadioStationPage {
        val array = runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull()
            ?: return SharedRadioStationPage(emptyList(), 0)
        return parseStationArray(
            array = array,
            limit = limit,
            requireLastCheckOk = requireLastCheckOk,
            deduplicate = deduplicate,
            fallbackName = fallbackName,
            trimFields = trimFields,
            uppercaseCodes = uppercaseCodes,
            deduplicateTags = deduplicateTags,
            clampNonNegative = clampNonNegative,
            synthesizeEmptyUuid = synthesizeEmptyUuid,
        )
    }

    /** Parses a JSON array of radio tags with optional trimming, case-insensitive deduplication, and limit. */
    fun parseTagArray(
        array: JsonArray,
        limit: Int = Int.MAX_VALUE,
        trimNames: Boolean = false,
        deduplicate: Boolean = false,
        clampNonNegative: Boolean = false,
    ): List<SharedRadioTag> {
        val seen = if (deduplicate) HashSet<String>() else null
        val tags = ArrayList<SharedRadioTag>(array.size)
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val rawName = obj.str("name").orEmpty()
            val name = if (trimNames) rawName.trim() else rawName
            if (name.isBlank()) continue
            if (deduplicate && seen?.add(name.lowercase(Locale.ROOT)) == false) continue
            val rawCount = obj.int("stationcount") ?: 0
            val count = if (clampNonNegative) rawCount.coerceAtLeast(0) else rawCount
            tags += SharedRadioTag(name = name, stationCount = count)
            if (limit >= 0 && tags.size >= limit) break
        }
        return tags
    }

    /** Parses a raw JSON tag-array response string into [SharedRadioTag] entries. */
    fun parseTagsJson(
        raw: String,
        limit: Int = Int.MAX_VALUE,
        trimNames: Boolean = false,
        deduplicate: Boolean = false,
        clampNonNegative: Boolean = false,
    ): List<SharedRadioTag> {
        val array = runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull()
            ?: return emptyList()
        return parseTagArray(
            array = array,
            limit = limit,
            trimNames = trimNames,
            deduplicate = deduplicate,
            clampNonNegative = clampNonNegative,
        )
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
