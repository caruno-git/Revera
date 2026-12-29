/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.api.Repeat
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopSettingsStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Bridges [DesktopAudioEngineImpl]'s mutex-protected queue state with [DesktopEngineAutoplayCoordinator],
 * handling proactive prefill triggers, generation-safe queue appends, and end-of-queue resolution.
 */
internal class DesktopEngineAutoplayBridge(
    private val controlMutex: Mutex,
    private val queueState: DesktopQueueState,
    private val settingsStore: DesktopSettingsStore,
    private val coordinator: DesktopEngineAutoplayCoordinator?,
    private val isClosed: () -> Boolean,
    private val isAutoplaySuppressed: () -> Boolean,
    private val onQueueAppendedLocked: () -> Unit,
) {
    private data class AutoplaySeedRequest(
        val currentTrack: DesktopAudioTrack,
        val currentIndex: Int,
        val expectedGen: Long,
        val snapshot: List<DesktopAudioTrack>,
    )

    fun onQueueChanged(initialQueueSize: Int = 0) {
        coordinator?.onQueueChanged(initialQueueSize = initialQueueSize)
    }

    fun close() {
        coordinator?.close()
    }

    fun triggerPrefillLocked() {
        if (isAutoplaySuppressed()) return
        val coord = coordinator ?: return
        val current = queueState.currentTrack ?: return
        coord.maybePrefill(
            currentTrack = current,
            currentIndex = queueState.currentIndex,
            remainingUpcoming = queueState.remainingUpcomingCount(),
            repeat = queueState.repeat,
            autoplayEnabled = settingsStore.current().autoplayEnabled,
            queueSnapshot = queueState.queue,
        ) { expectedGen, fetched ->
            controlMutex.withLock { appendTracksLocked(expectedGen, fetched) }
        }
    }

    private fun appendTracksLocked(expectedGen: Long, fetched: List<DesktopAudioTrack>): Boolean {
        val coord = coordinator ?: return false
        if (isClosed() || isAutoplaySuppressed() || coord.currentGeneration() != expectedGen || queueState.repeat != Repeat.OFF) {
            return false
        }
        if (!settingsStore.current().autoplayEnabled) return false
        val fresh = DesktopEngineAutoplayCoordinator.filterFresh(fetched, queueState.queue)
        if (fresh.isEmpty()) return false
        queueState.appendAutoplay(fresh) ?: return false
        onQueueAppendedLocked()
        return true
    }

    suspend fun resolveEndOfQueue(manualSkip: Boolean): QueuedTrackTarget? {
        val coord = coordinator ?: return null
        val (current, curIdx, expectedGen, snapshot) = controlMutex.withLock {
            if (isClosed() || isAutoplaySuppressed() || queueState.repeat != Repeat.OFF || !settingsStore.current().autoplayEnabled) {
                return null
            }
            val track = queueState.currentTrack?.takeUnless { it.isLive } ?: return null
            AutoplaySeedRequest(track, queueState.currentIndex, coord.currentGeneration(), queueState.queue)
        }
        val fetched = coord.awaitOrFetch(current, curIdx, expectedGen, snapshot)
        return controlMutex.withLock {
            if (isClosed() || isAutoplaySuppressed() || coord.currentGeneration() != expectedGen) return@withLock null
            if (fetched.isNotEmpty()) appendTracksLocked(expectedGen, fetched)
            val nextIdx = queueState.nextIndex(manualSkip = manualSkip) ?: return@withLock null
            queueState.skipTo(nextIdx)
            queueState.queue.getOrNull(nextIdx)?.let { QueuedTrackTarget(nextIdx, it) }
        }
    }
}
