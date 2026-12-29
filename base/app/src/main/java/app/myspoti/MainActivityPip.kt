// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti

import android.app.PictureInPictureParams
import android.content.BroadcastReceiver
import android.util.Rational
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.lifecycleScope
import app.myspoti.host.android.AppLog
import com.music.spotui.data.preferences.MusicVideoPref
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.SongPip
import com.music.spotui.video.MusicVideoController
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Manages Picture-in-Picture transitions and window action bindings for [MainActivity],
 * supporting both music-video PiP and song-card PiP ([SongPip]).
 */
internal class MainActivityPip(private val activity: AppCompatActivity) {
    /** In the picture-in-picture window: only the music video (or, with [pipSong], the song card) is drawn. */
    var inPip by mutableStateOf(false)
        private set

    /** The window holds the song ([SongPip]), not the music video. */
    var pipSong by mutableStateOf(false)
        private set

    private var pipReceiver: BroadcastReceiver? = null
    private var pipWatch: Job? = null

    /** Leaving the app (Home, recents) while a music video or song plays moves it into PiP. */
    fun onUserLeaveHint(tv: Boolean, signedIn: Boolean) {
        if (!SongPlayer.isPlaying() || activity.isInPictureInPictureMode) return
        val mv = MusicVideoController
        if (!MusicVideoPref.on || !mv.on.value || mv.player == null) {
            // No clip: the song itself, when the Picture-in-picture setting is on.
            // Not on a TV: the app there is a full-screen player already.
            if (tv || !signedIn || !SongPip.wanted()) return
            pipSong = true
            val entered = try {
                activity.enterPictureInPictureMode(SongPip.params(activity))
            } catch (e: Exception) {
                AppLog.d("song pip entry failed: ${e.message}")
                false
            }
            if (!entered) pipSong = false
            return
        }
        pipSong = false
        val ratio = mv.aspect.floatValue.coerceIn(MIN_VIDEO_ASPECT, MAX_VIDEO_ASPECT)
        try {
            activity.enterPictureInPictureMode(
                PictureInPictureParams.Builder()
                    .setAspectRatio(Rational((ratio * ASPECT_SCALE).toInt(), ASPECT_SCALE))
                    .build(),
            )
        } catch (e: Exception) {
            AppLog.d("video pip entry failed: ${e.message}")
        }
    }

    fun onModeChanged(isInPictureInPictureMode: Boolean) {
        inPip = isInPictureInPictureMode
        if (!pipSong) {
            MusicVideoController.inPip.value = isInPictureInPictureMode
        }
        if (isInPictureInPictureMode && pipSong) {
            if (pipReceiver == null) {
                pipReceiver = SongPip.listen(activity)
            }
            // Play and pause swap on the window's middle button as the music stops and starts.
            pipWatch?.cancel()
            pipWatch = activity.lifecycleScope.launch {
                snapshotFlow { Graph.currentSongState.playingState.value }.collect {
                    try {
                        activity.setPictureInPictureParams(SongPip.params(activity))
                    } catch (e: Exception) {
                        AppLog.d("song pip params update failed: ${e.message}")
                    }
                }
            }
        } else if (!isInPictureInPictureMode) {
            stopSongPip()
            pipSong = false
        }
    }

    fun release() {
        stopSongPip()
    }

    private fun stopSongPip() {
        pipWatch?.cancel()
        pipWatch = null
        pipReceiver?.let { receiver ->
            try {
                activity.unregisterReceiver(receiver)
            } catch (e: IllegalArgumentException) {
                AppLog.d("pip receiver already unregistered: ${e.message}")
            }
        }
        pipReceiver = null
    }

    private companion object {
        const val MIN_VIDEO_ASPECT = 0.5f
        const val MAX_VIDEO_ASPECT = 2.3f
        const val ASPECT_SCALE = 1000
    }
}
