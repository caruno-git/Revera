package com.music.spotui.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.myspoti.api.MediaCard
import app.myspoti.engine.R
import app.myspoti.extensions.Hook
import app.myspoti.extensions.Surface as ExtensionSurface
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.Features
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SearchResults
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.RecentItem
import com.music.spotui.data.preferences.addRecentItem
import com.music.spotui.data.preferences.clearRecentItems
import com.music.spotui.data.preferences.getRecentItems
import com.music.spotui.data.preferences.removeRecentItem
import com.music.spotui.data.preferences.toRecentItem
import com.music.spotui.data.preferences.toSong
import com.music.spotui.di.SongPlayer
import com.music.spotui.extensions.ExtensionBlocks
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.SwipeToQueue
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.cappedPageWidth
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.TabReselect
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.categoryRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.navigation.profileRoute
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.PageFill
import com.music.spotui.ui.theme.tone
import com.music.spotui.ui.viewmodel.SearchViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

@Composable
fun SearchScreen(navController: NavController) {
    val searchViewModel: SearchViewModel = viewModel()
    val results by searchViewModel.results.collectAsState()
    val searchResults = (results as? Response.Success)?.data ?: SearchResults()

    Surface(
        color = PageFill,
        modifier = Modifier
            .fillMaxSize()
            .background(PageFill),
    ) {
        SumUpSearchScreen(
            navController = navController,
            results = searchResults,
            searchViewModel = searchViewModel,
            loading = results is Response.Loading,
            failed = results is Response.Error,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SumUpSearchScreen(
    navController: NavController,
    results: SearchResults,
    searchViewModel: SearchViewModel,
    loading: Boolean = false,
    failed: Boolean = false,
) {
    val context = LocalContext.current
    val text = searchViewModel.query
    var searchFocused by remember { mutableStateOf(false) }
    var recents by remember {
        mutableStateOf(getRecentItems(context).filter { Features.PODCASTS || it.type != "show" })
    }
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    val listState = rememberLazyListState()
    val searchFieldFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        TabReselect.search.collect {
            runCatching { searchFieldFocus.requestFocus() }
            if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                listState.animateScrollToItem(0)
            }
        }
    }
    val filter = searchViewModel.filter
    menuSong?.let { sel ->
        SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
        )
    }

    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val dismissKeyboard = { keyboard?.hide(); focusManager.clearFocus() }
    val recordRecent: (RecentItem) -> Unit = { item ->
        dismissKeyboard()
        addRecentItem(context, item)
        recents = getRecentItems(context).filter { Features.PODCASTS || it.type != "show" }
    }
    val mixed = remember(results, filter) { filterSearchResults(results, filter).distinctBy { it.stableKey() } }
    val uniqueRecents = remember(recents) { recents.distinctBy { "${it.type}:${it.key}" } }
    val uniqueShows = remember(results.shows) { results.shows.distinctBy { it.id.ifBlank { it.name } } }
    val uniqueEpisodes = remember(results.episodes) { results.episodes.distinctBy { it.id } }
    val profiles by produceState(emptyList<MediaCard>(), text, filter) {
        value = emptyList()
        if (filter != SearchFilter.Profiles || text.isBlank()) return@produceState
        delay(250)
        value = runCatching { MyspotiRuntime.api.search.users(text.trim(), limit = 30).items }.getOrDefault(emptyList())
            .distinctBy { it.uri }
    }
    val suggestions by produceState(emptyList<String>(), text) {
        value = emptyList()
        if (text.isBlank()) return@produceState
        delay(300)
        value = runCatching { MyspotiRuntime.api.search.suggestions(text.trim(), 6) }.getOrDefault(emptyList())
            .filter { !it.equals(text.trim(), ignoreCase = true) }
            .distinct()
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(bottom = bottomBarsSpace()),
        modifier = Modifier
            .fillMaxSize()
            .cappedPageWidth()
            .background(PageFill)
            .statusBarsPadding(),
    ) {
        item { SearchTopBar() }
        stickyHeader {
            SearchStickyBar(
                text,
                onFocusChange = { searchFocused = it },
                focusRequester = searchFieldFocus,
            ) {
                searchViewModel.search(it)
            }
        }

        if (text.isBlank()) {
            if (searchFocused && recents.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp, 16.dp, 16.dp, 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            stringResource(R.string.assisted_curation_search_search_history_title),
                            color = AppText,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            stringResource(R.string.chat_content_picker_clear_recent_searches),
                            color = AppMuted,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.pressable(0.96f) {
                                clearRecentItems(context)
                                recents = emptyList()
                                clearSpotifyRecents()
                            },
                        )
                    }
                }
                items(
                    count = uniqueRecents.size,
                    key = { i -> "recent:${uniqueRecents[i].type}:${uniqueRecents[i].key}" },
                    contentType = { i -> "recent:${uniqueRecents[i].type}" },
                ) { i ->
                    val item = uniqueRecents[i]
                    val row: @Composable () -> Unit = {
                        RecentItemRow(
                            item = item,
                            onClick = {
                                when (item.type) {
                                    "song" -> item.toSong()?.let { song ->
                                        searchViewModel.startRadioFromSong(song)
                                        SongPlayer.playSong(song.url, context, songs = listOf(song), alone = true)
                                    }
                                    "artist" -> navController.navigate(artistRoute(item.name, item.key.takeIf { it != item.name }.orEmpty()))
                                    "album" -> navController.navigate(albumRoute(item.name, item.singer, item.key.takeIf { it != item.name }.orEmpty()))
                                    "show" -> navController.navigate(showRoute(item.key, item.name))
                                    "playlist" -> navController.navigate(playlistRoute(item.key, item.name))
                                }
                            },
                            onRemove = {
                                removeRecentItem(context, item)
                                recents = getRecentItems(context).filter { Features.PODCASTS || it.type != "show" }
                            },
                        )
                    }
                    val song = item.toSong()
                    if (song != null) SwipeToQueue(song, content = row) else row()
                }
            } else {
                item {
                    BrowseAllSection { genre, title ->
                        if (genre == NEW_RELEASES_GENRE) navController.navigate(Routes.NewReleases.route)
                        else navController.navigate(categoryRoute(genre, title))
                    }
                }
            }
        } else {
            if (suggestions.isNotEmpty()) item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    items(
                        count = suggestions.size,
                        key = { i -> "suggestion:${suggestions[i]}" },
                        contentType = { "suggestion" },
                    ) { i ->
                        val q = suggestions[i]
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(tone(0xFF2A2A2A))
                                .pressable(0.96f) { searchViewModel.search(q) }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Icon(Icons.Default.Search, null, tint = AppMuted, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(q, color = AppText, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            item { SearchFilterChips(filter) { searchViewModel.filter = it } }
            if (filter != SearchFilter.Profiles && mixed.isEmpty() && results.shows.isEmpty() && results.episodes.isEmpty()) item {
                SearchStatus(text, loading, failed) { searchViewModel.retry() }
            }
            if (filter == SearchFilter.Profiles) {
                items(
                    count = profiles.size,
                    key = { i -> "profile:${profiles[i].uri}" },
                    contentType = { "profile" },
                ) { i ->
                    val u = profiles[i]
                    SearchProfileRow(u.title, u.images.firstOrNull()?.url) {
                        dismissKeyboard()
                        navController.navigate(profileRoute(u.uri.substringAfterLast(':'), u.title))
                    }
                }
            }
            items(
                count = mixed.size,
                key = { i -> mixed[i].stableKey() },
                contentType = { i -> mixed[i]::class },
            ) { i ->
                when (val row = mixed[i]) {
                    is SearchRow.Song -> SwipeToQueue(row.song) {
                        SearchSongRow(
                            row.song,
                            searchViewModel,
                            onPlayed = { recordRecent(row.song.toRecentItem()) },
                            onLongClick = { menuSong = row.song },
                        )
                    }
                    is SearchRow.Artist -> SearchArtistRow(row.artist) {
                        recordRecent(
                            RecentItem(
                                type = "artist",
                                key = row.artist.id.ifBlank { row.artist.name },
                                name = row.artist.name,
                                image = row.artist.coverUri,
                            ),
                        )
                        navController.navigate(artistRoute(row.artist.name, row.artist.id))
                    }
                    is SearchRow.Album -> SearchAlbumRow(row.album) {
                        recordRecent(
                            RecentItem(
                                type = "album",
                                key = row.album.spotifyId.ifBlank { row.album.name },
                                name = row.album.name,
                                singer = row.album.artists,
                                image = row.album.coverUri,
                            ),
                        )
                        navController.navigate(albumRoute(row.album.name, row.album.artists, row.album.spotifyId))
                    }
                    is SearchRow.Playlist -> SearchPlaylistRow(row.playlist) {
                        recordRecent(
                            RecentItem(
                                type = "playlist",
                                key = row.playlist.spotifyId,
                                name = row.playlist.name,
                                singer = row.playlist.subtitle,
                                image = row.playlist.coverUri,
                            ),
                        )
                        navController.navigate(playlistRoute(row.playlist.spotifyId, row.playlist.name))
                    }
                }
            }
            if (Features.PODCASTS && (filter == SearchFilter.Top || filter == SearchFilter.Podcasts)) {
                if (uniqueShows.isNotEmpty()) {
                    item { SearchSectionHeader(stringResource(R.string.assisted_curation_search_filter_podcasts)) }
                    items(
                        count = uniqueShows.size,
                        key = { i -> "show:${uniqueShows[i].id.ifBlank { uniqueShows[i].name }}" },
                        contentType = { "show" },
                    ) { i ->
                        val show = uniqueShows[i]
                        SearchShowRow(show) {
                            recordRecent(
                                RecentItem(
                                    type = "show",
                                    key = show.id,
                                    name = show.name,
                                    singer = show.publisher,
                                    image = show.coverUri,
                                ),
                            )
                            navController.navigate(showRoute(show.id, show.name))
                        }
                    }
                }
                if (uniqueEpisodes.isNotEmpty()) {
                    item { SearchSectionHeader(stringResource(R.string.assisted_curation_search_filter_episodes)) }
                    items(
                        count = uniqueEpisodes.size,
                        key = { i -> "episode:${uniqueEpisodes[i].id}" },
                        contentType = { "episode" },
                    ) { i ->
                        val ep = uniqueEpisodes[i]
                        SearchSongRow(
                            ep,
                            searchViewModel,
                            onPlayed = { recordRecent(ep.toRecentItem()) },
                            onLongClick = { menuSong = ep },
                        )
                    }
                }
                if (filter != SearchFilter.Profiles) item {
                    ExtensionBlocks(
                        Hook.SEARCH,
                        ExtensionSurface.SEARCH,
                        buildJsonObject { put("query", JsonPrimitive(text.trim())) }.toString(),
                        delayMs = 400,
                    )
                }
            }
        }
    }
}

/** A single row in the search results: a track, an artist, or an album. */
sealed class SearchRow {
    data class Song(val song: SongsModel) : SearchRow()
    data class Artist(val artist: ArtistsModel) : SearchRow()
    data class Album(val album: AlbumsModel) : SearchRow()
    data class Playlist(val playlist: LibraryEntry) : SearchRow()

    fun stableKey(): String = when (this) {
        is Song -> "song:${song.id}"
        is Artist -> "artist:${artist.id.ifBlank { artist.name }}"
        is Album -> "album:${album.spotifyId.ifBlank { album.name }}"
        is Playlist -> "playlist:${playlist.spotifyId.ifBlank { playlist.name }}"
    }
}

enum class SearchFilter(@StringRes val label: Int) {
    Top(R.string.assisted_curation_search_filter_top),
    Songs(R.string.assisted_curation_search_filter_songs),
    Artists(R.string.assisted_curation_search_filter_artists),
    Albums(R.string.assisted_curation_search_filter_albums),
    Playlists(R.string.assisted_curation_search_filter_playlists),
    Podcasts(R.string.assisted_curation_search_filter_podcasts),
    Profiles(R.string.search_filter_profiles),
}

private fun filterSearchResults(results: SearchResults, filter: SearchFilter): List<SearchRow> = when (filter) {
    SearchFilter.Top -> mixSearchResults(results)
    SearchFilter.Songs -> results.songs.map { SearchRow.Song(it) }
    SearchFilter.Artists -> results.artists.map { SearchRow.Artist(it) }
    SearchFilter.Albums -> results.albums.map { SearchRow.Album(it) }
    SearchFilter.Playlists -> results.playlists.map { SearchRow.Playlist(it) }
    SearchFilter.Podcasts, SearchFilter.Profiles -> emptyList()
}

private fun mixSearchResults(results: SearchResults): List<SearchRow> {
    val songs = results.songs.iterator()
    val artists = results.artists.iterator()
    val albums = results.albums.iterator()
    val playlists = results.playlists.take(5).iterator()
    val out = ArrayList<SearchRow>()
    while (songs.hasNext() || artists.hasNext() || albums.hasNext() || playlists.hasNext()) {
        repeat(2) { if (songs.hasNext()) out += SearchRow.Song(songs.next()) }
        if (artists.hasNext()) out += SearchRow.Artist(artists.next())
        if (albums.hasNext()) out += SearchRow.Album(albums.next())
        if (playlists.hasNext()) out += SearchRow.Playlist(playlists.next())
    }
    return out
}

/** Spotify's own recent searches, cleared with the app's list. */
private fun clearSpotifyRecents() {
    val runtime = MyspotiRuntime
    runtime.scope.launch { runCatching { runtime.api.search.clearRecent() } }
}
