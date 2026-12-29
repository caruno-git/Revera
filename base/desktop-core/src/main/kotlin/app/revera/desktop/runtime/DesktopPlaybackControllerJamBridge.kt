/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Player
import app.myspoti.api.Repeat
import app.revera.desktop.contracts.DesktopAudioEngine
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.jam.DesktopJamPlaybackBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.Closeable

internal interface CloseableDesktopJamPlaybackBridge : DesktopJamPlaybackBridge, Closeable

/**
 * Direct local/remote playback transport bypassing Revera Room guest command interception.
 * Shared by [DesktopPlaybackControllerImpl] (for non-intercepted calls) and
 * [SerializedDesktopJamPlaybackBridge] (for host guest-command dispatch and guest sync),
 * preventing any sync-to-host command loopback.
 */
internal class DesktopDirectPlaybackTransport(
    private val audioEngine: DesktopAudioEngine,
    private val slimBridge: DesktopSlimChromiumPlaybackBridge,
    private val logger: DesktopLogger,
    private val playbackProvider: () -> DesktopPlaybackState,
    private val updatePlaybackPosition: (Long) -> Unit,
    private val enrichTrack: (DesktopAudioTrack) -> DesktopAudioTrack,
    private val autoplaySession: DesktopAutoplaySessionState?,
) {
    fun currentPlayback(): DesktopPlaybackState = playbackProvider()

    suspend fun togglePlayPause() = routePlayer(
        remote = { p ->
            val st = p.state.value
            when {
                st?.item == null -> playbackProvider().currentTrack?.uri?.takeIf { it.startsWith("spotify:") }?.let { p.play(it) }
                !st.isPaused -> p.pause()
                else -> p.resume()
            }
        },
        local = { audioEngine.togglePlayPause() },
    )

    suspend fun pause() {
        val remotePlayer = slimBridge.readyRemotePlayer()
        if (remotePlayer != null) {
            try {
                remotePlayer.pause()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.debug(TAG, "Slim Chromium pause failed: ${e.message}")
            }
        }
        val localState = audioEngine.state.value
        if (remotePlayer == null || localState.isPlaying || localState.isBuffering) {
            audioEngine.pause()
        }
    }

    suspend fun resume() = routePlayer(
        remote = { p ->
            if (p.state.value?.item == null) {
                playbackProvider().currentTrack?.uri?.takeIf { it.startsWith("spotify:") }?.let { p.play(it) }
            } else {
                p.resume()
            }
        },
        local = { audioEngine.resume() },
    )

    suspend fun seekTo(positionMs: Long) = routePlayer(
        remote = { p ->
            if (p.state.value?.item == null) return@routePlayer
            val dur = playbackProvider().durationMs
            val clamped = if (dur > 0L) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
            slimBridge.markLocalSeek(clamped)
            updatePlaybackPosition(clamped)
            p.seek(clamped)
        },
        local = { audioEngine.seekTo(positionMs) },
    )

    suspend fun next() {
        autoplaySession?.onManualSkip(playbackProvider())
        if (slimBridge.isUsingRemote) {
            try {
                slimBridge.nextOrAutoplay()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.debug(TAG, "Slim Chromium next failed: ${e.message}")
            }
            return
        }
        audioEngine.next()
    }

    suspend fun previous() = routePlayer(
        remote = { p -> if (p.state.value?.item != null) p.previous() },
        local = { audioEngine.previous() },
    )

    suspend fun setShuffle(enabled: Boolean) = routePlayer(
        remote = { it.setShuffle(enabled) },
        local = { audioEngine.setShuffle(enabled) },
    )

    suspend fun setRepeat(mode: Repeat) = routePlayer(
        remote = { it.setRepeat(mode) },
        local = { audioEngine.setRepeat(mode) },
    )

    suspend fun enqueue(track: DesktopAudioTrack, playNext: Boolean) {
        val remote = slimBridge.readyRemotePlayer()
        if (remote != null && track.uri.startsWith("spotify:")) {
            try {
                remote.addToQueue(listOf(track.uri))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.debug(TAG, "Slim Chromium enqueue failed: ${e.message}")
            }
            return
        }
        audioEngine.enqueue(listOf(enrichTrack(track)), playNext = playNext)
    }

    private suspend inline fun routePlayer(
        remote: suspend (Player) -> Unit,
        local: suspend () -> Unit,
    ) {
        val remotePlayer = slimBridge.readyRemotePlayer()
        if (remotePlayer != null) {
            try {
                remote(remotePlayer)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.debug(TAG, "Slim Chromium command failed: ${e.message}")
            }
        }
        local()
    }

    companion object {
        private const val TAG = "DesktopPlayback"
    }
}

/**
 * Builds a FIFO-serialized [DesktopJamPlaybackBridge] connecting [app.revera.desktop.jam.DesktopJamController]
 * and its synchronizer directly to [DesktopDirectPlaybackTransport], native [DesktopAudioEngine],
 * and Spotify TV [DesktopSlimChromiumPlaybackBridge] without looping back through guest intercepts.
 */
internal fun buildDesktopJamPlaybackBridge(
    scope: CoroutineScope,
    directTransport: DesktopDirectPlaybackTransport,
    audioEngine: DesktopAudioEngine,
    slimBridge: DesktopSlimChromiumPlaybackBridge,
    logger: DesktopLogger,
    enrichTrack: (DesktopAudioTrack) -> DesktopAudioTrack,
    autoplaySession: DesktopAutoplaySessionState?,
    onClearAbLoopIfTrackChanged: (String) -> Unit,
    onSetActiveContext: (String?) -> Unit,
    onSetListenSyncSuppressed: (Boolean) -> Unit,
): CloseableDesktopJamPlaybackBridge = SerializedDesktopJamPlaybackBridge(
    scope = scope,
    directTransport = directTransport,
    audioEngine = audioEngine,
    slimBridge = slimBridge,
    logger = logger,
    enrichTrack = enrichTrack,
    autoplaySession = autoplaySession,
    onClearAbLoopIfTrackChanged = onClearAbLoopIfTrackChanged,
    onSetActiveContext = onSetActiveContext,
    onSetListenSyncSuppressed = onSetListenSyncSuppressed,
)

private class SerializedDesktopJamPlaybackBridge(
    scope: CoroutineScope,
    private val directTransport: DesktopDirectPlaybackTransport,
    private val audioEngine: DesktopAudioEngine,
    private val slimBridge: DesktopSlimChromiumPlaybackBridge,
    private val logger: DesktopLogger,
    private val enrichTrack: (DesktopAudioTrack) -> DesktopAudioTrack,
    private val autoplaySession: DesktopAutoplaySessionState?,
    private val onClearAbLoopIfTrackChanged: (String) -> Unit,
    private val onSetActiveContext: (String?) -> Unit,
    private val onSetListenSyncSuppressed: (Boolean) -> Unit,
) : CloseableDesktopJamPlaybackBridge {

    private val commands = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val consumerJob: Job = scope.launch {
        for (command in commands) {
            try {
                command()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(TAG, "Jam playback bridge command failed: ${e.message}", e)
            }
        }
    }

    override fun currentState(): DesktopPlaybackState = directTransport.currentPlayback()

    override fun playTrack(track: DesktopAudioTrack, queue: List<DesktopAudioTrack>, positionMs: Long) {
        enqueueCommand {
            val clampedPos = positionMs.coerceAtLeast(0L)
            val baseQueue = if (queue.isNotEmpty()) queue else listOf(track)
            val enriched = enrichTrack(track)
            onSetActiveContext(null)
            onClearAbLoopIfTrackChanged(enriched.uri)
            if (slimBridge.shouldRouteTrack(enriched)) {
                val order = baseQueue.map { it.uri }.filter { it.startsWith("spotify:") }.takeIf { it.size > 1 }
                if (slimBridge.tryPlay(
                        uri = enriched.uri,
                        startTrackUri = null,
                        order = order,
                        positionMs = clampedPos,
                        seedTracks = baseQueue,
                    )
                ) {
                    return@enqueueCommand
                }
            }
            slimBridge.deactivateAndPause(force = true)
            val enrichedQueue = baseQueue.map(enrichTrack)
            val startIndex = enrichedQueue.indexOfFirst { it.uri == enriched.uri && it.id == enriched.id }
                .takeIf { it >= 0 } ?: 0
            autoplaySession?.resetForContext(null, enrichedQueue, startIndex)
            if (enrichedQueue.size <= 1) {
                audioEngine.playTrack(enriched, positionMs = clampedPos)
            } else {
                audioEngine.setQueue(enrichedQueue, startIndex = startIndex, play = true, initialPositionMs = clampedPos)
            }
        }
    }

    override fun pause() = enqueueCommand { directTransport.pause() }

    override fun resume() = enqueueCommand { directTransport.resume() }

    override fun seekTo(positionMs: Long) = enqueueCommand { directTransport.seekTo(positionMs.coerceAtLeast(0L)) }

    override fun next() = enqueueCommand { directTransport.next() }

    override fun previous() = enqueueCommand { directTransport.previous() }

    override fun enqueue(track: DesktopAudioTrack) = enqueueCommand { directTransport.enqueue(track, playNext = false) }

    private fun enqueueCommand(block: suspend () -> Unit) {
        commands.trySend(block)
    }

    override fun setSyncRateMultiplier(multiplier: Float) {
        val clamped = if (multiplier.isFinite()) multiplier.coerceIn(0.95f, 1.05f) else 1.0f
        audioEngine.setSyncRateMultiplier(clamped)
        slimBridge.setSyncRateMultiplier(clamped)
    }

    override fun setListenSyncSuppressed(suppressed: Boolean) {
        audioEngine.setAutoplaySuppressed(suppressed)
        onSetListenSyncSuppressed(suppressed)
    }

    override fun isRemoteSpotifyTvActive(): Boolean = slimBridge.isUsingRemote

    override fun close() {
        commands.close()
        consumerJob.cancel()
    }

    companion object {
        private const val TAG = "DesktopJamBridge"
    }
}
