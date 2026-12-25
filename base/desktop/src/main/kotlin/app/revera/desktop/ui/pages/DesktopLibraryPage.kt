/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import app.revera.desktop.ui.look.DesktopReveraIcons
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
        if (accountMode != DesktopAccountMode.NONE && playlists.isEmpty() && likedTracks.isEmpty() && savedAlbums.isEmpty()) {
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
        val base = if (trimmedFilter.isBlank()) playlists else playlists.filter { pl ->
            pl.name.contains(trimmedFilter, true) || (pl.owner?.contains(trimmedFilter, true) == true)
        }
        base.sortedByDescending { it.pinned || it.uri in pinnedSet }
    }
    val filteredLiked = remember(likedTracks, trimmedFilter) {
        if (trimmedFilter.isBlank()) likedTracks else likedTracks.filter { tr ->
            tr.title.contains(trimmedFilter, true) || tr.artist.contains(trimmedFilter, true) || tr.album.contains(trimmedFilter, true)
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
            .background(palette.pageFill)
            .padding(start = 26.dp, end = 20.dp, top = 22.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Library", color = palette.textPrimary, fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
                Spacer(Modifier.height(2.dp))
                Text(accountModeLabel(accountMode), color = palette.textSecondary, fontSize = 13.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                DesktopPrimaryButton(
                    label = "Create Playlist",
                    icon = Icons.Rounded.Add,
                    onClick = { navigator.openCreatePlaylistDialog() },
                )
                DesktopSearchInput(
                    value = filterQuery,
                    onValueChange = { filterQuery = it },
                    placeholder = "Filter ${activeTab.label.lowercase()}…",
                    modifier = Modifier.width(230.dp),
                )
                DesktopIconButton(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = "Refresh library",
                    enabled = !libraryLoading && accountMode != DesktopAccountMode.NONE,
                    onClick = refreshLibraryAction,
                    size = 38.dp,
                    iconSize = 20.dp,
                )
            }
        }

        Spacer(Modifier.height(16.dp))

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
                DesktopFilterPill(
                    label = tab.label,
                    count = count.takeIf { it > 0 },
                    selected = activeTab == tab,
                    onClick = { navigator.navigate(DesktopRoute.Library(tab)) },
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        val rawEmpty = when (activeTab) {
            DesktopLibraryTab.PLAYLISTS -> playlists.isEmpty() && likedTracks.isEmpty()
            DesktopLibraryTab.LIKED -> likedTracks.isEmpty()
            DesktopLibraryTab.ALBUMS -> savedAlbums.isEmpty()
            DesktopLibraryTab.ARTISTS -> savedArtists.isEmpty()
            DesktopLibraryTab.PODCASTS -> savedPodcasts.isEmpty()
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                accountMode == DesktopAccountMode.NONE && rawEmpty -> DesktopEmptyState(
                    title = "Sign in to sync your cloud library",
                    detail = "Playlists, liked songs, albums, artists, and podcasts sync with your Spotify or YouTube Music account. Local audio folders are available in Local Files.",
                    actionLabel = "Connect Account",
                    onAction = onOpenWelcome,
                    secondaryActionLabel = "Open Local Files",
                    onSecondaryAction = { navigator.navigate(DesktopRoute.LocalFiles) },
                    icon = Icons.Rounded.LibraryMusic,
                )

                loadError != null && rawEmpty -> DesktopErrorState(
                    title = "Could not load ${activeTab.label.lowercase()}",
                    message = loadError.orEmpty(),
                    onRetry = refreshLibraryAction,
                    secondaryLabel = "Account Setup",
                    onSecondary = onOpenWelcome,
                )

                libraryLoading && rawEmpty -> DesktopLoadingState(
                    label = "Loading ${activeTab.label.lowercase()}…",
                    detail = "Syncing library from ${accountModeLabel(accountMode)}",
                )

                else -> when (activeTab) {
                    DesktopLibraryTab.PLAYLISTS -> PlaylistsGridView(
                        filteredPlaylists, likedTracks, playlists.isEmpty() && likedTracks.isEmpty(), trimmedFilter,
                        pinnedSet, accountMode, services, navigator, { filterQuery = "" }, refreshLibraryAction,
                    )
                    DesktopLibraryTab.LIKED -> LikedSongsView(
                        filteredLiked, likedTracks.isEmpty(), trimmedFilter, services, navigator, { filterQuery = "" }, refreshLibraryAction,
                    )
                    DesktopLibraryTab.ALBUMS -> MediaItemsGridView(
                        "albums", filteredAlbums, savedAlbums.isEmpty(), trimmedFilter, services, navigator, { filterQuery = "" }, refreshLibraryAction,
                    )
                    DesktopLibraryTab.ARTISTS -> MediaItemsGridView(
                        "artists", filteredArtists, savedArtists.isEmpty(), trimmedFilter, services, navigator, { filterQuery = "" }, refreshLibraryAction,
                    )
                    DesktopLibraryTab.PODCASTS -> MediaItemsGridView(
                        "podcasts", filteredPodcasts, savedPodcasts.isEmpty(), trimmedFilter, services, navigator, { filterQuery = "" }, refreshLibraryAction,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaylistsGridView(
    playlists: List<DesktopPlaylistSummary>,
    likedTracks: List<DesktopAudioTrack>,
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
    val showLikedHero = (filterQuery.isBlank() || "liked songs".contains(filterQuery, ignoreCase = true)) &&
        (likedTracks.isNotEmpty() || accountMode != DesktopAccountMode.NONE)

    if (playlists.isEmpty() && !showLikedHero) {
        LibraryEmptyView("playlists", rawEmpty, filterQuery, onClearFilter, onRefresh)
        return
    }
    val gridState = rememberLazyGridState()
    val source = if (accountMode == DesktopAccountMode.YTMUSIC) DesktopTrackSource.YTMUSIC else DesktopTrackSource.SPOTIFY_WEB

    Box(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Adaptive(180.dp),
            contentPadding = PaddingValues(end = 14.dp, bottom = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (showLikedHero) {
                item(key = "pl-liked-hero", span = { GridItemSpan(minOf(2, maxLineSpan)) }) {
                    LikedSongsHeroCard(
                        likedTracks = likedTracks,
                        onOpen = {
                            if (accountMode == DesktopAccountMode.SPOTIFY) {
                                navigator.navigate(DesktopRoute.ContextDetail(LIKED_SONGS_URI, MediaKind.PLAYLIST, "Liked Songs"))
                            } else {
                                navigator.navigate(DesktopRoute.Library(DesktopLibraryTab.LIKED))
                            }
                        },
                        onPlay = {
                            scope.launch {
                                if (likedTracks.isNotEmpty()) {
                                    services.playback.setShuffle(false)
                                    services.playback.play(likedTracks.first(), likedTracks)
                                } else {
                                    services.playback.playContext(LIKED_SONGS_URI)
                                }
                            }
                        },
                    )
                }
            }
            items(items = playlists, key = { "pl:${it.uri}" }) { playlist ->
                val pinned = playlist.pinned || playlist.uri in pinnedSet
                val subtitle = buildList {
                    playlist.owner?.takeIf { it.isNotBlank() }?.let { add(it) }
                    if (playlist.trackCount > 0) add("${playlist.trackCount} tracks")
                }.joinToString(" · ").ifBlank { "Playlist" }
                val cardItem = DesktopMediaItem(playlist.uri, MediaKind.PLAYLIST, playlist.name, subtitle, playlist.imageUrl, source = source)
                DesktopMediaCard(
                    item = cardItem,
                    services = services,
                    isPinned = pinned,
                    onTogglePin = {
                        scope.launch {
                            runTrackAction(navigator, "Failed to update pin") { services.library.togglePinPlaylist(playlist.uri) }
                        }
                    },
                    onClick = { navigator.navigate(DesktopRoute.ContextDetail(playlist.uri, MediaKind.PLAYLIST, playlist.name)) },
                    onPlay = {
                        scope.launch {
                            runTrackAction(navigator, "Could not start playlist") { services.playback.playContext(playlist.uri) }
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
private fun LikedSongsHeroCard(
    likedTracks: List<DesktopAudioTrack>,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val fabProgress by animateFloatAsState(if (hovered) 1f else 0f, tween(170), label = "likedHeroFab")
    val previewLine = remember(likedTracks) {
        likedTracks.take(5).joinToString("  •  ") { tr ->
            if (tr.artist.isNotBlank()) "${tr.artist} - ${tr.title}" else tr.title
        }
    }
    val cardShape = RoundedCornerShape(12.dp)
    val heroGradient = remember {
        Brush.linearGradient(listOf(Color(0xFF21161C), Color(0xFF151218), Color(0xFF101015)))
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(238.dp)
            .clip(cardShape)
            .background(heroGradient)
            .border(width = 1.dp, color = palette.accent.copy(alpha = 0.28f), shape = cardShape)
            .hoverable(interaction)
            .clickable(onClick = onOpen)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(22.dp),
    ) {
        Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
            Text(
                text = previewLine.ifBlank { "Your saved favorite tracks across Spotify and desktop." },
                color = Color.White.copy(alpha = 0.86f),
                fontSize = 13.sp,
                lineHeight = 20.sp,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(0.88f),
            )
            Column(
                modifier = Modifier.padding(end = 56.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black.copy(alpha = 0.28f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = DesktopReveraIcons.FavoriteFilled,
                            contentDescription = null,
                            tint = palette.accent,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                    Text("Liked Songs", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
                }
                Text(
                    text = if (likedTracks.size == 1) "1 liked song" else "${likedTracks.size} liked songs",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        if (fabProgress > 0.02f) {
            Surface(
                onClick = onPlay,
                shape = RoundedCornerShape(12.dp),
                color = palette.accent,
                contentColor = palette.onAccent,
                shadowElevation = 8.dp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(48.dp)
                    .graphicsLayer { alpha = fabProgress; translationY = (1f - fabProgress) * 10f }
                    .pointerHoverIcon(PointerIcon.Hand),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = DesktopReveraIcons.Play,
                        contentDescription = "Play Liked Songs",
                        tint = palette.onAccent,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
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
        LibraryEmptyView("liked songs", rawEmpty, filterQuery, onClearFilter, onRefresh)
        return
    }
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("${tracks.size} tracks", color = palette.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DesktopPrimaryButton("Play All", icon = Icons.Rounded.PlayArrow, onClick = {
                    scope.launch { services.playback.setShuffle(false); services.playback.play(tracks.first(), tracks) }
                })
                DesktopSecondaryButton("Shuffle All", icon = Icons.Rounded.Shuffle, onClick = {
                    scope.launch { val sh = tracks.shuffled(); services.playback.setShuffle(true); services.playback.play(sh.first(), sh) }
                })
            }
        }
        DesktopTrackTable(tracks = tracks, services = services, navigator = navigator, modifier = Modifier.weight(1f))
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
        LibraryEmptyView(label, rawEmpty, filterQuery, onClearFilter, onRefresh)
        return
    }
    val gridState = rememberLazyGridState()
    Box(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Adaptive(180.dp),
            contentPadding = PaddingValues(end = 14.dp, bottom = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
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

private fun filterMediaItems(items: List<DesktopMediaItem>, query: String): List<DesktopMediaItem> {
    if (query.isBlank()) return items
    return items.filter { it.title.contains(query, true) || (it.subtitle?.contains(query, true) == true) }
}
