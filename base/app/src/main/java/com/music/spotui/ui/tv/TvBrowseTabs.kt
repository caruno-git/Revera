/*
 * The shell, Home shelves and list page follow Apple Music TV
 * (https://github.com/JObersi10/apple-music-tv), GPL-3.0, android/app/src/main/java/com/applemusicktv/ui/
 * AppShell.kt, screens/HomeScreen.kt and screens/PlaylistDetailScreen.kt at 7e5c594.
 * Modified for Myspoti, 2026-11.
 */
// Parts adapted from Android's Jetcaster sample (https://github.com/android/compose-samples), Copyright 2024 The Android Open Source Project, Apache License 2.0.
// Parts adapted from Android's JetStream sample (https://github.com/android/tv-samples), Copyright 2023 Google LLC, Apache License 2.0.
package com.music.spotui.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.myspoti.engine.R
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Features
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SearchResults
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.entity.withoutDj
import com.music.spotui.di.Graph
import com.music.spotui.ui.viewmodel.HomeViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** Home: Spotify's shelves as rows of covers, the first one big. Artists and shows stay on the phone. */
@Composable
internal fun TvHome(onOpen: (TvPage) -> Unit) {
    val vm: HomeViewModel = viewModel()
    val home by vm.home.collectAsState()
    val feed = (home as? Response.Success)?.data
    when {
        feed == null && home is Response.Loading -> TvShelfSkeleton(hero = true)
        feed == null -> TvRetry { vm.retry() }
        else -> TvHomeShelves(feed.greeting, feed.sections, onOpen)
    }
}

private data class TvHomeEntry(val item: HomeItem, val page: TvPage)
private data class TvHomeSection(val title: String, val entries: List<TvHomeEntry>)

/**
 * Home: the featured banner (the first shelf's first items, JetStream's FeaturedMoviesCarousel),
 * then the shelves as Jetcaster's Catalog: the first one in big cards, an untitled one named
 * [greeting]; each row gives the focus back to the card it last had (focusRestorer).
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun TvHomeShelves(greeting: String, feedSections: List<HomeSection>, onOpen: (TvPage) -> Unit) {
    val likedName = stringResource(R.string.collection_liked_songs_title)
    val homeName = stringResource(R.string.navigationbar_musicappitems_home_title)
    val albumKind = stringResource(R.string.album)
    val playlistKind = stringResource(R.string.assisted_curation_search_playlist)
    val artistKind = stringResource(R.string.artist_subtitle)
    val podcastKind = stringResource(R.string.album_type_podcast)
    val kinds = remember(albumKind, playlistKind, artistKind, podcastKind) {
        TvKinds(albumKind, playlistKind, artistKind, podcastKind)
    }
    val sections = remember(feedSections, likedName) {
        feedSections.withoutDj()
            .mapNotNull { s ->
                val resolved = s.items.mapNotNull { item -> item.page(likedName)?.let { TvHomeEntry(item, it) } }
                if (resolved.isEmpty()) null else TvHomeSection(s.title, resolved)
            }
    }
    val featured = remember(sections) { sections.firstOrNull()?.entries?.take(5).orEmpty() }
    val heroItems = remember(featured, kinds) {
        featured.map { (item, _) -> TvHeroItem(item.name, item.subtitleText(), kinds.of(item), item.imageUrl) }
    }
    val first = remember { FocusRequester() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 16.dp, bottom = 60.dp), verticalArrangement = Arrangement.spacedBy(TvSpace.section - 12.dp)) {
        if (heroItems.isNotEmpty()) item(key = "featured") {
            TvHero(
                heroItems,
                Modifier.padding(horizontal = TvSpace.start).focusRequester(first),
            ) { i -> featured.getOrNull(i)?.page?.let(onOpen) }
        }
        itemsIndexed(sections, key = { i, s -> "$i:${s.title}" }) { i, section ->
            val lead = i == 0
            Column(Modifier.fillMaxWidth()) {
                val title = section.title.ifBlank { greeting.ifBlank { homeName } }
                TvSectionTitle(title, Modifier.padding(start = TvSpace.start))
                LazyRow(
                    Modifier.focusRestorer(),
                    contentPadding = PaddingValues(horizontal = TvSpace.start, vertical = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(TvSpace.item),
                ) {
                    itemsIndexed(section.entries, key = { j, e -> "$j:${e.item.name}:${e.item.imageUrl}" }) { j, (item, page) ->
                        val focus = if (heroItems.isEmpty() && lead && j == 0) Modifier.focusRequester(first) else Modifier
                        if (lead) TvGradientCard(item.name, item.subtitleText(), item.imageUrl, TvSpace.cardMedium, focus) { onOpen(page) }
                        else TvAlbumCard(item.name, item.subtitleText(), item.imageUrl, 156.dp, round = item is HomeItem.Artist, modifier = focus) { onOpen(page) }
                    }
                }
            }
        }
    }
    LaunchedEffect(sections.isNotEmpty()) { if (sections.isNotEmpty()) runCatching { delay(80); first.requestFocus() } }
}

/** The words over the featured banner: what kind of item it shows. */
private class TvKinds(val album: String, val playlist: String, val artist: String, val show: String) {
    fun of(item: HomeItem) = when (item) {
        is HomeItem.Song -> ""
        is HomeItem.Album -> album
        is HomeItem.Playlist -> playlist
        is HomeItem.Artist -> artist
        is HomeItem.Show -> show
    }
}

/** The page a Home card opens, or null for one the TV cannot open (a card with no id, a single episode). */
private fun HomeItem.page(likedName: String): TvPage? = when (this) {
    is HomeItem.Song -> null
    is HomeItem.Album -> if (id.isBlank()) null else TvPage.Songs(LibraryEntry(id, name, artists.ifBlank { subtitle }, imageUrl, isPlaylist = false, uri = if (id.contains(':')) id else "spotify:album:$id"))
    is HomeItem.Playlist -> when {
        id == Api.HomeCache.LIKED_SONGS_ID -> TvPage.Songs(LibraryEntry("collection", likedName, "", imageUrl, isPlaylist = true, uri = TV_LIKED_URI))
        id.isNotBlank() -> TvPage.Songs(LibraryEntry(id, name, subtitle, imageUrl, isPlaylist = true, uri = if (id.contains(':')) id else "spotify:playlist:$id"))
        else -> null
    }
    is HomeItem.Artist -> if (id.isBlank()) null else TvPage.Artist(id, name)
    is HomeItem.Show -> if (id.isBlank() || isEpisode || !Features.PODCASTS) null else TvPage.Show(uri.ifBlank { id }, name)
}

private fun HomeItem.subtitleText(): String = when (this) {
    is HomeItem.Song -> song.singer
    is HomeItem.Album -> artists.ifBlank { subtitle }
    is HomeItem.Playlist -> subtitle
    is HomeItem.Show -> subtitle
    is HomeItem.Artist -> ""
}

/** Liked Songs, then the playlists and albums of Your Library (a folder opens its own list of them). */
@Composable
internal fun TvLibrary(onOpen: (TvPage) -> Unit) {
    val context = LocalContext.current
    var folder by remember { mutableStateOf<LibraryEntry?>(null) }
    var entries by remember { mutableStateOf<List<LibraryEntry>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    BackHandler(enabled = folder != null) { folder = null }
    LaunchedEffect(folder, attempt) {
        failed = false
        val f = folder
        val flow = if (f == null) Graph.api.getLibraryRoot() else Graph.api.getLibraryFolder(f.folderUri)
        when (val r = flow.first { it !is Response.Loading }) {
            is Response.Success -> {
                val liked = LibraryEntry("collection", context.getString(R.string.collection_liked_songs_title), "", Api.HomeCache.LIKED_COVER, isPlaylist = true, uri = TV_LIKED_URI)
                entries = (if (f == null) listOf(liked) else emptyList()) + r.data.filter { it.folderUri.isNotEmpty() || it.opens() }.filterNot { it.uri == TV_LIKED_URI }
            }
            else -> failed = true
        }
    }
    val list = entries
    when {
        failed && list == null -> TvRetry { attempt++ }
        list == null -> TvShelfSkeleton()
        else -> TvGrid(list) { e -> if (e.folderUri.isNotEmpty()) folder = e else onOpen(e.page()) }
    }
}

@Composable
private fun TvGrid(entries: List<LibraryEntry>, modifier: Modifier = Modifier, onClick: (LibraryEntry) -> Unit) {
    val first = remember { FocusRequester() }
    LazyVerticalGrid(
        GridCells.Adaptive(180.dp),
        modifier,
        contentPadding = PaddingValues(horizontal = TvSpace.start, vertical = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(TvSpace.item),
        verticalArrangement = Arrangement.spacedBy(TvSpace.medium),
    ) {
        itemsIndexed(entries, key = { _, it -> it.uri.ifEmpty { it.folderUri.ifEmpty { it.spotifyId } } }) { i, e ->
            TvAlbumCard(e.name, e.subtitle, e.coverUri, 156.dp, round = ":artist:" in e.uri, modifier = if (i == 0) Modifier.focusRequester(first) else Modifier) { onClick(e) }
        }
    }
    LaunchedEffect(entries) { runCatching { delay(80); first.requestFocus() } }
}

/**
 * Search: the field (the TV's own keyboard opens on it), then the songs in two columns and shelves
 * of artists, albums, playlists and (podcasts on) shows.
 */
@Composable
internal fun TvSearch(onOpen: (TvPage) -> Unit, onPlayed: () -> Unit) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var asked by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<SearchResults?>(null) }
    var failed by remember { mutableStateOf(false) }
    val field = remember { FocusRequester() }
    LaunchedEffect(asked) {
        if (asked.isBlank()) return@LaunchedEffect
        failed = false
        when (val r = Graph.api.searchEverything(asked).first { it !is Response.Loading }) {
            is Response.Success -> found = r.data
            else -> failed = true
        }
    }
    LaunchedEffect(Unit) { runCatching { delay(80); field.requestFocus() } }
    Column(Modifier.fillMaxSize().padding(top = 16.dp)) {
        Row(
            Modifier.padding(horizontal = TvSpace.start),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextField(
                query,
                { query = it },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.immersive_shell_search_hint)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { asked = query.trim() }),
                shape = RoundedCornerShape(12.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color(0xFF2C2C2E),
                    unfocusedContainerColor = Color(0xFF1C1C1E),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    cursorColor = TvAccent,
                ),
                modifier = Modifier.width(520.dp).focusRequester(field),
            )
            TvPillButton(Icons.Default.Search, stringResource(R.string.tv_search_button), filled = true) {
                asked = query.trim()
            }
            if (query.isNotEmpty()) {
                TvPillButton(Icons.Default.Clear, stringResource(R.string.tv_clear_button), filled = false) {
                    query = ""
                    asked = ""
                    found = null
                    failed = false
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        val f = found
        when {
            failed -> Text(stringResource(R.string.search_failed), color = TvSubtle, fontSize = 16.sp, modifier = Modifier.padding(start = TvSpace.start))
            f == null -> Unit
            f.isEmpty() -> Text(
                context.getString(R.string.assisted_curation_search_empty_view_no_result_title, asked),
                color = TvSubtle,
                fontSize = 16.sp,
                modifier = Modifier.padding(start = TvSpace.start),
            )
            else -> TvSearchResults(f, onOpen) { s -> tvPlaySong(s, null, listOf(s)); onPlayed() }
        }
    }
}

private fun SearchResults.isEmpty() = songs.isEmpty() && albums.isEmpty() && artists.isEmpty() && playlists.isEmpty() && (!Features.PODCASTS || shows.isEmpty())

@Composable
internal fun TvSearchResults(f: SearchResults, onOpen: (TvPage) -> Unit, onSong: (SongsModel) -> Unit) {
    val artists = remember(f) { f.artists.filter { it.id.isNotBlank() } }
    val albums = remember(f) { f.albums.filter { it.spotifyId.isNotBlank() } }
    val shows = remember(f) { if (Features.PODCASTS) f.shows.filter { it.id.isNotBlank() } else emptyList() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 60.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        if (f.songs.isNotEmpty()) item("songs") {
            Column(Modifier.padding(horizontal = TvSpace.start)) {
                TvSectionTitle(stringResource(R.string.assisted_curation_search_filter_songs), Modifier)
                val songs = f.songs.take(8)
                Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                    listOf(songs.take(4), songs.drop(4)).forEach { part ->
                        Column(Modifier.weight(1f)) { part.forEach { s -> TvSongRow(s, null) { onSong(s) } } }
                    }
                }
            }
        }
        if (artists.isNotEmpty()) item("artists") {
            TvShelf(stringResource(R.string.assisted_curation_search_filter_artists)) {
                itemsIndexed(artists, key = { i, a -> "$i:${a.id}" }) { _, a ->
                    TvAlbumCard(a.name, "", a.coverUri, 140.dp, round = true) { onOpen(TvPage.Artist(a.id, a.name)) }
                }
            }
        }
        if (albums.isNotEmpty()) item("albums") {
            TvShelf(stringResource(R.string.assisted_curation_search_filter_albums)) {
                itemsIndexed(albums, key = { i, a -> "$i:${a.spotifyId}" }) { _, a ->
                    TvAlbumCard(a.name, a.artists, a.coverUri, 156.dp) {
                        onOpen(TvPage.Songs(LibraryEntry(a.spotifyId, a.name, a.artists, a.coverUri, isPlaylist = false, uri = "spotify:album:${a.spotifyId}")))
                    }
                }
            }
        }
        if (f.playlists.isNotEmpty()) item("playlists") {
            TvShelf(stringResource(R.string.assisted_curation_search_filter_playlists)) {
                itemsIndexed(f.playlists, key = { i, e -> "$i:${e.uri}" }) { _, e ->
                    TvAlbumCard(e.name, e.subtitle, e.coverUri, 156.dp) { onOpen(TvPage.Songs(e)) }
                }
            }
        }
        if (shows.isNotEmpty()) item("shows") {
            TvShelf(stringResource(R.string.assisted_curation_search_filter_podcasts)) {
                itemsIndexed(shows, key = { i, sh -> "$i:${sh.id}" }) { _, sh ->
                    TvAlbumCard(sh.name, sh.publisher, sh.coverUri, 156.dp) { onOpen(TvPage.Show(sh.id, sh.name)) }
                }
            }
        }
    }
}

/** A Library row the TV opens: a playlist, an album, an artist or (podcasts on) a show. */
private fun LibraryEntry.opens() = ":playlist:" in uri || ":album:" in uri || ":artist:" in uri || uri == TV_LIKED_URI ||
    (Features.PODCASTS && (":show:" in uri || ":audiobook:" in uri))

/** The page a Library row opens. */
private fun LibraryEntry.page(): TvPage = when {
    ":artist:" in uri -> TvPage.Artist(uri.substringAfterLast(':'), name)
    ":show:" in uri || ":audiobook:" in uri -> TvPage.Show(uri, name)
    else -> TvPage.Songs(this)
}
