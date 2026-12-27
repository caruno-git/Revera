package com.music.spotui.di

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.cast.CastPlayback
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.preferences.HiddenSongs

/**
 * Manages local repeat modes (off, repeat all, repeat one, repeat once), hidden-track skipping,
 * start-at-zero guards, and Cast end-of-track repeat advancement for [LocalPlayer].
 */
internal class LocalPlayerRepeatPolicy(
    private val isActive: () -> Boolean,
    private val mainPlayer: () -> ExoPlayer?,
    private val currentTrack: () -> LocalTrack?,
    private val trackAt: (Int) -> LocalTrack?,
    private val trackCount: () -> Int,
    private val spotifyIdOf: (LocalTrack) -> String,
    private val onEndFade: () -> Unit,
    private val onNext: () -> Unit,
    private val onContinueIfLast: (ExoPlayer) -> Unit,
    private val onPrefetchNext: (ExoPlayer) -> Unit,
    private val onAtEnd: (ExoPlayer) -> Boolean,
    private val log: (String) -> Unit,
) {
    /** SongPlayer.repeatMode mirrored here (0 off, 1 all, 2 one, 3 once; see [LocalRepeat]). */
    var repeat: Int = LocalRepeat.OFF
        private set

    /** The song currently executing its single replay under [LocalRepeat.ONCE]. */
    private var replaying: LocalTrack? = null

    /** Consecutive hidden ("Not interested") tracks skipped automatically. */
    private var hiddenRun = 0

    fun resetForNewSession(p: ExoPlayer) {
        replaying = null
        repeat = SongPlayer.repeatMode.value
        applyRepeat(p)
    }

    fun setRepeatMode(mode: Int) {
        repeat = mode
        if (mode != LocalRepeat.ONCE) replaying = null
        mainPlayer()?.let {
            applyRepeat(it)
            if (isActive()) {
                onContinueIfLast(it)
                onPrefetchNext(it)
            }
        }
    }

    /** True when the current song will replay at its end (repeat one/once or single-song repeat all). */
    fun repeatsCurrent(): Boolean = mainPlayer()?.let { p ->
        isActive() && !CastPlayback.active &&
            LocalRepeat.atEnd(effectiveRepeat(), p.mediaItemCount, replayedNow()) == LocalRepeat.End.REPLAY
    } == true

    private fun replayedNow(): Boolean = replaying != null && replaying === currentTrack()

    /** Manual transport navigation cancels repeat-once because it applied only to the departing track. */
    fun cancelOnce(why: String) {
        if (repeat != LocalRepeat.ONCE) return
        log("repeat once: cancelled ($why), back to off")
        SongPlayer.setRepeatMode(LocalRepeat.OFF)
    }

    private fun onceDone() {
        log("repeat once: ${currentTrack()?.title} replayed, back to off")
        replaying = null
        SongPlayer.setRepeatMode(LocalRepeat.OFF)
    }

    /** Guards against ExoPlayer advancing past an item that must replay under repeat mode. */
    fun wentPastRepeat(p: ExoPlayer, left: Int): Boolean {
        val t = trackAt(left) ?: return false
        if (CastPlayback.active || !isActive() || left == p.currentMediaItemIndex) return false
        when (LocalRepeat.atEnd(effectiveRepeat(), p.mediaItemCount, replaying === t)) {
            LocalRepeat.End.NEXT -> return false
            LocalRepeat.End.ONCE_DONE -> {
                log("repeat once: ${t.title} replayed, back to off")
                replaying = null
                SongPlayer.setRepeatMode(LocalRepeat.OFF)
                return false
            }
            LocalRepeat.End.REPLAY -> Unit
        }
        log("the player went on to item ${p.currentMediaItemIndex + 1} by itself while ${t.title} is to play again: put back on it, not followed")
        replay(p, left, p.currentPosition)
        return true
    }

    /** Configures ExoPlayer repeat and pause-at-end flags for the active queue and radio state. */
    @OptIn(UnstableApi::class)
    fun applyRepeat(p: ExoPlayer) {
        val mode = if (currentTrack()?.isRadio == true) LocalRepeat.OFF else repeat
        val effective = effectiveRepeat(mode)
        p.repeatMode = LocalRepeat.playerMode(effective, p.mediaItemCount)
        p.pauseAtEndOfMediaItems = LocalRepeat.loopsSong(effective, p.mediaItemCount)
    }

    /** Replays the current track from 0:00 if repeat demands it, notifying listen sync as a new play. */
    fun playAgain(p: ExoPlayer, seekAt: Long? = null): Boolean {
        if (CastPlayback.active || !isActive()) return false
        val end = LocalRepeat.atEnd(effectiveRepeat(), p.mediaItemCount, replayedNow())
        if (end == LocalRepeat.End.NEXT) return false
        if (seekAt == null && p.playWhenReady && p.playbackState != Player.STATE_ENDED) return true
        if (end == LocalRepeat.End.ONCE_DONE) {
            onceDone()
            if (seekAt != null) return false
            if (p.hasNextMediaItem()) {
                onEndFade()
                p.seekToNextMediaItem()
                p.play()
                return true
            }
            if (p.playbackState == Player.STATE_ENDED) return false
            p.play()
            return true
        }
        if (seekAt != null) log("seek to the end of ${currentTrack()?.title} ($seekAt ms): it ended, and plays again")
        replay(p, p.currentMediaItemIndex, seekAt ?: p.currentPosition)
        return true
    }

    private fun replay(p: ExoPlayer, index: Int, endedAt: Long) {
        onEndFade()
        if (repeat == LocalRepeat.ONCE) replaying = trackAt(index)
        p.seekTo(index, 0L)
        p.play()
        log("repeat: ${currentTrack()?.title} plays again from ${p.currentPosition} ms (it ended at $endedAt ms)")
        AccountSync.listen.onLocalRepeat()
    }

    /** Ensures auto-transitioned or repeated items start cleanly at 0:00. */
    fun startsAtZero(p: ExoPlayer) {
        val at = p.currentPosition
        if (p.currentMediaItemIndex == 0 && p.mediaItemCount > 1 && repeat == LocalRepeat.ALL) {
            log("repeat: the queue plays again from ${currentTrack()?.title} at $at ms")
        }
        if (!LocalRepeat.startedLate(at)) return
        log("${currentTrack()?.title} started at $at ms, not at its start: moved to 0 ms")
        p.seekTo(0L)
    }

    /** Skips tracks marked "Not interested" during automatic advancement, bounded to one queue pass. */
    fun skipHidden(p: ExoPlayer, reason: Int): Boolean {
        val t = currentTrack()
        if (t == null || !HiddenSongs.isHidden(spotifyIdOf(t))) {
            hiddenRun = 0
            return false
        }
        val ours = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
            (hiddenRun > 0 && reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        if (!ours || hiddenRun >= trackCount() || !p.hasNextMediaItem()) {
            hiddenRun = 0
            return false
        }
        hiddenRun++
        log("skipped ${t.title}: hidden (not interested)")
        onNext()
        return true
    }

    /** Advances or replays the Cast queue when the remote Cast device finishes the active item. */
    fun castFinished() {
        val p = mainPlayer() ?: return
        val end = LocalRepeat.atEnd(effectiveRepeat(), p.mediaItemCount, replayedNow())
        if (end == LocalRepeat.End.ONCE_DONE) onceDone()
        when {
            end == LocalRepeat.End.REPLAY -> {
                if (repeat == LocalRepeat.ONCE) replaying = currentTrack()
                CastPlayback.replay()
            }
            p.hasNextMediaItem() -> {
                val before = currentTrack()
                p.seekToNextMediaItem()
                if (currentTrack() === before) CastPlayback.replay()
            }
            else -> onAtEnd(p)
        }
    }

    private fun effectiveRepeat(mode: Int = repeat): Int =
        if (MixedPlaylistQueue.active && mode == 1) 0 else mode
}
