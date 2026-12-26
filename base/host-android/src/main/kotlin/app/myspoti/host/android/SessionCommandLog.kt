package app.myspoti.host.android

import android.content.Context
import android.media.AudioManager
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.KeyEvent
import androidx.media.MediaSessionManager.RemoteUserInfo

/**
 * What the diagnostic says of a command from the system: who sent it, and what the session was
 * telling Android just then. Earbuds choose between play and pause themselves, from what they
 * believe plays: a "pause" sent to a paused player (reported with AirPods) could not be told
 * apart from a session left on "playing", or from a pause another app sent.
 */
internal object SessionCommandLog {
    private const val UNKNOWN = "unknown"

    /** The line of a media key, once per press; null for its release and its repeats. */
    fun key(session: MediaSessionCompat, event: KeyEvent): String? =
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) null
        else "media key: ${KeyEvent.keyCodeToString(event.keyCode)} from ${sender(session)}"

    /** Read before the command runs: it changes the state. [publishedMsAgo]: null when nothing was published yet. */
    fun details(context: Context, session: MediaSessionCompat, publishedMsAgo: Long?): String = describe(
        sender = sender(session),
        state = session.controller.playbackState?.state,
        publishedMsAgo = publishedMsAgo,
        musicActive = context.getSystemService(AudioManager::class.java).isMusicActive,
    )

    /** [musicActive]: some app, not always this one, has sound open on the music stream. */
    fun describe(sender: String, state: Int?, publishedMsAgo: Long?, musicActive: Boolean): String {
        val shown = when (state) {
            PlaybackStateCompat.STATE_PLAYING -> "playing"
            PlaybackStateCompat.STATE_BUFFERING -> "buffering"
            PlaybackStateCompat.STATE_PAUSED -> "paused"
            null -> "none"
            else -> "state $state"
        }
        val age = publishedMsAgo?.let { "published $it ms ago" } ?: "nothing published"
        return "from $sender, session $shown, $age, music active=$musicActive"
    }

    /** The package behind the command being handled; before Android 9 the system does not say. */
    private fun sender(session: MediaSessionCompat): String =
        runCatching { session.currentControllerInfo.packageName }.getOrNull()
            ?.takeIf { it != RemoteUserInfo.LEGACY_CONTROLLER } ?: UNKNOWN
}
