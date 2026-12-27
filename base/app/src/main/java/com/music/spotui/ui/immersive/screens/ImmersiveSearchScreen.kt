/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/screens/SearchScreen.kt at edc1e6f.
 * Modified for Myspoti, 2026-10.
 */
package com.music.spotui.ui.immersive.screens

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.myspoti.api.MediaCard
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.Features
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SearchResults
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.RecentItem
import com.music.spotui.data.preferences.addRecentItem
import com.music.spotui.data.preferences.clearRecentItems
import com.music.spotui.data.preferences.getRecentItems
import com.music.spotui.data.preferences.removeRecentItem
import com.music.spotui.data.preferences.toRecentItem
import com.music.spotui.data.preferences.toSong
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.WindowSize
import com.music.spotui.ui.components.cappedPageWidth
import com.music.spotui.ui.components.launchVoiceSearch
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveSearchField
import com.music.spotui.ui.immersive.components.SectionHeader
import com.music.spotui.ui.immersive.sheets.ImmersiveSongOptionsSheet
import com.music.spotui.ui.immersive.shell.ImmersiveTopBar
import com.music.spotui.ui.immersive.shell.immersiveChromeScroll
import com.music.spotui.ui.immersive.shell.immersiveHazeSource
import com.music.spotui.ui.immersive.shell.immersiveLargeTitle
import com.music.spotui.ui.immersive.shell.immersiveTopContentPadding
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.TabReselect
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.categoryRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.navigation.profileRoute
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.screens.SearchFilter
import com.music.spotui.ui.viewmodel.SearchViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Search in the Immersive look: the page's large title over a sticky search field and filter
 * pills; the category tiles and the recent searches while nothing is typed; with a query, the
 * top result then songs, artists, albums, playlists and podcasts as sections. The view model,
 * actions, recents, suggestions and sheets are those of the Classic Search screen.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ImmersiveSearchScreen(navController: NavController) {
    val vm: SearchViewModel = viewModel()
    val results by vm.results.collectAsState()
    val data = (results as? Response.Success)?.data ?: SearchResults()
    val loading = results is Response.Loading
    val failed = results is Response.Error
    val context = LocalContext.current
    val text = vm.query
    val filter = vm.filter

    // Recents are the items opened from results, not the typed queries, and show only once the
    // field is focused.
    var searchFocused by remember { mutableStateOf(false) }
    var recents by remember { mutableStateOf(loadRecents(context)) }
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    menuSong?.let { sel ->
        ImmersiveSongOptionsSheet(song = sel, navController = navController, context = context, onDismiss = { menuSong = null })
    }
    // A tap on a result puts the keyboard away; the query and the list stay as they are.
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val dismissKeyboard = { keyboard?.hide(); focusManager.clearFocus() }
    val recordRecent: (RecentItem) -> Unit = { item ->
        dismissKeyboard()
        addRecentItem(context, item)
        recents = loadRecents(context)
    }

    // Re-tapping the Search tab focuses the field and scrolls to the top; no query is re-run.
    val listState = rememberLazyListState()
    val fieldFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        TabReselect.search.collect {
            runCatching { fieldFocus.requestFocus() }
            if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                listState.animateScrollToItem(0)
            }
        }
    }

    val profiles by produceState(emptyList<MediaCard>(), text, filter) {
        value = emptyList()
        if (filter != SearchFilter.Profiles || text.isBlank()) return@produceState
        delay(250)
        value = runCatching { MyspotiRuntime.api.search.users(text.trim(), limit = 30).items }.getOrDefault(emptyList())
    }
    val suggestions by produceState(emptyList<String>(), text) {
        value = emptyList()
        if (text.isBlank()) return@produceState
        delay(300)
        value = runCatching { MyspotiRuntime.api.search.suggestions(text.trim(), 6) }.getOrDefault(emptyList())
            .filter { !it.equals(text.trim(), ignoreCase = true) }
    }
    val tiles = rememberBrowseTiles()

    val title = stringResource(R.string.navigationbar_musicappitems_search_title)
    val playSong: (SongsModel) -> Unit = { song ->
        // A radio from the tapped track (queue = this song + recommendations), not the list.
        vm.startRadioFromSong(song)
        SongPlayer.playSong(song.url, context, songs = listOf(song), alone = true)
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Immersive.PageFill)) {
        // Wide windows: more browse tiles per row (two on phones), counted in the list's capped width.
        val browseCols = WindowSize.columnsIn(minOf(maxWidth, WindowSize.MaxPageWidth), 2, 220.dp)
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = immersiveTopContentPadding(), bottom = Immersive.BottomChrome),
            // The field and the results capped at a readable width, centred, on wide windows
            // (they ran 1800 dp long).
            modifier = Modifier.fillMaxSize().cappedPageWidth().immersiveHazeSource().immersiveChromeScroll(),
        ) {
            immersiveLargeTitle(title)
            stickyHeader(key = "search:field") {
                Column(Modifier.fillMaxWidth().background(Immersive.Page).padding(top = 4.dp, bottom = 6.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = Immersive.Gutter),
                    ) {
                        ImmersiveSearchField(
                            query = text,
                            onQueryChange = { vm.search(it) },
                            onSubmit = { vm.search(text) },
                            focusRequester = fieldFocus,
                            placeholder = stringResource(R.string.search_header_field_hint),
                            modifier = Modifier
                                .weight(1f)
                                .onFocusChanged { searchFocused = it.hasFocus },
                        )
                        Spacer(Modifier.width(8.dp))
                        // Voice search: the Google app's own "Search with your voice" for music.
                        ImmersiveVoiceSearchButton(onClick = { launchVoiceSearch(context) })
                    }
                    if (text.isNotBlank()) {
                        ImmersiveChipRow {
                            val filters = SearchFilter.entries.filter { it != SearchFilter.Podcasts || Features.PODCASTS }
                            filters.forEach { f ->
                                val on = f == filter
                                ImmersiveChip(stringResource(f.label), selected = on) {
                                    vm.filter = if (on && f != SearchFilter.Top) SearchFilter.Top else f
                                }
                            }
                        }
                    }
                }
            }

            if (text.isBlank()) {
                if (searchFocused && recents.isNotEmpty()) {
                    recentSearches(
                        recents = recents,
                        onOpen = { item -> openRecent(item, navController, vm, context) },
                        onRemove = {
                            removeRecentItem(context, it)
                            recents = loadRecents(context)
                        },
                        onClear = {
                            clearRecentItems(context)
                            recents = emptyList()
                            // The account's own list too, so other devices forget them as well.
                            val runtime = MyspotiRuntime
                            runtime.scope.launch { runCatching { runtime.api.search.clearRecent() } }
                        },
                    )
                } else {
                    item(key = "search:browse-header") { SectionHeader(stringResource(R.string.browse_all)) }
                    items(tiles.chunked(browseCols), key = { row -> "browse:" + row.first().key }) { row ->
                        BrowseTileRow(row = row, columns = browseCols) { tile ->
                            // A genre opens a catalogue (a page of curated playlists), not a keyword search.
                            if (tile.key == ImmersiveNewReleasesGenre) navController.navigate(Routes.NewReleases.route)
                            else navController.navigate(categoryRoute(tile.key, tile.title))
                        }
                    }
                }
            } else {
                // The completions for what is typed: one tap searches it.
                if (suggestions.isNotEmpty()) {
                    items(suggestions, key = { "suggest:$it" }) { term ->
                        SuggestionRow(term) { vm.search(term) }
                    }
                }
                searchResults(
                    data = data,
                    filter = filter,
                    profiles = profiles,
                    text = text,
                    loading = loading,
                    failed = failed,
                    onRetry = { vm.retry() },
                    currentSongId = vm.currentSongId.value,
                    playing = Graph.currentSongState.playingState.value,
                    onSong = { song -> recordRecent(song.toRecentItem()); playSong(song) },
                    onSongMore = { menuSong = it },
                    onArtist = { artist ->
                        recordRecent(RecentItem(type = "artist", key = artist.id.ifBlank { artist.name }, name = artist.name, image = artist.coverUri))
                        navController.navigate(artistRoute(artist.name, artist.id))
                    },
                    onAlbum = { album ->
                        recordRecent(
                            RecentItem(
                                type = "album",
                                key = album.spotifyId.ifBlank { album.name },
                                name = album.name,
                                singer = album.artists,
                                image = album.coverUri,
                            ),
                        )
                        navController.navigate(albumRoute(album.name, album.artists, album.spotifyId))
                    },
                    onPlaylist = { playlist ->
                        recordRecent(
                            RecentItem(
                                type = "playlist",
                                key = playlist.spotifyId,
                                name = playlist.name,
                                singer = playlist.subtitle,
                                image = playlist.coverUri,
                            ),
                        )
                        navController.navigate(playlistRoute(playlist.spotifyId, playlist.name))
                    },
                    onShow = { show ->
                        recordRecent(RecentItem(type = "show", key = show.id, name = show.name, singer = show.publisher, image = show.coverUri))
                        navController.navigate(showRoute(show.id, show.name))
                    },
                    onProfile = { card ->
                        dismissKeyboard()
                        navController.navigate(profileRoute(card.uri.substringAfterLast(':'), card.title))
                    },
                )
            }
        }
        ImmersiveTopBar(title, listState)
    }
}

private fun loadRecents(context: Context): List<RecentItem> =
    getRecentItems(context).filter { Features.PODCASTS || it.type != "show" }

/** Replays a recent song or opens its album, artist, show or playlist, as the Classic screen does. */
private fun openRecent(item: RecentItem, navController: NavController, vm: SearchViewModel, context: Context) {
    when (item.type) {
        "song" -> item.toSong()?.let { song ->
            vm.startRadioFromSong(song)
            SongPlayer.playSong(song.url, context, songs = listOf(song), alone = true)
        }
        "artist" -> navController.navigate(artistRoute(item.name, item.key.takeIf { it != item.name }.orEmpty()))
        "album" -> navController.navigate(albumRoute(item.name, item.singer, item.key.takeIf { it != item.name }.orEmpty()))
        "show" -> navController.navigate(showRoute(item.key, item.name))
        "playlist" -> navController.navigate(playlistRoute(item.key, item.name))
    }
}

/** The mic button beside the search field: opens the device's voice search for music. */
@Composable
private fun ImmersiveVoiceSearchButton(onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(46.dp)
            .clip(CircleShape)
            .background(Immersive.Raised, CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Icon(
            Icons.Outlined.Mic,
            contentDescription = stringResource(R.string.voice_search),
            tint = Immersive.Text,
            modifier = Modifier.size(22.dp),
        )
    }
}
