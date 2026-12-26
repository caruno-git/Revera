/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.myspoti.extensions.LyricsResult
import app.myspoti.extensions.Outcome
import app.myspoti.extensions.SourceCooldown
import app.myspoti.extensions.TrackInfo
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyricWord
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.extensions.DesktopAtomicFiles
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tracks whether at least one lyrics provider was checked and whether any transient error occurred
 * during a multi-provider resolution pass.
 */
internal class DesktopLyricsLookupContext {
    val checkedAny = AtomicBoolean(false)
    val hadTransientFailure = AtomicBoolean(false)
}

/**
 * Cancellation-safe single-flight deduplicator for concurrent lyrics lookups on the same `trackKey`.
 */
internal class DesktopLyricsSingleFlight(
    dispatcher: CoroutineDispatcher,
) {
    private class Entry(
        val deferred: Deferred<DesktopLyrics?>,
        var waiters: Int = 1,
    )

    private val lock = Any()
    private val active = HashMap<String, Entry>()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    suspend fun awaitOrRun(
        trackKey: String,
        block: suspend () -> DesktopLyrics?,
    ): DesktopLyrics? {
        val entry: Entry
        val isCreator: Boolean
        synchronized(lock) {
            val existing = active[trackKey]
            if (existing != null) {
                existing.waiters += 1
                entry = existing
                isCreator = false
            } else {
                val deferred = scope.async(start = CoroutineStart.LAZY) { block() }
                val created = Entry(deferred = deferred, waiters = 1)
                active[trackKey] = created
                deferred.invokeOnCompletion {
                    synchronized(lock) {
                        active.remove(trackKey, created)
                    }
                }
                entry = created
                isCreator = true
            }
        }
        if (isCreator) {
            entry.deferred.start()
        }
        return try {
            entry.deferred.await()
        } finally {
            val shouldCancel = synchronized(lock) {
                entry.waiters -= 1
                if (entry.waiters <= 0 && !entry.deferred.isCompleted) {
                    active.remove(trackKey, entry)
                    true
                } else {
                    false
                }
            }
            if (shouldCancel) {
                entry.deferred.cancel()
            }
        }
    }
}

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
 * Two-tier (in-memory LRU + bounded disk JSON) cache with bounded negative-lookup TTL for resolved [DesktopLyrics].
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
    private val negativeCache = ConcurrentHashMap<String, Long>()
    private var writes = 0

    fun get(trackKey: String): DesktopLyrics? {
        memory[trackKey]?.let { return it }
        return readDisk(trackKey)?.also { memory[trackKey] = it }
    }

    fun isNegativeCached(trackKey: String): Boolean {
        val recordedAt = negativeCache[trackKey] ?: return false
        if (clock() - recordedAt < NEGATIVE_TTL_MS) return true
        negativeCache.remove(trackKey, recordedAt)
        return false
    }

    fun putNegative(trackKey: String) {
        if (negativeCache.size > MAX_NEGATIVE_ENTRIES) {
            val now = clock()
            negativeCache.entries.removeIf { now - it.value >= NEGATIVE_TTL_MS }
        }
        negativeCache[trackKey] = clock()
    }

    fun putMemory(trackKey: String, lyrics: DesktopLyrics) {
        negativeCache.remove(trackKey)
        memory[trackKey] = lyrics
    }

    fun put(trackKey: String, lyrics: DesktopLyrics) {
        negativeCache.remove(trackKey)
        memory[trackKey] = lyrics
        writeDisk(trackKey, lyrics)
    }

    fun clear() {
        negativeCache.clear()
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
            // Invalidate legacy bogus cache entries where unsynced (all-zero timestamp) lyrics were marked synced.
            if (envelope.lyrics.synced && !hasRealSyncTimestamps(envelope.lyrics.lines)) {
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
        private const val MAX_NEGATIVE_ENTRIES = 500
        private const val DISK_MAX_AGE_MS = 14L * 24L * 3_600_000L
        private const val PRUNE_INTERVAL = 20
        const val NEGATIVE_TTL_MS = 10 * 60_000L
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}

internal fun loadLocalSidecarLyrics(track: DesktopAudioTrack, trackKey: String): DesktopLyrics? {
    val localPath = track.localPath?.takeIf { it.isNotBlank() } ?: return null
    val audioFile = File(localPath)
    val parent = audioFile.parentFile ?: return null
    val baseName = audioFile.nameWithoutExtension
    val direct = File(parent, "$baseName.lrc")
    val sidecar = if (direct.isFile) {
        direct
    } else {
        parent.listFiles { f ->
            f.isFile && f.extension.equals("lrc", ignoreCase = true) &&
                f.nameWithoutExtension.equals(baseName, ignoreCase = true)
        }?.firstOrNull()
    } ?: return null

    val content = runCatching { sidecar.readText(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
    val syncedLines = DesktopLyricsParsers.parseLrc(content)
    if (syncedLines.isNotEmpty()) {
        return DesktopLyrics(
            trackKey = trackKey,
            provider = "Local LRC",
            synced = true,
            wordSynced = syncedLines.any { it.words.isNotEmpty() },
            lines = syncedLines,
        )
    }
    val plainLines = content.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { DesktopLyricLine(0L, text = it) }
        .toList()
    if (plainLines.isEmpty()) return null
    return DesktopLyrics(trackKey = trackKey, provider = "Local LRC", synced = false, wordSynced = false, lines = plainLines)
}

internal fun mapExtensionLyricsResult(
    trackKey: String,
    result: LyricsResult,
    trustedColors: Boolean,
): DesktopLyrics {
    val actuallySynced = result.synced && (
        result.lines.size <= 1 || result.lines.any { line ->
            line.startMs > 0L ||
                (line.endMs ?: 0L) > 0L ||
                line.words.orEmpty().any { it.startMs > 0L }
        }
    )
    val lines = result.lines.map { line ->
        DesktopLyricLine(
            startMs = if (actuallySynced) line.startMs else 0L,
            endMs = if (actuallySynced) line.endMs else null,
            text = line.text,
            words = if (actuallySynced) {
                line.words.orEmpty().map { w -> DesktopLyricWord(w.startMs, w.endMs, w.text) }
            } else {
                emptyList()
            },
            translation = line.translation,
            romanization = line.romanization,
            voice = line.voice,
            background = line.background,
        )
    }
    return DesktopLyrics(
        trackKey = trackKey,
        provider = result.provider,
        synced = actuallySynced,
        wordSynced = actuallySynced && lines.any { it.words.isNotEmpty() },
        lines = lines,
        language = result.language,
        translationLanguage = result.translationLanguage,
        colors = result.colors?.takeIf { trustedColors && it.size == 3 },
    )
}

private fun hasRealSyncTimestamps(lines: List<DesktopLyricLine>): Boolean =
    lines.size <= 1 || lines.any { line ->
        line.startMs > 0L || (line.endMs != null && line.endMs > 0L) || line.words.any { it.startMs > 0L }
    }

internal fun toExtensionTrackInfo(track: DesktopAudioTrack): TrackInfo = TrackInfo(
    id = track.id,
    uri = track.uri,
    title = track.title,
    artist = track.artist,
    artists = track.artists.ifEmpty { if (track.artist.isBlank()) emptyList() else listOf(track.artist) },
    album = track.album,
    durationMs = track.durationMs,
    isrc = track.isrc,
    cover = track.coverUrl,
)
