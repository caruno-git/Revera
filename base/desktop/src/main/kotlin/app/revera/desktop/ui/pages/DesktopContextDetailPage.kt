/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.formatDurationMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun DesktopContextDetailPage(
    route: DesktopRoute.ContextDetail,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()

    val settings by services.settings.settings.collectAsState()
    val playlists by services.library.playlists.collectAsState()
    val playback by services.playback.playback.collectAsState()
    val likedTracks by services.library.likedTracks.collectAsState()
    val downloadItems by services.downloads.items.collectAsState()
    val extensions by services.extensions.extensions.collectAsState()

    var page by remember(route.uri) { mutableStateOf<DesktopContextPage?>(null) }
    var loading by remember(route.uri) { mutableStateOf(true) }
    var loadError by remember(route.uri) { mutableStateOf<String?>(null) }
    var refreshNonce by remember(route.uri) { mutableIntStateOf(0) }
    var filterQuery by remember(route.uri) { mutableStateOf("") }
    var sortState by remember(route.uri) { mutableStateOf(DesktopTrackSortState()) }
    var descriptionExpanded by remember(route.uri) { mutableStateOf(false) }

    LaunchedEffect(route.uri, refreshNonce) {
        loading = true
        loadError = null
        try {
            val loaded = services.library.loadContext(route.uri)
            page = loaded
            loadError = loaded.error
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = e.message ?: "Failed to load ${mediaKindLabel(route.kind).lowercase()}."
        } finally {
            loading = false
        }
    }

    val currentPage = page
    val isPinned = remember(route.uri, settings.pinnedPlaylistUris, playlists) {
        route.uri in settings.pinnedPlaylistUris || playlists.any { it.uri == route.uri && it.pinned }
    }
    val likedBase = remember(likedTracks) { likedTracks.mapTo(HashSet()) { it.uri } }
    val likedOverrides = remember(route.uri) { mutableStateMapOf<String, Boolean>() }
    val downloadsByKey = remember(downloadItems) {
        buildMap<String, DesktopDownloadItem> {
            for (item in downloadItems) {
                put(item.trackId, item)
                put(item.uri, item)
            }
        }
    }
    val audioSources = remember(extensions) {
        services.extensions.audioSourceIds().map { id ->
            val label = extensions.firstOrNull { it.id == id }?.name ?: id
            id to label
        }
    }

    val rawTracks = currentPage?.tracks.orEmpty()
    val trimmedFilter = filterQuery.trim()
    val displayedTracks = remember(rawTracks, trimmedFilter, sortState) {
        val filtered = if (trimmedFilter.isBlank()) {
            rawTracks
        } else {
            rawTracks.filter { tr ->
                tr.title.contains(trimmedFilter, ignoreCase = true) ||
                    tr.artist.contains(trimmedFilter, ignoreCase = true) ||
                    tr.album.contains(trimmedFilter, ignoreCase = true)
            }
        }
        sortDesktopTracks(filtered, sortState)
    }

    val gridState = rememberLazyGridState()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(palette.page),
    ) {
        when {
            loading && currentPage == null -> {
                DesktopLoadingState(
                    label = "Loading ${route.titleHint.ifBlank { mediaKindLabel(route.kind) }}...",
                    detail = "Fetching track list and details",
                )
            }

            loadError != null && (currentPage == null || (currentPage.tracks.isEmpty() && currentPage.relatedItems.isEmpty())) -> {
                DesktopErrorState(
                    title = "Could not load ${route.titleHint.ifBlank { mediaKindLabel(route.kind) }}",
                    message = loadError.orEmpty(),
                    onRetry = { refreshNonce += 1 },
                )
            }

            currentPage != null -> {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(172.dp),
                    contentPadding = PaddingValues(start = 24.dp, end = 30.dp, top = 22.dp, bottom = 32.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item(key = "ctx-hero", span = { GridItemSpan(maxLineSpan) }) {
                        ContextHeroHeader(
                            page = currentPage,
                            services = services,
                            isPinned = isPinned,
                            refreshing = loading,
                            descriptionExpanded = descriptionExpanded,
                            onToggleDescription = { descriptionExpanded = !descriptionExpanded },
                            onPlay = {
                                scope.launch {
                                    services.playback.setShuffle(false)
                                    if (displayedTracks.isNotEmpty()) {
                                        services.playback.play(displayedTracks.first(), displayedTracks)
                                    } else {
                                        services.playback.playContext(currentPage.uri)
                                    }
                                }
                            },
                            onShuffle = {
                                scope.launch {
                                    services.playback.setShuffle(true)
                                    if (displayedTracks.isNotEmpty()) {
                                        val shuffled = displayedTracks.shuffled()
                                        services.playback.play(shuffled.first(), shuffled)
                                    } else {
                                        services.playback.playContext(currentPage.uri)
                                    }
                                }
                            },
                            onTogglePin = {
                                scope.launch {
                                    try {
                                        services.library.togglePinPlaylist(currentPage.uri)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        navigator.showStatus(e.message ?: "Failed to update pin")
                                    }
                                }
                            },
                            onDownloadAll = {
                                scope.launch {
                                    var queued = 0
                                    for (track in currentPage.tracks) {
                                        try {
                                            services.downloads.enqueue(track)
                                            queued += 1
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            // Individual track errors surface in Downloads.
                                        }
                                    }
                                    navigator.showStatus("Queued $queued tracks for download")
                                }
                            },
                            onRefresh = { refreshNonce += 1 },
                        )
                    }

                    if (rawTracks.size > 10) {
                        item(key = "ctx-filter", span = { GridItemSpan(maxLineSpan) }) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = if (trimmedFilter.isBlank()) {
                                        "${rawTracks.size} tracks"
                                    } else {
                                        "Showing ${displayedTracks.size} of ${rawTracks.size} tracks"
                                    },
                                    color = palette.textSecondary,
                                    fontSize = 13.sp,
                                )
                                DesktopSearchInput(
                                    value = filterQuery,
                                    onValueChange = { filterQuery = it },
                                    placeholder = "Filter tracks...",
                                    modifier = Modifier.width(260.dp),
                                )
                            }
                        }
                    }

                    if (displayedTracks.isNotEmpty()) {
                        item(key = "ctx-table-header", span = { GridItemSpan(maxLineSpan) }) {
                            Column {
                                DesktopTrackTableHeader(
                                    showAlbum = currentPage.kind != MediaKind.ALBUM,
                                    sortState = sortState,
                                    onSortColumn = { col -> sortState = sortState.toggle(col) },
                                )
                                HorizontalDivider(color = palette.border)
                            }
                        }
                        itemsIndexed(
                            items = displayedTracks,
                            key = { idx, track -> "ctx-tr:${track.uri}:$idx" },
                            span = { _, _ -> GridItemSpan(maxLineSpan) },
                        ) { idx, track ->
                            val isCurrent = playback.currentTrack?.let {
                                it.uri == track.uri || (it.id.isNotBlank() && it.id == track.id)
                            } == true
                            DesktopTrackRow(
                                index = idx + 1,
                                track = track,
                                services = services,
                                navigator = navigator,
                                isCurrentTrack = isCurrent,
                                isPlaying = isCurrent && playback.isPlaying,
                                isLiked = likedOverrides[track.uri] ?: (track.uri in likedBase),
                                downloadItem = downloadsByKey[track.id] ?: downloadsByKey[track.uri],
                                audioSources = audioSources,
                                showAlbum = currentPage.kind != MediaKind.ALBUM,
                                onPlay = {
                                    scope.launch {
                                        if (isCurrent) services.playback.togglePlayPause()
                                        else services.playback.play(track, displayedTracks)
                                    }
                                },
                                onToggleLike = {
                                    scope.launch {
                                        try {
                                            likedOverrides[track.uri] = services.library.toggleLike(track)
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            navigator.showStatus(e.message ?: "Failed to update like")
                                        }
                                    }
                                },
                            )
                        }
                    } else if (trimmedFilter.isNotBlank()) {
                        item(key = "ctx-filter-empty", span = { GridItemSpan(maxLineSpan) }) {
                            DesktopEmptyState(
                                title = "No tracks match \"$trimmedFilter\"",
                                detail = "Clear the filter to see all ${rawTracks.size} tracks.",
                                actionLabel = "Clear Filter",
                                onAction = { filterQuery = "" },
                            )
                        }
                    } else if (currentPage.relatedItems.isEmpty()) {
                        item(key = "ctx-empty", span = { GridItemSpan(maxLineSpan) }) {
                            DesktopEmptyState(
                                title = "No tracks listed",
                                detail = "This ${mediaKindLabel(currentPage.kind).lowercase()} currently contains no playable tracks.",
                                actionLabel = "Refresh",
                                onAction = { refreshNonce += 1 },
                            )
                        }
                    }

                    if (currentPage.relatedItems.isNotEmpty()) {
                        item(key = "ctx-related-hdr", span = { GridItemSpan(maxLineSpan) }) {
                            DesktopSectionHeader(
                                title = if (currentPage.kind == MediaKind.ARTIST) "Discography & Related" else "Related",
                                subtitle = "${currentPage.relatedItems.size} items",
                                modifier = Modifier.padding(top = 18.dp),
                            )
                        }
                        items(
                            items = currentPage.relatedItems,
                            key = { "ctx-rel:${it.uri}" },
                        ) { relItem ->
                            DesktopMediaCard(
                                item = relItem,
                                services = services,
                                onClick = { scope.launch { openMediaItem(relItem, services, navigator) } },
                                onPlay = { scope.launch { playMediaItem(relItem, services) } },
                            )
                        }
                    }
                }

                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(gridState),
                    style = desktopScrollbarStyle(palette),
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 3.dp),
                )
            }
        }
    }
}

@Composable
private fun ContextHeroHeader(
    page: DesktopContextPage,
    services: DesktopAppServices,
    isPinned: Boolean,
    refreshing: Boolean,
    descriptionExpanded: Boolean,
    onToggleDescription: () -> Unit,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    onTogglePin: () -> Unit,
    onDownloadAll: () -> Unit,
    onRefresh: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val totalDurationMs = remember(page.tracks) { page.tracks.sumOf { it.durationMs.coerceAtLeast(0L) } }
    val artworkShape = if (page.kind == MediaKind.ARTIST) CircleShape else RoundedCornerShape(10.dp)

    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        DesktopArtworkBox(
            coverUrl = page.imageUrl,
            localPath = page.tracks.firstOrNull()?.localPath,
            services = services,
            fallbackLabel = page.title,
            shape = artworkShape,
            modifier = Modifier.size(180.dp),
        )
        Spacer(Modifier.width(22.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = mediaKindLabel(page.kind),
                color = palette.textSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = page.title.ifBlank { "Untitled" },
                color = palette.textPrimary,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 34.sp,
            )

            val metaParts = buildList {
                page.subtitle?.takeIf { it.isNotBlank() }?.let { add(it) }
                if (page.tracks.isNotEmpty()) {
                    add("${page.tracks.size} tracks")
                }
                if (totalDurationMs > 0L) {
                    add(formatDurationMs(totalDurationMs))
                }
            }
            if (metaParts.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = metaParts.joinToString(" · "),
                    color = palette.textSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val desc = page.description?.trim().orEmpty()
            if (desc.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = desc,
                    color = palette.textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    maxLines = if (descriptionExpanded) 12 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (desc.length > 140) {
                    Text(
                        text = if (descriptionExpanded) "Show less" else "Show more",
                        color = palette.accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .clickable(onClick = onToggleDescription)
                            .pointerHoverIcon(PointerIcon.Hand),
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DesktopPrimaryButton(
                    label = "Play",
                    icon = Icons.Rounded.PlayArrow,
                    onClick = onPlay,
                )
                DesktopSecondaryButton(
                    label = "Shuffle",
                    icon = Icons.Rounded.Shuffle,
                    onClick = onShuffle,
                )
                if (page.kind == MediaKind.PLAYLIST) {
                    DesktopSecondaryButton(
                        label = if (isPinned) "Pinned" else "Pin",
                        icon = Icons.Rounded.PushPin,
                        onClick = onTogglePin,
                    )
                }
                if (page.tracks.isNotEmpty()) {
                    DesktopSecondaryButton(
                        label = "Download All",
                        icon = Icons.Rounded.Download,
                        onClick = onDownloadAll,
                    )
                }
                DesktopSecondaryButton(
                    label = if (refreshing) "Refreshing..." else "Refresh",
                    icon = Icons.Rounded.Refresh,
                    enabled = !refreshing,
                    onClick = onRefresh,
                )
            }
        }
    }
}
