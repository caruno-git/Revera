package com.music.spotui.radio.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.radio.RadioFavoritesStore
import com.music.spotui.radio.RadioPlayer
import com.music.spotui.radio.RadioStation
import com.music.spotui.ui.components.FindInListField
import com.music.spotui.ui.components.MinTouch
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.immersive.components.ImmersivePlayingBars
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.PageFade
import com.music.spotui.ui.theme.PageFill
import com.music.spotui.ui.theme.headerTint
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.launch

/**
 * The Live Radio screen of the Classic look ([ImmersiveLiveRadioScreen] is the Immersive one):
 * search the radio-browser.info directory, browse a handful of popular genres, and keep
 * favorites (see [LiveRadioState]). Deliberately its own small screen rather than reusing Library's
 * list/grid machinery — stations have no album, no artist, no duration, so little of that
 * machinery would apply.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveRadioScreen(navController: NavController) {
    val state = rememberLiveRadioState()
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // "Move": a handle on each favorite, to put them in another order (again: done), as on a playlist.
    val favs = rememberRadioFavoritesSectionState(listState, state.browsing) { "fav-$it" }
    val sectionTitle = liveRadioSectionHeading(state)
    val headerTop = headerTint(Color(0xFF1C6E7A), 0f)
    val pageFade = PageFade
    val headerBrush = remember(headerTop, pageFade) { Brush.verticalGradient(listOf(headerTop, pageFade)) }

    Box(Modifier.fillMaxSize().background(PageFill)) {
        PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = { state.refresh() }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = bottomBarsSpace())) {
            item(key = "radio:header") {
                Column(
                    Modifier.fillMaxWidth()
                        .background(headerBrush)
                        .statusBarsPadding().padding(horizontal = 16.dp),
                ) {
                    Spacer(Modifier.height(56.dp))
                    Image(
                        painterResource(R.drawable.live_radio_cover), null,
                        modifier = Modifier.align(Alignment.CenterHorizontally).size(120.dp).clip(RoundedCornerShape(6.dp)),
                    )
                    Text(stringResource(R.string.live_radio_title), color = AppText, fontSize = 26.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 16.dp))
                    Text(stringResource(R.string.live_radio_subtitle), color = AppMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                    Spacer(Modifier.height(14.dp))
                    FindInListField(state.query, { state.query = it }, stringResource(R.string.live_radio_search_hint), Modifier.fillMaxWidth())
                    Spacer(Modifier.height(10.dp))
                    ShuffleButton(RadioPlayer.shuffling.value) {
                        scope.launch { announceShuffle(context, RadioPlayer.shuffle()) }
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }

            if (favs.favorites.isNotEmpty() && state.browsing) {
                item(key = "fav-header") {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(end = 4.dp)) {
                        Box(Modifier.weight(1f)) { SectionTitle(stringResource(R.string.live_radio_favorites)) }
                        if (favs.favorites.size > 1) Icon(
                            Icons.Default.DragHandle,
                            contentDescription = stringResource(if (favs.moving) R.string.done else R.string.edit_playlist_items_move_chip),
                            tint = if (favs.moving) AppAccent else AppText.copy(alpha = 0.8f),
                            modifier = Modifier.size(MinTouch).pressable(0.9f, onClick = favs.toggleMoving).wrapContentSize().size(26.dp),
                        )
                    }
                }
                if (favs.reordering) item(key = "fav-hint") {
                    Text(stringResource(R.string.live_radio_reorder_hint), color = AppMuted, fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                }
                itemsIndexed(favs.shown, key = { _, s -> "fav-${s.stationUuid}" }) { _, s ->
                    StationRow(
                        s,
                        rowModifier = if (favs.reordering) movableFavorite(favs.drag, s.stationUuid, tone(0xFF2A2A2A)) else Modifier,
                        handle = if (favs.reordering) favs.drag.handle(s.stationUuid) else null,
                    )
                }
                item(key = "fav-spacer") { Spacer(Modifier.height(8.dp)) }
            }

            if (state.genres.isNotEmpty()) item(key = "radio:genres") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    for (g in state.genres) {
                        val on = g == state.genre
                        Text(
                            g, color = if (on) Color.Black else AppText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clip(RoundedCornerShape(50))
                                .background(if (on) AppAccent else tone(0xFF2A2A2A))
                                .pressable(0.95f) { state.pick(g) }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        )
                    }
                }
            }

            item(key = "radio:section") {
                SectionTitle(sectionTitle)
            }

            // Said even over the curated picks: what follows them is missing.
            if (state.error) item(key = "radio:error") {
                Text(stringResource(R.string.live_radio_error), color = AppMuted, fontSize = 14.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 16.dp))
            }
            val results = state.results
            when {
                state.loading && results == null -> item(key = "radio:loading") {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = AppAccent)
                    }
                }
                results?.isEmpty() == true && !state.error && state.unplayable == 0 -> item(key = "radio:empty") {
                    Text(stringResource(R.string.live_radio_no_results), color = AppMuted, fontSize = 14.sp,
                        modifier = Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center)
                }
                else -> itemsIndexed(results.orEmpty(), key = { _, s -> s.stationUuid }) { _, s ->
                    StationRow(s)
                }
            }
            if (state.unplayable > 0) item(key = "radio:unplayable") {
                Text(pluralStringResource(R.plurals.lib_radio_unplayable, state.unplayable, state.unplayable), color = AppMuted,
                    fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 16.dp))
            }
        }
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.statusBarsPadding().padding(12.dp).size(40.dp).clip(CircleShape)
                .background(AppBackground.copy(alpha = 0.4f)).pressable { navController.navigateUp() },
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.accessibility_navigate_back), tint = AppText)
        }
    }
}

/** The pill under the search field: plays a random station of the whole directory; a spinner while one is looked for. */
@Composable
private fun ShuffleButton(busy: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(50)).background(AppAccent)
            .pressable(0.97f) { if (!busy) onClick() }.padding(horizontal = 16.dp),
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = Color.Black, strokeWidth = 2.dp)
        else Icon(painterResource(R.drawable.ic_shuffle), null, tint = Color.Black, modifier = Modifier.size(20.dp))
        Text(stringResource(R.string.live_radio_shuffle), color = Color.Black, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, color = AppText, fontSize = 17.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun StationRow(station: RadioStation, rowModifier: Modifier = Modifier, handle: Modifier? = null) {
    val row = rememberStationRowState(station)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = rowModifier.fillMaxWidth().pressable(0.97f) { RadioPlayer.play(station) }
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Box(Modifier.size(48.dp)) {
            GlideImage(
                model = station.favicon, contentDescription = null, contentScale = ContentScale.Crop,
                loading = placeholder(R.drawable.live_radio_cover), failure = placeholder(R.drawable.live_radio_cover),
                modifier = Modifier.matchParentSize().clip(RoundedCornerShape(4.dp)),
            )
            // The same three dancing bars a playing song shows over its cover elsewhere in the app.
            if (row.playing) ImmersivePlayingBars(Modifier.align(Alignment.Center))
        }
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(station.name, color = if (row.current) AppAccent else AppText, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (row.subtitle.isNotBlank()) Text(row.subtitle, color = AppMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (handle != null) Icon(
            Icons.Default.DragHandle,
            contentDescription = stringResource(R.string.edit_playlist_items_move_chip),
            tint = AppText.copy(alpha = 0.7f),
            modifier = handle.size(28.dp),
        ) else Icon(
            painterResource(if (row.favorite) R.drawable.ic_favorite_filled else R.drawable.ic_favorite),
            contentDescription = stringResource(if (row.favorite) R.string.live_radio_unfavorite else R.string.live_radio_favorite),
            tint = if (row.favorite) AppAccent else AppText,
            modifier = Modifier.size(24.dp).pressable(0.9f) { RadioFavoritesStore.toggle(station) },
        )
    }
}
