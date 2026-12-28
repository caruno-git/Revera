/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.os.SystemClock
import app.myspoti.api.PlayerState
import app.myspoti.api.Repeat
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.power.EnergySettings
import com.music.spotui.data.DataSaver
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.preferences.AutoplayPref
import com.music.spotui.data.preferences.LastSession
import com.music.spotui.data.preferences.Look
import com.music.spotui.data.preferences.LookPref
import com.music.spotui.video.MusicVideoController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * Applies incoming Spotify Web Player [PlayerState] snapshots onto [SongPlayerState],
 * runs hold reconciliation timers, tracks ad/stall transitions, and triggers lyrics/clip prefetches.
 */
internal class SongPlayerStateApplier(private val core: SongPlayerState) {

    val intentEnded = Runnable { reconcile() }
    val pendingEnded = Runnable { reconcile() }
    val commandSettled = Runnable { reconcile() }
    val seekEnded = Runnable { reconcile() }

    fun reconcileAfter(check: Runnable, ms: Long) {
        core.main.removeCallbacks(check)
        core.main.postDelayed(check, ms.coerceAtLeast(0L) + SongPlayerConst.RECONCILE_MARGIN_MS)
    }

    /**
     * Puts the screen back on what the page last said once a hold is over (a play or pause
     * wanted, a song shown before it plays).
     */
    fun reconcile() {
        fun leftAlone() = !core.acceptsSessionUpdates() ||
            LocalPlayer.active.value ||
            SongPlayer.spotifyWebBackend.hasTransportsInFlight()
        if (leftAlone()) return
        core.scope.launch {
            withTimeoutOrNull(SongPlayerConst.RECONCILE_READ_MS) {
                runCatching { MyspotiRuntime.spotify.player.refresh() }
                    .onFailure { if (it is CancellationException) throw it }
            }
            if (leftAlone()) return@launch
            val s = core.api.player.state.value
            if (s != null) {
                applyState(s)
                return@launch
            }
            if (core.playing) {
                core.playing = false
                core.bufferingState.value = false
                core.boundState?.updatePlayingState(false)
                SongPlayer.serviceBridge.pushNotification(null, core.boundState?.likeState?.value ?: false)
            }
        }
    }

    private fun waiting(s: PlayerState): Boolean =
        s.isBuffering || core.soundStalled || (core.playing && s.isPaused)

    private fun resolvePlaying(paused: Boolean): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now < core.wantPlayingUntil) {
            if (!paused) core.wantPlayingUntil = 0
            return true
        }
        if (now < core.wantPausedUntil) {
            if (paused) core.wantPausedUntil = 0
            return false
        }
        return !paused
    }

    fun onSoundStalled(on: Boolean) {
        if (YtmWebPlayback.active) return
        if (on == core.soundStalled) return
        core.positionMs = SongPlayer.getCurrentPosition()
        core.positionAt = SystemClock.elapsedRealtime()
        core.soundStalled = on
        if (LocalPlayer.active.value || core.pendingTrackId != null) return
        val s = core.api.player.state.value ?: return
        core.bufferingState.value = waiting(s)
        SongPlayer.serviceBridge.pushNotification(null, core.boundState?.likeState?.value ?: false)
        MusicVideoController.onAudioBuffering(core.bufferingState.value, core.currentTrackId)
    }

    fun onAdPlaying(on: Boolean) {
        if (YtmWebPlayback.active) return
        if (core.adState.value == on) return
        core.adState.value = on
        SongPlayer.serviceBridge.pushNotification(null, core.boundState?.likeState?.value ?: false)
    }

    fun applyState(s: PlayerState?) {
        if (s == null || YtmWebPlayback.active) return
        core.stateSeen = true
        if (LocalPlayer.active.value && SongPlayer.localBackend.engineWhileLocal(s)) return
        if (AccountSync.watchActive && AccountSync.holdsSpotify) {
            if (AccountSync.holdsSpotifyPage) AccountSync.listen.onProviderState(s)
            return
        }
        if (LastSession.engineStateIsStale(
                SongPlayer.sessionStore.savedSource,
                SongPlayer.sessionStore.savedAtMs,
                s.timestampMs,
                s.isPaused,
            )
        ) {
            return
        }
        if (s.item != null && !s.isPaused) SongPlayer.queueManager.restoredQueuePending = false
        if (SongPlayer.sessionStore.resumeWhenReady) {
            SongPlayer.sessionStore.resumeWhenReady = false
            if (s.isPaused) SongPlayer.spotifyWebBackend.transport { core.api.player.resume() }
        }
        val item = s.item
        val uri = item?.uri.orEmpty()
        if (uri.isNotEmpty()) core.lastPageUri = uri
        if (SongPlayer.routing && !LocalPlayer.active.value) return
        val id = core.trackIdOf(uri)
        val wasIntended = SongPlayer.spotifyWebBackend.engineIntended()
        val pending = core.pendingTrackId
        if (pending != null) {
            if (id == pending || core.pendingItemUri == uri || SystemClock.elapsedRealtime() > core.pendingUntil) {
                core.pendingTrackId = null
                core.pendingItemUri = null
            } else {
                return
            }
        }
        val wasPlaying = core.playing
        val wasBuffering = core.bufferingState.value
        val predicted = SongPlayer.getCurrentPosition()
        core.playing = resolvePlaying(s.isPaused)
        core.bufferingState.value = waiting(s)
        SpeakerKeepAlive.set(core.playing && SongPlayer.connectController.activeDevice.value == null)
        val lengthBefore = core.durationMs
        core.durationMs = item?.durationMs ?: 0L
        val reported = s.positionAt(System.currentTimeMillis())
        val seeking = SongPlayer.spotifyWebBackend.updateSeekHold(uri, s)
        if (!seeking && !(wasPlaying && core.playing && !wasBuffering && !core.bufferingState.value && abs(reported - predicted) < 1000)) {
            core.positionMs = reported
            core.positionAt = SystemClock.elapsedRealtime()
        }
        val leftId = core.trackIdOf(core.nowPlayingState.value.uri)
        val trackChanged = uri != core.nowPlayingState.value.uri
        if (item != null) {
            SongPlayer.playbackModes.handleRepeatOnceOnState(
                item.name,
                s.repeat,
                trackChanged,
                predicted,
                lengthBefore,
                reported,
                seeking,
            )
        }
        val prevNow = core.nowPlayingState.value
        SongPlayer.skipController.handleAutoplayOnState(s, item, uri, prevNow, wasPlaying, lengthBefore, predicted, reported)
        if (item != null && trackChanged && core.playing && !core.adState.value && uri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX)) {
            SongPlayer.playbackModes.skipHidden(id, uri)
        }
        core.currentContextUri = s.contextUri.orEmpty()
        if (item != null) core.currentTrackId = id
        SongPlayer.timers.onTrackUriObserved(uri)
        core.nowPlayingState.value = SongPlayer.NowPlaying(
            contextUri = s.contextUri.orEmpty(),
            contextName = s.contextName.orEmpty(),
            provider = item?.provider.orEmpty(),
            uri = uri,
            explicit = item?.explicit == true,
            albumUri = item?.album?.uri.orEmpty(),
            prev = s.previous?.let(core::songOf),
            next = s.next?.let(core::songOf),
        )
        val moved = trackChanged || (!wasPlaying && core.playing)
        if (moved || AccountSync.listen.waitsBack) {
            val intended = wasIntended || SongPlayer.spotifyWebBackend.engineIntended()
            core.main.post {
                if (!LocalPlayer.active.value && !SongPlayer.routing) {
                    AccountSync.listen.onProviderPlayback(s, moved, intended)
                }
            }
        }
        if (MixedPlaylistQueue.active && !LocalPlayer.active.value) {
            core.main.post {
                MixedPlaylistQueue.onSpotifyState(
                    uri = uri,
                    trackId = id,
                    provider = item?.provider.orEmpty(),
                    isPaused = s.isPaused,
                    wasPlaying = wasPlaying,
                    positionMs = reported,
                    predictedMs = predicted,
                    durationMs = lengthBefore.takeIf { it > 0L } ?: core.durationMs,
                )
            }
        }
        SongPlayer.extensionRouter.checkResumeAfterPull(s, uri)
        val state = core.boundState ?: return
        SongPlayer.playbackModes.applyStateShuffle(state, s.contextUri.orEmpty(), uri, s.shuffle)
        SongPlayer.playbackModes.applyStateSpeed(uri, s.speed)
        SongPlayer.playbackModes.applyStateRepeat(state, s.repeat)
        if (item == null) {
            state.updatePlayingState(core.playing)
            SongPlayer.serviceBridge.pushNotification(null, state.likeState.value)
            return
        }
        val liked = SongPlayer.libraryStore.likedFor(uri, SongPlayer.libraryStore.library[uri] ?: false)
        state.likeState.value = liked
        val song = core.songOf(item)
        state.updateSongState(
            coverUri = song.coverUri,
            title = song.title,
            singer = song.singer,
            playingState = core.playing,
            songId = song.id,
            songIndex = state.queue.value.indexOfFirst { it.id == song.id }.coerceAtLeast(0),
            album = song.album,
        )
        SongPlayer.serviceBridge.pushNotification(song, liked)
        SongPlayer.sessionStore.saveLastTrack(
            song,
            uri,
            liked,
            s.contextUri.orEmpty(),
            s.contextName.orEmpty(),
            queue = SongPlayer.queueManager.spotifyQueueOf(id),
        )
        SongPlayer.playbackModes.trackListen(uri, song, ListenHistory.Source.SPOTIFY, core.playing)
        if (!core.adState.value && uri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX)) {
            MobileAutoplay.onPlaybackObserved(song, core.playing, core.bufferingState.value, reported, core.durationMs)
            if (!LocalPlayer.active.value && !YtmWebPlayback.active && !MixedPlaylistQueue.active &&
                SongPlayer.connectController.activeDevice.value == null &&
                core.api.jam.session.value == null &&
                AutoplayPref.on && !DataSaver.active &&
                s.repeat == Repeat.OFF && SongPlayer.playbackModes.repeatMode.value == LocalRepeat.OFF &&
                core.playing && SongPlayer.queueManager.nonAutoplayUpcomingCount() in 0..1
            ) {
                MobileAutoplay.prewarmForTail(song, s.contextUri, SongPlayer.queueManager.upcomingTailSongs(song))
            }
        }
        if (!trackChanged && SongPlayer.libraryStore.library[uri] == null) {
            SongPlayer.libraryStore.refreshCurrentLiked(fromState = true)
        }
        if (trackChanged) {
            SongPlayer.libraryStore.refreshCurrentLiked()
            SongPlayer.connectController.refreshDevice()
            if (core.playing && !core.adState.value && !MixedPlaylistQueue.active) {
                core.main.post {
                    if (core.nowPlayingState.value.uri == uri) {
                        SongPlayer.extensionRouter.backToExtensions(
                            song,
                            leftId,
                            SongPlayer.queueManager.upcomingSongs(song),
                            spotifyFirst = false,
                        ) {
                            SongPlayer.spotifyWebBackend.intendPlaying()
                            core.playing = true
                            SongPlayer.spotifyWebBackend.transport { core.api.player.resume() }
                        }
                    }
                }
            }
        }
        applyPostStatePrefetches(song)
    }

    private fun applyPostStatePrefetches(song: SongsModel) {
        val mv = MusicVideoController
        mv.onAudioBuffering(core.bufferingState.value, song.spotifyTrackId)
        val clipsShown = LookPref.look == Look.CLASSIC
        if (clipsShown && !core.bufferingState.value && core.playing && mv.inForeground &&
            (mv.wantVideo || mv.hasPlayerScreen) && song.spotifyTrackId.isNotBlank()
        ) {
            MusicVideoController.prepare(song.spotifyTrackId, song.title, song.singer, core.durationMs)
        }
        val lookups = EnergySettings.state.value.policy.allowBackgroundLookups
        if (!core.bufferingState.value && core.playing && lookups && (mv.inForeground || !DataSaver.metered)) {
            LyricsApi.prefetch(
                SongPlayer.serviceBridge.lyricsTrack(song),
                then = core.nowPlayingState.value.next?.let(SongPlayer.serviceBridge::lyricsTrack),
            )
        }
        if (!core.bufferingState.value && core.playing && mv.inForeground && lookups) {
            if (clipsShown && (mv.wantVideo || mv.hasPlayerScreen) && !MyspotiRuntime.host.licenseLimited()) {
                core.nowPlayingState.value.next?.takeIf { it.spotifyTrackId.isNotBlank() && it.durationMs > 0 }?.let {
                    mv.prefetch(it.spotifyTrackId, it.title, it.singer, it.durationMs.toLong())
                }
            }
        }
    }
}
