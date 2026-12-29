package app.myspoti.host.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.IntentCompat
import androidx.media.MediaBrowserServiceCompat.BrowserRoot

/**
 * Dispatches system media session callbacks, headset button mappings, stop-intent detection,
 * and Android Auto browser root / resumption items for [PlaybackService].
 */
internal class PlaybackCommandRouter(
    private val context: Context,
    private val controls: () -> PlaybackControls?,
    private val currentInfo: () -> NowPlayingInfo?,
    private val ensureStarted: () -> Unit,
) {
    fun command(name: String, wake: Boolean = true, run: PlaybackControls.() -> Unit) {
        AppLog.d("media session: $name")
        if (wake) ensureStarted()
        val c = controls()
        if (c == null) Log.w("Myspoti", "media session: $name dropped, the player is not attached yet")
        else c.run()
    }

    private fun systemPause(name: String, run: PlaybackControls.() -> Unit) {
        if (controls()?.ignoreSystemPause() == true) {
            AppLog.d("media session: $name ignored, mirrored page took the focus")
            return
        }
        command(name, wake = false, run)
    }

    private fun headset(cmd: HeadsetButtons.Command) {
        val episode = controls()?.isEpisode == true
        when (val action = HeadsetButtons.map(episode, PlaybackService.skipsOnEpisodes(context), cmd)) {
            HeadsetButtons.Action.NEXT -> command("next") { next() }
            HeadsetButtons.Action.PREVIOUS -> command("previous") { previous() }
            HeadsetButtons.Action.SEEK_FORWARD, HeadsetButtons.Action.SEEK_BACK -> {
                val delta = if (action == HeadsetButtons.Action.SEEK_FORWARD) HeadsetButtons.SKIP_MS else -HeadsetButtons.SKIP_MS
                command(HeadsetButtons.logLine(cmd, episode, action)) { skipBy(delta) }
            }
            HeadsetButtons.Action.NONE -> AppLog.d("media session: " + HeadsetButtons.logLine(cmd, episode, action))
        }
    }

    fun isStopIntent(intent: Intent?): Boolean =
        intent?.action == Intent.ACTION_MEDIA_BUTTON &&
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                ?.keyCode == KeyEvent.KEYCODE_MEDIA_STOP

    fun createSessionCallback(): MediaSessionCompat.Callback = object : MediaSessionCompat.Callback() {
        override fun onPlay() = command("play") { play() }

        override fun onPrepare() {
            AppLog.d("media session: prepare")
            command("prepare", wake = false) { prepare() }
        }

        override fun onPause() = systemPause("pause") { pause() }
        override fun onSkipToNext() = headset(HeadsetButtons.Command.NEXT)
        override fun onSkipToPrevious() = headset(HeadsetButtons.Command.PREVIOUS)
        override fun onFastForward() = headset(HeadsetButtons.Command.FAST_FORWARD)
        override fun onRewind() = headset(HeadsetButtons.Command.REWIND)

        override fun onMediaButtonEvent(mediaButtonEvent: Intent): Boolean {
            val event = IntentCompat.getParcelableExtra(mediaButtonEvent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
            val mapped = event?.let { HeadsetButtons.commandOf(it.keyCode) }
            if (event != null && mapped != null) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) headset(mapped)
                return true
            }
            return super.onMediaButtonEvent(mediaButtonEvent)
        }

        override fun onSeekTo(pos: Long) = command("seek", wake = false) { seekTo(pos) }
        override fun onStop() = systemPause("stop") { pause() }

        override fun onPlayFromMediaId(mediaId: String, extras: Bundle?) {
            if (mediaId == RESUME_ID) command("resume") { play() }
            else command("play $mediaId") { playFromMediaId(mediaId) }
        }

        override fun onSetShuffleMode(shuffleMode: Int) = command("shuffle mode $shuffleMode", wake = false) {
            setShuffle(shuffleMode != PlaybackStateCompat.SHUFFLE_MODE_NONE)
        }

        override fun onSetRepeatMode(repeatMode: Int) = command("repeat mode $repeatMode", wake = false) {
            cycleRepeat()
        }

        override fun onSkipToQueueItem(id: Long) = command("queue row $id") { skipToQueueItem(id) }

        override fun onPlayFromSearch(query: String, extras: Bundle?) = command("play from search") {
            val playlistHint = extras?.getString("android.intent.extra.playlist").orEmpty()
            if (query.isBlank() && playlistHint.isBlank()) play() else playFromSearch(query, extras)
        }

        override fun onCustomAction(action: String, extras: Bundle?) {
            when (action) {
                PlaybackSessionPresenter.ACTION_LIKE -> command("like", wake = false) { setLiked(!(currentInfo()?.liked ?: false)) }
                PlaybackSessionPresenter.ACTION_SHUFFLE -> command("shuffle", wake = false) { setShuffle(!(currentInfo()?.shuffle ?: false)) }
                PlaybackSessionPresenter.ACTION_RADIO -> command("radio") { startRadio() }
                PlaybackSessionPresenter.ACTION_REPEAT -> command("repeat", wake = false) { cycleRepeat() }
            }
        }
    }

    fun buildBrowserRoot(rootHints: Bundle?): BrowserRoot {
        if (rootHints?.getBoolean(BrowserRoot.EXTRA_RECENT) == true) {
            return BrowserRoot(RECENT_ROOT_ID, Bundle().apply { putBoolean(BrowserRoot.EXTRA_RECENT, true) })
        }
        return BrowserRoot(
            PlaybackService.ROOT_ID,
            Bundle().apply {
                putBoolean("android.media.browse.SEARCH_SUPPORTED", true)
                putBoolean("android.media.browse.CONTENT_STYLE_SUPPORTED", true)
                putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", 1)
                putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", 1)
            },
        )
    }

    fun recentItems(): MutableList<MediaBrowserCompat.MediaItem> {
        val info = currentInfo()?.takeIf { it.title.isNotBlank() } ?: return mutableListOf()
        val icon = info.coverUrl?.takeIf { it.startsWith("http") }
        return mutableListOf(
            MediaBrowserCompat.MediaItem(
                MediaDescriptionCompat.Builder()
                    .setMediaId(RESUME_ID)
                    .setTitle(info.title)
                    .setSubtitle(info.artist)
                    .setIconUri(icon?.let(Uri::parse))
                    .build(),
                MediaBrowserCompat.MediaItem.FLAG_PLAYABLE,
            ),
        )
    }

    companion object {
        const val EMPTY_ROOT_ID = "empty"
        const val RECENT_ROOT_ID = "recent"
        private const val RESUME_ID = "resume"
        const val PLAY_STORE = "com.android.vending"

        val ALLOWED_BROWSERS = setOf(
            "com.google.android.projection.gearhead",
            "com.google.android.apps.automotive.templates.host",
            "com.google.android.googlequicksearchbox",
            "com.google.android.carassistant",
            "com.android.systemui",
            "com.android.bluetooth",
            "com.android.wearable.app",
            "com.android.car.media",
        )

        val STORE_BROWSERS = setOf(
            "com.waze",
        )
    }
}
