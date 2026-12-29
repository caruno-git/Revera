package com.music.spotui.ui.viewmodel

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.ShowPage
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.EpisodeFilter
import com.music.spotui.data.preferences.PodcastPrefs
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.repository.AppRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A show page (podcast) or a book page (audiobook): one flow for the header and the rows, plus
 * the states a row can change on its own (followed, finished).
 */
class ShowViewModel(
    private val repository: AppRepository = Graph.repository,
    private val api: Api = Graph.api,
    private val currentSongState: CurrentSongState = Graph.currentSongState,
) : ViewModel() {

    val currentSongPlayingState: State<Boolean> get() = currentSongState.playingState
    val currentSongId: State<Int> get() = currentSongState.songId

    private val _page = MutableStateFlow<Response<ShowPage>>(Response.Loading())
    val page: StateFlow<Response<ShowPage>> = _page

    /** Following the show (the pill's state), updated on tap before Spotify answers. */
    val following = mutableStateOf(false)

    /**
     * Episode uri -> finished. Spotify's per-episode state comes with the rows; this holds what
     * the user just changed (and the page's own "markedasfinished" set).
     */
    val finished: SnapshotStateMap<String, Boolean> = mutableStateMapOf()

    val queue: State<List<SongsModel>> get() = currentSongState.queue

    fun updateQueue(songs: List<SongsModel>) = currentSongState.updateQueue(songs)

    fun updateSongState(coverUri: String, title: String, singer: String, playingState: Boolean, songId: Int, songIndex: Int = 0, album: String = "") {
        currentSongState.updateSongState(coverUri, title, singer, playingState, songId, songIndex, album)
    }

    /**
     * When the user opened this show before this visit (ms, 0 = never): episodes released after
     * it carry the "New" mark, which stays for the whole visit.
     */
    val previousOpened = mutableStateOf(0L)

    /** The episode filter of this show (remembered per show). */
    val filter = mutableStateOf(EpisodeFilter.ALL)

    fun setFilter(showId: String, value: EpisodeFilter) {
        filter.value = value
        PodcastPrefs.setFilter(showId, value)
    }

    /** True when [episode] came out since the user last opened the show. */
    fun isNew(episode: SongsModel): Boolean = !isFinished(episode) && PodcastPrefs.releasedAfter(episode.releaseDate, previousOpened.value)

    private var showKey: String? = null
    private var loadJob: Job? = null
    private var finishedJob: Job? = null

    fun loadShow(showId: String) {
        if (showKey == showId) return
        showKey = showId
        loadJob?.cancel()
        finishedJob?.cancel()
        previousOpened.value = PodcastPrefs.lastOpened(showId)
        filter.value = PodcastPrefs.filter(showId)
        loadJob = viewModelScope.launch(Dispatchers.IO) {
            repository.provideShowPage(showId).collect { response ->
                if (response !is Response.Loading || _page.value !is Response.Loading) {
                    _page.value = response
                }
                if (response is Response.Error) showKey = null
                val loaded = (response as? Response.Success)?.data ?: return@collect
                val uri = if (loaded.audiobook) "spotify:audiobook:${loaded.show.id}" else "spotify:show:${loaded.show.id}"
                val isFollowed = loaded.show.saved || SongPlayer.library[uri] == true
                withContext(Dispatchers.Main) { following.value = isFollowed }
                if (!loaded.audiobook && loaded.items.isNotEmpty()) {
                    PodcastPrefs.markOpened(showId, loaded.items.maxOf { it.releaseDate }, isFollowed)
                }
            }
        }
        finishedJob = viewModelScope.launch(Dispatchers.IO) {
            val marked = try { api.finishedEpisodes() } catch (e: CancellationException) { throw e } catch (_: Exception) { emptySet() }
            if (marked.isEmpty()) return@launch
            val updates = HashMap<String, Boolean>(marked.size)
            for (uri in marked) {
                val id = uri.substringAfterLast(':')
                updates[if (uri.startsWith("spotify:chapter:")) "chapter:$id" else "episode:$id"] = true
            }
            withContext(Dispatchers.Main) { finished.putAll(updates) }
        }
    }

    /** True when [episode] is finished: the last tap wins over what the row said. */
    fun isFinished(episode: SongsModel): Boolean = finished[episode.url] ?: episode.played

    /** "Mark as played" / "Mark as unplayed". */
    fun setFinished(episode: SongsModel, played: Boolean) {
        finished[episode.url] = played
        viewModelScope.launch(Dispatchers.IO) {
            try {
                api.setEpisodePlayed("spotify:${episode.url}", played)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Spotify refused: back to what the row said, the row is the truth.
                withContext(Dispatchers.Main) { finished.remove(episode.url) }
            }
        }
    }

    fun setFollow(showId: String, on: Boolean) {
        following.value = on
        PodcastPrefs.setFollowed(showId, on)
        val uri = if (showId.startsWith("spotify:")) showId
        else if ((_page.value as? Response.Success)?.data?.audiobook == true) "spotify:audiobook:$showId"
        else "spotify:show:$showId"
        SongPlayer.setSaved(uri, on)
    }
}
