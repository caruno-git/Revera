/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.revera.desktop.contracts.DesktopLicenceGuardSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LicenceBackoffDecision(
    val delayMs: Long,
    val stormActive: Boolean,
    val failureCount: Int,
    val reason: String,
)

/**
 * Tracks Widevine and playback licence 429/5xx failures to prevent retry storms by backing off
 * mirror and playback attempts exponentially without altering DRM or licence verification.
 */
class DesktopLicenceStormGuard(
    private val clock: () -> Long = System::currentTimeMillis,
    private val stormWindowMs: Long = STORM_WINDOW_MS,
    private val quietResetMs: Long = QUIET_RESET_MS,
    private val stormThreshold: Int = STORM_THRESHOLD,
) {
    private val lock = Any()
    private var failureCount = 0
    private var lastFailureAtMs = Long.MIN_VALUE
    private var lastRefusalAtMs = Long.MIN_VALUE
    private var holdUntilMs = 0L
    private var stormActive = false
    private var lastFailureReason: String? = null

    private val _snapshot = MutableStateFlow(DesktopLicenceGuardSnapshot())
    val snapshotFlow: StateFlow<DesktopLicenceGuardSnapshot> = _snapshot.asStateFlow()

    fun recordHttpStatus(
        httpStatus: Int,
        detail: String? = null,
        nowMs: Long = clock(),
    ): LicenceBackoffDecision? {
        if (httpStatus !in 400..599) return null
        if (!isRetryableLicenceStatus(httpStatus)) {
            synchronized(lock) {
                pruneIfQuietLocked(nowMs)
                lastRefusalAtMs = nowMs
                lastFailureReason = detail?.takeIf { it.isNotBlank() } ?: defaultReason(httpStatus)
                _snapshot.value = buildSnapshotLocked(nowMs)
            }
            return null
        }
        val reason = detail?.takeIf { it.isNotBlank() } ?: defaultReason(httpStatus)
        return recordFailure(reason = reason, nowMs = nowMs)
    }

    fun recordFailure(
        reason: String,
        nowMs: Long = clock(),
    ): LicenceBackoffDecision {
        val cleanReason = reason.trim().ifEmpty { "Licence request failed" }
        return synchronized(lock) {
            pruneIfQuietLocked(nowMs)
            val withinStormWindow = lastFailureAtMs != Long.MIN_VALUE && (nowMs - lastFailureAtMs) <= stormWindowMs
            failureCount = if (failureCount == 0 || withinStormWindow || stormActive) failureCount + 1 else 1
            lastFailureAtMs = nowMs
            lastRefusalAtMs = nowMs
            lastFailureReason = cleanReason
            stormActive = failureCount >= stormThreshold
            val stepIndex = (failureCount - 1).coerceIn(0, BACKOFF_LADDER_MS.lastIndex)
            val delayMs = BACKOFF_LADDER_MS[stepIndex]
            holdUntilMs = nowMs + delayMs
            _snapshot.value = buildSnapshotLocked(nowMs)
            LicenceBackoffDecision(
                delayMs = delayMs,
                stormActive = stormActive,
                failureCount = failureCount,
                reason = cleanReason,
            )
        }
    }

    fun holdRemainingMs(nowMs: Long = clock()): Long = synchronized(lock) {
        pruneIfQuietLocked(nowMs)
        if (nowMs < holdUntilMs) holdUntilMs - nowMs else 0L
    }

    fun stormHoldRemainingMs(nowMs: Long = clock()): Long = synchronized(lock) {
        pruneIfQuietLocked(nowMs)
        if (stormActive && nowMs < holdUntilMs) holdUntilMs - nowMs else 0L
    }

    fun isStormActive(nowMs: Long = clock()): Boolean = synchronized(lock) {
        pruneIfQuietLocked(nowMs)
        stormActive
    }

    fun isLicenceLimited(nowMs: Long = clock()): Boolean = holdRemainingMs(nowMs) > 0L

    fun licenceRefusedWithin(windowMs: Long, nowMs: Long = clock()): Boolean = synchronized(lock) {
        if (lastRefusalAtMs == Long.MIN_VALUE || windowMs < 0L) return@synchronized false
        val elapsed = nowMs - lastRefusalAtMs
        elapsed in 0L..windowMs
    }

    fun onHealthyPlayback(
        nowMs: Long = clock(),
        stableMs: Long = DEFAULT_HEALTHY_STABLE_MS,
    ) {
        synchronized(lock) {
            pruneIfQuietLocked(nowMs)
            if (failureCount == 0 && !stormActive) return
            val elapsedSinceFailure = if (lastFailureAtMs == Long.MIN_VALUE) Long.MAX_VALUE else nowMs - lastFailureAtMs
            val elapsedSinceRefusal = if (lastRefusalAtMs == Long.MIN_VALUE) Long.MAX_VALUE else nowMs - lastRefusalAtMs
            if (nowMs >= holdUntilMs && elapsedSinceFailure >= stableMs && elapsedSinceRefusal >= stableMs) {
                resetLocked()
            }
        }
    }

    fun snapshot(nowMs: Long = clock()): DesktopLicenceGuardSnapshot = synchronized(lock) {
        pruneIfQuietLocked(nowMs)
        val current = buildSnapshotLocked(nowMs)
        _snapshot.value = current
        current
    }

    fun reset() {
        synchronized(lock) {
            resetLocked()
        }
    }

    private fun pruneIfQuietLocked(nowMs: Long) {
        if (lastFailureAtMs != Long.MIN_VALUE && nowMs - lastFailureAtMs >= quietResetMs) {
            resetLocked()
        }
    }

    private fun resetLocked() {
        failureCount = 0
        lastFailureAtMs = Long.MIN_VALUE
        lastRefusalAtMs = Long.MIN_VALUE
        holdUntilMs = 0L
        stormActive = false
        lastFailureReason = null
        _snapshot.value = DesktopLicenceGuardSnapshot()
    }

    private fun buildSnapshotLocked(nowMs: Long): DesktopLicenceGuardSnapshot {
        val remaining = if (nowMs < holdUntilMs) holdUntilMs - nowMs else 0L
        return DesktopLicenceGuardSnapshot(
            stormActive = stormActive,
            holdRemainingMs = remaining,
            failureCount = failureCount,
            lastFailureReason = lastFailureReason,
        )
    }

    companion object {
        val BACKOFF_LADDER_MS = longArrayOf(15_000L, 30_000L, 60_000L, 120_000L)
        const val STORM_WINDOW_MS = 90_000L
        const val STORM_THRESHOLD = 2
        const val QUIET_RESET_MS = 5 * 60_000L
        const val DEFAULT_HEALTHY_STABLE_MS = 15_000L

        fun isRetryableLicenceStatus(httpStatus: Int): Boolean =
            httpStatus == 429 || httpStatus in 500..599

        private fun defaultReason(httpStatus: Int): String = when (httpStatus) {
            429 -> "HTTP 429 licence rate limited"
            in 500..599 -> "HTTP $httpStatus licence server error"
            else -> "HTTP $httpStatus licence refused"
        }
    }
}
