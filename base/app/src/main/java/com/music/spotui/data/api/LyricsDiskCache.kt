package com.music.spotui.data.api

import android.util.Log
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.LyricWord
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.entity.LyricsColors
import com.music.spotui.data.local.MediaLibraryLyrics
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.LyricsOfflinePref
import com.music.spotui.data.writeTextSafely
import com.music.spotui.di.Graph
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

internal const val LYRICS_MISS_RETRY_MS = 120_000L

/**
 * In-memory cache state for a single track key.
 */
internal sealed interface LyricsCacheEntry {
    /** Complete result obtained after every source answered. */
    data class Full(val lyrics: Lyrics) : LyricsCacheEntry

    /**
     * Lyrics found while an extension had still not answered (or loaded from an offline
     * download / sidecar): shown immediately, and re-queried after [LYRICS_MISS_RETRY_MS].
     */
    data class Partial(val lyrics: Lyrics, val at: Long = System.currentTimeMillis()) : LyricsCacheEntry

    /** A miss is cached briefly because "not found" is often a timeout rather than a fact. */
    data class Miss(
        val at: Long = System.currentTimeMillis(),
        val retryMs: Long = LYRICS_MISS_RETRY_MS,
    ) : LyricsCacheEntry
}

/**
 * In-memory LRU cache, private disk cache (`lyrics_cache2`), and offline-download kept-lyrics
 * persistence for [LyricsApi]. Every disk call copes with there being no app context (unit tests).
 */
internal object LyricsDiskCache {
    private const val TAG = "LyricsApi"
    private const val MEMORY_MAX = 100
    private const val MAX_FILES = 300
    private const val MAX_AGE_MS = 14 * 24 * 3_600_000L

    private val memory = object : LinkedHashMap<String, LyricsCacheEntry>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LyricsCacheEntry>) =
            size > MEMORY_MAX
    }

    private val dir: File? by lazy {
        runCatching {
            val files = Graph.app.filesDir
            // lyrics_cache1 kept word timings moved by a wrong pairing (God's Plan off by 74 s): dropped once.
            File(files, "lyrics_cache1").takeIf { it.exists() }?.deleteRecursively()
            File(files, "lyrics_cache2").also { it.mkdirs() }
        }.getOrNull()
    }

    private val writes = AtomicInteger(0)

    // ── In-memory LRU cache ──

    fun get(key: String): LyricsCacheEntry? = synchronized(memory) { memory[key] }

    fun cached(key: String): Lyrics? = when (val c = get(key)) {
        is LyricsCacheEntry.Full -> c.lyrics
        is LyricsCacheEntry.Partial -> c.lyrics
        else -> null
    }

    /** Whether [key]'s lyrics were found with every source's answer: nothing better is to come. */
    fun settled(key: String): Boolean = get(key) is LyricsCacheEntry.Full

    fun wanted(track: LyricsApi.Track): Boolean {
        if (track.title.isBlank() && track.trackId.isBlank()) return false
        return when (val c = get(track.key)) {
            is LyricsCacheEntry.Full -> false
            is LyricsCacheEntry.Miss -> System.currentTimeMillis() - c.at >= c.retryMs
            is LyricsCacheEntry.Partial -> System.currentTimeMillis() - c.at >= LYRICS_MISS_RETRY_MS
            null -> true
        }
    }

    fun putFull(key: String, lyrics: Lyrics) {
        synchronized(memory) { memory[key] = LyricsCacheEntry.Full(lyrics) }
    }

    fun putPartial(key: String, lyrics: Lyrics) {
        synchronized(memory) { memory[key] = LyricsCacheEntry.Partial(lyrics) }
    }

    fun putMiss(key: String, retryMs: Long = LYRICS_MISS_RETRY_MS) {
        synchronized(memory) { memory[key] = LyricsCacheEntry.Miss(retryMs = retryMs) }
    }

    fun replaceFull(key: String, expected: Lyrics, updated: Lyrics): Boolean = synchronized(memory) {
        val current = memory[key]
        if (current is LyricsCacheEntry.Full && current.lyrics == expected) {
            memory[key] = LyricsCacheEntry.Full(updated)
            true
        } else {
            false
        }
    }

    fun remove(key: String) {
        synchronized(memory) { memory.remove(key) }
    }

    fun clearMemory() {
        synchronized(memory) { memory.clear() }
    }

    fun dropIncompleteMemory() {
        synchronized(memory) {
            memory.values.removeAll { it is LyricsCacheEntry.Miss || it is LyricsCacheEntry.Partial }
        }
    }

    /** What is already here for [track], from memory or storage, whole: asks no one. */
    fun known(track: LyricsApi.Track): Lyrics? {
        val found = when (val c = get(track.key)) {
            is LyricsCacheEntry.Full -> c.lyrics
            is LyricsCacheEntry.Partial, is LyricsCacheEntry.Miss -> null
            null -> readDisk(track.key)
        }
        return found?.takeIf { it.synced && it.uncapped && !it.isEmpty }
    }

    // ── Private disk cache ──

    private fun file(key: String): File? {
        val sha = MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
        return dir?.let { File(it, sha.joinToString("") { b -> "%02x".format(b) } + ".json") }
    }

    fun readDisk(key: String): Lyrics? = runCatching {
        val f = file(key)?.takeIf { it.exists() } ?: return null
        val o = JSONObject(f.readText())
        if (o.getString("key") != key) return null
        if (System.currentTimeMillis() - o.getLong("at") > MAX_AGE_MS) {
            f.delete()
            return null
        }
        f.setLastModified(System.currentTimeMillis()) // used just now: it stays
        decode(o)
    }.onFailure { Log.w(TAG, "unreadable lyrics file: ${it.javaClass.simpleName}") }.getOrNull()

    fun writeDisk(key: String, lyrics: Lyrics) {
        if (!keepable(lyrics)) return
        runCatching {
            val f = file(key) ?: return
            val o = encode(lyrics).put("key", key).put("at", System.currentTimeMillis())
            writeTextSafely(f, o.toString(), sync = false)
            if (writes.incrementAndGet() % 20 == 0) prune()
        }.onFailure { Log.w(TAG, "could not keep lyrics: ${it.javaClass.simpleName}") }
    }

    fun dropDisk(key: String) {
        runCatching { file(key)?.delete() }
    }

    fun clearDisk() {
        runCatching { dir?.listFiles()?.forEach { it.delete() } }
    }

    private fun prune() {
        dir?.listFiles { f -> f.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(MAX_FILES)
            ?.forEach { it.delete() }
    }

    // ── Offline kept lyrics & serialization ──

    /** What can be kept with a download: lyrics with lines, not a Free account's cut-short preview. */
    fun keepable(lyrics: Lyrics): Boolean = !lyrics.isEmpty && lyrics.uncapped

    fun encode(l: Lyrics): JSONObject = JSONObject()
        .put("synced", l.synced)
        .put("language", l.language)
        .put("provider", l.provider)
        .put("trl", l.translationLanguage)
        .put("colors", l.colors?.let { JSONArray(listOf(it.background, it.text, it.highlight)) })
        .put(
            "lines",
            JSONArray().also { arr ->
                l.lines.forEach { line ->
                    arr.put(
                        JSONObject().put("t", line.timeMs).put("x", line.text).also { lo ->
                            line.words?.let { ws -> lo.put("w", wordsJson(ws)) }
                            line.translation?.let { lo.put("tr", it) }
                            line.romanization?.let { lo.put("ro", it) }
                            line.voice?.let { lo.put("v", it) }
                            line.background?.let { lo.put("bg", it) }
                            line.backgroundWords?.let { lo.put("bw", wordsJson(it)) }
                        },
                    )
                }
            },
        )

    private fun wordsJson(ws: List<LyricWord>): JSONArray =
        JSONArray().also { wa -> ws.forEach { w -> wa.put(JSONArray(listOf(w.startMs, w.endMs, w.text))) } }

    private fun wordsOf(wa: JSONArray?): List<LyricWord>? = wa?.let {
        List(it.length()) { j ->
            it.getJSONArray(j).let { w -> LyricWord(w.getLong(0), w.getLong(1), w.getString(2)) }
        }
    }

    // Entries written before translations, voices and backing vocals existed lack their keys: they read as none.
    fun decode(o: JSONObject): Lyrics {
        val colors = o.optJSONArray("colors")?.let { LyricsColors(it.getInt(0), it.getInt(1), it.getInt(2)) }
        val lines = o.getJSONArray("lines").let { arr ->
            List(arr.length()) { i ->
                val lo = arr.getJSONObject(i)
                LyricLine(
                    timeMs = lo.getLong("t"),
                    text = lo.getString("x"),
                    words = wordsOf(lo.optJSONArray("w")),
                    translation = lo.optString("tr").ifEmpty { null },
                    romanization = lo.optString("ro").ifEmpty { null },
                    voice = if (lo.has("v")) lo.optInt("v") else null,
                    background = lo.optString("bg").ifEmpty { null },
                    backgroundWords = wordsOf(lo.optJSONArray("bw")),
                )
            }
        }
        return Lyrics(
            lines = lines,
            synced = o.getBoolean("synced"),
            language = o.optString("language").takeIf { it.isNotEmpty() && it != "null" },
            provider = o.optString("provider").takeIf { it.isNotEmpty() && it != "null" },
            colors = colors,
            translationLanguage = o.optString("trl").takeIf { it.isNotEmpty() && it != "null" },
        )
    }

    /**
     * The lyrics kept with a downloaded song (OfflineStore.lyricsFile), for as long as the song is:
     * read when there is no connection or no source had any, and written again when found anew.
     * Shown as a [LyricsCacheEntry.Partial]: the song is looked up again a while later, when there may be a connection.
     */
    fun readKept(track: LyricsApi.Track): Lyrics? = runCatching {
        val f = OfflineStore.lyricsFile(track.offlineKey)?.takeIf { it.isFile } ?: return null
        decode(JSONObject(f.readText()))
    }.getOrNull()?.takeUnless { it.isEmpty }?.also {
        putPartial(track.key, it)
        Log.d(TAG, "${track.title}: ${it.lines.size} lines kept with the download")
    }

    fun keep(track: LyricsApi.Track, lyrics: Lyrics) {
        if (!keepable(lyrics)) return
        runCatching {
            val f = OfflineStore.lyricsFile(track.offlineKey) ?: return
            f.parentFile?.mkdirs()
            writeTextSafely(f, encode(lyrics).toString(), sync = false)
        }.onFailure { Log.w(TAG, "could not keep lyrics with the download: ${it.javaClass.simpleName}") }
        MediaLibraryLyrics.saveSidecarIfMissing(track, lyrics)
    }

    /** Lyrics found for a downloaded song replace the ones kept with it (the setting on). */
    fun keepIfDownloaded(track: LyricsApi.Track, lyrics: Lyrics) {
        if (!runCatching { LyricsOfflinePref.on && OfflineStore.isDownloaded(track.offlineKey) }.getOrDefault(false)) {
            return
        }
        keep(track, lyrics)
    }
}
