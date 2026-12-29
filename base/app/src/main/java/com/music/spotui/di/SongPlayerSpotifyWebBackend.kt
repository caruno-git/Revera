/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import app.myspoti.api.PlayerState
import app.myspoti.engine.R
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.extensions.Extensions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/**
 * [SongPlayerPlaybackBackend] for Spotify's Web Player ([app.myspoti.api.MyspotiApi.player]).
 * Owns serialized transport locking, command timeouts, optimistic intent holds, seek retry,
 * Jam follow-ups, and episode resume verification. Incoming state application lives in
 * [SongPlayerStateApplier].
 */
internal class SongPlayerSpotifyWebBackend(
    private val core: SongPlayerState,
) : SongPlayerPlaybackBackend {

    private companion object {
        const val JAM_FOLLOW_MS = 3_000L
    }

    override val id: SongPlayerBackendId = SongPlayerBackendId.SPOTIFY_WEB

    val transportLock = Mutex()
    val transportGen = AtomicInteger()
    /** Transports started and not over yet: reconciliation leaves the screen to them meanwhile. */
    private val transportsInFlight = AtomicInteger()
    /** The transport holding [transportLock], and since when. */
    @Volatile private var runningTransport: Job? = null
    @Volatile private var runningSince = 0L

    @Volatile private var seekUri = ""
    @Volatile private var seekTarget = 0L
    @Volatile private var seekAt = 0L
    @Volatile private var seekUntil = 0L
    private var seekJob: Job? = null
    private var seekSeq = 0

    override fun isActive(): Boolean = true

    override fun isPlaying(): Boolean = core.playing

    override fun durationMs(): Long = core.durationMs

    override fun positionMs(): Long = core.extrapolatedPositionMs(SongPlayer.playbackModes.speed.value)

    override fun positionMoving(): Boolean = core.playing && !core.bufferingState.value

    fun hasTransportsInFlight(): Boolean = transportsInFlight.get() > 0

    override fun resume(by: String) {
        if (!core.isEpisode && SongPlayer.extensionRouter.refusedWithoutAccountPlayer(
                null,
                core.trackIdOf(core.nowPlayingState.value.uri),
            )
        ) {
            return
        }
        Haptics.click()
        intendPlaying()
        core.playing = true
        core.positionAt = SystemClock.elapsedRealtime()
        if (core.api.player.state.value?.isPaused != false) core.bufferingState.value = true
        if (!core.stateSeen) SongPlayer.sessionStore.resumeWhenReady = true
        val uri = core.nowPlayingState.value.uri
        transport(checkAfter = true) { core.api.player.resume() }
        jamFollowUp(wantPaused = false)
        scheduleEpisodeResumeCheck(uri)
    }

    override fun pause(send: Boolean) {
        intendPaused()
        core.positionMs = SongPlayer.getCurrentPosition()
        core.positionAt = SystemClock.elapsedRealtime()
        core.playing = false
        if (send) {
            transport(pullBack = false) { core.api.player.pause() }
            jamFollowUp(wantPaused = true)
        }
    }

    override fun next(by: String) {
        SongPlayer.playbackModes.cancelRepeatOnce("next")
        Extensions.skipAsked("forward")
        if (MyspotiRuntime.host.licenseLimited()) {
            Toast.makeText(Graph.app, R.string.spotify_limited, Toast.LENGTH_LONG).show()
            return
        }
        if (SongPlayer.skipController.canBackToExtensionsOnNext()) {
            SongPlayer.queueManager.engineQueue.value.let { it.queued + it.nextUp }.firstOrNull()?.song?.let { t ->
                if (SongPlayer.extensionRouter.backToExtensions(
                        t,
                        core.trackIdOf(core.nowPlayingState.value.uri),
                        SongPlayer.queueManager.upcomingSongs(t),
                        fallback = SongPlayer.skipController::sendNext,
                    )
                ) {
                    return
                }
            }
        }
        if (!core.isEpisode && SongPlayer.extensionRouter.refusedWithoutAccountPlayer(
                null,
                core.trackIdOf(core.nowPlayingState.value.uri),
            )
        ) {
            return
        }
        if (SongPlayer.nativeDrmBackend.handleTakeoverBeforeNext(SongPlayer.skipController::sendNext)) return
        SongPlayer.skipController.sendNext()
    }

    override fun previous(by: String) {
        SongPlayer.playbackModes.cancelRepeatOnce("previous")
        if (SongPlayer.getCurrentPosition() <= 3_000) Extensions.skipAsked("backward")
        intendPlaying()
        if (SongPlayer.skipController.absorbPreviousIntoBurst()) return
        if (SongPlayer.getCurrentPosition() <= 3_000) {
            core.nowPlayingState.value.prev?.let { t ->
                val cur = SongPlayer.queueManager.engineQueue.value.current ?: t
                val songs = listOf(t) + SongPlayer.queueManager.upcomingSongs(cur)
                    .filter { it.spotifyTrackId != t.spotifyTrackId }
                if (SongPlayer.extensionRouter.backToExtensions(
                        t,
                        core.trackIdOf(core.nowPlayingState.value.uri),
                        songs,
                        forward = false,
                    ) {
                        intendPlaying()
                        transport(pullBack = false) { core.api.player.previous() }
                    }
                ) {
                    return
                }
            }
        }
        SongPlayer.skipController.cancelBurst()
        val now = SystemClock.elapsedRealtime()
        SongPlayer.skipController.markSkipSent(now)
        core.positionMs = 0L
        core.positionAt = now
        if (SongPlayer.nativeDrmBackend.isLocalNativeActive()) {
            SongPlayer.nativeDrmBackend.dispatchPrevious()
            return
        }
        transport(waitReady = !core.stateSeen, checkAfter = true, pullBack = false) { core.api.player.previous() }
    }

    override fun swipePrevious() {
        val np = core.nowPlayingState.value
        val target = np.prev ?: return
        val uri = target.url.takeIf { it.startsWith("spotify:") || it.startsWith("episode:") || it.startsWith("chapter:") }
            ?: target.spotifyTrackId.takeIf { it.isNotBlank() }?.let { SongPlayerConst.SPOTIFY_TRACK_PREFIX + it }
            ?: return
        SongPlayer.skipController.cancelBurst()
        val ctx = np.contextUri.ifBlank { null }
        SongPlayer.playSong(
            uri,
            contextUri = ctx,
            songs = SongPlayer.queueManager.upcomingSongs(target),
            alone = ctx == null,
        )
    }

    override fun seekTo(ms: Long) {
        SongPlayer.skipController.cancelBurst()
        val now = SystemClock.elapsedRealtime()
        core.positionMs = ms
        core.positionAt = now
        seekUri = core.nowPlayingState.value.uri
        seekTarget = ms
        seekAt = now
        seekUntil = now + SongPlayerConst.SEEK_HOLD_MS
        SongPlayer.stateApplier.reconcileAfter(SongPlayer.stateApplier.seekEnded, SongPlayerConst.SEEK_HOLD_MS)
        val seq = ++seekSeq
        seekJob?.cancel()
        seekJob = core.scope.launch {
            try {
                repeat(2) { attempt ->
                    runCatching { withTimeoutOrNull(SongPlayerConst.SEEK_SEND_MS) { core.api.player.seek(ms) } }
                        .onFailure {
                            if (it is CancellationException) throw it
                            Log.w(SongPlayerConst.TAG, "seek failed: ${it.message}")
                        }
                    val landed = withTimeoutOrNull(SongPlayerConst.SEEK_CHECK_MS) {
                        core.api.player.state.first { it != null && (it.item?.uri != seekUri || seekLanded(it)) }
                    }
                    if (landed != null) return@launch
                    Log.w(SongPlayerConst.TAG, "seek to $ms not taken by the page${if (attempt == 0) ": sent again" else ""}")
                }
            } finally {
                if (seq == seekSeq) {
                    seekUntil = 0L
                    core.main.removeCallbacks(SongPlayer.stateApplier.seekEnded)
                    core.main.post { SongPlayer.stateApplier.reconcile() }
                }
            }
        }
    }

    override fun setShuffle(on: Boolean) {
        Haptics.toggle(on)
        if (!AppShuffle.toggle(on)) {
            SongPlayer.playbackModes.setPageShuffle(on)
            return
        }
        SongPlayer.serviceBridge.pushNotification(null, core.boundState?.likeState?.value ?: false)
    }

    override fun setRepeatMode(mode: Int) {
        SongPlayer.playbackModes.applySpotifyRepeatMode(mode)
    }

    override fun clearQueue() {
        SongPlayer.queueManager.clearSpotifyQueueState()
        command { core.api.player.clearQueue() }
    }

    override fun describe(): String =
        if (SongPlayer.connectController.activeDevice.value != null) "spotify connect" else "spotify"

    fun playSpotifyItem(
        song: String,
        trackId: String,
        itemUri: String,
        spoken: Boolean,
        ctx: String?,
        contextUri: String?,
        order: List<String>?,
        positionMs: Long?,
    ) {
        if (ctx != null) {
            val sent = order?.takeIf { ctx == contextUri }
            SongPlayer.playbackModes.recordPlayOrder(ctx, sent)
        }
        core.playedByHand = itemUri
        markPending(if (spoken) "" else trackId, itemUri)
        transport(pullBack = SongPlayer.connectController.activeDevice.value == null) { isLatest ->
            YtmWebPlayback.awaitStopped()
            playChecked(itemUri, isLatest) {
                Log.d(SongPlayerConst.TAG, "playing $itemUri in ${ctx ?: "no context"}: ${SongPlayer.skipController.queueTag()}")
                if (ctx != null) {
                    val sent = order?.takeIf { ctx == contextUri }
                    core.api.player.play(
                        ctx,
                        trackUri = itemUri,
                        index = SongPlayer.contextRegistry.rowIndex(song, ctx, sent),
                        positionMs = positionMs,
                        order = sent,
                    )
                } else {
                    core.api.player.play(itemUri, positionMs = positionMs)
                }
            }
        }
    }

    fun intendPlaying() {
        core.wantPlayingUntil = SystemClock.elapsedRealtime() + 4000
        core.wantPausedUntil = 0
        SongPlayer.stateApplier.reconcileAfter(SongPlayer.stateApplier.intentEnded, 4000)
    }

    fun intendPaused() {
        core.wantPausedUntil = SystemClock.elapsedRealtime() + 1500
        core.wantPlayingUntil = 0
        SongPlayer.stateApplier.reconcileAfter(SongPlayer.stateApplier.intentEnded, 1500)
    }

    fun schedulePendingReconcile(delayMs: Long) {
        SongPlayer.stateApplier.reconcileAfter(SongPlayer.stateApplier.pendingEnded, delayMs)
    }

    fun markPending(
        trackId: String,
        itemUri: String? = trackId.takeIf { it.isNotBlank() }?.let { SongPlayerConst.SPOTIFY_TRACK_PREFIX + it },
        holdMs: Long = SongPlayerConst.PENDING_MS,
    ) {
        SongPlayer.skipController.clearPendingSkip()
        core.pendingItemUri = itemUri
        core.bufferingState.value = true
        itemUri?.let { core.boundState?.likeState?.value = SongPlayer.libraryStore.library[it] ?: false }
        intendPlaying()
        core.pendingTrackId = trackId
        core.pendingUntil = SystemClock.elapsedRealtime() + holdMs
        SongPlayer.stateApplier.reconcileAfter(SongPlayer.stateApplier.pendingEnded, holdMs)
        core.playing = true
        core.positionMs = 0
        core.positionAt = SystemClock.elapsedRealtime()
    }

    /** Myspoti itself asked the engine to play lately (a pick, a play, a skip): not another device's doing. */
    fun engineIntended(): Boolean =
        SystemClock.elapsedRealtime() < core.wantPlayingUntil ||
            core.pendingTrackId != null ||
            SongPlayer.sessionStore.resumeWhenReady

    fun updateSeekHold(uri: String, s: PlayerState): Boolean {
        if (seekHeld(uri) && seekLanded(s)) seekUntil = 0L
        return seekHeld(uri)
    }

    private fun seekLanded(s: PlayerState): Boolean {
        if (s.item?.uri != seekUri) return false
        val at = s.positionAt(System.currentTimeMillis())
        val played = SystemClock.elapsedRealtime() - seekAt
        return at >= seekTarget - SongPlayerConst.SEEK_NEAR_MS && at <= seekTarget + played + SongPlayerConst.SEEK_NEAR_MS
    }

    private fun seekHeld(uri: String): Boolean = uri == seekUri && SystemClock.elapsedRealtime() < seekUntil

    /** Runs an API call off the caller, logging failures instead of crashing the UI. */
    fun command(onFailure: (Throwable) -> Unit = {}, block: suspend () -> Unit) {
        core.scope.launch {
            runCatching { block() }.onFailure {
                if (it is CancellationException) throw it
                Log.w(SongPlayerConst.TAG, "command failed: ${it.message}")
                onFailure(it)
            }
        }
    }

    /** Play, pause, skip: sent one at a time and only the newest one counts. */
    fun transport(
        pullBack: Boolean = true,
        waitReady: Boolean = true,
        checkAfter: Boolean = false,
        done: ((ok: Boolean) -> Unit)? = null,
        block: suspend (isLatest: () -> Boolean) -> Unit,
    ) {
        val gen = transportGen.incrementAndGet()
        val session = core.sessionGen.get()
        runningTransport?.let { job ->
            val held = SystemClock.elapsedRealtime() - runningSince
            if (job.isActive && held >= SongPlayerConst.TRANSPORT_STUCK_MS) {
                Log.w(SongPlayerConst.TAG, "transport stuck for $held ms: given up for the newer one")
                job.cancel()
            }
        }
        core.scope.launch {
            val self = coroutineContext[Job]
            var told = false
            fun tell(ok: Boolean) {
                if (told) return
                told = true
                done?.invoke(ok)
            }
            var answered = false
            transportsInFlight.incrementAndGet()
            try {
                transportLock.withLock {
                    if (gen != transportGen.get()) return@withLock
                    runningTransport = self
                    runningSince = SystemClock.elapsedRealtime()
                    if (waitReady && !core.api.ready.value &&
                        withTimeoutOrNull(SongPlayerConst.READY_WAIT_MS) { core.api.ready.first { it } } == null
                    ) {
                        Log.w(SongPlayerConst.TAG, "transport dropped: the player page is not ready")
                        return@withLock
                    }
                    if (gen != transportGen.get()) return@withLock
                    AccountSync.listen.awaitEnded()
                    val checkLater = pullBack && checkAfter && SongPlayer.connectController.activeDevice.value == null
                    if (pullBack && !checkLater && core.api.ready.value) {
                        SongPlayer.connectController.takeBackPlayback()
                    }
                    if (session != core.sessionGen.get()) return@withLock
                    try {
                        withTimeout(SongPlayerConst.TRANSPORT_TIMEOUT_MS) { block { gen == transportGen.get() } }
                        answered = true
                        tell(true)
                    } catch (_: TimeoutCancellationException) {
                        Log.w(SongPlayerConst.TAG, "transport #$gen timed out after ${SongPlayerConst.TRANSPORT_TIMEOUT_MS} ms; reconciling observed state")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(SongPlayerConst.TAG, "transport #$gen failed: ${e.message}")
                    }
                    if (checkLater && gen == transportGen.get() && core.api.ready.value) {
                        SongPlayer.connectController.takeBackPlayback()
                    }
                }
            } finally {
                if (runningTransport === self) runningTransport = null
                tell(false)
                transportsInFlight.decrementAndGet()
                if (answered) {
                    val until = SystemClock.elapsedRealtime() + SongPlayerConst.COMMAND_SETTLE_MS
                    if (core.wantPlayingUntil != 0L) core.wantPlayingUntil = maxOf(core.wantPlayingUntil, until)
                    if (core.wantPausedUntil != 0L) core.wantPausedUntil = maxOf(core.wantPausedUntil, until)
                }
                SongPlayer.stateApplier.reconcileAfter(SongPlayer.stateApplier.commandSettled, SongPlayerConst.COMMAND_SETTLE_MS)
            }
        }
    }

    private suspend fun playChecked(itemUri: String, isLatest: () -> Boolean, play: suspend () -> Unit) {
        if (SongPlayer.nativeDrmBackend.bypassPlayCheck(itemUri)) {
            play()
            return
        }
        val before = core.api.player.state.value?.item?.uri
        play()
        repeat(2) { attempt ->
            val moved = withTimeoutOrNull(SongPlayerConst.PLAY_CHECK_MS) {
                core.api.player.state.first { s ->
                    val u = s?.item?.uri
                    u == itemUri || (u != null && u != before && !s.isPaused) || !isLatest()
                }
            }
            if (moved != null || !isLatest()) return
            if (attempt == 0) {
                Log.w(SongPlayerConst.TAG, "play of $itemUri not taken: sent again")
                play()
            }
        }
    }

    private fun jamFollowUp(wantPaused: Boolean) {
        val jam = core.api.jam.session.value ?: return
        if (jam.isHost || jam.listensHere) return
        core.scope.launch {
            delay(JAM_FOLLOW_MS)
            if (core.playing == wantPaused) return@launch
            withTimeoutOrNull(SongPlayerConst.RECONCILE_READ_MS) {
                runCatching { MyspotiRuntime.spotify.player.refresh() }
                    .onFailure { if (it is CancellationException) throw it }
            }
            val s = core.api.player.state.value ?: return@launch
            if (s.isPaused == wantPaused || core.playing == wantPaused) return@launch
            AppLog.d("jam: the host did not ${if (wantPaused) "pause" else "play"} in ${JAM_FOLLOW_MS / 1000} s, sent again")
            transport(pullBack = false) { if (wantPaused) core.api.player.pause() else core.api.player.resume() }
        }
    }

    private fun scheduleEpisodeResumeCheck(uri: String) {
        if (!core.isEpisodeUri(uri)) return
        core.scope.launch {
            delay(SongPlayerConst.EPISODE_RESUME_CHECK_MS)
            if (!core.playing || LocalPlayer.active.value) return@launch
            val s = core.api.player.state.value
            if (s?.item?.uri == uri && s.isPaused) {
                Log.i(SongPlayerConst.TAG, "episode resume not taken: playing $uri again (${SongPlayer.skipController.queueTag()})")
                val ctx = core.nowPlayingState.value.contextUri.ifBlank { uri }
                runCatching {
                    core.api.player.play(ctx, trackUri = uri.takeIf { ctx != it }, positionMs = SongPlayer.getCurrentPosition())
                }.onFailure { if (it is CancellationException) throw it }
            }
        }
    }

    fun clearSession() {
        transportGen.incrementAndGet()
        runningTransport?.cancel()
        seekSeq++
        seekJob?.cancel()
        seekUntil = 0L
        seekUri = ""
    }
}
