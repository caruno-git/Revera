/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val sendVolume: suspend (Double) -> Unit,
) {
    private val dispatchLock = Any()
    private val pendingTarget = AtomicReference<Double?>(null)
    private val lastLocalWriteMs = AtomicLong(0L)
    private var dispatchJob: Job? = null

    fun markLocalWrite() {
        lastLocalWriteMs.set(clockMs())
    }

    fun enqueueOutbound(level: Double) {
        lastLocalWriteMs.set(clockMs())
        pendingTarget.set(level.coerceIn(0.0, 1.0))
        synchronized(dispatchLock) {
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

        val remoteMuted = remoteLevel <= MUTE_THRESHOLD
        return when {
            currentMuted && remoteMuted -> null
            currentMuted && !remoteMuted -> {
                if (remoteLevel > UNMUTE_THRESHOLD) remoteLevel to false else null
            }
            !currentMuted && remoteMuted -> {
                val remembered = if (currentVolume > UNMUTE_THRESHOLD) currentVolume else 0f
                remembered to true
            }
            else -> {
                if (abs(currentVolume - remoteLevel) > epsilon) remoteLevel to false else null
            }
        }
    }

    fun close() {
        pendingTarget.set(null)
        synchronized(dispatchLock) {
            dispatchJob?.cancel()
            dispatchJob = null
        }
    }

    private suspend fun drainOutbound() {
        val selfJob = currentCoroutineContext()[Job]
        try {
            while (true) {
                val next = synchronized(dispatchLock) {
                    val target = pendingTarget.getAndSet(null)
                    if (target == null) {
                        if (dispatchJob === selfJob) dispatchJob = null
                        return
                    }
                    target
                }
                sendVolume(next)
                if (throttleMs > 0L) delay(throttleMs)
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
        const val DEFAULT_POLL_INTERVAL_MS: Long = 2_500L
        const val DEFAULT_POLL_GRACE_MS: Long = 1_000L
        const val DEFAULT_EPSILON: Float = 0.015f
        private const val MUTE_THRESHOLD: Float = 0.001f
        private const val UNMUTE_THRESHOLD: Float = 0.01f
    }
}
