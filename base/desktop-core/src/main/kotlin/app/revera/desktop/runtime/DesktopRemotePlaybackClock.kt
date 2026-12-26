/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.PlayerState
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Drives live playback progress ticks while controlling Spotify Web Player over CDP.
 *
 * Spotify Web Player only pushes [PlayerState] on discrete transitions (track change, pause,
 * resume, seek). Between transitions, [PlayerState.positionAt] computes the exact live position.
 * This clock ticks position updates, protects in-flight user seeks from snapping backward,
 * refreshes stuck buffering states, and resyncs periodically against the browser player.
 */
internal class DesktopRemotePlaybackClock(
    private val tickIntervalMs: Long = DEFAULT_TICK_INTERVAL_MS,
    private val osSyncIntervalMs: Long = DEFAULT_OS_SYNC_INTERVAL_MS,
    private val resyncIntervalMs: Long = DEFAULT_RESYNC_INTERVAL_MS,
    private val bufferingInitialDelayMs: Long = DEFAULT_BUFFERING_INITIAL_DELAY_MS,
    private val bufferingRetryIntervalMs: Long = DEFAULT_BUFFERING_RETRY_INTERVAL_MS,
    private val seekHoldMs: Long = DEFAULT_SEEK_HOLD_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val hiddenTickIntervalMs: Long = DEFAULT_HIDDEN_TICK_INTERVAL_MS,
    private val hiddenOsSyncIntervalMs: Long = DEFAULT_HIDDEN_OS_SYNC_INTERVAL_MS,
) {
    private val seekHoldUntilMs = AtomicLong(0L)
    private val seekTargetMs = AtomicLong(-1L)

    fun onLocalSeek(targetMs: Long) {
        seekTargetMs.set(targetMs.coerceAtLeast(0L))
        seekHoldUntilMs.set(clockMs() + seekHoldMs)
    }

    fun onRemoteState(remote: PlayerState) {
        val target = seekTargetMs.get()
        if (target < 0L) return
        val reported = remote.positionAt(clockMs())
        if (abs(reported - target) <= SEEK_LANDED_TOLERANCE_MS || clockMs() >= seekHoldUntilMs.get()) {
            clearSeekHold()
        }
    }

    fun clearSeekHold() {
        seekTargetMs.set(-1L)
        seekHoldUntilMs.set(0L)
    }

    fun isHoldingSeek(): Boolean = clockMs() < seekHoldUntilMs.get()

    suspend fun runForState(
        remote: PlayerState,
        stalled: Boolean,
        isStillRemote: () -> Boolean,
        onTick: suspend (positionMs: Long, syncOs: Boolean) -> Unit,
        onRefreshState: suspend () -> Unit,
        isWindowVisible: () -> Boolean = { true },
        speedProvider: () -> Float = { 1.0f },
    ) {
        val item = remote.item ?: return
        if (remote.isPaused || stalled) return

        if (remote.isBuffering) {
            delay(bufferingInitialDelayMs)
            var attempts = 0
            while (isStillRemote() && attempts < MAX_BUFFERING_REFRESH_ATTEMPTS) {
                onRefreshState()
                attempts++
                delay(bufferingRetryIntervalMs)
            }
            return
        }

        val durationMs = item.durationMs
        var lastOsSyncMs = clockMs()
        var lastResyncMs = lastOsSyncMs
        var lastTickWallMs = lastOsSyncMs
        var lastPublishedPos = remote.positionAt(lastOsSyncMs)
        var lastSyncedOsPos = lastPublishedPos

        while (isStillRemote()) {
            val visibleBeforeSleep = isWindowVisible()
            val sleepMs = if (visibleBeforeSleep) tickIntervalMs else maxOf(tickIntervalMs, hiddenTickIntervalMs)
            delay(sleepMs)
            if (!isStillRemote() || remote.isPaused || stalled) break
            val now = clockMs()
            val visibleNow = isWindowVisible()
            val customSpeed = speedProvider().takeIf { it.isFinite() && it in 0.5f..2.0f } ?: 1.0f
            val livePos = if (abs(customSpeed - 1.0f) > 0.005f) {
                val delta = ((now - lastTickWallMs).coerceAtLeast(0L) * customSpeed.toDouble()).toLong()
                val nextPos = lastPublishedPos + delta
                if (durationMs > 0L) nextPos.coerceIn(0L, durationMs) else nextPos.coerceAtLeast(0L)
            } else {
                remote.positionAt(now)
            }
            lastTickWallMs = now
            if (!isHoldingSeek() && livePos != lastPublishedPos) {
                val effectiveOsSyncMs = if (visibleNow) {
                    osSyncIntervalMs
                } else {
                    maxOf(osSyncIntervalMs, hiddenOsSyncIntervalMs)
                }
                val syncOs = livePos != lastSyncedOsPos && (now - lastOsSyncMs) >= effectiveOsSyncMs
                lastPublishedPos = livePos
                onTick(livePos, syncOs)
                if (syncOs) {
                    lastOsSyncMs = now
                    lastSyncedOsPos = livePos
                }
            }

            val rate = if (abs(customSpeed - 1.0f) > 0.005f) customSpeed.toDouble()
            else remote.speed.takeIf { it.isFinite() && it >= 0.0 } ?: 1.0
            val unboundedPos = remote.positionMs + ((now - remote.timestampMs).coerceAtLeast(0L) * rate).toLong()
            val overdue = durationMs > 0L && unboundedPos > durationMs + OVERDUE_GRACE_MS
            val duePeriodicResync = (now - lastResyncMs) >= resyncIntervalMs
            if (duePeriodicResync || (overdue && (now - lastResyncMs) >= OVERDUE_RESYNC_MIN_GAP_MS)) {
                lastResyncMs = now
                onRefreshState()
            }
        }
    }

    companion object {
        const val DEFAULT_TICK_INTERVAL_MS: Long = 200L
        const val DEFAULT_HIDDEN_TICK_INTERVAL_MS: Long = 1_000L
        const val DEFAULT_OS_SYNC_INTERVAL_MS: Long = 5_000L
        const val DEFAULT_HIDDEN_OS_SYNC_INTERVAL_MS: Long = 15_000L
        const val DEFAULT_RESYNC_INTERVAL_MS: Long = 15_000L
        const val DEFAULT_BUFFERING_INITIAL_DELAY_MS: Long = 500L
        const val DEFAULT_BUFFERING_RETRY_INTERVAL_MS: Long = 1_000L
        const val DEFAULT_SEEK_HOLD_MS: Long = 1_200L
        private const val SEEK_LANDED_TOLERANCE_MS: Long = 2_500L
        private const val OVERDUE_GRACE_MS: Long = 1_500L
        private const val OVERDUE_RESYNC_MIN_GAP_MS: Long = 2_000L
        private const val MAX_BUFFERING_REFRESH_ATTEMPTS: Int = 20
    }
}
