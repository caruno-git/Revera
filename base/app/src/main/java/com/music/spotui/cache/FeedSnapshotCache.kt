package com.music.spotui.cache

import android.content.Context
import app.myspoti.catalog.shared.TimedLruCache
import com.music.spotui.data.writeTextSafely
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Disk-backed JSON snapshot cache for instant Home / Library / Search cold starts.
 *
 * Lets the UI render immediately from the last known snapshot while fresh data loads
 * in the background, and keeps the app usable offline.
 */
class FeedSnapshotCache(
    private val rootDir: File,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val defaultTtlMs: Long = DEFAULT_TTL_MS,
) {
    @Serializable
    data class Entry(
        val key: String,
        val savedAtMs: Long,
        val payloadJson: String,
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val memory = TimedLruCache<Entry>(MAX_MEMORY_ENTRIES, clockMs)

    init {
        rootDir.mkdirs()
    }

    fun get(key: String, maxAgeMs: Long = Long.MAX_VALUE): Entry? {
        val cached = memory.get(key)
        val entry = cached ?: readFromDisk(key)?.also { loaded ->
            memory.putUntil(key, loaded, Long.MAX_VALUE)
        } ?: return null
        if (maxAgeMs != Long.MAX_VALUE && clockMs() - entry.savedAtMs > maxAgeMs) return null
        return entry
    }

    fun isStale(key: String, ttlMs: Long = defaultTtlMs): Boolean {
        val entry = get(key) ?: return true
        return clockMs() - entry.savedAtMs > ttlMs
    }

    fun put(key: String, payloadJson: String) {
        val entry = Entry(key = key, savedAtMs = clockMs(), payloadJson = payloadJson)
        memory.putUntil(key, entry, Long.MAX_VALUE)
        val encoded = json.encodeToString(entry)
        val target = fileFor(key)
        writeTextSafely(target, encoded, sync = false)
    }

    fun remove(key: String) {
        memory.remove(key)
        fileFor(key).delete()
    }

    fun clear() {
        memory.clear()
        rootDir.listFiles()?.forEach { it.delete() }
    }

    private fun readFromDisk(key: String): Entry? {
        val file = fileFor(key)
        if (!file.isFile) return null
        return runCatching {
            json.decodeFromString<Entry>(file.readText())
        }.getOrNull()
    }

    private fun fileFor(key: String): File {
        val safe = key.replace(SAFE_KEY_REGEX, "_").take(80)
        val hash = key.hashCode().toUInt().toString(16)
        return File(rootDir, "${safe}_$hash.json")
    }

    companion object {
        const val DEFAULT_TTL_MS = 30L * 60L * 1000L
        private const val MAX_MEMORY_ENTRIES = 32
        private val SAFE_KEY_REGEX = Regex("[^a-zA-Z0-9._-]")

        fun fromContext(context: Context): FeedSnapshotCache =
            FeedSnapshotCache(File(context.noBackupFilesDir, "feed_snapshots"))
    }
}
