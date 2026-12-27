/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.jam

import app.revera.desktop.contracts.DesktopJamMode
import app.revera.desktop.contracts.DesktopJamSnapshot
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.Closeable

/**
 * FIFO-serialized IO broadcaster for Revera Room host state updates, guaranteeing that
 * consecutive playback transitions are published and assigned monotonic revisions in exact
 * emission order without racing coroutines.
 */
internal class JamHostBroadcastPipeline(
    scope: CoroutineScope,
    private val logger: DesktopLogger,
    private val dispatch: (JamRoomState) -> Unit,
) : Closeable {
    private val queue = Channel<JamRoomState>(Channel.UNLIMITED)
    private val worker: Job = scope.launch(Dispatchers.IO) {
        for (state in queue) {
            try {
                dispatch(state)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.debug(TAG, "Host room state broadcast failed: ${e.message}")
            }
        }
    }

    fun enqueue(state: JamRoomState) {
        queue.trySend(state)
    }

    override fun close() {
        queue.close()
        worker.cancel()
    }

    companion object {
        private const val TAG = "DesktopJamBroadcast"
    }
}

internal fun observeSpotifyClusterSnapshots(
    scope: CoroutineScope,
    observer: SpotifyClusterObserver,
    synchronizer: JamPlaybackSynchronizer,
): Job = scope.launch {
    observer.snapshot.collectLatest { cluster ->
        if (cluster == null) return@collectLatest
        val uri = cluster.trackUri.orEmpty()
        val isrc = if (!cluster.isAd && uri.startsWith("spotify:track:", ignoreCase = true)) {
            observer.fetchTrackIsrc(uri)
        } else {
            null
        }
        synchronizer.onTargetUpdated(cluster.toSyncTarget(isrc), cluster.observedAtMs)
    }
}

internal fun observeReveraRoomClient(
    scope: CoroutineScope,
    client: ReveraJamRoomClient,
    isHost: Boolean,
    stateFlow: MutableStateFlow<DesktopJamSnapshot>,
    synchronizer: JamPlaybackSynchronizer,
): Job = scope.launch {
    launch {
        client.members.collect { list ->
            stateFlow.update { cur ->
                if (cur.mode == DesktopJamMode.REVERA_ROOM) {
                    cur.copy(members = list.map { it.toDesktopJamMember() })
                } else {
                    cur
                }
            }
        }
    }
    launch {
        client.allowGuestControl.collect { allow ->
            stateFlow.update { cur ->
                if (cur.mode == DesktopJamMode.REVERA_ROOM) cur.copy(allowGuestControl = allow) else cur
            }
        }
    }
    launch {
        client.clockOffsetMs.collect { offset ->
            if (!isHost) synchronizer.setClockOffsetMs(offset)
        }
    }
    launch {
        client.connected.collect { ok ->
            stateFlow.update { cur ->
                if (cur.mode != DesktopJamMode.REVERA_ROOM || !cur.active) cur
                else if (isHost) cur.copy(syncStatus = if (ok) "Hosting room" else "Reconnecting relay...")
                else if (!ok) cur.copy(syncStatus = "Reconnecting...")
                else cur
            }
        }
    }
    launch {
        client.lastError.collect { err ->
            if (!err.isNullOrBlank()) {
                stateFlow.update { cur ->
                    if (cur.mode == DesktopJamMode.REVERA_ROOM) cur.copy(error = err) else cur
                }
            }
        }
    }
}
