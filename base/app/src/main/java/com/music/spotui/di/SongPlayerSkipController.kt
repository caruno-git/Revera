/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.os.SystemClock
import android.util.Log
import app.myspoti.api.NowPlaying as ApiNowPlaying
import app.myspoti.api.PlayerState
import app.myspoti.api.Repeat
import app.myspoti.engine.R
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.DataSaver
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.AutoplayPref
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * Coordinates Spotify skip-burst coalescing, skip verification, and web autoplay radio transitions.
 */
internal class SongPlayerSkipController(private val core: SongPlayerState) {

    private companion object {
        const val BURST_VERIFY_MS = 2_500L
    }

    /** Hands out the tokens of [showSkipTarget]; 0 is never one. */
    private var skipShownSeq = 0
    /** The skip whose song is pending on screen; 0 when the pending song is not a skip's (a pick). */
    var pendingSkip: Int = 0
        private set
    /** When the last skip command left. */
    private var skipSentAt = 0L

    /** When the last "next" tap came, the queue as it was at the first one, and the taps since. */
    private var burstAt = 0L
    private var burstUpcoming: List<ApiNowPlaying> = emptyList()
    private var burstTaps = 0
    var pendingSkips: Int = 0
        private set

    private var burstTarget: ApiNowPlaying? = null
    private var burstContext = ""
    private var burstSeq = 0

    /** Bumped by every user transport action (tap or pick); [verifyBurst] only runs if it did not move since it was scheduled. */
    var tapSeq: Int = 0
        private set
    private var verifyTap = 0

    /** The autoplay item already paused on, so it is paused once, not on every state. */
    private var autoplayHandledUri = ""
    /** The server autoplay track already intercepted and replaced with Revera Fusion. */
    private var autoplayInterceptedUri = ""
    private var webAutoplayJob: Job? = null
    private var webAutoplaySeq = 0L
    private var webAutoplaySeed = ""
    private var webAutoplayAt = 0L
    @Volatile private var lastPlayableTailUri = ""
    @Volatile private var lastPlayableTailCtx = ""

    private val sendSkips = Runnable {
        if (pendingSkips <= 0) return@Runnable
        pendingSkips = 0
        skipSentAt = SystemClock.elapsedRealtime()
        val target = burstUpcoming.getOrNull(burstTaps - 1)
        AppLog.d("next taps merged: $burstTaps skips${if (target != null) " in one jump to ${target.name}" else ", sent as a plain next"}")
        val shown = pendingSkip
        SongPlayer.spotifyWebBackend.transport(
            waitReady = !core.stateSeen,
            checkAfter = true,
            pullBack = false,
            done = { ok -> skipDone(shown, ok) },
        ) {
            if (target == null) core.api.player.next() else core.api.player.skipTo(target)
        }
        if (target != null && (!NativeAudio.on || SongPlayer.connectController.activeDevice.value != null)) {
            burstTarget = target
            burstContext = core.nowPlayingState.value.contextUri
            burstSeq++
            verifyTap = tapSeq
            core.main.removeCallbacks(verifyBurst)
            core.main.postDelayed(verifyBurst, BURST_VERIFY_MS)
        }
    }

    private val verifyBurst = Runnable {
        val t = burstTarget ?: return@Runnable
        burstTarget = null
        if (NativeAudio.on && SongPlayer.connectController.activeDevice.value == null) return@Runnable
        val seq = burstSeq
        val tap = verifyTap
        if (tap != tapSeq || SystemClock.elapsedRealtime() - burstAt < BURST_VERIFY_MS || !core.playing) return@Runnable
        if (core.lastPageUri == t.uri || burstContext.isBlank()) return@Runnable
        Log.d(SongPlayerConst.TAG, "skips landed on ${core.lastPageUri}, not ${t.name}: playing it (${queueTag()})")
        AppLog.d("skips landed on another song than ${t.name}: it is played by name")
        if (t.provider == "queue") return@Runnable
        val order = SongPlayer.playbackModes.playedOrder?.takeIf { it.first == burstContext }?.second
        SongPlayer.spotifyWebBackend.transport {
            if (seq == burstSeq && tap == tapSeq) core.api.player.play(burstContext, t.uri, order = order)
        }
    }

    fun clearPendingSkip() {
        pendingSkip = 0
    }

    fun markSkipSent(now: Long) {
        skipSentAt = now
    }

    fun canBackToExtensionsOnNext(): Boolean =
        pendingSkips == 0 && (NativeAudio.on || SystemClock.elapsedRealtime() - skipSentAt >= SongPlayerConst.MIN_SKIP_GAP_MS)

    /**
     * A previous counts as -1 in the burst. Skips still waiting to be sent just lose one.
     * Returns true when the previous was absorbed by the pending burst.
     */
    fun absorbPreviousIntoBurst(): Boolean {
        if (pendingSkips <= 0) return false
        pendingSkips--
        burstTaps--
        tapSeq++
        burstAt = SystemClock.elapsedRealtime()
        if (pendingSkips == 0) core.main.removeCallbacks(sendSkips)
        return true
    }

    fun sendNext() {
        SongPlayer.spotifyWebBackend.intendPlaying()
        tapSeq++
        val now = SystemClock.elapsedRealtime()
        if (SongPlayer.nativeDrmBackend.isLocalNativeActive()) {
            SongPlayer.nativeDrmBackend.dispatchNext(now)
            return
        }
        val curUri = core.nowPlayingState.value.uri
        if (!LocalPlayer.active.value && !YtmWebPlayback.active && !MixedPlaylistQueue.active &&
            SongPlayer.connectController.activeDevice.value == null &&
            core.api.jam.session.value == null &&
            AutoplayPref.on &&
            !DataSaver.active &&
            SongPlayer.playbackModes.repeatMode.value == LocalRepeat.OFF &&
            curUri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX) &&
            !SongPlayer.queueManager.hasNonAutoplayUpcomingPlayable() &&
            startWebAutoplayRadio(
                curUri,
                core.nowPlayingState.value.contextUri,
                fromNext = true,
                seedSong = SongPlayer.queueManager.engineQueue.value.current,
            )
        ) {
            return
        }
        val sinceSent = now - skipSentAt
        if (now - burstAt > SongPlayerConst.SKIP_BURST_MS && sinceSent >= SongPlayerConst.MIN_SKIP_GAP_MS) {
            burstAt = now
            burstUpcoming = SongPlayer.queueManager.apiQueue?.let { it.queued + it.nextUp }.orEmpty()
            burstTaps = 1
            pendingSkips = 0
            skipSentAt = now
            core.positionMs = 0L
            core.positionAt = now
            val shown = showSkipTarget()
            val tappedOn = core.api.player.state.value?.item?.uri
            SongPlayer.spotifyWebBackend.transport(
                waitReady = !core.stateSeen,
                checkAfter = true,
                pullBack = false,
                done = { ok -> skipDone(shown, ok) },
            ) {
                val cur = core.api.player.state.value?.item?.uri
                if (tappedOn != null && cur != null && cur != tappedOn) {
                    AppLog.d("next not sent: the song it was tapped on had already ended")
                    return@transport
                }
                core.api.player.next()
            }
            return
        }
        burstAt = now
        if (burstTaps == 0 || burstUpcoming.isEmpty()) {
            burstUpcoming = SongPlayer.queueManager.apiQueue?.let { it.queued + it.nextUp }.orEmpty()
            burstTaps = 0
        }
        burstTaps++
        pendingSkips++
        showSkipTarget()
        core.main.removeCallbacks(sendSkips)
        core.main.postDelayed(sendSkips, maxOf(SongPlayerConst.SKIP_BURST_MS, SongPlayerConst.MIN_SKIP_GAP_MS - sinceSent))
    }

    private fun showSkipTarget(): Int {
        val token = ++skipShownSeq
        val n = if (burstTaps <= 1) {
            core.nowPlayingState.value.next
        } else {
            burstUpcoming.getOrNull(burstTaps - 1)?.let(core::songOf)
        }
        if (n == null) {
            core.pendingTrackId = null
            core.pendingItemUri = null
            pendingSkip = 0
            return 0
        }
        SongPlayer.spotifyWebBackend.markPending(n.spotifyTrackId, holdMs = SongPlayerConst.SKIP_PENDING_MAX_MS)
        pendingSkip = token
        core.boundState?.updateSongState(n.coverUri, n.title, n.singer, true, n.id, 0, n.album)
        core.durationMs = n.durationMs.toLong()
        SongPlayer.serviceBridge.pushNotification(n, false)
        return token
    }

    private fun skipDone(token: Int, ok: Boolean) {
        if (token == 0 || token != pendingSkip || core.pendingTrackId == null) return
        if (ok) {
            val now = SystemClock.elapsedRealtime()
            core.pendingUntil = minOf(core.pendingUntil, now + SongPlayerConst.SKIP_ANSWERED_MS)
            SongPlayer.spotifyWebBackend.schedulePendingReconcile(core.pendingUntil - now)
            return
        }
        Log.w(SongPlayerConst.TAG, "skip not taken by the page: the screen shows what it plays")
        pendingSkip = 0
        core.pendingTrackId = null
        core.pendingItemUri = null
        SongPlayer.stateApplier.applyState(core.api.player.state.value)
    }

    fun cancelBurst() {
        tapSeq++
        pendingSkips = 0
        burstTarget = null
        burstTaps = 0
        burstAt = 0L
        burstUpcoming = emptyList()
        core.main.removeCallbacks(sendSkips)
        core.main.removeCallbacks(verifyBurst)
    }

    /** "shuffle=..., next=[...]": the page's shuffle flag and the first upcoming songs, for the play logs. */
    fun queueTag(): String {
        val up = SongPlayer.queueManager.apiQueue?.let { it.queued + it.nextUp }.orEmpty()
            .take(5)
            .joinToString { it.name.take(30) }
        return "shuffle=${core.api.player.state.value?.shuffle} next=[$up]"
    }

    fun updatePlayableTailFromQueue(currentQueueUri: String, hasUpcoming: Boolean) {
        if (currentQueueUri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX)) {
            if (!hasUpcoming) {
                lastPlayableTailUri = currentQueueUri
                lastPlayableTailCtx = core.currentContextUri
            } else if (currentQueueUri == lastPlayableTailUri) {
                lastPlayableTailUri = ""
            }
        }
    }

    fun cancelWebAutoplay() {
        lastPlayableTailUri = ""
        webAutoplaySeq++
        webAutoplayJob?.cancel()
    }

    fun handleAutoplayOnState(
        s: PlayerState,
        item: ApiNowPlaying?,
        uri: String,
        prevNow: SongPlayer.NowPlaying,
        wasPlaying: Boolean,
        lengthBefore: Long,
        predicted: Long,
        reported: Long,
    ) {
        // Autoplay off: stop once, when the player moves on to a track it picked itself (tracks only, B11).
        if (item != null && item.provider == "autoplay" && uri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX) && !AutoplayPref.on) {
            if (!s.isPaused && uri != autoplayHandledUri) {
                autoplayHandledUri = uri
                SongPlayer.pauseSilentlyInternal()
            }
        } else if (item?.provider != "autoplay") {
            autoplayHandledUri = ""
        }
        // Autoplay on: intercept Spotify's server-side autoplay (which dumps into Liked Songs) and run Revera Fusion.
        if (item != null && item.provider == "autoplay" && uri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX) &&
            AutoplayPref.on && !DataSaver.active &&
            s.repeat == Repeat.OFF && SongPlayer.playbackModes.repeatMode.value == LocalRepeat.OFF &&
            !LocalPlayer.active.value && !YtmWebPlayback.active && !MixedPlaylistQueue.active &&
            SongPlayer.connectController.activeDevice.value == null &&
            core.api.jam.session.value == null &&
            !s.isPaused && uri != autoplayInterceptedUri
        ) {
            autoplayInterceptedUri = uri
            val seedUri = prevNow.uri.takeIf { it.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX) } ?: uri
            val seedCtx = prevNow.contextUri.ifBlank { s.contextUri.orEmpty() }
            val seedSong = SongPlayer.queueManager.engineQueue.value.current
                ?.takeIf { SongPlayerConst.SPOTIFY_TRACK_PREFIX + it.spotifyTrackId == seedUri }
                ?: core.songOf(item)
            AppLog.d("autoplay intercept: server autoplay $uri replaced by Revera Fusion (seed=$seedUri)")
            startWebAutoplayRadio(seedUri, seedCtx, fromNext = false, seedSong = seedSong, forceReplace = true)
            return
        } else if (item?.provider != "autoplay") {
            autoplayInterceptedUri = ""
        }
        val nowMs = SystemClock.elapsedRealtime()
        val noUpcoming = !SongPlayer.queueManager.hasNonAutoplayUpcomingPlayable()
        if (!s.isPaused && wasPlaying && noUpcoming && prevNow.uri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX)) {
            lastPlayableTailUri = prevNow.uri
            lastPlayableTailCtx = prevNow.contextUri
        }
        val tailSeed = when {
            lastPlayableTailUri.isNotEmpty() && (prevNow.uri == lastPlayableTailUri || uri == lastPlayableTailUri) -> lastPlayableTailUri
            else -> ""
        }
        val tailCtx = if (tailSeed == prevNow.uri && prevNow.contextUri.isNotBlank()) prevNow.contextUri else lastPlayableTailCtx
        val nearPrevEnd = lengthBefore > 0L && (predicted >= lengthBefore - 15_000L || reported >= lengthBefore - 5_000L)
        val endedToStart = s.isPaused &&
            nowMs >= core.wantPausedUntil &&
            s.repeat == Repeat.OFF && SongPlayer.playbackModes.repeatMode.value == LocalRepeat.OFF &&
            !LocalPlayer.active.value && !YtmWebPlayback.active && !MixedPlaylistQueue.active && !NativeAudio.on &&
            SongPlayer.connectController.activeDevice.value == null &&
            core.api.jam.session.value == null &&
            AutoplayPref.on &&
            !DataSaver.active &&
            tailSeed.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX) &&
            (
                (uri != tailSeed && tailCtx.isNotBlank() && s.contextUri == tailCtx && reported <= 5_000L) ||
                    (uri == tailSeed && nearPrevEnd && (reported <= 5_000L || reported >= lengthBefore - 5_000L))
                )
        if (endedToStart) {
            lastPlayableTailUri = ""
            startWebAutoplayRadio(
                tailSeed,
                tailCtx,
                fromNext = false,
                seedSong = SongPlayer.queueManager.engineQueue.value.current,
            )
        }
    }

    fun startWebAutoplayRadio(
        seedUri: String,
        fallbackContextUri: String,
        fromNext: Boolean,
        seedSong: SongsModel? = null,
        forceReplace: Boolean = false,
    ): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (!fromNext && !forceReplace && seedUri == webAutoplaySeed && now - webAutoplayAt < 15_000L) return false
        webAutoplaySeed = seedUri
        webAutoplayAt = now
        val seq = ++webAutoplaySeq
        webAutoplayJob?.cancel()
        core.bufferingState.value = true
        AppLog.d("autoplay: starting Fusion radio for $seedUri (fromNext=$fromNext, intercept=$forceReplace)")
        webAutoplayJob = core.scope.launch {
            try {
                val tail = SongPlayer.queueManager.upcomingTailSongs(seedSong)
                val fused = withTimeout(10_000L) {
                    MobileAutoplay.resolveRadioBatch(seedUri, seedSong, fallbackContextUri, queueTail = tail)
                }
                if (fused != null) {
                    val (stationUri, batch) = fused
                    val uris = batch.mapNotNull { t ->
                        t.spotifyTrackId.takeIf(String::isNotBlank)?.let { SongPlayerConst.SPOTIFY_TRACK_PREFIX + it }
                    }
                    if (uris.isNotEmpty()) {
                        val radioTitle = Graph.app.getString(
                            R.string.song_radio_name,
                            seedSong?.title?.ifBlank { null } ?: batch.first().title,
                        )
                        core.main.post {
                            if (webAutoplaySeq != seq) return@post
                            if (!AutoplayPref.on ||
                                LocalPlayer.active.value || YtmWebPlayback.active ||
                                SongPlayer.connectController.activeDevice.value != null
                            ) {
                                core.bufferingState.value = false
                                return@post
                            }
                            if (!fromNext && !forceReplace && core.playing) return@post
                            SongPlayer.registerContextName(stationUri, radioTitle)
                            AppLog.d("autoplay: playing ${uris.first()} in $stationUri (${uris.size} tracks)")
                            SongPlayer.playSong(
                                uris.first(),
                                contextUri = stationUri,
                                order = uris,
                                songs = batch,
                                askExtensions = false,
                            )
                        }
                        return@launch
                    }
                }
                val radio = withTimeout(10_000L) {
                    MyspotiRuntime.spotify.extras.radio(seedUri)
                        ?: fallbackContextUri.takeIf { it.startsWith("spotify:playlist:") }
                            ?.let { MyspotiRuntime.spotify.extras.radio(it) }
                } ?: error("radio unavailable")
                val tracks = withTimeout(10_000L) {
                    MyspotiRuntime.spotify.playlists.tracks(radio, 0, 30).items
                }.filter { it.uri != seedUri && it.uri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX) }
                val first = tracks.firstOrNull() ?: error("radio returned no next song")
                core.main.post {
                    if (webAutoplaySeq != seq) return@post
                    if (!AutoplayPref.on ||
                        LocalPlayer.active.value || YtmWebPlayback.active ||
                        SongPlayer.connectController.activeDevice.value != null
                    ) {
                        core.bufferingState.value = false
                        return@post
                    }
                    if (!fromNext && !forceReplace && core.playing) return@post
                    AppLog.d("autoplay fallback radio: playing ${first.uri} in $radio")
                    SongPlayer.playSong(first.uri, contextUri = radio, askExtensions = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.d("web autoplay failed: ${e.javaClass.simpleName}: ${e.message}")
                core.main.post {
                    if (webAutoplaySeq != seq) return@post
                    core.bufferingState.value = false
                    if (forceReplace) return@post
                    val tailPos = (core.durationMs - SongPlayerConst.END_LEAD_MS).coerceAtLeast(0L)
                    AppLog.d("web autoplay fallback: playing $seedUri alone at ${tailPos}ms")
                    SongPlayer.playSong(
                        seedUri,
                        contextUri = seedUri,
                        positionMs = tailPos.takeIf { it > 0L },
                        askExtensions = false,
                        alone = true,
                    )
                }
            }
        }
        return true
    }

    fun resetForAccountChange() {
        pendingSkip = 0
        pendingSkips = 0
        skipShownSeq++
        autoplayInterceptedUri = ""
    }
}
