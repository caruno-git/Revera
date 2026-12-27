/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.mutableStateOf
import app.myspoti.api.ItemKind
import app.myspoti.api.MyspotiApi
import app.myspoti.api.NowPlaying as ApiNowPlaying
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.catalog.CatalogRuntime
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.SpotifyAudioSourcePref
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.atomic.AtomicInteger

internal enum class SongPlayerBackendId {
    LOCAL,
    NATIVE_DRM,
    YTM_WEB,
    SPOTIFY_WEB,
}

/**
 * Common transport contract across playback backends (local/AutoMix, native DRM, YouTube Music
 * web playback, and Spotify Web Player).
 */
internal interface SongPlayerPlaybackBackend {
    val id: SongPlayerBackendId
    fun isActive(): Boolean
    fun isPlaying(): Boolean
    fun durationMs(): Long
    fun positionMs(): Long
    fun positionMoving(): Boolean
    fun resume(by: String)
    fun pause(send: Boolean = true)
    fun next(by: String)
    fun previous(by: String)
    fun swipePrevious()
    fun seekTo(ms: Long)
    fun setShuffle(on: Boolean)
    fun setRepeatMode(mode: Int)
    fun clearQueue()
    fun describe(): String
}

internal object SongPlayerConst {
    const val SPOTIFY_TRACK_PREFIX = "spotify:track:"
    const val LIKED_CONTEXT = "spotify:collection:tracks"
    const val CONTEXT_FALLBACK_PROVIDER = "context_fallback"
    const val TAG = "MspPlayer"
    const val BY_CALL = "phone call"

    const val PENDING_MS = 6000L
    /** The longest a song is shown loading while the extensions are asked (they answer sooner). */
    const val ROUTE_HOLD_MS = 40_000L
    /** The end-of-track timer pauses this close to the end (before the next item starts). */
    const val END_OF_TRACK_MARGIN_MS = 600L
    /** How often the state is read again while another device plays and the app is on screen. */
    const val REMOTE_REFRESH_MS = 3_000L
    /**
     * The same with the app in the background or the screen off: the notification's clock runs on
     * by itself and Spotify's own messages bring a change; the song's end is read at once (overdue).
     */
    const val REMOTE_BACKGROUND_REFRESH_MS = 30_000L
    /** How often the state is read again while this phone plays (the page pushes its changes). */
    const val LOCAL_REFRESH_MS = 15_000L
    /** Nothing to read (this phone is idle): the refresh loop sleeps this long, or until a state or a Connect device wakes it. */
    const val IDLE_WAKE_MS = 60_000L
    /** A song this far past its end with no new state from the page: the state is read at once. */
    const val SONG_END_GRACE_MS = 1_500L
    /** A transport command that has not answered by then is given up (the next one runs). */
    const val TRANSPORT_TIMEOUT_MS = 15_000L
    /**
     * A transport command still running this long when a newer one comes is stuck (a dead
     * connection, a page that does not answer): it is given up at once rather than holding the
     * newer one for the rest of [TRANSPORT_TIMEOUT_MS]. A skip normally answers well within it.
     */
    const val TRANSPORT_STUCK_MS = 3_000L
    /**
     * The longest a skip is shown ahead of the page: its burst gap, its turn behind a stuck command
     * and its own timeout. Once it is answered, the page has [SKIP_ANSWERED_MS].
     */
    const val SKIP_PENDING_MAX_MS = TRANSPORT_TIMEOUT_MS + 5_000L
    /**
     * An answered skip whose song has not come by then: the old song is heard again (the engine
     * brings its sound back 2.5 s after the skip, SpotifyPlayer.FADE_BACK_MAX_MS), so the screen
     * shows it again too.
     */
    const val SKIP_ANSWERED_MS = 3_000L
    /** How long a play has to show up in the page's state before it is sent again. */
    const val PLAY_CHECK_MS = 4_000L
    /** A resume of an episode that the page did not take is asked for again after that. */
    const val EPISODE_RESUME_CHECK_MS = 2_500L
    /** A timed sleep timer lowers the volume over its last seconds. */
    const val SLEEP_FADE_MS = 15_000L
    /** "Next" taps closer than this are sent as one jump. */
    const val SKIP_BURST_MS = 350L
    /** Skip commands are at least this far apart; taps in between add up. */
    const val MIN_SKIP_GAP_MS = 2_000L
    /** An ad break shorter than this is never shown (see the adPlaying collector). */
    const val AD_SHOW_AFTER_MS = 2_000L
    /** After a local file starts, engine states this recent still predate the pause. */
    const val LOCAL_GRACE_MS = 2500L
    /**
     * After the Spotify page (re)loaded, its states are the session restored, not a command from
     * another device: the local player is not stopped for them.
     */
    const val PAGE_TAKEOVER_GRACE_MS = 10_000L
    /** An answered command's state reaches the app within this. */
    const val COMMAND_SETTLE_MS = 1_500L
    /** A hold's end is checked this long after it, so the hold is over by then. */
    const val RECONCILE_MARGIN_MS = 100L
    /** The page's state is read again that long at most before the screen is put right. */
    const val RECONCILE_READ_MS = 3_000L
    /** A seek is sent within this, or given up for this try. */
    const val SEEK_SEND_MS = 5_000L
    /** How long a seek has to show up in the page's state before it is sent again. */
    const val SEEK_CHECK_MS = 3_000L
    /** The longest a seek holds the clock against the page (both tries and their sends). */
    const val SEEK_HOLD_MS = 2 * (SEEK_SEND_MS + SEEK_CHECK_MS)
    /** A page position this close to a seek's target (or past it by the time played) is the seek. */
    const val SEEK_NEAR_MS = 2_000L
    /** A picked song from this row on is also sent by its place in the list. */
    const val INDEXED_ROW_FROM = 100
    /** The car's queue shows the current song and at most this many after it. */
    const val CAR_QUEUE_MAX = 50
    /** A burst of queue changes (a skip, a list loading) reaches the car once, this long after its last one. */
    const val CAR_QUEUE_SETTLE_MS = 300L
    /** How long before its end the last song is played by Spotify, so its autoplay goes on at once. */
    const val END_LEAD_MS = 1_000L
    /** A transport command waits that long for the page to load before it is dropped. */
    const val READY_WAIT_MS = 30_000L
}

/**
 * Shared mutable playback state and pure track/URI helpers used across all [SongPlayer]
 * collaborators. Owned and instantiated first by [SongPlayer].
 */
internal class SongPlayerState {
    val main: Handler = Handler(Looper.getMainLooper())
    val api: MyspotiApi get() = MyspotiRuntime.api
    val scope: CoroutineScope get() = MyspotiRuntime.scope

    var boundState: CurrentSongState? = null

    @Volatile var playing: Boolean = false
    val bufferingState = mutableStateOf(false)
    val adState = mutableStateOf(false)
    @Volatile var durationMs: Long = 0L
    @Volatile var positionMs: Long = 0L
    @Volatile var positionAt: Long = 0L
    /** The page says it plays, but nothing is heard: the clock waits. */
    @Volatile var soundStalled: Boolean = false
    @Volatile var currentTrackId: String = ""
    @Volatile var currentContextUri: String = ""
    @Volatile var stateSeen: Boolean = false

    // A track the user just picked: the player reports the previous one for a moment,
    // which must not overwrite the optimistic now-playing state.
    @Volatile var pendingTrackId: String? = null
    @Volatile var pendingItemUri: String? = null
    @Volatile var pendingUntil: Long = 0L

    // After play / pause the player reports the old state for a moment; keep the requested one.
    @Volatile var wantPlayingUntil: Long = 0L
    @Volatile var wantPausedUntil: Long = 0L

    /** When the user last skipped, went back, paused, played or picked a song (elapsedRealtime). */
    @Volatile var userActedAt: Long = 0L
    var waitingForNetwork: Job? = null

    /** Moved by clearSession: a transport started for an account that signed out is never sent. */
    val sessionGen = AtomicInteger()

    /** Wakes the refresh loop when it sleeps: a state was pushed, or a Connect device took over. */
    val refreshWake = Channel<Unit>(Channel.CONFLATED)

    val nowPlayingState = mutableStateOf(SongPlayer.NowPlaying())
    val mirrorPauseGuard = MirrorPauseGuard()

    /** The hidden song the user asked for by hand: it plays, it is not skipped. */
    var playedByHand: String = ""
    var lastPageUri: String = ""

    private val featSearchPattern = Regex("""\s*[\(\[]\s*(feat|ft)\..*?[\)\]]""", RegexOption.IGNORE_CASE)

    /** Spotify playback is independent of the library/listen-sync account. */
    val accountPlays: Boolean
        get() = SpotifyAudioSourcePref.on

    val isEpisode: Boolean
        get() = isEpisodeUri(nowPlayingState.value.uri)

    fun acceptsSessionUpdates(): Boolean =
        accountPlays && !YtmWebPlayback.active && CatalogRuntime.signedIn()

    fun isEpisodeUri(uri: String): Boolean =
        uri.startsWith("spotify:episode:") || uri.startsWith("spotify:chapter:")

    fun isPlayableUri(uri: String): Boolean =
        uri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX) || isEpisodeUri(uri)

    fun trackIdOf(uri: String): String =
        uri.removePrefix(SongPlayerConst.SPOTIFY_TRACK_PREFIX)
            .takeIf { uri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX) }
            .orEmpty()

    fun songIdFor(trackId: String, fallback: String): Int =
        (if (trackId.isNotBlank()) "track:$trackId" else "uri:$fallback").hashCode() and 0x7fffffff

    fun songOf(n: ApiNowPlaying): SongsModel {
        val id = trackIdOf(n.uri)
        val artists = n.artists.joinToString(", ") { it.name }
        return SongsModel(
            id = songIdFor(id, n.uri),
            title = n.name,
            album = n.album?.name.orEmpty(),
            singer = artists,
            coverUri = n.imageUrl.orEmpty(),
            url = if (n.kind == ItemKind.EPISODE) n.uri.removePrefix("spotify:") else buildSpotifyPlayQuery(id, n.name, artists),
            spotifyTrackId = id,
            explicit = n.explicit,
            durationMs = n.durationMs.toInt(),
            albumId = n.album?.uri?.substringAfterLast(':').orEmpty(),
        )
    }

    fun buildSpotifyPlayQuery(spotifyTrackId: String, title: String, artist: String): String {
        val searchText = listOf(title.replace(featSearchPattern, "").trim(), artist)
            .filter { it.isNotBlank() }
            .joinToString(" ")
        return if (spotifyTrackId.isBlank()) searchText else "${SongPlayerConst.SPOTIFY_TRACK_PREFIX}$spotifyTrackId|$searchText"
    }

    fun spotifyTrackIdForPlayback(song: String): String? =
        if (song.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX)) {
            song.removePrefix(SongPlayerConst.SPOTIFY_TRACK_PREFIX)
                .substringBefore('|')
                .takeIf { it.isNotBlank() }
        } else {
            null
        }

    fun extrapolatedPositionMs(episodeSpeed: Double): Long {
        val base = positionMs.coerceAtLeast(0L).let { if (durationMs > 0L) it.coerceAtMost(durationMs) else it }
        if (!playing || bufferingState.value) return base
        val rate = if (isEpisode) episodeSpeed.coerceIn(0.5, 3.5) else 1.0
        val now = base + ((SystemClock.elapsedRealtime() - positionAt) * rate).toLong()
        return if (durationMs > 0) now.coerceAtMost(durationMs) else now
    }

    fun clearCoreState() {
        sessionGen.incrementAndGet()
        pendingTrackId = null
        pendingItemUri = null
        pendingUntil = 0L
        wantPlayingUntil = 0L
        wantPausedUntil = 0L
        stateSeen = false
        playing = false
        bufferingState.value = false
        adState.value = false
        durationMs = 0L
        positionMs = 0L
        currentTrackId = ""
        currentContextUri = ""
        nowPlayingState.value = SongPlayer.NowPlaying()
    }
}
