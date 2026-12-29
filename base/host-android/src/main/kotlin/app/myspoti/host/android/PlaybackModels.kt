package app.myspoti.host.android

import android.content.Context
import android.os.Bundle
import android.support.v4.media.MediaBrowserCompat
import kotlin.math.abs

/** What the notification, lock screen, Bluetooth and Android Auto show. */
data class NowPlayingInfo(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverUrl: String?,
    val durationMs: Long,
    val positionMs: Long,
    val playing: Boolean,
    val buffering: Boolean = false,
    val liked: Boolean = false,
    val shuffle: Boolean = false,
    val episode: Boolean = false,
    val streamed: Boolean = true,
    val speed: Float = 1f,
    val repeat: Int = 0,
    val radio: Boolean = false,
) {
    /**
     * Audio goes on, or is about to: a song plays or loads, or an ad break runs. An ad is shown
     * "paused" ([playing] false, for the screens) but the page plays it (muted) and the app is busy
     * getting past it: the service keeps the foreground and its locks then.
     */
    val makesSound: Boolean get() = playing || buffering || id == AD_ID

    /** Everything but the position: a moving position alone is not a new state. */
    fun sameAs(other: NowPlayingInfo): Boolean = sameMetadata(other) && playing == other.playing &&
        buffering == other.buffering && liked == other.liked && shuffle == other.shuffle &&
        repeat == other.repeat && radio == other.radio && episode == other.episode &&
        streamed == other.streamed && abs(speed - other.speed) < 0.01f

    /** The session's metadata is the same (what it carries with its artwork, sent again only when it changes). */
    fun sameMetadata(other: NowPlayingInfo): Boolean = id == other.id && title == other.title &&
        artist == other.artist && album == other.album && coverUrl == other.coverUrl &&
        durationMs == other.durationMs

    /** The notification shows the same (its text, its cover, its play / pause, like and 15 s buttons): not posted again. */
    fun sameNotification(other: NowPlayingInfo): Boolean = title == other.title && artist == other.artist &&
        album == other.album && coverUrl == other.coverUrl && playing == other.playing &&
        liked == other.liked && episode == other.episode

    /**
     * Where the system's extrapolation of [before] (published [elapsedMs] ago) puts the position
     * now is more than [toleranceMs] away from this state's: a seek, a stall caught up, a song
     * shorter than said. Only then is a state that moved only its position published again.
     */
    fun positionJumpedFrom(before: NowPlayingInfo, elapsedMs: Long, toleranceMs: Long = POSITION_JUMP_MS): Boolean {
        val running = before.playing && !before.buffering
        val expected = before.positionMs + if (running) (elapsedMs * before.speed).toLong() else 0L
        return abs(positionMs - expected) > toleranceMs
    }

    companion object {
        /** The [id] the app gives an ad break (the screens then say "Advertisement"). */
        const val AD_ID = "spotify:ad"
        /** See [positionJumpedFrom]. */
        const val POSITION_JUMP_MS = 2_000L
    }
}

/**
 * A row of the queue the car shows (Android Auto, some lock screens). [id] is all the car hands back
 * on a tap ([PlaybackControls.skipToQueueItem]); [iconUri] a content:// URI, the car loads no web image.
 */
data class QueueEntry(val id: Long, val title: String, val artist: String, val iconUri: String?)

/** Commands from the system (notification buttons, headset, car, lock screen). */
interface PlaybackControls {
    fun play()
    fun pause()
    fun next()
    fun previous()
    fun seekTo(ms: Long)
    fun setLiked(liked: Boolean)
    fun playFromMediaId(mediaId: String)
    fun playFromSearch(query: String, extras: Bundle? = null)
    fun setRemoteVolume(volume: Int)
    fun setShuffle(on: Boolean) {}
    fun startRadio() {}
    fun cycleRepeat() {}
    /** What plays is a podcast episode. */
    val isEpisode: Boolean get() = false
    /** Skips [deltaMs] within the episode; at its end, goes on to the next item. */
    fun skipBy(deltaMs: Long) {}
    /** A row of the car's queue was tapped: [id] is its [QueueEntry.id] (see [PlaybackService.updateQueue]). */
    fun skipToQueueItem(id: Long) {}
    /**
     * True when a pause from the system is the echo of our own Web Player taking the audio focus
     * for a mirrored (unheard) song: not the user's pause, so it must not stop the local player.
     */
    fun ignoreSystemPause(): Boolean = false
    /** Prewarm the player and network stack as soon as Android Auto connects or prepares. */
    fun prepare() {}
}

/** Android Auto / media browser content. */
interface MediaLibrary {
    suspend fun children(context: Context, parentId: String): List<MediaBrowserCompat.MediaItem>
    suspend fun search(query: String): List<MediaBrowserCompat.MediaItem>
}
