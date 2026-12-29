package com.music.spotui.extensions

import app.myspoti.extensions.AudioStream
import com.music.spotui.data.offline.ExtStreamCache
import com.music.spotui.data.preferences.LosslessWifiPref
import com.music.spotui.data.preferences.YtmAudioSourcePref
import com.music.spotui.di.Graph
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory and SharedPreferences-backed cache of resolved [AudioStream] answers for [ExtensionAudio].
 *
 * Preserves the `"extension_answers"` SharedPreferences format (`"order"` + `"a:<trackId>"`) so
 * cold relaunches resume streams without waiting for extension startup.
 */
internal object ExtensionAudioCache {
    private const val KEEP_MS = 10 * 60_000L
    private const val PREFS = "extension_answers"
    private const val MAX_SAVED = 4

    private class Known(val stream: AudioStream, val at: Long = System.currentTimeMillis()) {
        val fresh: Boolean get() = System.currentTimeMillis() - at < stream.keepMs(KEEP_MS)
    }

    private val known = ConcurrentHashMap<String, Known>()
    private val prefs get() = Graph.app.getSharedPreferences(PREFS, 0)

    @Volatile
    private var loaded = false

    fun streamOf(trackId: String): AudioStream? = known[trackId]?.stream

    fun isFresh(trackId: String): Boolean = known[trackId]?.fresh == true

    fun hasFreshAllowed(trackId: String): Boolean {
        loadSavedOnce()
        return known[trackId]?.let { it.fresh && LosslessWifiPref.allows(it.stream) } == true
    }

    fun allowed(trackId: String): Boolean = known[trackId]?.stream?.let(LosslessWifiPref::allows) ?: false

    fun freshStream(
        cacheKey: String,
        trackKey: String = cacheKey,
        requireAllowed: Boolean = false,
        requireEligible: Boolean = false,
    ): AudioStream? {
        val pinned = TrackSourceOverrides.audioSourceOf(trackKey)
        return known[cacheKey]?.takeIf { entry ->
            entry.fresh &&
                (pinned == null || entry.stream.providerId == pinned) &&
                (!requireAllowed || LosslessWifiPref.allows(entry.stream)) &&
                (!requireEligible || Extensions.canUseAudioAnswer(entry.stream.providerId, trackKey))
        }?.stream
    }

    fun keep(trackId: String, stream: AudioStream) {
        // Another file than the one cached for the song: drop stale cached bytes before reading.
        if (stream.webVideoId == null) ExtStreamCache.answered(Graph.app, trackId, stream)
        known[trackId] = Known(stream)
        ExtensionAudio.answers.intValue++
        saveAnswer(trackId, stream)
    }

    fun forgetAll() = known.clear()

    fun forgetTrack(trackId: String) {
        known.remove(trackId)
    }

    fun forgetAllBut(playing: String?) {
        known.keys.removeIf { it != playing }
    }

    /** Restores still-fresh saved answers into [known] once before first lookup. */
    fun loadSavedOnce() {
        if (loaded) return
        loaded = true
        runCatching {
            val p = prefs
            for (id in p.getString("order", "").orEmpty().split(',').filter { it.isNotBlank() }) {
                val raw = p.getString("a:$id", null) ?: continue
                val o = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: continue
                val headers = (o["headers"] as? JsonObject)?.entries
                    ?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.content?.let { k to it } }
                    ?.toMap()
                    .orEmpty()
                val s = AudioStream(
                    url = o.str("url").orEmpty(),
                    headers = headers,
                    mimeType = o.str("mime"),
                    durationMs = o.num("duration"),
                    providerId = o.str("provider"),
                    manifest = o.str("manifest"),
                    expiresInMs = o.num("expires"),
                    bitDepth = o.num("bits")?.toInt(),
                    sampleRate = o.num("rate")?.toInt(),
                    codec = o.str("codec"),
                    source = o.str("source"),
                    recordingId = o.str("recordingId"),
                )
                val entry = Known(s, o.num("at") ?: 0L)
                if (entry.fresh && known[id] == null && (s.providerId != BuiltinAudioSources.YTM || YtmAudioSourcePref.on)) {
                    known[id] = entry
                }
            }
        }
    }

    private fun saveAnswer(trackId: String, s: AudioStream) {
        // A transformed file (decrypted, remuxed) is not replayed from a bare address.
        if (s.transform != null || s.webVideoId != null || trackId.isBlank()) return
        val json = buildJsonObject {
            put("at", JsonPrimitive(System.currentTimeMillis()))
            put("url", JsonPrimitive(s.url))
            put("headers", JsonObject(s.headers.mapValues { JsonPrimitive(it.value) }))
            s.mimeType?.let { put("mime", JsonPrimitive(it)) }
            s.durationMs?.let { put("duration", JsonPrimitive(it)) }
            s.providerId?.let { put("provider", JsonPrimitive(it)) }
            s.manifest?.let { put("manifest", JsonPrimitive(it)) }
            s.expiresInMs?.let { put("expires", JsonPrimitive(it)) }
            s.bitDepth?.let { put("bits", JsonPrimitive(it)) }
            s.sampleRate?.let { put("rate", JsonPrimitive(it)) }
            s.codec?.let { put("codec", JsonPrimitive(it)) }
            s.source?.let { put("source", JsonPrimitive(it)) }
            s.recordingId?.let { put("recordingId", JsonPrimitive(it)) }
        }.toString()
        runCatching {
            val p = prefs
            val order = p.getString("order", "").orEmpty().split(',').filter { it.isNotBlank() && it != trackId } + trackId
            val keep = order.takeLast(MAX_SAVED)
            p.edit().apply {
                order.dropLast(MAX_SAVED).forEach { remove("a:$it") }
                putString("a:$trackId", json)
                putString("order", keep.joinToString(","))
            }.apply()
        }
    }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.num(k: String): Long? = (this[k] as? JsonPrimitive)?.content?.toLongOrNull()
}
