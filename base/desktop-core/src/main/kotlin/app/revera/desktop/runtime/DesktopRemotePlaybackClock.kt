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
    private val seekIssuedAtMs = AtomicLong(-1L)
    private val seekOriginMs = AtomicLong(-1L)

    fun onLocalSeek(targetMs: Long, fromMs: Long = -1L) {
        val now = clockMs()
        seekTargetMs.set(targetMs.coerceAtLeast(0L))
        seekOriginMs.set(fromMs)
        seekIssuedAtMs.set(now)
        seekHoldUntilMs.set(now + seekHoldMs)
    }

    fun onRemoteState(remote: PlayerState) {
        val target = seekTargetMs.get()
        if (target < 0L) return
        val now = clockMs()
        if (now >= seekHoldUntilMs.get()) {
            clearSeekHold()
            return
        }
        val issuedAt = seekIssuedAtMs.get()
        if (remote.timestampMs > 0L && issuedAt >= 0L && remote.timestampMs < issuedAt) return
        val reported = remote.positionAt(now)
        val elapsedSinceSeek = (now - issuedAt).coerceAtLeast(0L)
        val expectedTarget = if (remote.isPaused || remote.isBuffering) {
            target
        } else {
            val rate = remote.speed.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
            val projected = target + (elapsedSinceSeek * rate).toLong()
            val dur = remote.item?.durationMs ?: 0L
            if (dur > 0L) projected.coerceIn(0L, dur) else projected.coerceAtLeast(0L)
        }
        val origin = seekOriginMs.get()
        val tolerance = if (origin >= 0L) {
            val delta = abs(target - origin)
            if (delta <= SEEK_LANDED_TOLERANCE_MS) {
                (delta / 2L).coerceIn(MIN_SHORT_SEEK_TOLERANCE_MS, SEEK_LANDED_TOLERANCE_MS)
            } else {
                SEEK_LANDED_TOLERANCE_MS
            }
        } else {
            SEEK_LANDED_TOLERANCE_MS
        }
        if (abs(reported - target) <= tolerance || abs(reported - expectedTarget) <= tolerance) {
            clearSeekHold()
        }
    }

    fun clearSeekHold() {
        seekTargetMs.set(-1L)
        seekOriginMs.set(-1L)
        seekIssuedAtMs.set(-1L)
        seekHoldUntilMs.set(0L)
    }

    fun isHoldingSeek(): Boolean = seekTargetMs.get() >= 0L && clockMs() < seekHoldUntilMs.get()

    fun heldTargetMs(): Long? {
        val target = seekTargetMs.get()
        return if (target >= 0L && clockMs() < seekHoldUntilMs.get()) target else null
    }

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
        var lastSeekRefreshAtMs = -1L

        while (isStillRemote()) {
            val visibleBeforeSleep = isWindowVisible()
            val sleepMs = if (visibleBeforeSleep) tickIntervalMs else maxOf(tickIntervalMs, hiddenTickIntervalMs)
            delay(sleepMs)
            if (!isStillRemote() || remote.isPaused || stalled) break
            val now = clockMs()
            val visibleNow = isWindowVisible()
            val curSeekIssuedAt = seekIssuedAtMs.get()
            if (isHoldingSeek()) {
                lastTickWallMs = now
                if (curSeekIssuedAt >= 0L &&
                    lastSeekRefreshAtMs != curSeekIssuedAt &&
                    (now - curSeekIssuedAt) >= SEEK_REFRESH_DELAY_MS
                ) {
                    lastSeekRefreshAtMs = curSeekIssuedAt
                    lastResyncMs = now
                    onRefreshState()
                }
                continue
            }
            if (curSeekIssuedAt >= 0L && curSeekIssuedAt > remote.timestampMs) {
                // Seek hold expired while still on a pre-seek snapshot; pull fresh state instead of snapping backward.
                lastTickWallMs = now
                if ((now - lastResyncMs) >= SEEK_EXPIRED_RESYNC_GAP_MS) {
                    lastResyncMs = now
                    onRefreshState()
                }
                if (now >= seekHoldUntilMs.get() + SEEK_EXPIRED_FALLBACK_GRACE_MS) {
                    clearSeekHold()
                    lastPublishedPos = remote.positionAt(now)
                }
                continue
            }
            val customSpeed = speedProvider().takeIf { it.isFinite() && it in 0.5f..2.0f } ?: 1.0f
            val livePos = if (abs(customSpeed - 1.0f) > 0.005f) {
                val delta = ((now - lastTickWallMs).coerceAtLeast(0L) * customSpeed.toDouble()).toLong()
                val nextPos = lastPublishedPos + delta
                if (durationMs > 0L) nextPos.coerceIn(0L, durationMs) else nextPos.coerceAtLeast(0L)
            } else {
                remote.positionAt(now)
            }
            lastTickWallMs = now
            if (livePos != lastPublishedPos) {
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
        const val DEFAULT_SEEK_HOLD_MS: Long = 2_500L
        private const val SEEK_LANDED_TOLERANCE_MS: Long = 2_500L
        private const val MIN_SHORT_SEEK_TOLERANCE_MS: Long = 150L
        private const val SEEK_REFRESH_DELAY_MS: Long = 450L
        private const val SEEK_EXPIRED_RESYNC_GAP_MS: Long = 1_000L
        private const val SEEK_EXPIRED_FALLBACK_GRACE_MS: Long = 1_500L
        private const val OVERDUE_GRACE_MS: Long = 1_500L
        private const val OVERDUE_RESYNC_MIN_GAP_MS: Long = 2_000L
        private const val MAX_BUFFERING_REFRESH_ATTEMPTS: Int = 20
    }
}
