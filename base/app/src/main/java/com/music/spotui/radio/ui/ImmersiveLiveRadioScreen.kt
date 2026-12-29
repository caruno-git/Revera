package com.music.spotui.radio.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import kotlinx.coroutines.launch
import app.myspoti.engine.R
import com.music.spotui.radio.RadioFavoritesStore
import com.music.spotui.radio.RadioPlayer
import com.music.spotui.radio.RadioStation
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveListRow
import com.music.spotui.ui.immersive.components.ImmersiveMessageState
import com.music.spotui.ui.immersive.components.ImmersiveSearchField
import com.music.spotui.ui.immersive.components.SectionHeader
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.immersive.components.immersiveSongListSkeleton
import com.music.spotui.ui.immersive.pages.ImmersivePage
import com.music.spotui.ui.immersive.screens.ImmersiveChip
import com.music.spotui.ui.immersive.screens.ImmersiveChipRow

/**
 * The Live Radio screen of the Immersive look, on the same [LiveRadioState] as the Classic
 * [LiveRadioScreen]: the page scaffold with its large title, the search capsule, the genre pills
 * and the stations as list rows, the favorites first while nothing is searched.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImmersiveLiveRadioScreen(navController: NavController) {
    val state = rememberLiveRadioState()
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // "Move": a handle on each favorite, to put them in another order (again: done), as on a playlist.
    val favs = rememberRadioFavoritesSectionState(listState, state.browsing) { "fav:$it" }
    val sectionTitle = liveRadioSectionHeading(state)
    PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = { state.refresh() }, modifier = Modifier.fillMaxSize()) {
    ImmersivePage(
        title = stringResource(R.string.live_radio_title),
        subtitle = stringResource(R.string.live_radio_subtitle),
        onBack = { navController.popBackStack() },
        listState = listState,
    ) {
        item(key = "radio:search") {
            ImmersiveSearchField(
                query = state.query, onQueryChange = { state.query = it }, onSubmit = {},
                placeholder = stringResource(R.string.live_radio_search_hint),
                modifier = Modifier.padding(horizontal = Immersive.Gutter, vertical = 6.dp),
            )
        }
        item(key = "radio:shuffle") {
            ShuffleButton(RadioPlayer.shuffling.value) { scope.launch { announceShuffle(context, RadioPlayer.shuffle()) } }
        }
        if (state.genres.isNotEmpty()) item(key = "radio:genres") {
            ImmersiveChipRow {
                state.genres.forEach { g -> ImmersiveChip(g, selected = g == state.genre, onClick = { state.pick(g) }) }
            }
        }
        if (favs.favorites.isNotEmpty() && state.browsing) {
            item(key = "radio:favorites") {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(end = Immersive.Gutter)) {
                    Box(Modifier.weight(1f)) { SectionHeader(stringResource(R.string.live_radio_favorites)) }
                    if (favs.favorites.size > 1) Icon(
                        Icons.Rounded.DragHandle,
                        contentDescription = stringResource(if (favs.moving) R.string.done else R.string.edit_playlist_items_move_chip),
                        tint = if (favs.moving) Immersive.Accent else Immersive.TextSecondary,
                        modifier = Modifier.size(36.dp).clip(CircleShape)
                            .immersiveClickable(onClick = favs.toggleMoving, pressedScale = 0.9f).padding(6.dp),
                    )
                }
            }
            if (favs.reordering) item(key = "radio:reorder-hint") {
                Text(stringResource(R.string.live_radio_reorder_hint), color = Immersive.TextSecondary, fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = Immersive.Gutter, vertical = 4.dp))
            }
            items(favs.shown, key = { "fav:" + it.stationUuid }) {
                StationRow(
                    it,
                    rowModifier = if (favs.reordering) movableFavorite(favs.drag, it.stationUuid, Immersive.Raised) else Modifier,
                    handle = if (favs.reordering) favs.drag.handle(it.stationUuid) else null,
                )
            }
        }
        item(key = "radio:section") {
            SectionHeader(sectionTitle)
        }
        // Said even over the curated picks: what follows them is missing.
        if (state.error) item(key = "radio:error") { ImmersiveMessageState(stringResource(R.string.live_radio_error)) }
        val results = state.results
        when {
            state.loading && results == null -> immersiveSongListSkeleton(keyPrefix = "radio:skeleton")
            results?.isEmpty() == true && !state.error && state.unplayable == 0 -> item(key = "radio:empty") {
                ImmersiveMessageState(stringResource(R.string.live_radio_no_results))
            }
            else -> items(results.orEmpty(), key = { it.stationUuid }) { StationRow(it) }
        }
        if (state.unplayable > 0) item(key = "radio:unplayable") {
            ImmersiveMessageState(pluralStringResource(R.plurals.lib_radio_unplayable, state.unplayable, state.unplayable))
        }
    }
    }
}

/** The pill under the search field: plays a random station of the whole directory; a spinner while one is looked for. */
@Composable
private fun ShuffleButton(busy: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier.padding(horizontal = Immersive.Gutter, vertical = 6.dp).fillMaxWidth().height(44.dp)
            .clip(RoundedCornerShape(50)).background(Immersive.Text)
            .immersiveClickable(onClick = { if (!busy) onClick() }, pressedScale = 0.97f),
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = Immersive.Page, strokeWidth = 2.dp)
        else Icon(Icons.Rounded.Shuffle, contentDescription = null, tint = Immersive.Page, modifier = Modifier.size(20.dp))
        Text(stringResource(R.string.live_radio_shuffle), color = Immersive.Page, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun StationRow(station: RadioStation, rowModifier: Modifier = Modifier, handle: Modifier? = null) {
    val row = rememberStationRowState(station)
    ImmersiveListRow(
        title = station.name,
        subtitle = row.subtitle,
        imageUrl = station.favicon.ifBlank { null },
        round = false,
        onClick = { RadioPlayer.play(station) },
        modifier = rowModifier,
        playing = row.playing,
        trailing = {
            if (handle != null) Icon(
                Icons.Rounded.DragHandle,
                contentDescription = stringResource(R.string.edit_playlist_items_move_chip),
                tint = Immersive.TextSecondary,
                modifier = handle.size(36.dp).padding(6.dp),
            ) else Icon(
                if (row.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = stringResource(if (row.favorite) R.string.live_radio_unfavorite else R.string.live_radio_favorite),
                tint = if (row.favorite) Immersive.Accent else Immersive.TextSecondary,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .immersiveClickable(onClick = { RadioFavoritesStore.toggle(station) }, pressedScale = 0.9f)
                    .padding(7.dp),
            )
        },
    )
}
