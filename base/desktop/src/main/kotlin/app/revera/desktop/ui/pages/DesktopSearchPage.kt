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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class DesktopSearchFilter(val label: String) {
    ALL("All"),
    TRACKS("Tracks"),
    ALBUMS("Albums"),
    ARTISTS("Artists"),
    PLAYLISTS("Playlists"),
    LOCAL("Local Files"),
}

@Composable
fun DesktopSearchPage(
    route: DesktopRoute.Search,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()

    val searchState by services.library.searchState.collectAsState()
    val settings by services.settings.settings.collectAsState()
    val accountMode by services.auth.accountMode.collectAsState()
    val playback by services.playback.playback.collectAsState()
    val likedTracks by services.library.likedTracks.collectAsState()
    val downloadItems by services.downloads.items.collectAsState()
    val extensions by services.extensions.extensions.collectAsState()
    val focusSignal by navigator.searchFocusSignal.collectAsState()

    var query by remember(route.initialQuery) { mutableStateOf(route.initialQuery) }
    var activeFilter by remember { mutableStateOf(DesktopSearchFilter.ALL) }
    var immediateNonce by remember { mutableIntStateOf(0) }
    var immediateTerm by remember { mutableStateOf<String?>(null) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(focusSignal) {
        if (focusSignal > 0) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    LaunchedEffect(route.initialQuery) {
        if (route.initialQuery.isBlank()) {
            runCatching { focusRequester.requestFocus() }
        } else {
            immediateTerm = route.initialQuery.trim()
            immediateNonce += 1
        }
    }

    LaunchedEffect(query, immediateNonce) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@LaunchedEffect
        val runNow = immediateTerm == trimmed
        if (!runNow) {
            delay(280L)
        }
        immediateTerm = null
        try {
            services.library.search(trimmed)
            recordRecentSearch(services, trimmed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            navigator.showStatus(e.message ?: "Search request failed")
        }
    }

    val localAudioTracks = remember(searchState.localTracks) {
        searchState.localTracks.map { it.toAudioTrack() }
    }
    val likedBase = remember(likedTracks) { likedTracks.mapTo(HashSet()) { it.uri } }
    val likedOverrides = remember { mutableStateMapOf<String, Boolean>() }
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

    val totalCount = searchState.tracks.size +
        searchState.albums.size +
        searchState.artists.size +
        searchState.playlists.size +
        localAudioTracks.size

    val showTracks = activeFilter == DesktopSearchFilter.ALL || activeFilter == DesktopSearchFilter.TRACKS
    val showAlbums = activeFilter == DesktopSearchFilter.ALL || activeFilter == DesktopSearchFilter.ALBUMS
    val showArtists = activeFilter == DesktopSearchFilter.ALL || activeFilter == DesktopSearchFilter.ARTISTS
    val showPlaylists = activeFilter == DesktopSearchFilter.ALL || activeFilter == DesktopSearchFilter.PLAYLISTS
    val showLocal = activeFilter == DesktopSearchFilter.ALL || activeFilter == DesktopSearchFilter.LOCAL

    val hasVisibleResults = (showTracks && searchState.tracks.isNotEmpty()) ||
        (showAlbums && searchState.albums.isNotEmpty()) ||
        (showArtists && searchState.artists.isNotEmpty()) ||
        (showPlaylists && searchState.playlists.isNotEmpty()) ||
        (showLocal && localAudioTracks.isNotEmpty())

    val gridState = rememberLazyGridState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.page)
            .padding(start = 24.dp, end = 18.dp, top = 20.dp),
    ) {
        Text(
            text = "Search",
            color = palette.textPrimary,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DesktopSearchInput(
                value = query,
                onValueChange = { query = it },
                placeholder = if (accountMode == DesktopAccountMode.NONE) {
                    "Search local files and indexed music (Enter to search)"
                } else {
                    "Search tracks, albums, artists, playlists, or local files"
                },
                focusRequester = focusRequester,
                onSubmit = {
                    val trimmed = query.trim()
                    if (trimmed.isNotBlank()) {
                        immediateTerm = trimmed
                        immediateNonce += 1
                    }
                },
                onClear = { query = "" },
                modifier = Modifier.weight(1f),
            )
            DesktopPrimaryButton(
                label = "Search",
                enabled = query.isNotBlank(),
                onClick = {
                    val trimmed = query.trim()
                    if (trimmed.isNotBlank()) {
                        immediateTerm = trimmed
                        immediateNonce += 1
                    }
                },
            )
        }

        Spacer(Modifier.height(12.dp))

        if (query.isNotBlank()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            ) {
                DesktopSearchFilter.entries.forEach { filter ->
                    val count = when (filter) {
                        DesktopSearchFilter.ALL -> totalCount
                        DesktopSearchFilter.TRACKS -> searchState.tracks.size
                        DesktopSearchFilter.ALBUMS -> searchState.albums.size
                        DesktopSearchFilter.ARTISTS -> searchState.artists.size
                        DesktopSearchFilter.PLAYLISTS -> searchState.playlists.size
                        DesktopSearchFilter.LOCAL -> localAudioTracks.size
                    }
                    DesktopFilterChip(
                        label = filter.label,
                        count = if (searchState.query.equals(query.trim(), ignoreCase = true)) count else null,
                        selected = activeFilter == filter,
                        onClick = { activeFilter = filter },
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                query.isBlank() -> {
                    SearchLandingView(
                        recentSearches = settings.recentSearches,
                        accountMode = accountMode,
                        onSelectRecent = { term ->
                            query = term
                            immediateTerm = term
                            immediateNonce += 1
                        },
                        onClearRecent = {
                            scope.launch {
                                services.settings.update { it.copy(recentSearches = emptyList()) }
                            }
                        },
                    )
                }

                searchState.loading && !hasVisibleResults -> {
                    DesktopLoadingState(
                        label = "Searching for \"${query.trim()}\"...",
                        detail = if (accountMode == DesktopAccountMode.NONE) {
                            "Checking local music library"
                        } else {
                            "Checking ${accountModeLabel(accountMode)} and local files"
                        },
                    )
                }

                searchState.error != null && !hasVisibleResults -> {
                    DesktopErrorState(
                        title = "Search failed",
                        message = searchState.error.orEmpty(),
                        onRetry = {
                            immediateTerm = query.trim()
                            immediateNonce += 1
                        },
                    )
                }

                !searchState.loading && !hasVisibleResults -> {
                    DesktopEmptyState(
                        title = "No results for \"${query.trim()}\"",
                        detail = if (activeFilter != DesktopSearchFilter.ALL && totalCount > 0) {
                            "No matches in ${activeFilter.label}. Switch to All to view $totalCount matches in other categories."
                        } else {
                            "Check spelling, try a shorter title or artist name, or switch categories."
                        },
                        actionLabel = if (activeFilter != DesktopSearchFilter.ALL && totalCount > 0) {
                            "Show All Categories"
                        } else {
                            "Clear Search"
                        },
                        onAction = {
                            if (activeFilter != DesktopSearchFilter.ALL && totalCount > 0) {
                                activeFilter = DesktopSearchFilter.ALL
                            } else {
                                query = ""
                            }
                        },
                        icon = Icons.Rounded.Search,
                    )
                }

                else -> {
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Adaptive(172.dp),
                        contentPadding = PaddingValues(end = 12.dp, bottom = 28.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        if (showTracks && searchState.tracks.isNotEmpty()) {
                            item(key = "sec-tracks", span = { GridItemSpan(maxLineSpan) }) {
                                Column {
                                    DesktopSectionHeader(
                                        title = "Tracks",
                                        subtitle = "${searchState.tracks.size} matches",
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    DesktopTrackTableHeader()
                                    HorizontalDivider(color = palette.border)
                                }
                            }
                            itemsIndexed(
                                items = if (activeFilter == DesktopSearchFilter.ALL) searchState.tracks.take(12) else searchState.tracks,
                                key = { idx, track -> "sr-track:${track.uri}:$idx" },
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
                                    onPlay = {
                                        scope.launch {
                                            if (isCurrent) services.playback.togglePlayPause()
                                            else services.playback.play(track, searchState.tracks)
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
                        }

                        if (showAlbums && searchState.albums.isNotEmpty()) {
                            item(key = "sec-albums", span = { GridItemSpan(maxLineSpan) }) {
                                DesktopSectionHeader(
                                    title = "Albums",
                                    subtitle = "${searchState.albums.size} matches",
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                            items(
                                items = if (activeFilter == DesktopSearchFilter.ALL) searchState.albums.take(10) else searchState.albums,
                                key = { "sr-album:${it.uri}" },
                            ) { item ->
                                DesktopMediaCard(
                                    item = item,
                                    services = services,
                                    onClick = { scope.launch { openMediaItem(item, services, navigator) } },
                                    onPlay = { scope.launch { playMediaItem(item, services) } },
                                )
                            }
                        }

                        if (showArtists && searchState.artists.isNotEmpty()) {
                            item(key = "sec-artists", span = { GridItemSpan(maxLineSpan) }) {
                                DesktopSectionHeader(
                                    title = "Artists",
                                    subtitle = "${searchState.artists.size} matches",
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                            items(
                                items = if (activeFilter == DesktopSearchFilter.ALL) searchState.artists.take(10) else searchState.artists,
                                key = { "sr-artist:${it.uri}" },
                            ) { item ->
                                DesktopMediaCard(
                                    item = item,
                                    services = services,
                                    onClick = { scope.launch { openMediaItem(item, services, navigator) } },
                                    onPlay = { scope.launch { playMediaItem(item, services) } },
                                )
                            }
                        }

                        if (showPlaylists && searchState.playlists.isNotEmpty()) {
                            item(key = "sec-playlists", span = { GridItemSpan(maxLineSpan) }) {
                                DesktopSectionHeader(
                                    title = "Playlists",
                                    subtitle = "${searchState.playlists.size} matches",
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                            items(
                                items = if (activeFilter == DesktopSearchFilter.ALL) searchState.playlists.take(10) else searchState.playlists,
                                key = { "sr-playlist:${it.uri}" },
                            ) { item ->
                                DesktopMediaCard(
                                    item = item,
                                    services = services,
                                    onClick = { scope.launch { openMediaItem(item, services, navigator) } },
                                    onPlay = { scope.launch { playMediaItem(item, services) } },
                                )
                            }
                        }

                        if (showLocal && localAudioTracks.isNotEmpty()) {
                            item(key = "sec-local", span = { GridItemSpan(maxLineSpan) }) {
                                Column(modifier = Modifier.padding(top = 8.dp)) {
                                    DesktopSectionHeader(
                                        title = "Local Files",
                                        subtitle = "${localAudioTracks.size} matches on disk",
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    DesktopTrackTableHeader()
                                    HorizontalDivider(color = palette.border)
                                }
                            }
                            itemsIndexed(
                                items = localAudioTracks,
                                key = { idx, track -> "sr-local:${track.id}:$idx" },
                                span = { _, _ -> GridItemSpan(maxLineSpan) },
                            ) { idx, track ->
                                val isCurrent = playback.currentTrack?.let {
                                    it.id == track.id || it.uri == track.uri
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
                                    onPlay = {
                                        scope.launch {
                                            if (isCurrent) services.playback.togglePlayPause()
                                            else services.playback.play(track, localAudioTracks)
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
                        }
                    }
                    VerticalScrollbar(
                        adapter = rememberScrollbarAdapter(gridState),
                        style = desktopScrollbarStyle(palette),
                        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchLandingView(
    recentSearches: List<String>,
    accountMode: DesktopAccountMode,
    onSelectRecent: (String) -> Unit,
    onClearRecent: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(end = 12.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (recentSearches.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DesktopSectionHeader(
                    title = "Recent Searches",
                    trailing = {
                        DesktopSecondaryButton(
                            label = "Clear Recent",
                            onClick = onClearRecent,
                        )
                    },
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    recentSearches.forEach { term ->
                        DesktopFilterChip(
                            label = term,
                            selected = false,
                            onClick = { onSelectRecent(term) },
                        )
                    }
                }
            }
        }

        DesktopEmptyState(
            title = "Search your music",
            detail = if (accountMode == DesktopAccountMode.NONE) {
                "Type a track title, artist, or album to search your indexed local music folders. Press Ctrl+K anytime to focus search."
            } else {
                "Search across ${accountModeLabel(accountMode)} tracks, albums, artists, playlists, and your local folders. Press Ctrl+K anytime to focus."
            },
            icon = if (recentSearches.isNotEmpty()) Icons.Rounded.History else Icons.Rounded.Search,
        )
    }
}

private suspend fun recordRecentSearch(services: DesktopAppServices, term: String) {
    if (term.length < 2) return
    services.settings.update { current ->
        val deduped = current.recentSearches.filterNot { it.equals(term, ignoreCase = true) }
        current.copy(recentSearches = (listOf(term) + deduped).take(12))
    }
}
