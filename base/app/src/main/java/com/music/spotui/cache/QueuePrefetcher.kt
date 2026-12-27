package com.music.spotui.cache

import com.music.spotui.data.preferences.PrefetchMode
import com.music.spotui.di.LocalRepeat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

/**
 * Multi-track lookahead prefetcher for extension-backed queues.
 *
 * Uses a short adaptive startup delay ([STEADY_DELAY_MS] during normal playback, raised to
 * [RAPID_SKIP_DELAY_MS] while skipping quickly through tracks), respects URL expiration
 * (`keepMs`/`expiresInMs`), source cooldowns, `LosslessWifiPref`, `DataSaver`, metered
 * policies, [ThermalGuard], and [BackgroundBudget].
 *
 * For the immediate next track, warms its start (DASH first segment or `StreamHead`) and
 * caches the audio body into `ExtStreamCache` so track boundaries play gaplessly and survive
 * transient drops. For deeper queue tracks (+2..+3), resolves URLs and warms their start
 * bytes when the URL lifetime covers the estimated wait until playback.
 */
class QueuePrefetcher(
    private val scope: CoroutineScope,
    private val thermalGuard: ThermalGuard,
    private val budget: BackgroundBudget,
    private val policyProvider: () -> PrefetchPolicy,
    private val resolveStream: suspend (PrefetchCandidate) -> ResolvedPrefetchStream?,
    private val warmDash: suspend (PrefetchCandidate, ResolvedPrefetchStream) -> Long,
    private val warmHead: suspend (
        candidate: PrefetchCandidate,
        stream: ResolvedPrefetchStream,
        untilMs: Long,
        keepGoing: () -> Boolean,
    ) -> Long,
    private val cacheBody: suspend (
        candidate: PrefetchCandidate,
        maxBytes: Long,
        keepGoing: () -> Boolean,
    ) -> Long,
    private val onNetworkLoad: () -> Unit = {},
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val delayFn: suspend (Long) -> Unit = { ms -> delay(ms) },
) {
    private val lock = Any()
    private var job: Job? = null
    private var activeKeys: List<String> = emptyList()
    private var lastScheduleMs: Long = 0L
    private var rapidSkipStreak: Int = 0

    /**
     * Schedules lookahead prefetching for [candidates] (ordered from immediate next onward).
     * Re-scheduling with an identical active target list leaves the running job undisturbed;
     * any change cancels the previous job immediately.
     */
    fun schedule(candidates: List<PrefetchCandidate>, forceRestart: Boolean = false) {
        val effectiveDepth = effectiveDepth(policyProvider())
        if (effectiveDepth <= 0) {
            cancel()
            return
        }

        val unique = deduplicateCandidates(candidates, effectiveDepth)
        if (unique.isEmpty()) {
            cancel()
            return
        }

        val targetKeys = unique.map { it.trackId }
        synchronized(lock) {
            if (!forceRestart && job?.isActive == true && activeKeys == targetKeys) {
                return
            }
            job?.cancel()
            val startDelayMs = computeStartDelayLocked()
            activeKeys = targetKeys
            val launched = scope.launch {
                val currentJob = coroutineContext[Job]
                try {
                    runPlan(unique, startDelayMs)
                } finally {
                    synchronized(lock) {
                        if (job === currentJob && activeKeys == targetKeys) {
                            activeKeys = emptyList()
                            job = null
                        }
                    }
                }
            }
            job = launched
        }
    }

    /** Cancels any in-flight prefetch and clears the active target snapshot. */
    fun cancel() {
        synchronized(lock) {
            job?.cancel()
            job = null
            activeKeys = emptyList()
        }
    }

    /** Cancels in-flight work and resets the rapid-skip detector (e.g. on stop or source change). */
    fun reset() {
        synchronized(lock) {
            job?.cancel()
            job = null
            activeKeys = emptyList()
            lastScheduleMs = 0L
            rapidSkipStreak = 0
        }
    }

    private fun deduplicateCandidates(candidates: List<PrefetchCandidate>, limit: Int): List<PrefetchCandidate> {
        val unique = ArrayList<PrefetchCandidate>(limit)
        val seen = HashSet<String>(limit * 2)
        for (c in candidates) {
            if (c.trackId.isBlank() || !seen.add(c.trackId)) continue
            unique.add(c)
            if (unique.size >= limit) break
        }
        return unique
    }

    private fun computeStartDelayLocked(): Long {
        val now = clockMs()
        val rapid = lastScheduleMs != 0L && (now - lastScheduleMs) < RAPID_SKIP_WINDOW_MS
        rapidSkipStreak = if (rapid) (rapidSkipStreak + 1).coerceAtMost(MAX_RAPID_STREAK) else 0
        lastScheduleMs = now
        return if (rapidSkipStreak > 0) RAPID_SKIP_DELAY_MS else STEADY_DELAY_MS
    }

    private suspend fun runPlan(candidates: List<PrefetchCandidate>, startDelayMs: Long) {
        val activeJob = coroutineContext[Job]
        val stillRunning: () -> Boolean = { activeJob?.isActive != false }
        if (startDelayMs > 0L) delayFn(startDelayMs)
        val initialDepth = effectiveDepth(policyProvider())
        if (initialDepth <= 0) return

        val limit = minOf(candidates.size, initialDepth)
        for (idx in 0 until limit) {
            if (!prefetchCandidate(idx, candidates[idx], stillRunning)) return
        }
    }

    /** Returns false when the plan should terminate early (policy/depth no longer permits [idx]). */
    private suspend fun prefetchCandidate(
        idx: Int,
        candidate: PrefetchCandidate,
        stillRunning: () -> Boolean,
    ): Boolean {
        val policy = policyProvider()
        if (idx >= effectiveDepth(policy)) return false
        if (!policy.sourcesAvailable(candidate.trackId)) return true

        onNetworkLoad()
        val stream = try {
            resolveStream(candidate)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return true

        if (!stream.allowedByPolicy || stream.keepMs < MIN_USEFUL_KEEP_MS) return true
        if (expiresBeforePlayback(idx, candidate, stream)) return true

        val postResolve = policyProvider()
        if (effectiveDepth(postResolve) <= idx) return false

        warmStreamHead(idx, candidate, stream, postResolve.metered, stillRunning)
        if (idx == 0) {
            cacheImmediateBody(candidate, stillRunning)
        }
        return true
    }

    private fun expiresBeforePlayback(
        idx: Int,
        candidate: PrefetchCandidate,
        stream: ResolvedPrefetchStream,
    ): Boolean = idx > 0 &&
        stream.expiresInMs != null &&
        stream.expiresInMs > 0L &&
        candidate.estimatedWaitMs > 0L &&
        stream.expiresInMs <= candidate.estimatedWaitMs + EXPIRY_MARGIN_MS

    private suspend fun warmStreamHead(
        idx: Int,
        candidate: PrefetchCandidate,
        stream: ResolvedPrefetchStream,
        metered: Boolean,
        stillRunning: () -> Boolean,
    ) {
        if (!budget.canSpend(HEAD_ESTIMATE_BYTES, metered)) return
        val warmedBytes = try {
            if (stream.manifest != null) {
                warmDash(candidate, stream)
            } else if (!stream.hasTransform && stream.url.isNotBlank()) {
                val untilMs = clockMs() + stream.keepMs
                warmHead(candidate, stream, untilMs) {
                    stillRunning() && canContinueAt(idx)
                }
            } else {
                0L
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            0L
        }
        if (warmedBytes > 0L) budget.record(warmedBytes, metered)
    }

    private suspend fun cacheImmediateBody(
        candidate: PrefetchCandidate,
        stillRunning: () -> Boolean,
    ) {
        val bodyPolicy = policyProvider()
        if (!canCacheBody(bodyPolicy)) return
        val bodyMetered = bodyPolicy.metered
        val remainingBudget = budget.remaining(bodyMetered)
        val cap = if (bodyMetered) {
            minOf(METERED_BODY_CAP_BYTES, bodyPolicy.bodyCacheCapBytes, remainingBudget)
        } else {
            minOf(bodyPolicy.bodyCacheCapBytes, remainingBudget)
        }
        if (cap < MIN_BODY_CACHE_BYTES) return
        val cachedBytes = try {
            cacheBody(candidate, cap) {
                stillRunning() && canCacheBody(policyProvider())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            0L
        }
        if (cachedBytes > 0L) budget.record(cachedBytes, bodyMetered)
    }

    private fun canContinueAt(index: Int): Boolean = effectiveDepth(policyProvider()) > index

    private fun canCacheBody(policy: PrefetchPolicy): Boolean {
        if (!policy.permitsRun() || policy.energySaver) return false
        return thermalGuard.level() == ThermalGuard.Level.FULL
    }

    private fun effectiveDepth(policy: PrefetchPolicy): Int {
        if (!policy.permitsRun()) return 0
        val thermal = thermalGuard.level()
        if (thermal == ThermalGuard.Level.PAUSED) return 0
        val requested = PrefetchMode.clampDepth(policy.depth)
        return when {
            thermal == ThermalGuard.Level.REDUCED -> 1
            policy.energySaver -> 1
            else -> requested
        }
    }

    companion object {
        const val STEADY_DELAY_MS = 3_500L
        const val RAPID_SKIP_WINDOW_MS = 2_500L
        const val RAPID_SKIP_DELAY_MS = 6_000L
        const val MIN_USEFUL_KEEP_MS = 15_000L
        const val EXPIRY_MARGIN_MS = 15_000L
        const val HEAD_ESTIMATE_BYTES = 512L * 1024L
        const val MIN_BODY_CACHE_BYTES = 512L * 1024L
        const val METERED_BODY_CAP_BYTES = 4L * 1024L * 1024L
        private const val MAX_RAPID_STREAK = 8

        /**
         * Collects up to [depth] upcoming extension tracks from [queue] after [currentIndex],
         * honoring repeat modes, skipping hidden tracks and non-extension local/downloaded items,
         * and accumulating [PrefetchCandidate.estimatedWaitMs].
         */
        fun <T> selectUpcoming(
            queue: List<T>,
            currentIndex: Int,
            depth: Int,
            repeatMode: Int,
            remainingCurrentMs: Long,
            isHidden: (T) -> Boolean,
            toCandidate: (track: T, waitMs: Long) -> PrefetchCandidate?,
            durationMs: (T) -> Long,
        ): List<PrefetchCandidate> {
            val wanted = depth.coerceIn(0, PrefetchMode.MAX_DEPTH)
            if (wanted == 0 || queue.isEmpty() || currentIndex !in queue.indices) return emptyList()
            if (repeatMode == LocalRepeat.ONE) return emptyList()

            val wrap = repeatMode == LocalRepeat.ALL && queue.size > 1
            val maxSteps = queue.size - 1
            val out = ArrayList<PrefetchCandidate>(wanted)
            val seen = HashSet<String>(wanted * 2)
            var waitMs = remainingCurrentMs.coerceAtLeast(0L)
            var idx = currentIndex

            for (step in 1..maxSteps) {
                val nextIdx = idx + 1
                idx = when {
                    nextIdx < queue.size -> nextIdx
                    wrap -> 0
                    else -> break
                }
                if (idx == currentIndex) break
                val item = queue[idx]
                if (isHidden(item)) continue
                val candidate = toCandidate(item, waitMs)
                if (candidate != null && candidate.trackId.isNotBlank() && seen.add(candidate.trackId)) {
                    out.add(candidate)
                    if (out.size >= wanted) break
                }
                waitMs += durationMs(item).coerceAtLeast(0L)
            }
            return out
        }
    }
}
