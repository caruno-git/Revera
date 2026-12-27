package com.music.spotui.ui.viewmodel

import android.content.Context
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.radio.RadioPlayer
import com.music.spotui.ui.components.ArtistChooser
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.repository.AppRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PlayerViewModel(
    private val currentSongState: CurrentSongState = Graph.currentSongState,
    private val repository: AppRepository = Graph.repository,
) : ViewModel() {

    val currentSongTitle: State<String> get() = currentSongState.title
    val currentSongSinger: State<String> get() = currentSongState.singer
    val currentSongCoverUri: State<String> get() = currentSongState.coverUri
    val currentSongPlayingState: State<Boolean> get() = currentSongState.playingState
    val currentSongIndex: State<Int> get() = currentSongState.songIndex
    val currentSongAlbum: State<String> get() = currentSongState.album
    val currentSongId: State<Int> get() = currentSongState.songId
    val queue: State<List<SongsModel>> get() = currentSongState.queue

    fun updateQueue(songs: List<SongsModel>) = currentSongState.updateQueue(songs)

    val shuffleState = currentSongState.shuffle
    val repeatState = currentSongState.repeat
    val likeState = currentSongState.likeState

    // Spotify owns the queue (context + autoplay): skip in the engine.
    fun playNextSongs(queueSongs: List<SongsModel>, context: Context) {
        SongPlayer.swipeNext()
    }

    // Associate every Canvas result with the confirmed track that requested it.
    private val canvasRequests = CanvasRequests()
    private val _canvasState = mutableStateOf(CanvasTrackState())
    internal val canvasState: State<CanvasTrackState> get() = _canvasState
    private var canvasJob: Job? = null

    fun loadCanvas(trackId: String, allowFetch: Boolean = true) {
        // Already looked up (prefetched when the song started, or a reopened player): at once,
        // so the screen knows before its first frame whether the Canvas or the cover shows.
        repository.knownCanvas(trackId)?.let { known ->
            canvasJob?.cancel()
            canvasJob = null
            canvasRequests.resolve(trackId, known.getOrNull())
            _canvasState.value = canvasRequests.state
            return
        }
        val request = canvasRequests.select(trackId, allowFetch) ?: return
        canvasJob?.cancel()
        canvasJob = null
        _canvasState.value = canvasRequests.state
        if (!request.fetch) return
        canvasJob = viewModelScope.launch {
            try {
                val url = withContext(Dispatchers.IO) { repository.provideCanvasUrl(request.trackId) }
                if (canvasRequests.complete(request, url)) _canvasState.value = canvasRequests.state
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A transient network/token failure falls back to the artwork.
                if (canvasRequests.fail(request)) _canvasState.value = canvasRequests.state
            } finally {
                if (canvasRequests.owns(request)) canvasJob = null
            }
        }
    }

    private var radioJob: Job? = null

    /** "Go to song radio": opens the track's radio, Spotify's station playlist. */
    fun goToSongRadio(trackId: String, title: String, navigate: (route: String) -> Unit, onFailed: () -> Unit) {
        radioJob?.cancel()
        radioJob = viewModelScope.launch {
            val id = withContext(Dispatchers.IO) {
                Graph.api.radioPlaylistId("spotify:track:$trackId")
            }
            if (id.isNullOrBlank()) onFailed()
            else navigate(playlistRoute(id, title))
        }
    }

    /** The song's artist page; a song by several artists asks which one first (see ArtistChooser). */
    fun goToArtist(trackId: String, fallbackName: String, navigate: (route: String) -> Unit) =
        ArtistChooser.goForTrack(trackId, fallbackName, navigate)

    fun playPreviousSong(queueSongs: List<SongsModel>, context: Context) {
        SongPlayer.previous()
    }

    fun formatDuration(durationMillis: Long): String {
        val totalSeconds = (durationMillis / 1000L).coerceAtLeast(0L)
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return if (seconds < 10L) "$minutes:0$seconds" else "$minutes:$seconds"
    }

    fun updateSongState(coverUri: String, title: String, singer: String, playingState: Boolean, songId: Int, songIndex: Int = 0, album: String = "") {
        currentSongState.updateSongState(coverUri, title, singer, playingState, songId, songIndex, album)
    }

    // Shuffle / repeat / like are Spotify's: toggle them in the engine and show
    // the new value right away (the engine status confirms it shortly after).
    fun updateShuffleState(shuffleState: Boolean) {
        SongPlayer.setShuffle(shuffleState)
        currentSongState.shuffle.value = shuffleState
    }

    fun updateRepeatState(repeatState: Boolean) {
        SongPlayer.setRepeat(repeatState)
        currentSongState.updateRepeatState(repeatState)
    }

    fun updateLikeState(likeState: Boolean) {
        // A Live Radio station is saved as a radio favorite, never in Spotify's Liked Songs.
        if (RadioPlayer.setCurrentFavorite(likeState)) return
        SongPlayer.setLiked(likeState)
    }
}
