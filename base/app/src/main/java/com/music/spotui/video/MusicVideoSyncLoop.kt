package com.music.spotui.video

import androidx.compose.runtime.MutableState
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.myspoti.host.android.AppLog
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.OutputLag
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Keeps the video [ExoPlayer] aligned with the playing song: small drifts are corrected
 * via playback speed adjustments, larger drifts by seeking, with output-lag compensation.
 */
internal class MusicVideoSyncLoop(
    private val scope: CoroutineScope,
    private val host: Host,
) {
    internal interface Host {
        val state: MutableState<MusicVideoController.State>
        val on: MutableState<Boolean>
        val clipSound: MutableState<Boolean>
        fun isAppVisible(): Boolean
        fun currentTrackId(): String
        fun surfaceCount(): Int
        fun isWarmedWithSound(): Boolean
        fun currentPlayer(): ExoPlayer?
        fun onVideoDurationObserved(durationMs: Long)
    }

    private var syncJob: Job? = null

    /** The song is unheard on the phone: the clip's sound is what plays. */
    @Volatile private var hushed = false
    private var hushedFor = ""

    fun isRunning(): Boolean = syncJob?.isActive == true

    fun cancel() {
        syncJob?.cancel()
    }

    fun hush(enabled: Boolean) {
        val track = SongPlayer.currentTrackId
        if (enabled == hushed && (!enabled || hushedFor == track)) return
        hushed = enabled
        hushedFor = if (enabled) track else ""
        host.currentPlayer()?.volume = if (enabled) 1f else 0f
        AppLog.d(
            if (enabled) "clip sound: the clip is heard, the song plays on unheard"
            else "clip sound: the song is heard",
        )
    }

    /**
     * How late the sound is heard after the page plays it: Bluetooth delays it (reported: the clip
     * "out of sync from time to time" — with earbuds on). The picture follows what is heard.
     */
    fun outputLagMs(): Long {
        // The clip's own sound: picture and sound leave the same player, already together.
        if (hushed) return 0L
        return OutputLag.ms()
    }

    /** Keeps the video on the song: small drifts by speed, big ones by seeking. */
    fun start(player: ExoPlayer, initial: AudioAlign.TimeMap) {
        syncJob?.cancel()
        syncJob = scope.launch {
            while (isActive && host.on.value) {
                // The full map replaces the quick one when refinement finishes.
                val map = (host.state.value as? MusicVideoController.State.Ready)?.map ?: initial
                val playing = SongPlayer.isPlaying()
                val shown = playing && !SongPlayer.isBuffering && host.isAppVisible() &&
                    host.surfaceCount() > 0 && SongPlayer.activeDevice.value == null
                if (player.playWhenReady != shown) player.playWhenReady = shown
                // Clip sound: the song goes unheard only while the clip is really playing with its
                // sound; buffering, paused, an ad or anything else, the song is heard again at once.
                val sounding = shown && host.clipSound.value && host.isWarmedWithSound() &&
                    player.isPlaying && SongPlayer.currentTrackId == host.currentTrackId() && !SongPlayer.adPlaying &&
                    // The extension's own sound plays, not the engine's: nothing to hush.
                    !LocalPlayer.active.value
                hush(if (CLIP_SOUND_ENABLED) sounding else false)
                player.volume = if (hushed) 1f else 0f
                // The song's own speed (the local player's setting; Spotify's songs play at 1x): the clip keeps up with it.
                val rate = if (LocalPlayer.active.value) LocalPlayer.rate() else 1f
                if (!shown) {
                    player.applyClipSpeed(rate)
                    delay(SYNC_HIDDEN_POLL_MS)
                    continue
                }
                if (player.playbackState == Player.STATE_READY) {
                    if (player.duration > 0) host.onVideoDurationObserved(player.duration)
                    val target = map.toVideo((SongPlayer.getCurrentPosition() - outputLagMs()).coerceAtLeast(0))
                    val drift = player.currentPosition - target
                    applyDriftCorrection(player, target, drift, rate, playing)
                }
                delay(SYNC_ACTIVE_POLL_MS)
            }
        }
    }

    private fun applyDriftCorrection(
        player: ExoPlayer,
        target: Long,
        drift: Long,
        rate: Float,
        playing: Boolean,
    ) {
        when {
            // A seek holds the picture until the frame is decoded (a visible freeze,
            // reported): seen only, a drift under 2.5 s is caught up by speed instead.
            (if (hushed) abs(drift) > 600 else abs(drift) > 2_500) -> {
                AppLog.d("clip: $drift ms off at ${SongPlayer.getCurrentPosition()} ms of the song, put back")
                player.seekTo(target)
                player.applyClipSpeed(rate)
            }
            // Heard, the clip is corrected gently (a 10 % change is heard); seen only, firmly.
            hushed && abs(drift) > 120 -> player.applyClipSpeed(rate * (1f - drift / 4000f).coerceIn(0.97f, 1.03f))
            hushed -> if (abs(drift) < 40) player.applyClipSpeed(rate)
            playing && abs(drift) > 600 -> player.applyClipSpeed(rate * (1f - drift / 2000f).coerceIn(0.6f, 1.5f))
            playing && abs(drift) > 40 -> player.applyClipSpeed(rate * (1f - drift / 2000f).coerceIn(0.9f, 1.1f))
            else -> player.applyClipSpeed(rate)
        }
    }

    private companion object {
        const val CLIP_SOUND_ENABLED = false
        const val SYNC_ACTIVE_POLL_MS = 150L
        const val SYNC_HIDDEN_POLL_MS = 500L
    }
}
