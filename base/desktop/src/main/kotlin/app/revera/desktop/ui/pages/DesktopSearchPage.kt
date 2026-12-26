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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material.icons.Icons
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
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class DesktopSearchFilter {
    ALL,
    TRACKS,
    ARTISTS,
    ALBUMS,
    PLAYLISTS,
    SHOWS,
    EPISODES,
    LOCAL,
}

private fun searchFilterLabel(filter: DesktopSearchFilter, strings: ReveraStrings): String = when (filter) {
    DesktopSearchFilter.ALL -> "All"
    DesktopSearchFilter.TRACKS -> strings.t("search.tracks")
    DesktopSearchFilter.ARTISTS -> strings.t("search.artists")
    DesktopSearchFilter.ALBUMS -> strings.t("search.albums")
    DesktopSearchFilter.PLAYLISTS -> strings.t("search.playlists")
    DesktopSearchFilter.SHOWS -> strings.t("library.tab_podcasts")
    DesktopSearchFilter.EPISODES -> strings.t("kind.episode")
    DesktopSearchFilter.LOCAL -> strings.t("search.local")
}

private val OFFLINE_BROWSE_TAGS = listOf("Rock", "Jazz", "Electronic", "Lo-Fi", "Acoustic", "Classical", "Ambient", "Instrumental", "FLAC", "MP3")

@Composable
fun DesktopSearchPage(
    route: DesktopRoute.Search,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val searchState by services.library.searchState.collectAsState()
    val recentSearchItems by services.library.recentSearchItems.collectAsState()
    val categories by services.library.categories.collectAsState()
    val localLibrary by services.library.localLibrary.collectAsState()
    val settings by services.settings.settings.collectAsState()
    val accountMode by services.auth.accountMode.collectAsState()
    val authState by services.auth.state.collectAsState()
    val playback by rememberTrackPlaybackSlice(services.playback)
    val likedTracks by services.library.likedTracks.collectAsState()
    val downloadItems by services.downloads.items.collectAsState()
    val extensions by services.extensions.extensions.collectAsState()
    val focusSignal by navigator.searchFocusSignal.collectAsState()

    val liveQuery by navigator.searchQuery.collectAsState()
    val query = liveQuery
    val setQuery: (String) -> Unit = { navigator.updateSearchQuery(it) }
    var activeFilter by remember { mutableStateOf(DesktopSearchFilter.ALL) }
    var immediateNonce by remember { mutableIntStateOf(0) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(accountMode, authState) {
        if (categories.isEmpty()) {
            try {
                services.library.refreshCategories()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Offline fallback tags handle unavailable categories.
            }
        }
        try {
            services.library.refreshRecentSearches()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Local recentSearches pills remain available offline.
        }
    }
    LaunchedEffect(focusSignal) {
        if (focusSignal > 0) runCatching { focusRequester.requestFocus() }
    }
    LaunchedEffect(route.initialQuery) {
        if (route.initialQuery.isNotBlank() && route.initialQuery != navigator.searchQuery.value) {
            navigator.updateSearchQuery(route.initialQuery)
        } else if (navigator.searchQuery.value.isBlank()) {
            runCatching { focusRequester.requestFocus() }
        }
    }
    // Live results while typing: each keystroke cancels the previous in-flight request.
    LaunchedEffect(query, immediateNonce) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@LaunchedEffect
        delay(LIVE_SEARCH_DEBOUNCE_MS)
        try {
            services.library.search(trimmed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            navigator.showStatus(e.message ?: "Search request failed")
        }
    }
    LaunchedEffect(query) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@LaunchedEffect
        delay(RECENT_SEARCH_IDLE_MS)
        recordRecentSearch(services, trimmed)
    }

    val localAudioTracks = remember(searchState.localTracks) { searchState.localTracks.map { it.toAudioTrack() } }
    val likedBase = remember(likedTracks) { likedTracks.mapTo(HashSet()) { it.uri } }
    val likedOverrides = remember { mutableStateMapOf<String, Boolean>() }
    val downloadsByKey = remember(downloadItems) {
        buildMap<String, DesktopDownloadItem> {
            downloadItems.forEach { put(it.trackId, it); put(it.uri, it) }
        }
    }
    val audioSources = remember(extensions) {
        services.extensions.audioSourceIds().map { id -> id to (extensions.firstOrNull { it.id == id }?.name ?: id) }
    }

    val totalCount = searchState.tracks.size + searchState.artists.size + searchState.albums.size +
        searchState.playlists.size + searchState.shows.size + searchState.episodes.size + localAudioTracks.size
    val hasVisibleResults = when (activeFilter) {
        DesktopSearchFilter.ALL -> totalCount > 0
        DesktopSearchFilter.TRACKS -> searchState.tracks.isNotEmpty()
        DesktopSearchFilter.ARTISTS -> searchState.artists.isNotEmpty()
        DesktopSearchFilter.ALBUMS -> searchState.albums.isNotEmpty()
        DesktopSearchFilter.PLAYLISTS -> searchState.playlists.isNotEmpty()
        DesktopSearchFilter.SHOWS -> searchState.shows.isNotEmpty()
        DesktopSearchFilter.EPISODES -> searchState.episodes.isNotEmpty()
        DesktopSearchFilter.LOCAL -> localAudioTracks.isNotEmpty()
    }
    val topResult = remember(searchState) { selectTopResult(searchState) }
    val showAll = activeFilter == DesktopSearchFilter.ALL
    val visibleEpisodes = remember(searchState.episodes, showAll) {
        if (showAll) searchState.episodes.take(6) else searchState.episodes
    }
    val visibleLocalTracks = remember(localAudioTracks, showAll) {
        if (showAll) localAudioTracks.take(10) else localAudioTracks
    }
    val showTrackAlbum = remember(searchState.tracks) { hasMeaningfulAlbumColumn(searchState.tracks) }
    val showTrackSource = remember(searchState.tracks) { hasMeaningfulQualityColumn(searchState.tracks) }
    val showEpisodeAlbum = remember(visibleEpisodes) { hasMeaningfulAlbumColumn(visibleEpisodes) }
    val showEpisodeSource = remember(visibleEpisodes) { hasMeaningfulQualityColumn(visibleEpisodes) }
    val showLocalAlbum = remember(visibleLocalTracks) { hasMeaningfulAlbumColumn(visibleLocalTracks) }
    val showLocalSource = remember(visibleLocalTracks) { hasMeaningfulQualityColumn(visibleLocalTracks) }
    val listState = rememberLazyListState()

    val triggerQuery: (String) -> Unit = { term ->
        setQuery(term)
        immediateNonce += 1
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.pageFill)
            .padding(start = 26.dp, end = 20.dp, top = 22.dp),
    ) {
        Text(strings.t("search.title"), color = palette.textPrimary, fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DesktopSearchInput(
                value = query,
                onValueChange = setQuery,
                placeholder = if (accountMode == DesktopAccountMode.NONE) strings.t("topbar.search_placeholder") else strings.t("search.placeholder"),
                focusRequester = focusRequester,
                onSubmit = { if (query.isNotBlank()) triggerQuery(query) },
                onClear = { setQuery("") },
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(14.dp))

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
                        DesktopSearchFilter.ARTISTS -> searchState.artists.size
                        DesktopSearchFilter.ALBUMS -> searchState.albums.size
                        DesktopSearchFilter.PLAYLISTS -> searchState.playlists.size
                        DesktopSearchFilter.SHOWS -> searchState.shows.size
                        DesktopSearchFilter.EPISODES -> searchState.episodes.size
                        DesktopSearchFilter.LOCAL -> localAudioTracks.size
                    }
                    DesktopFilterPill(
                        label = searchFilterLabel(filter, strings),
                        count = if (searchState.query.equals(query.trim(), ignoreCase = true) && count > 0) count else null,
                        selected = activeFilter == filter,
                        onClick = { activeFilter = filter },
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                query.isBlank() -> SearchBrowseLanding(
                    recentSearches = settings.recentSearches,
                    recentSearchItems = recentSearchItems,
                    categories = categories,
                    localTags = remember(localLibrary.artists) {
                        (localLibrary.artists.take(8).map { it.name } + OFFLINE_BROWSE_TAGS).distinct().take(12)
                    },
                    services = services,
                    navigator = navigator,
                    onSelectQuery = triggerQuery,
                    onRemoveRecent = { term ->
                        scope.launch {
                            services.settings.update { cur -> cur.copy(recentSearches = cur.recentSearches.filterNot { it.equals(term, true) }) }
                        }
                    },
                    onClearRecent = {
                        scope.launch { services.library.clearRecentSearches() }
                    },
                )

                searchState.loading && !hasVisibleResults -> DesktopLoadingState(
                    label = "Searching for \"${query.trim()}\"…",
                    detail = if (accountMode == DesktopAccountMode.NONE) "Checking local music library" else "Checking ${accountModeLabel(accountMode)} and local files",
                )

                searchState.error != null && !hasVisibleResults -> DesktopErrorState(
                    title = "Search failed",
                    message = searchState.error.orEmpty(),
                    onRetry = { triggerQuery(query) },
                )

                !searchState.loading && !hasVisibleResults -> DesktopEmptyState(
                    title = strings.tf("settings.no_matches", query.trim()),
                    detail = if (activeFilter != DesktopSearchFilter.ALL && totalCount > 0) {
                        "No matches in ${searchFilterLabel(activeFilter, strings)}. Switch to All to view $totalCount matches."
                    } else {
                        "Check spelling or try a shorter artist, album, or track name."
                    },
                    actionLabel = if (activeFilter != DesktopSearchFilter.ALL && totalCount > 0) "Show All" else strings.t("settings.clear_search"),
                    onAction = { if (activeFilter != DesktopSearchFilter.ALL && totalCount > 0) activeFilter = DesktopSearchFilter.ALL else setQuery("") },
                    icon = Icons.Rounded.Search,
                )

                else -> {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(end = 14.dp, bottom = 32.dp),
                        verticalArrangement = Arrangement.spacedBy(24.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        if (activeFilter == DesktopSearchFilter.ALL && (topResult != null || searchState.tracks.isNotEmpty())) {
                            item(key = "sr-top-hero") {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.Top) {
                                    if (topResult != null) {
                                        TopResultHeroCard(
                                            item = topResult,
                                            services = services,
                                            onClick = { scope.launch { openMediaItem(topResult, services, navigator) } },
                                            onPlay = { scope.launch { playMediaItem(topResult, services) } },
                                            modifier = Modifier.weight(0.40f),
                                        )
                                    }
                                    if (searchState.tracks.isNotEmpty()) {
                                        Column(modifier = Modifier.weight(0.60f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            DesktopSectionHeader(strings.t("search.tracks"))
                                            searchState.tracks.take(5).forEach { track ->
                                                val isCur = playback.currentTrack?.let { it.uri == track.uri || (it.id.isNotBlank() && it.id == track.id) } == true
                                                CompactSearchSongRow(track, services, isCur) {
                                                    scope.launch {
                                                        if (isCur) services.playback.togglePlayPause()
                                                        else services.playback.play(track, searchState.tracks)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (activeFilter == DesktopSearchFilter.TRACKS && searchState.tracks.isNotEmpty()) {
                            item(key = "sr-tracks-hdr") {
                                Column {
                                    DesktopSectionHeader(strings.t("search.tracks"), subtitle = "${searchState.tracks.size}")
                                    Spacer(Modifier.height(6.dp))
                                    DesktopTrackTableHeader(showAlbum = showTrackAlbum, showSource = showTrackSource)
                                    HorizontalDivider(color = palette.separator)
                                }
                            }
                            itemsIndexed(items = searchState.tracks, key = { idx, tr -> "sr-tr:${tr.uri}:$idx" }) { idx, track ->
                                val isCur = playback.currentTrack?.let { it.uri == track.uri || (it.id.isNotBlank() && it.id == track.id) } == true
                                DesktopTrackRow(
                                    index = idx + 1,
                                    track = track,
                                    services = services,
                                    navigator = navigator,
                                    isCurrentTrack = isCur,
                                    isPlaying = isCur && playback.isPlaying,
                                    isLiked = likedOverrides[track.uri] ?: (track.uri in likedBase),
                                    downloadItem = downloadsByKey[track.id] ?: downloadsByKey[track.uri],
                                    audioSources = audioSources,
                                    showAlbum = showTrackAlbum,
                                    showSource = showTrackSource,
                                    onPlay = { scope.launch { if (isCur) services.playback.togglePlayPause() else services.playback.play(track, searchState.tracks) } },
                                    onToggleLike = { scope.launch { runTrackAction(navigator, "Failed to update like") { services.library.toggleLike(track) }?.let { likedOverrides[track.uri] = it } } },
                                )
                            }
                        }

                        if ((showAll || activeFilter == DesktopSearchFilter.ARTISTS) && searchState.artists.isNotEmpty()) {
                            item(key = "sr-artists") { SearchMediaCarousel(strings.t("search.artists"), searchState.artists, services, navigator) }
                        }
                        if ((showAll || activeFilter == DesktopSearchFilter.ALBUMS) && searchState.albums.isNotEmpty()) {
                            item(key = "sr-albums") { SearchMediaCarousel(strings.t("search.albums"), searchState.albums, services, navigator) }
                        }
                        if ((showAll || activeFilter == DesktopSearchFilter.PLAYLISTS) && searchState.playlists.isNotEmpty()) {
                            item(key = "sr-playlists") { SearchMediaCarousel(strings.t("search.playlists"), searchState.playlists, services, navigator) }
                        }
                        if ((showAll || activeFilter == DesktopSearchFilter.SHOWS) && searchState.shows.isNotEmpty()) {
                            item(key = "sr-shows") { SearchMediaCarousel(strings.t("library.tab_podcasts"), searchState.shows, services, navigator) }
                        }
                        if ((showAll || activeFilter == DesktopSearchFilter.EPISODES) && searchState.episodes.isNotEmpty()) {
                            item(key = "sr-ep-hdr") { DesktopSectionHeader(strings.t("kind.episode"), subtitle = "${searchState.episodes.size}") }
                            itemsIndexed(
                                items = visibleEpisodes,
                                key = { idx, ep -> "sr-ep:${ep.uri}:$idx" },
                            ) { idx, ep ->
                                val isCur = playback.currentTrack?.uri == ep.uri
                                DesktopTrackRow(
                                    index = idx + 1,
                                    track = ep,
                                    services = services,
                                    navigator = navigator,
                                    isCurrentTrack = isCur,
                                    isPlaying = isCur && playback.isPlaying,
                                    isLiked = likedOverrides[ep.uri] ?: (ep.uri in likedBase),
                                    downloadItem = downloadsByKey[ep.id] ?: downloadsByKey[ep.uri],
                                    audioSources = audioSources,
                                    showAlbum = showEpisodeAlbum,
                                    showSource = showEpisodeSource,
                                    onPlay = { scope.launch { if (isCur) services.playback.togglePlayPause() else services.playback.play(ep, searchState.episodes) } },
                                    onToggleLike = { scope.launch { runTrackAction(navigator, "Failed to update like") { services.library.toggleLike(ep) }?.let { likedOverrides[ep.uri] = it } } },
                                )
                            }
                        }
                        if ((showAll || activeFilter == DesktopSearchFilter.LOCAL) && localAudioTracks.isNotEmpty()) {
                            item(key = "sr-local-hdr") {
                                Column {
                                    DesktopSectionHeader(strings.t("search.local"), subtitle = "${localAudioTracks.size}")
                                    Spacer(Modifier.height(6.dp))
                                    DesktopTrackTableHeader(showAlbum = showLocalAlbum, showSource = showLocalSource)
                                    HorizontalDivider(color = palette.separator)
                                }
                            }
                            itemsIndexed(
                                items = visibleLocalTracks,
                                key = { idx, tr -> "sr-loc:${tr.id}:$idx" },
                            ) { idx, track ->
                                val isCur = playback.currentTrack?.let { it.id == track.id || it.uri == track.uri } == true
                                DesktopTrackRow(
                                    index = idx + 1,
                                    track = track,
                                    services = services,
                                    navigator = navigator,
                                    isCurrentTrack = isCur,
                                    isPlaying = isCur && playback.isPlaying,
                                    isLiked = likedOverrides[track.uri] ?: (track.uri in likedBase),
                                    downloadItem = downloadsByKey[track.id] ?: downloadsByKey[track.uri],
                                    audioSources = audioSources,
                                    showAlbum = showLocalAlbum,
                                    showSource = showLocalSource,
                                    onPlay = { scope.launch { if (isCur) services.playback.togglePlayPause() else services.playback.play(track, localAudioTracks) } },
                                    onToggleLike = { scope.launch { runTrackAction(navigator, "Failed to update like") { services.library.toggleLike(track) }?.let { likedOverrides[track.uri] = it } } },
                                )
                            }
                        }
                    }
                    VerticalScrollbar(
                        adapter = rememberScrollbarAdapter(listState),
                        style = desktopScrollbarStyle(palette),
                        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                    )
                }
            }
        }
    }
}

private const val LIVE_SEARCH_DEBOUNCE_MS = 180L
private const val RECENT_SEARCH_IDLE_MS = 1_800L

private suspend fun recordRecentSearch(services: DesktopAppServices, term: String) {
    if (term.length < 2) return
    services.settings.update { current ->
        val deduped = current.recentSearches.filterNot { it.equals(term, ignoreCase = true) }
        current.copy(recentSearches = (listOf(term) + deduped).take(12))
    }
}
