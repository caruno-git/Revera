/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Player
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPlaybackState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/**
 * Serializes and coalesces outbound remote seek requests (latest-wins).
 * Prevents concurrent rapid seeks from overlapping over CDP while guaranteeing callers
 * suspend until the latest requested position has finished executing.
 */
internal class DesktopRemoteSeekCoalescer {
    private val mutex = Mutex()
    private val sessionGen = AtomicLong(0L)
    private val pendingTargetMs = AtomicLong(NO_TARGET)

    fun cancelPending() {
        sessionGen.incrementAndGet()
        pendingTargetMs.set(NO_TARGET)
    }

    suspend fun submit(
        targetMs: Long,
        onExecute: suspend (Long) -> Unit,
    ) {
        val clamped = targetMs.coerceAtLeast(0L)
        val expectedSession = sessionGen.get()
        pendingTargetMs.set(clamped)
        mutex.withLock {
            if (sessionGen.get() != expectedSession) return
            val next = pendingTargetMs.getAndSet(NO_TARGET)
            if (next < 0L) return
            onExecute(next)
        }
    }

    companion object {
        private const val NO_TARGET: Long = -1L
    }
}

internal suspend fun executeCoalescedSpotifyTvSeek(
    isActive: () -> Boolean,
    readyPlayer: () -> Player?,
    playbackProvider: () -> DesktopPlaybackState,
    markLocalSeek: (clampedMs: Long, fromMs: Long) -> Unit,
    clearSeekHold: () -> Unit,
    refreshRemote: suspend (Player) -> Unit,
    seekCoalescer: DesktopRemoteSeekCoalescer,
    logger: DesktopLogger,
    tag: String,
    positionMs: Long,
    onOptimisticPosition: (Long) -> Unit,
): Boolean {
    if (!isActive()) return false
    val player = readyPlayer() ?: return true
    val cur = playbackProvider()
    val remoteItem = player.state.value?.item
    if (remoteItem == null && cur.currentTrack == null) return true
    val dur = cur.durationMs.takeIf { it > 0L }
        ?: remoteItem?.durationMs?.takeIf { it > 0L }
        ?: cur.currentTrack?.durationMs?.takeIf { it > 0L }
        ?: 0L
    val clamped = if (dur > 0L) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
    markLocalSeek(clamped, cur.positionMs)
    onOptimisticPosition(clamped)
    seekCoalescer.submit(clamped) { target ->
        val activePlayer = readyPlayer() ?: return@submit
        try {
            activePlayer.seek(target)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(tag, "Spotify TV seek failed: ${e.message}")
            clearSeekHold()
            refreshRemote(activePlayer)
        }
    }
    return true
}
