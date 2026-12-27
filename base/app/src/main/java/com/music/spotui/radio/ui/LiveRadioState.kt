package com.music.spotui.radio.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.music.spotui.radio.RadioBrowserApi
import com.music.spotui.radio.RadioStation
import kotlinx.coroutines.delay
import java.io.IOException

/**
 * What the Live Radio screen shows, in either look: the search typed, the genre picked, and the
 * directory's answer to them. The two looks only draw it ([LiveRadioScreen], [ImmersiveLiveRadioScreen]).
 */
@Stable
internal class LiveRadioState(query: String = "", genre: String = "") {
    var query by mutableStateOf(query)
    var genre by mutableStateOf(genre)
        private set
    var genres by mutableStateOf<List<String>>(emptyList())
        private set
    var results by mutableStateOf<List<RadioStation>?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    /** How many more stations matched the search that the app cannot play: said under the list. */
    var unplayable by mutableIntStateOf(0)
        private set
    /** The directory did not answer the last ask: said on the screen, even over the curated picks. */
    var error by mutableStateOf(false)
        private set

    /** The suggestions are being drawn again after a pull down: the pull's indicator shows. */
    var refreshing by mutableStateOf(false)
        private set
    /** Counts the pulls down: each one is a new key for the asks, so the suggestions are drawn again. */
    var drawn by mutableIntStateOf(0)
        private set

    /** [results] is a random draw (not a search's answer): it can stay on screen while the next draw is asked for. */
    private var showsRandom = false

    /** Nothing searched or picked: the favorites and the popular stations show. */
    val browsing: Boolean get() = query.isBlank() && genre.isBlank()

    /** Pulled down: draws the suggestions again (a search or genre shown is asked again, with the same words). */
    fun refresh() {
        refreshing = true
        drawn++
    }

    /** A genre chip tapped: picked (a search typed is cleared), or put down when it already was. */
    fun pick(tag: String) {
        genre = if (genre == tag) "" else tag
        query = ""
    }

    /** The genre chips; none when the directory does not answer (the stations' own ask says so). */
    suspend fun loadGenres() {
        genres = try { RadioBrowserApi.tags(limit = 16).map { it.name } } catch (_: IOException) { emptyList() }
    }

    /**
     * Asks the directory for what [query] and [genre] say, a little after the user stops typing
     * (a newer ask cancels this one: its caller is keyed on both).
     */
    suspend fun load() {
        val q = query; val g = genre
        error = false
        unplayable = 0
        if (q.isBlank() && g.isBlank()) {
            // A new random draw of the directory every time the screen opens or is pulled down. What
            // showed before stays until the new one is there (and when it cannot be had, with the error said).
            if (!showsRandom) results = null
            loading = true
            try {
                ask { RadioBrowserApi.randomStations() }?.let { results = it; showsRandom = true }
                if (results == null) results = emptyList()
            } finally {
                loading = false
                refreshing = false
            }
            return
        }
        try {
            if (q.isNotBlank()) delay(400)
            loading = true
            // A station's uuid pasted from the directory's site is looked up as such, a name otherwise.
            val uuid = RadioBrowserApi.asStationUuid(q)
            val found = uuid?.let { ask { RadioBrowserApi.byUuid(it) }?.takeIf { r -> r.stations.isNotEmpty() || r.unplayable > 0 } }
                ?: ask { RadioBrowserApi.search(query = q, tag = g) }
            results = found?.stations
            showsRandom = false
            unplayable = found?.unplayable ?: 0
        } finally {
            loading = false
            refreshing = false
        }
    }

    /** [call]'s answer, or null with [error] set when the directory could not be reached. */
    private suspend fun <T> ask(call: suspend () -> T): T? =
        try { call() } catch (_: IOException) { error = true; null }

    companion object {
        val Saver = listSaver<LiveRadioState, String>(
            save = { listOf(it.query, it.genre) },
            restore = { LiveRadioState(it[0], it[1]) },
        )
    }
}

/** The screen's [LiveRadioState], kept across a rotation, with its asks to the directory running. */
@Composable
internal fun rememberLiveRadioState(): LiveRadioState {
    val state = rememberSaveable(saver = LiveRadioState.Saver) { LiveRadioState() }
    LaunchedEffect(Unit) { state.loadGenres() }
    LaunchedEffect(state.query, state.genre, state.drawn) { state.load() }
    return state
}
