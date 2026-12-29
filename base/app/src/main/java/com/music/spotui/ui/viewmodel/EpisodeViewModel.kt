package com.music.spotui.ui.viewmodel

import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.SongsModel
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

/** One episode page: the episode itself plus the two marks a listener can change on it. */
class EpisodeViewModel(
    private val repository: AppRepository = Graph.repository,
    private val api: Api = Graph.api,
) : ViewModel() {

    private val _episode = MutableStateFlow<SongsModel?>(null)
    val episode: StateFlow<SongsModel?> = _episode

    /** True once Spotify answered nothing: the page says so instead of staying empty. */
    val failed = mutableStateOf(false)
    val loading = mutableStateOf(true)
    /** Finished, as the episode page's own menu shows it. */
    val finished = mutableStateOf(false)

    private var key: String? = null
    private var loadJob: Job? = null
    private var finishedJob: Job? = null

    fun load(episodeId: String) {
        if (key == episodeId) return
        key = episodeId
        loadJob?.cancel()
        finishedJob?.cancel()
        loading.value = true
        failed.value = false
        finished.value = false
        val uri = if (episodeId.startsWith("spotify:")) episodeId else "spotify:episode:$episodeId"
        loadJob = viewModelScope.launch(Dispatchers.IO) {
            val loaded = try { repository.provideEpisode(episodeId) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            withContext(Dispatchers.Main) {
                loading.value = false
                failed.value = loaded == null
                if (loaded != null) {
                    _episode.value = loaded
                    if (loaded.played) finished.value = true
                    SongPlayer.requestSaved(uri)
                }
            }
        }
        finishedJob = viewModelScope.launch(Dispatchers.IO) {
            val marked = try { api.finishedEpisodes().contains(uri) } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
            if (marked) withContext(Dispatchers.Main) { finished.value = true }
        }
    }

    /** "Mark as played" / "Mark as unplayed". */
    fun setFinished(episode: SongsModel, played: Boolean) {
        finished.value = played
        _episode.value = episode.copy(played = played)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                api.setEpisodePlayed("spotify:${episode.url}", played)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                withContext(Dispatchers.Main) { finished.value = episode.played }
            }
        }
    }
}
