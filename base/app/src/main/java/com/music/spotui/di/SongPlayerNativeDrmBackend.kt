/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import app.myspoti.host.android.AppLog
import com.music.spotui.extensions.AudioRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [SongPlayerPlaybackBackend] for native DRM / [NativeAudio] Spotify playback, including
 * queued native skip dispatch, takeover pull-back, and cold-session resume/step recovery.
 */
internal class SongPlayerNativeDrmBackend(
    private val core: SongPlayerState,
) : SongPlayerPlaybackBackend {

    private companion object {
        /** How long a cold step's queued songs wait for the played song to show on the page. */
        const val COLD_STEP_RESTORE_WAIT_MS = 8_000L
    }

    override val id: SongPlayerBackendId = SongPlayerBackendId.NATIVE_DRM

    override fun isActive(): Boolean =
        NativeAudio.on &&
            SongPlayer.connectController.activeDevice.value == null &&
            !LocalPlayer.active.value &&
            !YtmWebPlayback.active

    override fun isPlaying(): Boolean = core.playing

    override fun durationMs(): Long = core.durationMs

    override fun positionMs(): Long = core.extrapolatedPositionMs(SongPlayer.playbackModes.speed.value)

    override fun positionMoving(): Boolean = core.playing && !core.bufferingState.value

    override fun resume(by: String) = SongPlayer.spotifyWebBackend.resume(by)

    override fun pause(send: Boolean) = SongPlayer.spotifyWebBackend.pause(send)

    override fun next(by: String) = SongPlayer.spotifyWebBackend.next(by)

    override fun previous(by: String) = SongPlayer.spotifyWebBackend.previous(by)

    override fun swipePrevious() = SongPlayer.spotifyWebBackend.swipePrevious()

    override fun seekTo(ms: Long) = SongPlayer.spotifyWebBackend.seekTo(ms)

    override fun setShuffle(on: Boolean) = SongPlayer.spotifyWebBackend.setShuffle(on)

    override fun setRepeatMode(mode: Int) = SongPlayer.spotifyWebBackend.setRepeatMode(mode)

    override fun clearQueue() = SongPlayer.spotifyWebBackend.clearQueue()

    override fun describe(): String = "spotify"

    fun isLocalNativeActive(): Boolean =
        NativeAudio.on && SongPlayer.connectController.activeDevice.value == null

    fun bypassPlayCheck(itemUri: String): Boolean =
        isLocalNativeActive() && !itemUri.startsWith("spotify:chapter:")

    /**
     * Another device took playback without being picked here: its commands are refused on a free
     * account. Bring the music back before skipping, instead of leaving the screen on the last song.
     */
    fun handleTakeoverBeforeNext(onLocalReady: () -> Unit): Boolean {
        if (!NativeAudio.on ||
            SongPlayer.connectController.activeDevice.value == null ||
            SongPlayer.connectController.chosenRemoteId != null
        ) {
            return false
        }
        core.scope.launch {
            SongPlayer.connectController.takeBackPlayback()
            if (SongPlayer.connectController.activeDevice.value == null) {
                onLocalReady()
            } else {
                SongPlayer.spotifyWebBackend.transport(pullBack = false, checkAfter = true) {
                    core.api.player.next()
                }
            }
        }
        return true
    }

    fun dispatchNext(now: Long) {
        SongPlayer.skipController.cancelBurst()
        SongPlayer.skipController.clearPendingSkip()
        core.pendingTrackId = null
        core.pendingItemUri = null
        core.bufferingState.value = true
        SongPlayer.skipController.markSkipSent(now)
        core.positionMs = 0L
        core.positionAt = now
        NativeAudio.skipNextQueued()
    }

    fun dispatchPrevious() {
        SongPlayer.skipController.clearPendingSkip()
        core.pendingTrackId = null
        core.pendingItemUri = null
        NativeAudio.skipPrevQueued()
    }

    fun playColdResumeFromNative() {
        core.main.post {
            val np = core.nowPlayingState.value
            if (np.uri.isBlank()) return@post
            val q = SongPlayer.queueManager.engineQueue.value
            val songs = (listOfNotNull(q.current) + (q.queued + q.nextUp).map { it.song }).takeIf { it.isNotEmpty() }
            val key = if (core.isEpisodeUri(np.uri)) np.uri.removePrefix("spotify:") else np.uri
            val ctx = np.contextUri.ifBlank { null }
            SongPlayer.playSong(
                key,
                contextUri = ctx,
                positionMs = SongPlayer.getCurrentPosition().takeIf { it > 0L },
                songs = songs,
                askExtensions = false,
                alone = ctx == null,
            )
        }
    }

    fun playColdStepFromNative(forward: Boolean) {
        core.main.post {
            val np = core.nowPlayingState.value
            val q = SongPlayer.queueManager.engineQueue.value
            val target = if (forward) {
                np.next ?: (q.queued + q.nextUp).firstOrNull()?.song
            } else {
                if (SongPlayer.getCurrentPosition() > 3_000L) {
                    SongPlayer.seekTo(0L)
                    return@post
                }
                np.prev ?: q.current
            }
            // The user's queued songs: playing the target as a track of its list resets the page's
            // queue, so the ones after it are added again once it plays there.
            val queuedUris = q.queued.map { it.uri }.filter { core.isPlayableUri(it) }
            if (target != null) {
                val key = target.url.takeIf {
                    it.startsWith("spotify:") || it.startsWith("episode:") || it.startsWith("chapter:")
                } ?: (if (target.spotifyTrackId.isNotBlank()) SongPlayerConst.SPOTIFY_TRACK_PREFIX + target.spotifyTrackId else return@post)
                val targetUri = when {
                    target.spotifyTrackId.isNotBlank() -> SongPlayerConst.SPOTIFY_TRACK_PREFIX + target.spotifyTrackId
                    key.startsWith("spotify:") -> key
                    else -> "spotify:$key"
                }
                val ctx = np.contextUri.ifBlank { null }
                SongPlayer.playSong(
                    key,
                    contextUri = ctx,
                    songs = SongPlayer.queueManager.upcomingSongs(target),
                    askExtensions = false,
                    alone = ctx == null,
                )
                if (forward) restoreQueuedAfterColdStep(targetUri, queuedUris)
            } else if (np.uri.isNotBlank()) {
                val key = if (core.isEpisodeUri(np.uri)) np.uri.removePrefix("spotify:") else np.uri
                val ctx = np.contextUri.ifBlank { null }
                SongPlayer.playSong(key, contextUri = ctx, askExtensions = false, alone = ctx == null)
                if (forward) restoreQueuedAfterColdStep(np.uri, queuedUris)
            }
        }
    }

    /**
     * Adds the queued songs after [targetUri] ([AudioRoute.queuedAfter]) at the head of the page's
     * queue once [targetUri] plays there: the cold step's play of its list reset that queue.
     */
    private fun restoreQueuedAfterColdStep(targetUri: String, queuedUris: List<String>) {
        val remaining = AudioRoute.queuedAfter(queuedUris, targetUri)
        if (remaining.isEmpty()) return
        core.scope.launch {
            val landed = withTimeoutOrNull(COLD_STEP_RESTORE_WAIT_MS) {
                core.api.player.state.first { s -> s?.item?.uri == targetUri }
            }
            if (landed == null || core.nowPlayingState.value.uri != targetUri || LocalPlayer.active.value) {
                return@launch
            }
            withTimeoutOrNull(COLD_STEP_RESTORE_WAIT_MS) {
                core.api.player.queue.first { q -> q?.current?.uri == targetUri }
            }
            if (core.nowPlayingState.value.uri != targetUri || LocalPlayer.active.value) {
                return@launch
            }
            AppLog.d("cold step: ${remaining.size} queued songs added to the page queue again")
            runCatching {
                core.api.player.playNext(remaining)
            }.onFailure {
                if (it is CancellationException) throw it
                AppLog.d("cold step: queued songs not added again (${it.message})")
            }
        }
    }
}
