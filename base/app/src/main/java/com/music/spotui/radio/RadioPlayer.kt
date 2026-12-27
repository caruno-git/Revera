package com.music.spotui.radio

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.mutableStateOf
import androidx.media3.common.MimeTypes
import app.myspoti.engine.R
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Starts a Live Radio station by handing it to [LocalPlayer] as a one-item "queue" (no duration,
 * no next/previous, no crossfade). From there it is simply a Local Files track as far as the
 * rest of the app is concerned — [LocalPlayer] already feeds the mini player, the full player,
 * the notification and the lock screen, and already pauses/resumes Spotify. No separate player,
 * session or notification exists here, so removing this file removes the feature cleanly.
 */
object RadioPlayer {
    @Volatile private var started: RadioStation? = null

    /** Counts the stations started: a shuffle that finds its station after another was picked leaves it alone. */
    private val playRequest = AtomicInteger(0)

    /** A random station is being looked for (the shuffle buttons show it, and are not pressed twice). */
    val shuffling = mutableStateOf(false)

    enum class Shuffled { STARTED, NOTHING_FOUND, DIRECTORY_UNREACHABLE, SUPERSEDED }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The station [LocalPlayer] is on (playing or paused) — null once anything else plays, or nothing does. */
    fun current(): RadioStation? {
        val station = started ?: return null
        return station.takeIf { LocalPlayer.current()?.let { it.isRadio && it.id == stableId(station) } == true }
    }

    /**
     * Whether a Live Radio station is what plays, for a composable: reads the shown song's id, so the
     * caller recomposes when the song (and with it the playback source) changes.
     */
    fun isActive(): Boolean {
        Graph.currentSongState.songId.value
        return current() != null
    }

    /**
     * The Spotify-liked state [spotifyLiked] a screen holds, or - while a station plays - whether that
     * station is a Live Radio favorite. Reads the favorites map, so a screen using it recomposes on a change.
     */
    fun likedOr(spotifyLiked: Boolean): Boolean =
        current()?.let { RadioFavoritesStore.favorites.containsKey(it.stationUuid) } ?: spotifyLiked

    /** Sets whether the station playing is a favorite; false (nothing done) when no station plays, so the caller keeps its own like. */
    fun setCurrentFavorite(on: Boolean): Boolean {
        val station = current() ?: return false
        if (on) RadioFavoritesStore.add(station) else RadioFavoritesStore.remove(station.stationUuid)
        return true
    }

    /** Starts [station]: LocalPlayer.play pauses Spotify / whatever else was playing on its own. */
    fun play(station: RadioStation) {
        // A favorite saved before a stream was checked, say: never handed to a player that would fail on it.
        if (!RadioBrowserApi.playable(station.streamUrl)) return
        started = station
        playRequest.incrementAndGet()
        RadioStreamInfo.begin(station.streamUrl)
        LocalPlayer.play(
            listOf(track(station)), 0,
            context = Graph.app.getString(R.string.live_radio_title), contextUri = "",
        )
        scope.launch { RadioBrowserApi.reportClick(station.stationUuid) }
    }

    /**
     * Plays a random working station of the whole directory (see [RadioBrowserApi.randomReachable]: a few
     * streams are tried at most, so a bad run ends). Call from the main thread; the network runs off it.
     * A station picked by hand while this looked is not replaced by its find ([Shuffled.SUPERSEDED]).
     */
    suspend fun shuffle(): Shuffled = shuffle({ RadioBrowserApi.randomReachable() }, ::play)

    internal suspend fun shuffle(find: suspend () -> RadioStation?, start: (RadioStation) -> Unit): Shuffled {
        if (shuffling.value) return Shuffled.SUPERSEDED
        shuffling.value = true
        val request = playRequest.incrementAndGet()
        try {
            val station = try { find() } catch (_: IOException) { return Shuffled.DIRECTORY_UNREACHABLE }
                ?: return Shuffled.NOTHING_FOUND
            if (playRequest.get() != request) return Shuffled.SUPERSEDED
            start(station)
            return Shuffled.STARTED
        } finally {
            shuffling.value = false
        }
    }

    /** Leaves radio: only actually stops LocalPlayer if it is still on the station (not, say, a song since played). */
    fun stop() {
        playRequest.incrementAndGet()
        if (LocalPlayer.current()?.isRadio == true) LocalPlayer.stop()
        started = null
        RadioStreamInfo.end()
    }

    /**
     * Shares the stream address the station is playing from, and nothing else (no name, no homepage):
     * the very URL [LocalPlayer] was handed ([track]'s uri), for an HLS station its playlist.
     */
    fun share(context: Context) {
        val station = current() ?: return
        val url = LocalPlayer.current()?.uri?.toString()?.takeIf { it.isNotBlank() } ?: station.streamUrl
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
        context.startActivity(Intent.createChooser(send, context.getString(R.string.action_share_label)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** The synthetic song id LocalPlayer/SongPlayer show [station] under, to match against Graph.currentSongState. */
    fun songIdFor(station: RadioStation): Int = ("local:" + stableId(station)).hashCode() and 0x7fffffff

    private fun track(station: RadioStation) = LocalTrack(
        id = stableId(station), uri = Uri.parse(station.streamUrl),
        title = station.name, artist = station.tags.firstOrNull()?.ifBlank { null } ?: station.country,
        album = Graph.app.getString(R.string.live_radio_title), durationMs = 0L,
        artUri = station.favicon.takeIf { it.isNotBlank() }?.let(Uri::parse)
            ?: Uri.parse("android.resource://${Graph.app.packageName}/drawable/live_radio_cover"),
        isRadio = true, mimeType = MimeTypes.APPLICATION_M3U8.takeIf { station.hls },
    )

    /**
     * Below -2^32: out of the range MediaStore hands out (always >= 0) and of the downloads' own
     * negative ids (OfflineStore.localIdOf, -1 to -2^31), so it is never taken for either.
     */
    private fun stableId(station: RadioStation) = -(1L shl 32) - (station.stationUuid.hashCode().toLong() and 0x7fffffffL)
}
