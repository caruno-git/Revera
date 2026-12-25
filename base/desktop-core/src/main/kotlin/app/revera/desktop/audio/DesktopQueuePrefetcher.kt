/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class PrefetchedTrack(
    val track: DesktopAudioTrack,
    val cachedFile: File?,
    val resolvedAtMs: Long,
    val expiresAtMs: Long,
) {
    fun isExpired(currentTimeMs: Long): Boolean = currentTimeMs >= expiresAtMs
}

/**
 * Multi-track queue prefetcher (1..3 tracks ahead) respecting Data Saver,
 * stream URL TTL expiration, and per-source failure cooldowns.
 */
class DesktopQueuePrefetcher(
    private val settingsStore: DesktopSettingsStore,
    private val streamSource: StreamMediaSource,
    private val streamResolver: suspend (DesktopAudioTrack, Boolean) -> DesktopAudioTrack,
    private val logger: DesktopLogger,
    private val scope: CoroutineScope,
    private val defaultTtlMs: Long = DEFAULT_TTL_MS,
    private val failureCooldownMs: Long = DEFAULT_FAILURE_COOLDOWN_MS,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) : Closeable {
    private val cache = ConcurrentHashMap<String, PrefetchedTrack>()
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val sourceCooldownUntil = ConcurrentHashMap<String, Long>()

    fun prefetchUpcoming(
        queue: List<DesktopAudioTrack>,
        currentIndex: Int,
        shuffleOrder: List<Int> = emptyList(),
    ) {
        val settings = settingsStore.current()
        if (settings.dataSaverEnabled) {
            cancelAllRemoteJobs()
            return
        }
        val depth = settings.prefetchDepth.coerceIn(MIN_DEPTH, MAX_DEPTH)
        val targets = selectUpcomingTracks(queue, currentIndex, depth, shuffleOrder)
        val targetIds = targets.mapTo(HashSet(targets.size)) { it.id }

        // Cancel prefetch jobs for tracks that left the lookahead window.
        val iterator = activeJobs.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in targetIds) {
                entry.value.cancel()
                iterator.remove()
            }
        }

        val now = nowMs()
        evictExpired(now)

        for (track in targets) {
            if (track.isLive) continue
            val existing = cache[track.id]
            if (existing != null && !existing.isExpired(now)) continue
            if (activeJobs[track.id]?.isActive == true) continue

            val sourceKey = sourceKeyFor(track)
            if (isSourceOnCooldown(sourceKey)) continue

            val job = scope.launch(Dispatchers.IO) {
                try {
                    val resolved = streamResolver(track, true)
                    val ttlMs = extractTtlMs(resolved) ?: defaultTtlMs
                    val resolvedAt = nowMs()
                    val cachedFile = if (resolved.localPath.isNullOrBlank()) {
                        streamSource.cacheTrackStream(resolved)
                    } else {
                        File(resolved.localPath).takeIf { it.isFile }
                    }
                    sourceCooldownUntil.remove(sourceKey)
                    cache[track.id] = PrefetchedTrack(
                        track = resolved,
                        cachedFile = cachedFile,
                        resolvedAtMs = resolvedAt,
                        expiresAtMs = resolvedAt + ttlMs.coerceAtLeast(1L),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    sourceCooldownUntil[sourceKey] = nowMs() + failureCooldownMs
                    logger.warn(TAG, "Prefetch failed for '${track.title}' ($sourceKey): ${e.message}")
                } finally {
                    activeJobs.remove(track.id)
                }
            }
            activeJobs[track.id] = job
        }
    }

    fun peek(trackId: String): PrefetchedTrack? {
        val entry = cache[trackId] ?: return null
        if (entry.isExpired(nowMs())) {
            cache.remove(trackId, entry)
            return null
        }
        return entry
    }

    fun consume(trackId: String): PrefetchedTrack? {
        val entry = cache.remove(trackId) ?: return null
        return if (entry.isExpired(nowMs())) null else entry
    }

    fun putResolved(
        track: DesktopAudioTrack,
        expiresInMs: Long? = null,
        cachedFile: File? = null,
    ) {
        val now = nowMs()
        val ttl = (expiresInMs ?: defaultTtlMs).coerceAtLeast(1L)
        cache[track.id] = PrefetchedTrack(
            track = track,
            cachedFile = cachedFile,
            resolvedAtMs = now,
            expiresAtMs = now + ttl,
        )
    }

    fun isSourceOnCooldown(sourceKey: String): Boolean {
        val until = sourceCooldownUntil[sourceKey] ?: return false
        val now = nowMs()
        if (now >= until) {
            sourceCooldownUntil.remove(sourceKey, until)
            return false
        }
        return true
    }

    fun prefetchedCount(): Int {
        val now = nowMs()
        evictExpired(now)
        return cache.size
    }

    fun clear() {
        cancelAllRemoteJobs()
        cache.clear()
        sourceCooldownUntil.clear()
    }

    override fun close() {
        clear()
    }

    private fun cancelAllRemoteJobs() {
        for (job in activeJobs.values) {
            job.cancel()
        }
        activeJobs.clear()
    }

    private fun evictExpired(now: Long) {
        val iter = cache.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (entry.value.isExpired(now)) {
                iter.remove()
            }
        }
    }

    private fun selectUpcomingTracks(
        queue: List<DesktopAudioTrack>,
        currentIndex: Int,
        depth: Int,
        shuffleOrder: List<Int>,
    ): List<DesktopAudioTrack> {
        if (queue.isEmpty() || currentIndex !in queue.indices) return emptyList()
        val result = ArrayList<DesktopAudioTrack>(depth)
        if (shuffleOrder.size == queue.size) {
            val posInOrder = shuffleOrder.indexOf(currentIndex)
            if (posInOrder >= 0) {
                for (offset in 1..depth) {
                    val idx = shuffleOrder.getOrNull(posInOrder + offset) ?: break
                    queue.getOrNull(idx)?.let { result += it }
                }
                return result
            }
        }
        for (offset in 1..depth) {
            val nextIdx = currentIndex + offset
            if (nextIdx >= queue.size) break
            result += queue[nextIdx]
        }
        return result
    }

    private fun sourceKeyFor(track: DesktopAudioTrack): String =
        track.sourceExtensionId?.takeIf { it.isNotBlank() } ?: track.source.name

    private fun extractTtlMs(track: DesktopAudioTrack): Long? =
        track.streamHeaders.entries
            .firstOrNull { it.key.equals(HEADER_EXPIRES_IN_MS, ignoreCase = true) }
            ?.value
            ?.toLongOrNull()

    companion object {
        private const val TAG = "QueuePrefetcher"
        const val HEADER_EXPIRES_IN_MS: String = "X-Revera-Expires-In-Ms"
        const val MIN_DEPTH: Int = 1
        const val MAX_DEPTH: Int = 3
        const val DEFAULT_TTL_MS: Long = 20L * 60L * 1000L
        const val DEFAULT_FAILURE_COOLDOWN_MS: Long = 60_000L
    }
}
