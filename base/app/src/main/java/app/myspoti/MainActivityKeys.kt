// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti

import android.view.KeyEvent
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer

/**
 * Hardware, media, and external-keyboard shortcut dispatch for [MainActivity] (DeX, tablets):
 * Space plays or pauses, media keys drive the player, and Ctrl + arrows (or unhandled plain arrows)
 * seek by 10 seconds.
 */
internal object MainActivityKeys {
    private const val SEEK_STEP_MS = 10_000L

    /** Handles keys left unused by focused controls (text fields take Space, buttons take Enter). */
    fun onKeyDown(keyCode: Int, event: KeyEvent, signedIn: Boolean, inPip: Boolean): Boolean =
        signedIn && !inPip && handleShortcut(keyCode, event)

    /** Intercepts Ctrl + left/right before pages consume arrow keys for focus navigation. */
    fun onDispatchKeyEvent(event: KeyEvent, signedIn: Boolean, inPip: Boolean): Boolean {
        val isCtrlSeek = event.action == KeyEvent.ACTION_DOWN &&
            event.isCtrlPressed &&
            signedIn &&
            !inPip &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
        return isCtrlSeek && handleShortcut(event.keyCode, event)
    }

    private fun handleShortcut(keyCode: Int, event: KeyEvent): Boolean {
        val player = SongPlayer
        if (Graph.currentSongState.title.value.isBlank()) return false
        when (keyCode) {
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (event.repeatCount == 0) {
                    if (player.isPlaying()) player.pause(by = "keyboard") else player.play(by = "keyboard")
                }
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> if (event.repeatCount == 0) player.play(by = "keyboard")
            KeyEvent.KEYCODE_MEDIA_PAUSE -> if (event.repeatCount == 0) player.pause(by = "keyboard")
            KeyEvent.KEYCODE_MEDIA_NEXT -> if (event.repeatCount == 0) player.next(by = "keyboard")
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> if (event.repeatCount == 0) player.previous(by = "keyboard")
            KeyEvent.KEYCODE_DPAD_LEFT -> player.skipBy(-SEEK_STEP_MS)
            KeyEvent.KEYCODE_DPAD_RIGHT -> player.skipBy(SEEK_STEP_MS)
            else -> return false
        }
        return true
    }
}
