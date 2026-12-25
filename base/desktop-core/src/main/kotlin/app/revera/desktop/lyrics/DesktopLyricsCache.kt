/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.myspoti.extensions.Outcome
import app.myspoti.extensions.SourceCooldown
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.extensions.DesktopAtomicFiles
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-provider failure cooldown and per-track miss tracking for lyrics resolution.
 */
internal class DesktopLyricsHealth(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val cooldown = SourceCooldown(clock)
    private val failureStreak = ConcurrentHashMap<String, Int>()
    private val missingByTrackProvider = ConcurrentHashMap<String, Long>()

    fun cooldownReason(provider: String): String? = cooldown.reason(provider)

    fun recordAnswered(provider: String) {
        failureStreak.remove(provider)
        cooldown.note(provider, Outcome.Found)
    }

    fun recordFailed(provider: String, network: Boolean = false) {
        val streak = failureStreak.merge(provider, 1, Int::plus) ?: 1
        if (streak >= FAILURES_IN_A_ROW) {
            failureStreak.remove(provider)
            val untilMs = clock() + if (network) NETWORK_COOLDOWN_MS else SERVER_COOLDOWN_MS
            cooldown.note(provider, Outcome.ServerDown(untilMs = untilMs))
        }
    }

    fun isMissing(trackKey: String, provider: String): Boolean {
        val key = "$provider|$trackKey"
        val at = missingByTrackProvider[key] ?: return false
        if (clock() - at < MISSING_TTL_MS) return true
        missingByTrackProvider.remove(key, at)
        return false
    }

    fun recordMissing(trackKey: String, provider: String) {
        if (missingByTrackProvider.size > MAX_MISSING_ENTRIES) {
            val now = clock()
            missingByTrackProvider.entries.removeIf { now - it.value >= MISSING_TTL_MS }
        }
        missingByTrackProvider["$provider|$trackKey"] = clock()
    }

    fun clearAll() {
        failureStreak.clear()
        missingByTrackProvider.clear()
    }

    companion object {
        const val FAILURES_IN_A_ROW = 3
        const val SERVER_COOLDOWN_MS = 10 * 60_000L
        const val NETWORK_COOLDOWN_MS = 30_000L
        const val MISSING_TTL_MS = 5 * 60_000L
        private const val MAX_MISSING_ENTRIES = 500
    }
}

/**
 * Two-tier (in-memory LRU + bounded disk JSON) cache for resolved [DesktopLyrics].
 */
internal class DesktopLyricsCache(
    private val paths: DesktopPaths,
    private val logger: DesktopLogger? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Serializable
    private data class CachedLyricsFile(
        val key: String,
        val cachedAtMs: Long,
        val lyrics: DesktopLyrics,
    )

    private val memory: MutableMap<String, DesktopLyrics> = Collections.synchronizedMap(
        object : LinkedHashMap<String, DesktopLyrics>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DesktopLyrics>?): Boolean =
                size > MAX_MEMORY_ENTRIES
        },
    )
    private var writes = 0

    fun get(trackKey: String): DesktopLyrics? {
        memory[trackKey]?.let { return it }
        return readDisk(trackKey)?.also { memory[trackKey] = it }
    }

    fun putMemory(trackKey: String, lyrics: DesktopLyrics) {
        memory[trackKey] = lyrics
    }

    fun put(trackKey: String, lyrics: DesktopLyrics) {
        memory[trackKey] = lyrics
        writeDisk(trackKey, lyrics)
    }

    fun clear() {
        memory.clear()
        paths.lyricsCacheDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.forEach { it.delete() }
    }

    private fun fileFor(trackKey: String): File {
        val digest = MessageDigest.getInstance("SHA-1").digest(trackKey.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { b -> String.format(Locale.ROOT, "%02x", b.toInt() and 0xFF) }
        return File(paths.lyricsCacheDir, "$hex.json")
    }

    private fun readDisk(trackKey: String): DesktopLyrics? {
        val file = fileFor(trackKey)
        if (!file.isFile) return null
        return runCatching {
            val envelope = JSON.decodeFromString(CachedLyricsFile.serializer(), file.readText(Charsets.UTF_8))
            if (envelope.key != trackKey) return null
            if (clock() - envelope.cachedAtMs > DISK_MAX_AGE_MS) {
                file.delete()
                return null
            }
            file.setLastModified(clock())
            envelope.lyrics
        }.getOrNull()
    }

    private fun writeDisk(trackKey: String, lyrics: DesktopLyrics) {
        if (lyrics.lines.isEmpty()) return
        runCatching {
            paths.ensureDirectories()
            val envelope = CachedLyricsFile(key = trackKey, cachedAtMs = clock(), lyrics = lyrics)
            DesktopAtomicFiles.writeText(fileFor(trackKey), JSON.encodeToString(CachedLyricsFile.serializer(), envelope))
            if (++writes % PRUNE_INTERVAL == 0) {
                prune()
            }
        }.onFailure { err ->
            logger?.warn(LOG_TAG, "Failed to write lyrics cache", err)
        }
    }

    private fun prune() {
        paths.lyricsCacheDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(MAX_DISK_FILES)
            ?.forEach { it.delete() }
    }

    companion object {
        private const val LOG_TAG = "DesktopLyricsCache"
        private const val MAX_MEMORY_ENTRIES = 120
        private const val MAX_DISK_FILES = 300
        private const val DISK_MAX_AGE_MS = 14L * 24L * 3_600_000L
        private const val PRUNE_INTERVAL = 20
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}
