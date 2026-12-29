package com.music.spotui.playcount

import kotlin.math.min

/**
 * Threshold and deduplication rules for counting a valid play / scrobble.
 *
 * Follows standard rules:
 * - Track must be >= [minTrackDurationMs] (default 30s).
 * - Count once continuous/accumulated active listening reaches min(half duration, [maxThresholdMs])
 *   and at least [minListenMs] (default 30s).
 * - Seeks do not inflate listened time.
 */
class PlayCountRules(
    private val minTrackDurationMs: Long = 30_000L,
    private val minListenMs: Long = 30_000L,
    private val maxThresholdMs: Long = 240_000L,
    private val dedupeWindowMs: Long = 60_000L,
) {
    private var lastCountedTrackId: String? = null
    private var lastCountedAtMs: Long = 0L

    fun requiredListenMs(durationMs: Long): Long {
        if (durationMs < minTrackDurationMs) return Long.MAX_VALUE
        val half = durationMs / 2L
        return min(half, maxThresholdMs).coerceAtLeast(minListenMs)
    }

    fun shouldCount(
        trackId: String,
        durationMs: Long,
        activeListenMs: Long,
        alreadyCountedThisSession: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (trackId.isBlank() || alreadyCountedThisSession) return false
        if (durationMs < minTrackDurationMs) return false
        if (activeListenMs < requiredListenMs(durationMs)) return false
        if (trackId == lastCountedTrackId && (nowMs - lastCountedAtMs) in 0L until dedupeWindowMs) {
            return false
        }
        return true
    }

    fun markCounted(trackId: String, nowMs: Long = System.currentTimeMillis()) {
        lastCountedTrackId = trackId
        lastCountedAtMs = nowMs
    }

    fun resetDedupe() {
        lastCountedTrackId = null
        lastCountedAtMs = 0L
    }
}
