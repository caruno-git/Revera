/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopPlaylistSummary
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.ui.DesktopLibraryTab
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun DesktopLibraryPage(
    route: DesktopRoute.Library,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenWelcome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()

    val playlists by services.library.playlists.collectAsState()
    val likedTracks by services.library.likedTracks.collectAsState()
    val savedAlbums by services.library.savedAlbums.collectAsState()
    val savedArtists by services.library.savedArtists.collectAsState()
    val savedPodcasts by services.library.savedPodcasts.collectAsState()
    val libraryLoading by services.library.libraryLoading.collectAsState()
    val settings by services.settings.settings.collectAsState()
    val accountMode by services.auth.accountMode.collectAsState()

    var filterQuery by remember { mutableStateOf("") }
    var loadError by remember { mutableStateOf<String?>(null) }

    val activeTab = route.tab
    val pinnedSet = remember(settings.pinnedPlaylistUris) { settings.pinnedPlaylistUris.toSet() }

    LaunchedEffect(accountMode) {
        if (
            accountMode != DesktopAccountMode.NONE &&
            playlists.isEmpty() &&
            likedTracks.isEmpty() &&
            savedAlbums.isEmpty()
        ) {
            loadError = null
            try {
                services.library.refreshLibrary(force = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loadError = e.message ?: "Could not load your library."
            }
        }
    }

    val trimmedFilter = filterQuery.trim()
    val filteredPlaylists = remember(playlists, pinnedSet, trimmedFilter) {
        val base = if (trimmedFilter.isBlank()) {
            playlists
        } else {
            playlists.filter { pl ->
                pl.name.contains(trimmedFilter, ignoreCase = true) ||
                    (pl.owner?.contains(trimmedFilter, ignoreCase = true) == true)
            }
        }
        base.sortedByDescending { it.pinned || it.uri in pinnedSet }
    }
    val filteredLiked = remember(likedTracks, trimmedFilter) {
        if (trimmedFilter.isBlank()) likedTracks
        else likedTracks.filter { tr ->
            tr.title.contains(trimmedFilter, ignoreCase = true) ||
                tr.artist.contains(trimmedFilter, ignoreCase = true) ||
                tr.album.contains(trimmedFilter, ignoreCase = true)
        }
    }
    val filteredAlbums = remember(savedAlbums, trimmedFilter) { filterMediaItems(savedAlbums, trimmedFilter) }
    val filteredArtists = remember(savedArtists, trimmedFilter) { filterMediaItems(savedArtists, trimmedFilter) }
    val filteredPodcasts = remember(savedPodcasts, trimmedFilter) { filterMediaItems(savedPodcasts, trimmedFilter) }

    val refreshLibraryAction: () -> Unit = {
        scope.launch {
            loadError = null
            try {
                services.library.refreshLibrary(force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loadError = e.message ?: "Library refresh failed."
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.page)
            .padding(start = 24.dp, end = 18.dp, top = 20.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Your Library",
                    color = palette.textPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = accountModeLabel(accountMode),
                    color = palette.textSecondary,
                    fontSize = 13.sp,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DesktopSearchInput(
                    value = filterQuery,
                    onValueChange = { filterQuery = it },
                    placeholder = "Filter ${activeTab.label.lowercase()}...",
                    modifier = Modifier.width(260.dp),
                )
                DesktopSecondaryButton(
                    label = if (libraryLoading) "Refreshing..." else "Refresh",
                    icon = Icons.Rounded.Refresh,
                    enabled = !libraryLoading && accountMode != DesktopAccountMode.NONE,
                    onClick = refreshLibraryAction,
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
        ) {
            DesktopLibraryTab.entries.forEach { tab ->
                val count = when (tab) {
                    DesktopLibraryTab.PLAYLISTS -> playlists.size
                    DesktopLibraryTab.LIKED -> likedTracks.size
                    DesktopLibraryTab.ALBUMS -> savedAlbums.size
                    DesktopLibraryTab.ARTISTS -> savedArtists.size
                    DesktopLibraryTab.PODCASTS -> savedPodcasts.size
                }
                DesktopFilterChip(
                    label = tab.label,
                    count = count.takeIf { it > 0 },
                    selected = activeTab == tab,
                    onClick = { navigator.navigate(DesktopRoute.Library(tab)) },
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        val rawEmpty = when (activeTab) {
            DesktopLibraryTab.PLAYLISTS -> playlists.isEmpty()
            DesktopLibraryTab.LIKED -> likedTracks.isEmpty()
            DesktopLibraryTab.ALBUMS -> savedAlbums.isEmpty()
            DesktopLibraryTab.ARTISTS -> savedArtists.isEmpty()
            DesktopLibraryTab.PODCASTS -> savedPodcasts.isEmpty()
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                accountMode == DesktopAccountMode.NONE && rawEmpty -> {
                    DesktopEmptyState(
                        title = "Sign in to sync your cloud library",
                        detail = "Playlists, liked songs, albums, artists, and podcasts require a Spotify or YouTube Music account. Local audio folders are available in Local Files.",
                        actionLabel = "Connect Account",
                        onAction = onOpenWelcome,
                        secondaryActionLabel = "Open Local Files",
                        onSecondaryAction = { navigator.navigate(DesktopRoute.LocalFiles) },
                        icon = Icons.Rounded.LibraryMusic,
                    )
                }

                loadError != null && rawEmpty -> {
                    DesktopErrorState(
                        title = "Could not load ${activeTab.label.lowercase()}",
                        message = loadError.orEmpty(),
                        onRetry = refreshLibraryAction,
                        secondaryLabel = "Account Setup",
                        onSecondary = onOpenWelcome,
                    )
                }

                libraryLoading && rawEmpty -> {
                    DesktopLoadingState(
                        label = "Loading ${activeTab.label.lowercase()}...",
                        detail = "Syncing library from ${accountModeLabel(accountMode)}",
                    )
                }

                else -> {
                    when (activeTab) {
                        DesktopLibraryTab.PLAYLISTS -> PlaylistsGridView(
                            playlists = filteredPlaylists,
                            rawEmpty = playlists.isEmpty(),
                            filterQuery = trimmedFilter,
                            pinnedSet = pinnedSet,
                            accountMode = accountMode,
                            services = services,
                            navigator = navigator,
                            onClearFilter = { filterQuery = "" },
                            onRefresh = refreshLibraryAction,
                        )

                        DesktopLibraryTab.LIKED -> LikedSongsView(
                            tracks = filteredLiked,
                            rawEmpty = likedTracks.isEmpty(),
                            filterQuery = trimmedFilter,
                            services = services,
                            navigator = navigator,
                            onClearFilter = { filterQuery = "" },
                            onRefresh = refreshLibraryAction,
                        )

                        DesktopLibraryTab.ALBUMS -> MediaItemsGridView(
                            label = "albums",
                            items = filteredAlbums,
                            rawEmpty = savedAlbums.isEmpty(),
                            filterQuery = trimmedFilter,
                            services = services,
                            navigator = navigator,
                            onClearFilter = { filterQuery = "" },
                            onRefresh = refreshLibraryAction,
                        )

                        DesktopLibraryTab.ARTISTS -> MediaItemsGridView(
                            label = "artists",
                            items = filteredArtists,
                            rawEmpty = savedArtists.isEmpty(),
                            filterQuery = trimmedFilter,
                            services = services,
                            navigator = navigator,
                            onClearFilter = { filterQuery = "" },
                            onRefresh = refreshLibraryAction,
                        )

                        DesktopLibraryTab.PODCASTS -> MediaItemsGridView(
                            label = "podcasts",
                            items = filteredPodcasts,
                            rawEmpty = savedPodcasts.isEmpty(),
                            filterQuery = trimmedFilter,
                            services = services,
                            navigator = navigator,
                            onClearFilter = { filterQuery = "" },
                            onRefresh = refreshLibraryAction,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistsGridView(
    playlists: List<DesktopPlaylistSummary>,
    rawEmpty: Boolean,
    filterQuery: String,
    pinnedSet: Set<String>,
    accountMode: DesktopAccountMode,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onClearFilter: () -> Unit,
    onRefresh: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    if (playlists.isEmpty()) {
        LibraryEmptyView(
            categoryLabel = "playlists",
            rawEmpty = rawEmpty,
            filterQuery = filterQuery,
            onClearFilter = onClearFilter,
            onRefresh = onRefresh,
        )
        return
    }
    val gridState = rememberLazyGridState()
    val source = if (accountMode == DesktopAccountMode.YTMUSIC) {
        DesktopTrackSource.YTMUSIC
    } else {
        DesktopTrackSource.SPOTIFY_WEB
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Adaptive(172.dp),
            contentPadding = PaddingValues(end = 12.dp, bottom = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(items = playlists, key = { "pl:${it.uri}" }) { playlist ->
                val pinned = playlist.pinned || playlist.uri in pinnedSet
                val subtitle = buildList {
                    playlist.owner?.takeIf { it.isNotBlank() }?.let { add(it) }
                    if (playlist.trackCount > 0) add("${playlist.trackCount} tracks")
                }.joinToString(" · ").ifBlank { "Playlist" }

                val cardItem = DesktopMediaItem(
                    uri = playlist.uri,
                    kind = MediaKind.PLAYLIST,
                    title = playlist.name,
                    subtitle = subtitle,
                    imageUrl = playlist.imageUrl,
                    source = source,
                )
                DesktopMediaCard(
                    item = cardItem,
                    services = services,
                    isPinned = pinned,
                    onTogglePin = {
                        scope.launch {
                            try {
                                services.library.togglePinPlaylist(playlist.uri)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                navigator.showStatus(e.message ?: "Failed to update pin")
                            }
                        }
                    },
                    onClick = {
                        navigator.navigate(
                            DesktopRoute.ContextDetail(
                                uri = playlist.uri,
                                kind = MediaKind.PLAYLIST,
                                titleHint = playlist.name,
                            ),
                        )
                    },
                    onPlay = {
                        scope.launch {
                            try {
                                services.playback.playContext(playlist.uri)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                navigator.showStatus(e.message ?: "Could not start playlist")
                            }
                        }
                    },
                )
            }
        }
        VerticalScrollbar(
            adapter = rememberScrollbarAdapter(gridState),
            style = desktopScrollbarStyle(palette),
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
        )
    }
}

@Composable
private fun LikedSongsView(
    tracks: List<DesktopAudioTrack>,
    rawEmpty: Boolean,
    filterQuery: String,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onClearFilter: () -> Unit,
    onRefresh: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    if (tracks.isEmpty()) {
        LibraryEmptyView(
            categoryLabel = "liked songs",
            rawEmpty = rawEmpty,
            filterQuery = filterQuery,
            onClearFilter = onClearFilter,
            onRefresh = onRefresh,
        )
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "${tracks.size} tracks",
                color = palette.textSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DesktopPrimaryButton(
                    label = "Play All",
                    icon = Icons.Rounded.PlayArrow,
                    onClick = {
                        scope.launch {
                            services.playback.setShuffle(false)
                            services.playback.play(tracks.first(), tracks)
                        }
                    },
                )
                DesktopSecondaryButton(
                    label = "Shuffle All",
                    icon = Icons.Rounded.Shuffle,
                    onClick = {
                        scope.launch {
                            val shuffled = tracks.shuffled()
                            services.playback.setShuffle(true)
                            services.playback.play(shuffled.first(), shuffled)
                        }
                    },
                )
            }
        }
        DesktopTrackTable(
            tracks = tracks,
            services = services,
            navigator = navigator,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun MediaItemsGridView(
    label: String,
    items: List<DesktopMediaItem>,
    rawEmpty: Boolean,
    filterQuery: String,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onClearFilter: () -> Unit,
    onRefresh: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    if (items.isEmpty()) {
        LibraryEmptyView(
            categoryLabel = label,
            rawEmpty = rawEmpty,
            filterQuery = filterQuery,
            onClearFilter = onClearFilter,
            onRefresh = onRefresh,
        )
        return
    }
    val gridState = rememberLazyGridState()
    Box(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Adaptive(172.dp),
            contentPadding = PaddingValues(end = 12.dp, bottom = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(items = items, key = { "$label:${it.uri}" }) { item ->
                DesktopMediaCard(
                    item = item,
                    services = services,
                    onClick = { scope.launch { openMediaItem(item, services, navigator) } },
                    onPlay = { scope.launch { playMediaItem(item, services) } },
                )
            }
        }
        VerticalScrollbar(
            adapter = rememberScrollbarAdapter(gridState),
            style = desktopScrollbarStyle(palette),
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
        )
    }
}

@Composable
private fun LibraryEmptyView(
    categoryLabel: String,
    rawEmpty: Boolean,
    filterQuery: String,
    onClearFilter: () -> Unit,
    onRefresh: () -> Unit,
) {
    if (!rawEmpty && filterQuery.isNotBlank()) {
        DesktopEmptyState(
            title = "No $categoryLabel match \"$filterQuery\"",
            detail = "Try a different keyword or clear the filter to view your full collection.",
            actionLabel = "Clear Filter",
            onAction = onClearFilter,
        )
    } else {
        DesktopEmptyState(
            title = "No saved $categoryLabel yet",
            detail = "Save $categoryLabel from search or refresh your account library to pull the latest items.",
            actionLabel = "Refresh Library",
            onAction = onRefresh,
        )
    }
}

private fun filterMediaItems(
    items: List<DesktopMediaItem>,
    query: String,
): List<DesktopMediaItem> {
    if (query.isBlank()) return items
    return items.filter { item ->
        item.title.contains(query, ignoreCase = true) ||
            (item.subtitle?.contains(query, ignoreCase = true) == true)
    }
}
