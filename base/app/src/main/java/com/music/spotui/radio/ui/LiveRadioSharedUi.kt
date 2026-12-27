package com.music.spotui.radio.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import app.myspoti.engine.R
import com.music.spotui.di.Graph
import com.music.spotui.radio.RadioFavoritesStore
import com.music.spotui.radio.RadioPlayer
import com.music.spotui.radio.RadioStation
import java.util.Locale

internal class RadioFavoritesSectionState(
    val favorites: List<RadioStation>,
    val shown: List<RadioStation>,
    val moving: Boolean,
    val reordering: Boolean,
    val drag: RadioFavoriteDrag,
    val toggleMoving: () -> Unit,
)

@Composable
internal fun rememberRadioFavoritesSectionState(
    listState: LazyListState,
    browsing: Boolean,
    keyOf: (String) -> String,
): RadioFavoritesSectionState {
    val favorites by remember { derivedStateOf { RadioFavoritesStore.list() } }
    var moving by remember { mutableStateOf(false) }
    val reordering = moving && favorites.size > 1 && browsing
    val drag = rememberRadioFavoriteDrag(listState, keyOf)
    val favoriteIds = remember(favorites) { favorites.map { it.stationUuid } }
    drag.ids = favoriteIds
    LaunchedEffect(favorites, reordering) { drag.settle() }
    val favoritesById = remember(favorites) { favorites.associateBy { it.stationUuid } }
    val shown = if (reordering) drag.order?.mapNotNull { favoritesById[it] } ?: favorites else favorites
    return RadioFavoritesSectionState(
        favorites = favorites,
        shown = shown,
        moving = moving,
        reordering = reordering,
        drag = drag,
        toggleMoving = { moving = !moving },
    )
}

internal data class StationRowState(
    val current: Boolean,
    val playing: Boolean,
    val favorite: Boolean,
    val subtitle: String,
)

@Composable
internal fun rememberStationRowState(station: RadioStation): StationRowState {
    val stationSongId = remember(station.stationUuid) { RadioPlayer.songIdFor(station) }
    val current by remember(stationSongId) {
        derivedStateOf { Graph.currentSongState.songId.value == stationSongId }
    }
    val playing by remember(stationSongId) {
        derivedStateOf { current && Graph.currentSongState.playingState.value }
    }
    val favorite by remember(station.stationUuid) {
        derivedStateOf { RadioFavoritesStore.isFavorite(station.stationUuid) }
    }
    val subtitle = remember(station) { stationSubtitle(station) }
    return StationRowState(current = current, playing = playing, favorite = favorite, subtitle = subtitle)
}

@Composable
internal fun liveRadioSectionHeading(state: LiveRadioState): String = when {
    state.query.isNotBlank() -> stringResource(R.string.live_radio_search_results)
    state.genre.isNotBlank() -> state.genre.replaceFirstChar { ch ->
        if (ch.isLowerCase()) ch.titlecase(Locale.getDefault()) else ch.toString()
    }
    else -> stringResource(R.string.live_radio_popular)
}

/** Says what a shuffle could not do: nothing when a station started (or another was picked meanwhile). */
internal fun announceShuffle(context: Context, result: RadioPlayer.Shuffled) {
    val message = when (result) {
        RadioPlayer.Shuffled.NOTHING_FOUND -> R.string.live_radio_shuffle_none
        RadioPlayer.Shuffled.DIRECTORY_UNREACHABLE -> R.string.live_radio_error
        else -> return
    }
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}

/** A station's line under its name, either look: its country, first genre and bitrate. */
internal fun stationSubtitle(station: RadioStation): String = buildString {
    if (station.country.isNotBlank()) append(station.country)
    val tag = station.tags.firstOrNull()
    if (!tag.isNullOrBlank()) {
        if (isNotEmpty()) append(" · ")
        append(tag)
    }
    if (station.bitrateKbps > 0) {
        if (isNotEmpty()) append(" · ")
        append(station.bitrateKbps).append(" kbps")
    }
}
