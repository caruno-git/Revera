/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Player
import app.myspoti.api.PlayerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * Keeps desktop volume slider and Spotify Web Player volume synchronized in both directions:
 * - Outbound: leading + throttled + trailing dispatch so dragging updates live without flooding
 *   and the final released value is guaranteed to be sent.
 * - Inbound: reads actual Spotify Web Player volume on connect and during playback while ignoring
 *   stale reads during the local-write grace window.
 */
internal class DesktopRemoteVolumeSync(
    private val scope: CoroutineScope,
    private val throttleMs: Long = DEFAULT_THROTTLE_MS,
    private val pollGraceMs: Long = DEFAULT_POLL_GRACE_MS,
    private val epsilon: Float = DEFAULT_EPSILON,
    private val errorBackoffMs: Long = DEFAULT_ERROR_BACKOFF_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val sendVolume: suspend (Double) -> Unit,
) {
    private val dispatchLock = Any()
    private val outboundMutex = Mutex()
    private val pendingTarget = AtomicReference<Double?>(null)
    private val lastDispatchedTarget = AtomicReference<Double?>(null)
    private val lastLocalWriteMs = AtomicLong(0L)
    private val initialInboundSynced = AtomicBoolean(false)
    private var dispatchJob: Job? = null

    fun markLocalWrite() {
        lastLocalWriteMs.set(clockMs())
    }

    fun recordDispatched(level: Double) {
        if (!level.isFinite()) return
        val clamped = level.coerceIn(0.0, 1.0)
        lastLocalWriteMs.set(clockMs())
        lastDispatchedTarget.set(clamped)
        initialInboundSynced.set(true)
    }

    fun nextPollIntervalMs(remoteState: PlayerState?): Long = when {
        remoteState?.item == null -> IDLE_POLL_INTERVAL_MS
        remoteState.isPaused -> PAUSED_POLL_INTERVAL_MS
        else -> ACTIVE_POLL_INTERVAL_MS
    }

    fun shouldPollInbound(remoteState: PlayerState?): Boolean {
        if (remoteState?.item != null) return true
        return !initialInboundSynced.get()
    }

    fun resetInboundSession() {
        initialInboundSynced.set(false)
        lastDispatchedTarget.set(null)
    }

    fun enqueueOutbound(level: Double) {
        if (!level.isFinite()) return
        val clamped = level.coerceIn(0.0, 1.0)
        lastLocalWriteMs.set(clockMs())
        synchronized(dispatchLock) {
            pendingTarget.set(clamped)
            if (dispatchJob?.isActive == true) return
            dispatchJob = scope.launch { drainOutbound() }
        }
    }

    suspend fun pollInbound(
        player: Player,
        currentVolume: Float,
        currentMuted: Boolean,
    ): Pair<Float, Boolean>? {
        if (withinLocalWriteGrace()) return null
        val remoteLevel = try {
            player.volume().toFloat().coerceIn(0f, 1f)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        if (withinLocalWriteGrace()) return null
        initialInboundSynced.set(true)

        val remoteMuted = remoteLevel <= MUTE_THRESHOLD
        val update = when {
            currentMuted && remoteMuted -> null
            currentMuted && !remoteMuted -> {
                if (remoteLevel > UNMUTE_THRESHOLD) remoteLevel to false else null
            }
            !currentMuted && remoteMuted -> {
                if (currentVolume > MUTE_THRESHOLD) {
                    val remembered = if (currentVolume > UNMUTE_THRESHOLD) currentVolume else 0f
                    remembered to true
                } else {
                    null
                }
            }
            else -> {
                if (abs(currentVolume - remoteLevel) > epsilon) remoteLevel to false else null
            }
        }
        if (update != null) {
            lastDispatchedTarget.set(null)
        }
        return update
    }

    fun close() {
        pendingTarget.set(null)
        lastDispatchedTarget.set(null)
        initialInboundSynced.set(false)
        synchronized(dispatchLock) {
            dispatchJob?.cancel()
            dispatchJob = null
        }
    }

    private suspend fun drainOutbound() {
        val selfJob = currentCoroutineContext()[Job]
        try {
            outboundMutex.withLock {
                var consecutiveFailures = 0
                while (true) {
                    val next = synchronized(dispatchLock) {
                        val target = pendingTarget.getAndSet(null)
                        if (target == null) {
                            if (dispatchJob === selfJob) dispatchJob = null
                            return
                        }
                        target
                    }
                    val previous = lastDispatchedTarget.get()
                    if (previous != null && abs(previous - next) <= OUTBOUND_DEDUP_EPSILON) {
                        continue
                    }
                    val startedAtMs = clockMs()
                    val failed = try {
                        sendVolume(next)
                        false
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        true
                    }
                    val elapsedMs = (clockMs() - startedAtMs).coerceAtLeast(0L)
                    if (failed) {
                        lastDispatchedTarget.set(null)
                        consecutiveFailures++
                        if (errorBackoffMs > 0L) delay(errorBackoffMs)
                        if (consecutiveFailures <= MAX_CONSECUTIVE_RETRIES) {
                            synchronized(dispatchLock) {
                                if (pendingTarget.get() == null) {
                                    pendingTarget.set(next)
                                }
                            }
                        }
                    } else {
                        consecutiveFailures = 0
                        lastDispatchedTarget.set(next)
                        val waitMs = if (elapsedMs >= SLOW_DISPATCH_THRESHOLD_MS) {
                            maxOf(throttleMs, errorBackoffMs)
                        } else {
                            throttleMs
                        }
                        if (waitMs > 0L) delay(waitMs)
                    }
                }
            }
        } finally {
            synchronized(dispatchLock) {
                if (dispatchJob === selfJob) dispatchJob = null
            }
        }
    }

    private fun withinLocalWriteGrace(): Boolean {
        val last = lastLocalWriteMs.get()
        return last > 0L && (clockMs() - last) < pollGraceMs
    }

    companion object {
        const val DEFAULT_THROTTLE_MS: Long = 60L
        const val ACTIVE_POLL_INTERVAL_MS: Long = 5_000L
        const val PAUSED_POLL_INTERVAL_MS: Long = 25_000L
        const val IDLE_POLL_INTERVAL_MS: Long = 30_000L
        const val DEFAULT_POLL_INTERVAL_MS: Long = ACTIVE_POLL_INTERVAL_MS
        const val DEFAULT_POLL_GRACE_MS: Long = 1_000L
        const val DEFAULT_ERROR_BACKOFF_MS: Long = 1_000L
        const val DEFAULT_EPSILON: Float = 0.015f
        private const val SLOW_DISPATCH_THRESHOLD_MS: Long = 2_000L
        private const val OUTBOUND_DEDUP_EPSILON: Double = 0.0001
        private const val MAX_CONSECUTIVE_RETRIES: Int = 2
        private const val MUTE_THRESHOLD: Float = 0.001f
        private const val UNMUTE_THRESHOLD: Float = 0.01f
    }
}
