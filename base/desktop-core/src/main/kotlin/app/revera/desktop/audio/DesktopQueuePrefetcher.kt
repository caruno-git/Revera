/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDebugCacheState
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
 * stream URL TTL expiration, lookahead deduplication, instant skip cancellation,
 * and per-source failure cooldowns.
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
    private val debugMonitor: DesktopDebugMonitorImpl? = null,
    private val sequential: Boolean = false,
    private val startDelayMs: Long = 0L,
    private val rapidSkipDelayMs: Long = 0L,
    private val rapidSkipWindowMs: Long = DEFAULT_RAPID_SKIP_WINDOW_MS,
) : Closeable {
    private val cache = ConcurrentHashMap<String, PrefetchedTrack>()
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val sourceCooldownUntil = ConcurrentHashMap<String, Long>()
    private val jobLock = Any()
    private var coordinatorJob: Job? = null
    private var coordinatorTargetIds: List<String> = emptyList()
    private var lastScheduleMs: Long = 0L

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
        val keepIds = HashSet<String>(targets.size + 1)
        queue.getOrNull(currentIndex)?.id?.let(keepIds::add)
        for (target in targets) keepIds.add(target.id)

        // Cancel prefetch jobs for tracks outside current playback and the lookahead window.
        synchronized(jobLock) {
            val iterator = activeJobs.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key !in keepIds) {
                    entry.value.cancel()
                    iterator.remove()
                }
            }
        }

        val now = nowMs()
        evictExpired(now)

        if (targets.isEmpty()) {
            synchronized(jobLock) {
                coordinatorJob?.cancel()
                coordinatorJob = null
                coordinatorTargetIds = emptyList()
            }
            return
        }

        if (sequential || startDelayMs > 0L || rapidSkipDelayMs > 0L) {
            scheduleSequentialTargets(targets, now)
            return
        }

        for (track in targets) {
            startTrackPrefetchJob(track, now)?.start()
        }
    }

    /**
     * Immediately cancels the pending lookahead coordinator and all in-flight prefetch jobs except
     * [keepTrackId] (preserved so an imminent skip to an already-prefetching track can join it).
     */
    fun cancelExcept(keepTrackId: String? = null) {
        synchronized(jobLock) {
            coordinatorJob?.cancel()
            coordinatorJob = null
            coordinatorTargetIds = emptyList()
            val iterator = activeJobs.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (keepTrackId == null || entry.key != keepTrackId) {
                    entry.value.cancel()
                    iterator.remove()
                }
            }
        }
    }

    private fun scheduleSequentialTargets(targets: List<DesktopAudioTrack>, now: Long) {
        val targetIds = targets.map { it.id }
        val launchedCoordinator: Job = synchronized(jobLock) {
            if (coordinatorJob?.isActive == true && coordinatorTargetIds == targetIds) {
                return
            }
            coordinatorJob?.cancel()
            val isRapid = lastScheduleMs != 0L && (now - lastScheduleMs) < rapidSkipWindowMs
            lastScheduleMs = now
            val effectiveDelayMs = if (isRapid && rapidSkipDelayMs > startDelayMs) rapidSkipDelayMs else startDelayMs
            coordinatorTargetIds = targetIds
            val created = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                val self = coroutineContext[Job]
                try {
                    if (effectiveDelayMs > 0L) delay(effectiveDelayMs)
                    for (track in targets) {
                        if (!isActive || settingsStore.current().dataSaverEnabled) break
                        val job = startTrackPrefetchJob(track, nowMs(), reuseActive = true) ?: continue
                        job.start()
                        if (sequential) {
                            job.join()
                        }
                    }
                } finally {
                    synchronized(jobLock) {
                        if (coordinatorJob === self) {
                            coordinatorJob = null
                            coordinatorTargetIds = emptyList()
                        }
                    }
                }
            }
            coordinatorJob = created
            created
        }
        launchedCoordinator.start()
    }

    private fun startTrackPrefetchJob(
        track: DesktopAudioTrack,
        now: Long,
        reuseActive: Boolean = false,
    ): Job? {
        if (track.isLive) return null
        val existing = cache[track.id]
        if (existing != null && !existing.isExpired(now)) return null

        val sourceKey = sourceKeyFor(track)
        if (isSourceOnCooldown(sourceKey)) return null

        return synchronized(jobLock) {
            val running = activeJobs[track.id]
            if (running?.isActive == true) {
                return@synchronized if (reuseActive) running else null
            }
            val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                runSingleTrackPrefetch(track, sourceKey)
            }
            activeJobs[track.id] = job
            job
        }
    }

    private suspend fun runSingleTrackPrefetch(track: DesktopAudioTrack, sourceKey: String) {
        val startedNs = System.nanoTime()
        val debugEventId = debugMonitor?.beginEvent(
            kind = DesktopDebugEventKind.CACHE,
            source = sourceKey,
            summary = "Prefetch '${track.title}'",
            detail = track.artist,
        ) ?: DesktopDebugMonitorImpl.DISABLED_ID
        debugMonitor?.updateCacheItem(
            trackId = track.id,
            title = track.title,
            artist = track.artist,
            source = sourceKey,
            state = DesktopDebugCacheState.RESOLVING,
        )
        try {
            val resolved = streamResolver(track, true)
            if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw CancellationException("Prefetch superseded")
            val hasMedia = !resolved.localPath.isNullOrBlank() ||
                !resolved.streamUrl.isNullOrBlank() ||
                !resolved.dashManifest.isNullOrBlank()
            if (!hasMedia) {
                debugMonitor?.finishEvent(
                    id = debugEventId,
                    status = DesktopDebugEventStatus.ERROR,
                    detail = "no playable stream",
                    durationMs = (System.nanoTime() - startedNs) / 1_000_000L,
                )
                return
            }
            val resolvedSource = sourceKeyFor(resolved)
            debugMonitor?.updateCacheItem(
                trackId = track.id,
                title = resolved.title,
                artist = resolved.artist,
                source = resolvedSource,
                state = DesktopDebugCacheState.CACHING,
            )
            val ttlMs = extractTtlMs(resolved) ?: defaultTtlMs
            val resolvedAt = nowMs()
            val cachedFile = if (resolved.localPath.isNullOrBlank()) {
                streamSource.cacheTrackStreamCancellable(resolved)
            } else {
                File(resolved.localPath).takeIf { it.isFile }
            }
            if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw CancellationException("Prefetch superseded")
            sourceCooldownUntil.remove(sourceKey)
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
            val fileBytes = cachedFile?.takeIf { it.isFile }?.length()
            cache[track.id] = PrefetchedTrack(
                track = resolved,
                cachedFile = cachedFile,
                resolvedAtMs = resolvedAt,
                expiresAtMs = resolvedAt + ttlMs.coerceAtLeast(1L),
            )
            debugMonitor?.updateCacheItem(
                trackId = track.id,
                title = resolved.title,
                artist = resolved.artist,
                source = resolvedSource,
                state = DesktopDebugCacheState.CACHED,
                durationMs = elapsedMs,
                bytes = fileBytes,
                note = if (cachedFile != null) "disk cache" else "resolved url",
            )
            debugMonitor?.finishEvent(
                id = debugEventId,
                status = DesktopDebugEventStatus.OK,
                detail = if (cachedFile != null) "cached to disk ($resolvedSource)" else "resolved ($resolvedSource)",
                durationMs = elapsedMs,
                bytes = fileBytes,
            )
        } catch (e: CancellationException) {
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
            debugMonitor?.updateCacheItem(
                trackId = track.id,
                title = track.title,
                artist = track.artist,
                source = sourceKey,
                state = DesktopDebugCacheState.CANCELLED,
                durationMs = elapsedMs,
            )
            debugMonitor?.finishEvent(
                id = debugEventId,
                status = DesktopDebugEventStatus.CANCELLED,
                detail = e.message ?: "cancelled",
                durationMs = elapsedMs,
            )
            throw e
        } catch (e: Exception) {
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
            if (!kotlinx.coroutines.currentCoroutineContext().isActive) {
                debugMonitor?.finishEvent(
                    id = debugEventId,
                    status = DesktopDebugEventStatus.CANCELLED,
                    detail = "cancelled during I/O",
                    durationMs = elapsedMs,
                )
                throw CancellationException("Prefetch cancelled during I/O", e)
            }
            sourceCooldownUntil[sourceKey] = nowMs() + failureCooldownMs
            debugMonitor?.updateCacheItem(
                trackId = track.id,
                title = track.title,
                artist = track.artist,
                source = sourceKey,
                state = DesktopDebugCacheState.FAILED,
                durationMs = elapsedMs,
                note = e.message ?: e.javaClass.simpleName,
            )
            debugMonitor?.finishEvent(
                id = debugEventId,
                status = DesktopDebugEventStatus.ERROR,
                detail = e.message ?: e.javaClass.simpleName,
                durationMs = elapsedMs,
            )
            logger.warn(TAG, "Prefetch failed for '${track.title}' ($sourceKey): ${e.message}")
        } finally {
            val selfJob = kotlin.coroutines.coroutineContext[Job]
            if (selfJob != null) {
                synchronized(jobLock) {
                    activeJobs.remove(track.id, selfJob)
                }
            }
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
        synchronized(jobLock) {
            activeJobs.remove(trackId)?.cancel()
        }
        val entry = cache.remove(trackId) ?: return null
        return if (entry.isExpired(nowMs())) null else entry
    }

    /**
     * Returns an already-prefetched track immediately, or joins an active in-flight prefetch job
     * up to [maxWaitMs] instead of discarding nearly finished resolve/download work.
     */
    suspend fun awaitAndConsume(trackId: String, maxWaitMs: Long = DEFAULT_AWAIT_CONSUME_MS): PrefetchedTrack? {
        cache.remove(trackId)?.let { entry ->
            if (!entry.isExpired(nowMs())) return entry
        }
        val activeJob = synchronized(jobLock) { activeJobs[trackId] }
        if (activeJob != null) {
            val completedInTime = try {
                withTimeoutOrNull(maxWaitMs.coerceAtLeast(1L)) {
                    activeJob.join()
                    true
                } == true
            } catch (e: CancellationException) {
                cancelIfSameJob(trackId, activeJob)
                throw e
            }
            if (!completedInTime) {
                cancelIfSameJob(trackId, activeJob)
            }
        }
        val entry = cache.remove(trackId) ?: return null
        return if (entry.isExpired(nowMs())) null else entry
    }

    private fun cancelIfSameJob(trackId: String, expected: Job) {
        synchronized(jobLock) {
            if (activeJobs.remove(trackId, expected)) {
                expected.cancel()
            }
        }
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

    internal fun activeJobCount(): Int = synchronized(jobLock) {
        activeJobs.values.count { it.isActive }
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
        synchronized(jobLock) {
            coordinatorJob?.cancel()
            coordinatorJob = null
            coordinatorTargetIds = emptyList()
            for (job in activeJobs.values) {
                job.cancel()
            }
            activeJobs.clear()
        }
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

    internal fun selectUpcomingTracks(
        queue: List<DesktopAudioTrack>,
        currentIndex: Int,
        depth: Int,
        shuffleOrder: List<Int> = emptyList(),
    ): List<DesktopAudioTrack> {
        if (queue.isEmpty() || currentIndex !in queue.indices) return emptyList()
        val result = ArrayList<DesktopAudioTrack>(depth)
        val seenIds = HashSet<String>(depth + 1)
        if (shuffleOrder.size == queue.size) {
            val posInOrder = shuffleOrder.indexOf(currentIndex)
            if (posInOrder >= 0) {
                for (offset in 1..depth) {
                    val idx = shuffleOrder.getOrNull(posInOrder + offset) ?: break
                    val candidate = queue.getOrNull(idx) ?: continue
                    if (seenIds.add(candidate.id)) {
                        result += candidate
                    }
                }
                return result
            }
        }
        for (offset in 1..depth) {
            val nextIdx = currentIndex + offset
            if (nextIdx >= queue.size) break
            val candidate = queue[nextIdx]
            if (seenIds.add(candidate.id)) {
                result += candidate
            }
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
        const val DEFAULT_PREFETCH_DEPTH: Int = 2
        const val MAX_DEPTH: Int = 3
        const val DEFAULT_AWAIT_CONSUME_MS: Long = 4_000L
        const val DEFAULT_TTL_MS: Long = 20L * 60L * 1000L
        const val DEFAULT_FAILURE_COOLDOWN_MS: Long = 60_000L
        const val ENGINE_STEADY_DELAY_MS: Long = 1_500L
        const val ENGINE_RAPID_SKIP_DELAY_MS: Long = 3_500L
        const val DEFAULT_RAPID_SKIP_WINDOW_MS: Long = 2_500L
    }
}
