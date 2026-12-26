/*
 * The shell, Home shelves and list page follow Apple Music TV
 * (https://github.com/JObersi10/apple-music-tv), GPL-3.0, android/app/src/main/java/com/applemusicktv/ui/
 * AppShell.kt, screens/HomeScreen.kt and screens/PlaylistDetailScreen.kt at 7e5c594.
 * Modified for Myspoti, 2026-11.
 *
 * Changes: Myspoti's own data (Home feed, Your Library, search, lists) and engine; one stack of
 * lists over the open tab instead of a navigation graph; no onboarding, video, radio, settings
 * or update checks (those stay on the phone).
 */
// Parts adapted from Android's Jetcaster sample (https://github.com/android/compose-samples), Copyright 2024 The Android Open Source Project, Apache License 2.0.
// Parts adapted from Android's JetStream sample (https://github.com/android/tv-samples), Copyright 2023 Google LLC, Apache License 2.0.
package com.music.spotui.ui.tv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.myspoti.engine.R
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Features
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.entity.withoutDj
import kotlinx.coroutines.delay

@Composable
internal fun TvHomeContent(
    home: Response<HomeFeedModel>,
    onRetry: () -> Unit,
    onSong: (SongsModel, List<SongsModel>) -> Unit,
    onOpen: (TvPage) -> Unit,
) {
    if (home is Response.Success) {
        TvHomeShelves(home.data.greeting, home.data.sections, onRetry, onSong, onOpen)
        return
    }
    // Keep the remote focused on Retry during the ViewModel's background retries.
    // A late success still replaces this screen, without cancelling the in-flight request.
    var showRetry by remember { mutableStateOf(home is Response.Error) }
    LaunchedEffect(home, showRetry) {
        if (showRetry) return@LaunchedEffect
        if (home is Response.Loading) delay(30_000)
        showRetry = true
    }
    if (showRetry) {
        val message = if (home is Response.Error) R.string.home_error else R.string.tv_home_delayed
        TvRetry(stringResource(message)) {
            if (home is Response.Loading) showRetry = false
            onRetry()
        }
    } else {
        TvShelfSkeleton(hero = true)
    }
}

/**
 * Home: the featured banner (the first shelf's first items, JetStream's FeaturedMoviesCarousel),
 * then the shelves as Jetcaster's Catalog: the first one in big cards, an untitled one named
 * [greeting]; each row gives the focus back to the card it last had (focusRestorer).
 */
private data class TvHomeEntry(val item: HomeItem, val page: TvPage?)
private data class TvHomeSection(val title: String, val entries: List<TvHomeEntry>)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TvHomeShelves(
    greeting: String,
    feedSections: List<HomeSection>,
    onRetry: () -> Unit,
    onSong: (SongsModel, List<SongsModel>) -> Unit,
    onOpen: (TvPage) -> Unit,
) {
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
                val resolved = s.items.mapNotNull { item ->
                    if (item is HomeItem.Song) {
                        val song = item.song
                        if (song.playable && song.url.isNotBlank() && !song.isEpisode && !song.isChapter) TvHomeEntry(item, null)
                        else null
                    } else item.page(likedName)?.let { TvHomeEntry(item, it) }
                }
                if (resolved.isEmpty()) null else TvHomeSection(s.title, resolved)
            }
    }
    if (sections.isEmpty()) {
        TvRetry(stringResource(R.string.home_empty), onRetry)
        return
    }
    fun open(entry: TvHomeEntry, shelf: TvHomeSection) {
        val item = entry.item
        if (item is HomeItem.Song) {
            onSong(item.song, shelf.entries.mapNotNull { (it.item as? HomeItem.Song)?.song })
        } else entry.page?.let(onOpen)
    }
    val featured = remember(sections) { sections.first().entries.take(5) }
    val heroItems = remember(featured, kinds) {
        featured.map { (item, _) -> TvHeroItem(item.name, item.subtitleText(), kinds.of(item), item.imageUrl) }
    }
    val first = remember { FocusRequester() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 16.dp, bottom = 60.dp), verticalArrangement = Arrangement.spacedBy(TvSpace.section - 12.dp)) {
        item(key = "featured") {
            TvHero(heroItems,
                Modifier.padding(horizontal = TvSpace.start).focusRequester(first)) { i -> featured.getOrNull(i)?.let { open(it, sections.first()) } }
        }
        itemsIndexed(sections, key = { i, s -> "$i:${s.title}" }) { i, section ->
            val lead = i == 0
            Column(Modifier.fillMaxWidth()) {
                val title = section.title.ifBlank { greeting.ifBlank { homeName } }
                TvSectionTitle(title, Modifier.padding(start = TvSpace.start))
                LazyRow(Modifier.focusRestorer(), contentPadding = PaddingValues(horizontal = TvSpace.start, vertical = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(TvSpace.item)) {
                    itemsIndexed(section.entries, key = { j, e -> "$j:${e.item.name}:${e.item.imageUrl}" }) { _, entry ->
                        val item = entry.item
                        if (lead) TvGradientCard(item.name, item.subtitleText(), item.imageUrl, TvSpace.cardMedium) { open(entry, section) }
                        else TvAlbumCard(item.name, item.subtitleText(), item.imageUrl, 156.dp, round = item is HomeItem.Artist) { open(entry, section) }
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { delay(80); first.requestFocus() } }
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
        id == Api.HomeCache.LIKED_SONGS_ID -> TvPage.Songs(LibraryEntry("collection", likedName, "", imageUrl, isPlaylist = true, uri = LIKED))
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
