/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import app.myspoti.api.Image
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.util.concurrent.ConcurrentHashMap

internal fun JsonElement?.asObj(): JsonObject? = this as? JsonObject
internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
internal fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
internal fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()

/** Loads a bundled UTF-8 script resource from this module's classpath. */
internal fun loadYtmResource(path: String): String =
    checkNotNull(YtmJsonNav::class.java.getResourceAsStream(path)) { "Missing bundled resource: $path" }
        .bufferedReader(Charsets.UTF_8)
        .use { it.readText() }

/** Bounded TTL cache backed by [ConcurrentHashMap] with reference-comparable entries. */
internal class YtmTtlCache<K : Any, V : Any>(
    private val ttlMs: Long,
    private val maxEntries: Int,
) {
    class Entry<V>(val value: V, val atMs: Long)

    private val entries = ConcurrentHashMap<K, Entry<V>>()

    fun getEntry(key: K): Entry<V>? = entries[key]

    fun getFresh(key: K, nowMs: Long = System.currentTimeMillis()): V? =
        entries[key]?.takeIf { nowMs - it.atMs < ttlMs }?.value

    fun put(key: K, value: V, nowMs: Long = System.currentTimeMillis()) {
        if (entries.size >= maxEntries) {
            val cutoff = nowMs - ttlMs
            entries.entries.removeIf { it.value.atMs < cutoff }
            if (entries.size >= maxEntries) entries.clear()
        }
        entries[key] = Entry(value, nowMs)
    }

    fun clear() {
        entries.clear()
    }
}

/** Lenient JSON tree navigation and scalar extractors shared across InnerTube parsers. */
internal object YtmJsonNav {
    private val COUNT = Regex("""([\d,.\s]+)\s+(songs?|tracks?|titres?|chansons?)""", RegexOption.IGNORE_CASE)

    /** Every object found under [key], anywhere in [e], in document order. */
    fun deep(e: JsonElement?, key: String): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        fun walk(x: JsonElement?) {
            when (x) {
                is JsonObject -> for ((k, v) in x) {
                    if (k == key && v is JsonObject) out += v
                    walk(v)
                }
                is JsonArray -> for (item in x) walk(item)
                else -> {}
            }
        }
        walk(e)
        return out
    }

    /** First object under [key] matching [predicate], stopping traversal immediately when found. */
    fun deepFirst(e: JsonElement?, key: String, predicate: (JsonObject) -> Boolean = { true }): JsonObject? {
        when (e) {
            is JsonObject -> for ((k, v) in e) {
                if (k == key && v is JsonObject && predicate(v)) return v
                val found = deepFirst(v, key, predicate)
                if (found != null) return found
            }
            is JsonArray -> for (item in e) {
                val found = deepFirst(item, key, predicate)
                if (found != null) return found
            }
            else -> {}
        }
        return null
    }

    fun deepAny(e: JsonElement?, key: String, predicate: (JsonObject) -> Boolean = { true }): Boolean =
        deepFirst(e, key, predicate) != null

    fun deepAnyKey(e: JsonElement?, keys: Set<String>): Boolean {
        when (e) {
            is JsonObject -> for ((k, v) in e) {
                if (v is JsonObject && k in keys) return true
                if (deepAnyKey(v, keys)) return true
            }
            is JsonArray -> for (item in e) {
                if (deepAnyKey(item, keys)) return true
            }
            else -> {}
        }
        return false
    }

    /** Collects objects for all [keys] in a single tree traversal, preserving document order per key. */
    fun deepMulti(e: JsonElement?, keys: Set<String>): Map<String, MutableList<JsonObject>> {
        val out = HashMap<String, MutableList<JsonObject>>(keys.size * 2)
        fun walk(x: JsonElement?) {
            when (x) {
                is JsonObject -> for ((k, v) in x) {
                    if (v is JsonObject && k in keys) out.getOrPut(k) { ArrayList() }.add(v)
                    walk(v)
                }
                is JsonArray -> for (item in x) walk(item)
                else -> {}
            }
        }
        walk(e)
        return out
    }

    fun runs(o: JsonObject?): List<JsonObject> = o?.arr("runs")?.mapNotNull { it.asObj() }.orEmpty()

    /** The text of a `{runs: [...]}` or `{simpleText}` field. */
    fun text(o: JsonObject?): String? {
        if (o == null) return null
        o.str("simpleText")?.let { return it }
        val arr = o.arr("runs") ?: return null
        if (arr.isEmpty()) return null
        if (arr.size == 1) return arr[0].asObj()?.str("text")?.takeIf { it.isNotEmpty() }
        val sb = StringBuilder()
        for (el in arr) el.asObj()?.str("text")?.let { sb.append(it) }
        return if (sb.isEmpty()) null else sb.toString()
    }

    fun browseOf(o: JsonObject?): Pair<String, String?>? {
        val b = o?.obj("navigationEndpoint")?.obj("browseEndpoint") ?: return null
        val id = b.str("browseId") ?: return null
        val type = b.obj("browseEndpointContextSupportedConfigs")?.obj("browseEndpointContextMusicConfig")?.str("pageType")
        return id to type
    }

    fun watchOf(o: JsonObject?): JsonObject? = o?.obj("navigationEndpoint")?.obj("watchEndpoint")

    fun videoType(watch: JsonObject?): String? =
        watch?.obj("watchEndpointMusicSupportedConfigs")?.obj("watchEndpointMusicConfig")?.str("musicVideoType")

    fun images(o: JsonObject?): List<Image> {
        if (o == null) return emptyList()
        val list = deepFirst(o, "thumbnail") { t -> t.arr("thumbnails") != null }?.arr("thumbnails") ?: o.arr("thumbnails") ?: return emptyList()
        if (list.isEmpty()) return emptyList()
        val out = ArrayList<Image>(list.size)
        for (el in list) {
            val t = el.asObj() ?: continue
            val url = t.str("url") ?: continue
            out.add(Image(url, t.int("width"), t.int("height")))
        }
        return out
    }

    /** "3:45" or "1:02:03" in ms; null when it is not a length. */
    fun lengthMs(s: String?): Long? {
        if (s == null) return null
        var start = 0
        var end = s.length
        while (start < end && s[start].isWhitespace()) start++
        while (end > start && s[end - 1].isWhitespace()) end--
        val len = end - start
        if (len != 4 && len != 5 && len != 7 && len != 8) return null
        var i = start
        var first = 0L
        var digits = 0
        while (i < end && s[i] in '0'..'9') {
            first = first * 10 + (s[i] - '0')
            digits++
            i++
        }
        if (digits !in 1..2 || i >= end || s[i] != ':') return null
        var acc = first
        var groups = 0
        while (i < end) {
            if (s[i] != ':' || i + 2 >= end) return null
            val d1 = s[i + 1]
            val d2 = s[i + 2]
            if (d1 !in '0'..'9' || d2 !in '0'..'9') return null
            acc = acc * 60 + (d1 - '0') * 10 + (d2 - '0')
            groups++
            i += 3
        }
        return if (groups in 1..2) acc * 1000L else null
    }

    fun countOf(s: String): Int? {
        val value = COUNT.find(s)?.groups?.get(1)?.value ?: return null
        var result = 0
        var hasDigit = false
        for (i in value.indices) {
            val c = value[i]
            if (c in '0'..'9') {
                val d = c - '0'
                if (result > (Int.MAX_VALUE - d) / 10) return null
                result = result * 10 + d
                hasDigit = true
            }
        }
        return if (hasDigit) result else null
    }
}
