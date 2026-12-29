/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.os.SystemClock
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.music.spotui.cast.CastPlayback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.pow

/**
 * Owns sleep timer (timed fade-out & end-of-track pause) and A-B loop state and timers.
 */
internal class SongPlayerTimers(private val core: SongPlayerState) {

    // -- Sleep timer --
    private val _sleepEndsAt = mutableStateOf<Long?>(null) // elapsedRealtime, or -1 = end of track
    val sleepEndsAt: State<Long?> get() = _sleepEndsAt

    private val sleepRunnable = Runnable {
        _sleepEndsAt.value = null
        // The fade ends in the pause itself.
        if (sleepFade?.isActive != true) SongPlayer.pauseSilentlyInternal()
    }
    private val sleepFadeRunnable = Runnable { startSleepFade() }
    private var sleepFade: Job? = null
    private var sleepTrackId: String? = null

    /** "End of track": pauses just before the item ends, or as soon as another one plays. */
    private val endOfTrackWatch = object : Runnable {
        override fun run() {
            val t = sleepTrackId ?: return
            val uri = core.nowPlayingState.value.uri.ifBlank { core.currentTrackId }
            val duration = SongPlayer.getDuration()
            val moved = uri.isNotBlank() && uri != t
            val atEnd = duration > 0 && SongPlayer.isPlaying() &&
                SongPlayer.getCurrentPosition() >= duration - SongPlayerConst.END_OF_TRACK_MARGIN_MS
            if (moved || atEnd) {
                sleepTrackId = null
                _sleepEndsAt.value = null
                SongPlayer.pauseSilentlyInternal()
                return
            }
            core.main.postDelayed(this, 250)
        }
    }

    /** [minutes] null = off, 0 = at the end of the current track. */
    fun setSleepTimer(minutes: Int?) {
        core.main.removeCallbacks(sleepRunnable)
        core.main.removeCallbacks(sleepFadeRunnable)
        core.main.removeCallbacks(endOfTrackWatch)
        sleepFade?.cancel()
        sleepFade = null // a fade under way ends with the volume back, the song going on
        sleepTrackId = null
        when {
            minutes == null -> _sleepEndsAt.value = null
            minutes == 0 -> {
                // Any source (song, episode, local file, repeat one): the uri and the clock.
                sleepTrackId = core.nowPlayingState.value.uri.ifBlank { core.currentTrackId }
                _sleepEndsAt.value = -1L
                core.main.removeCallbacks(endOfTrackWatch)
                core.main.post(endOfTrackWatch)
            }
            else -> {
                _sleepEndsAt.value = SystemClock.elapsedRealtime() + minutes * 60_000L
                core.main.postDelayed(sleepRunnable, minutes * 60_000L)
                core.main.postDelayed(
                    sleepFadeRunnable,
                    (minutes * 60_000L - SongPlayerConst.SLEEP_FADE_MS).coerceAtLeast(0L),
                )
            }
        }
    }

    /**
     * The last [SongPlayerConst.SLEEP_FADE_MS] of a timed sleep timer: the volume goes down along
     * the ear's curve and the song is paused at the end of the timer, the volume back for the next
     * play. Spotify songs use the pause's own ramp ([app.myspoti.api.Player.pauseSlowly]), the
     * others the player's volume.
     */
    private fun startSleepFade() {
        if (!SongPlayer.isPlaying()) return
        sleepFade?.cancel()
        sleepFade = core.scope.launch {
            if (LocalPlayer.active.value) {
                fadeLocalOut(SongPlayerConst.SLEEP_FADE_MS)
                return@launch
            }
            runCatching { core.api.player.pauseSlowly(SongPlayerConst.SLEEP_FADE_MS) }
                .onFailure { if (it is CancellationException) throw it }
            if (core.playing) {
                _sleepEndsAt.value = null
                SongPlayer.pauseSilentlyInternal(send = false)
            }
        }
    }

    private suspend fun fadeLocalOut(ms: Long) {
        val cast = CastPlayback.active
        val base = if (cast) CastPlayback.volume.floatValue else 1f
        fun set(gain: Float) = if (cast) CastPlayback.setVolume(base * gain) else LocalPlayer.setGain(gain)
        val startedAt = SystemClock.elapsedRealtime()
        try {
            while (true) {
                if (!SongPlayer.isPlaying()) return // paused meanwhile: only the volume to put back
                val t = ((SystemClock.elapsedRealtime() - startedAt).toFloat() / ms).coerceIn(0f, 1f)
                if (t >= 1f) break
                set(10.0.pow(-2.0 * t).toFloat()) // 1 down to -40 dB
                delay(if (cast) 1_000L else 250L)
            }
            _sleepEndsAt.value = null
            SongPlayer.pauseSilentlyInternal()
            delay(300) // the tail of the buffer is not heard at the old level
        } finally {
            withContext(NonCancellable) { set(1f) }
        }
    }

    // -- A-B loop --
    private val _abLoop = mutableStateOf(SongPlayer.AbLoopState())
    val abLoop: State<SongPlayer.AbLoopState> get() = _abLoop
    private var lastAbSeekAt = 0L

    private val abLoopWatch = object : Runnable {
        override fun run() {
            val st = _abLoop.value
            if (!st.active) return
            val uri = core.nowPlayingState.value.uri
            if (uri.isNotBlank() && st.trackUri.isNotBlank() && uri != st.trackUri) {
                clearAbLoop()
                return
            }
            val a = st.aMs ?: return
            val b = st.bMs ?: return
            val now = SystemClock.elapsedRealtime()
            if (SongPlayer.isPlaying() && now - lastAbSeekAt > 350L && SongPlayer.getCurrentPosition() >= b) {
                lastAbSeekAt = now
                SongPlayer.seekTo(a)
            }
            core.main.postDelayed(this, 150L)
        }
    }

    fun onTrackUriObserved(uri: String) {
        val trackUri = _abLoop.value.trackUri
        if (trackUri.isNotBlank() && uri.isNotBlank() && uri != trackUri) {
            clearAbLoop()
        }
    }

    fun setAbLoopA(ms: Long) {
        val uri = core.nowPlayingState.value.uri
        if (uri.isBlank()) return
        val cur = _abLoop.value.takeIf { it.trackUri == uri } ?: SongPlayer.AbLoopState(uri)
        val clamped = ms.coerceAtLeast(0L)
        val b = cur.bMs?.takeIf { it > clamped + 200L }
        _abLoop.value = SongPlayer.AbLoopState(uri, clamped, b)
        core.main.removeCallbacks(abLoopWatch)
        if (_abLoop.value.active) core.main.post(abLoopWatch)
    }

    fun setAbLoopB(ms: Long) {
        val uri = core.nowPlayingState.value.uri
        if (uri.isBlank()) return
        val cur = _abLoop.value.takeIf { it.trackUri == uri } ?: SongPlayer.AbLoopState(uri)
        val a = cur.aMs ?: 0L
        val clamped = ms.coerceAtLeast(a + 200L).let {
            if (core.durationMs > 0L) it.coerceAtMost(core.durationMs) else it
        }
        _abLoop.value = SongPlayer.AbLoopState(uri, a, clamped)
        core.main.removeCallbacks(abLoopWatch)
        core.main.post(abLoopWatch)
    }

    fun nudgeAbLoopA(deltaMs: Long) {
        val cur = _abLoop.value
        val a = cur.aMs ?: return
        val next = (a + deltaMs).coerceAtLeast(0L)
        val limit = cur.bMs?.let { it - 200L } ?: (core.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE)
        _abLoop.value = cur.copy(aMs = next.coerceAtMost(limit))
    }

    fun nudgeAbLoopB(deltaMs: Long) {
        val cur = _abLoop.value
        val b = cur.bMs ?: return
        val min = (cur.aMs ?: 0L) + 200L
        val max = core.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
        _abLoop.value = cur.copy(bMs = (b + deltaMs).coerceIn(min, max))
    }

    fun clearAbLoop() {
        core.main.removeCallbacks(abLoopWatch)
        _abLoop.value = SongPlayer.AbLoopState()
    }

    fun clearSession() {
        _sleepEndsAt.value = null
        sleepFade?.cancel()
        sleepFade = null
        core.main.removeCallbacks(sleepFadeRunnable)
        core.main.removeCallbacks(sleepRunnable)
        core.main.removeCallbacks(endOfTrackWatch)
        sleepTrackId = null
        clearAbLoop()
    }
}
