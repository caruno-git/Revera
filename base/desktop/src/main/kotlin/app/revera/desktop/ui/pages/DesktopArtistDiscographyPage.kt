/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as lazyGridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopArtistDiscographyPage
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.ui.DesktopDiscographyFilter
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.look.DesktopCardGridSkeleton
import app.revera.desktop.ui.look.DesktopListSkeleton
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.LocalDesktopOverlayInsets
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val BackLinkShape = RoundedCornerShape(8.dp)

@Immutable
private data class DiscographyPlaybackSlice(
    val currentTrack: DesktopAudioTrack?,
    val isPlaying: Boolean,
    val isBuffering: Boolean,
)

/**
 * Full Spotify-style Artist Discography page showing release dates, release types, track counts,
 * labels, category filters, sort order, List/Grid toggle, and inline expandable tracklists.
 */
@Composable
fun DesktopArtistDiscographyPage(
    route: DesktopRoute.ArtistDiscography,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val authState by services.auth.state.collectAsState()
    val likedTracks by services.library.likedTracks.collectAsState()
    val downloadItems by services.downloads.items.collectAsState()
    val extensions by services.extensions.extensions.collectAsState()
    val playbackFlow = remember(services.playback) {
        services.playback.playback
            .map { DiscographyPlaybackSlice(it.currentTrack, it.isPlaying, it.isBuffering) }
            .distinctUntilChanged()
    }
    val playback by playbackFlow.collectAsState(
        initial = services.playback.playback.value.let { DiscographyPlaybackSlice(it.currentTrack, it.isPlaying, it.isBuffering) },
    )

    var page by remember(route.artistUri) { mutableStateOf<DesktopArtistDiscographyPage?>(null) }
    var loading by remember(route.artistUri) { mutableStateOf(true) }
    var loadError by remember(route.artistUri) { mutableStateOf<String?>(null) }
    var refreshNonce by remember(route.artistUri) { mutableIntStateOf(0) }
    var selectedFilter by remember(route.artistUri, route.initialFilter) {
        mutableStateOf(if (route.initialFilter == DesktopDiscographyFilter.POPULAR) DesktopDiscographyFilter.ALL else route.initialFilter)
    }
    var sortOrder by remember(route.artistUri) { mutableStateOf(DesktopDiscographySort.NEWEST_FIRST) }
    var viewMode by remember(route.artistUri) { mutableStateOf(DesktopDiscographyViewMode.LIST) }

    val expandedUris = remember(route.artistUri) { mutableStateMapOf<String, Boolean>() }
    val albumDetails = remember(route.artistUri) { mutableStateMapOf<String, DiscographyAlbumTracksState>() }
    val likedOverrides = remember(route.artistUri) { mutableStateMapOf<String, Boolean>() }
    val likedBase = remember(likedTracks) { likedTracks.mapTo(HashSet()) { it.uri } }
    val downloadsByKey = remember(downloadItems) { indexDownloadsByTrackKey(downloadItems) }
    val audioSources = remember(extensions) { resolveAudioSourceLabels(services, extensions) }
    val authConnected = authState is DesktopAuthState.Connected

    LaunchedEffect(route.artistUri, refreshNonce, authConnected) {
        loading = true
        loadError = null
        try {
            val loaded = services.library.loadArtistDiscography(route.artistUri)
            page = loaded
            loadError = loaded.error
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            loadError = if (strings.isRussian) {
                "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0437\u0430\u0433\u0440\u0443\u0437\u0438\u0442\u044C \u0434\u0438\u0441\u043A\u043E\u0433\u0440\u0430\u0444\u0438\u044E. \u041F\u0440\u043E\u0432\u0435\u0440\u044C\u0442\u0435 \u043F\u043E\u0434\u043A\u043B\u044E\u0447\u0435\u043D\u0438\u0435 \u0438 \u043F\u043E\u043F\u0440\u043E\u0431\u0443\u0439\u0442\u0435 \u0441\u043D\u043E\u0432\u0430."
            } else {
                "Could not load discography. Check your connection and try again."
            }
        } finally {
            loading = false
        }
    }

    fun loadAlbumInline(release: DesktopMediaItem, force: Boolean = false) {
        if (!force && albumDetails[release.uri] is DiscographyAlbumTracksState.Loaded) return
        if (!force && albumDetails[release.uri] is DiscographyAlbumTracksState.Loading) return
        albumDetails[release.uri] = DiscographyAlbumTracksState.Loading
        scope.launch {
            try {
                val loaded = services.library.loadContext(release.uri)
                albumDetails[release.uri] = if (loaded.error != null && loaded.tracks.isEmpty()) {
                    DiscographyAlbumTracksState.Failed(loaded.error.orEmpty())
                } else {
                    DiscographyAlbumTracksState.Loaded(loaded)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                albumDetails[release.uri] = DiscographyAlbumTracksState.Failed(
                    if (strings.isRussian) {
                        "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0437\u0430\u0433\u0440\u0443\u0437\u0438\u0442\u044C \u0442\u0440\u0435\u043A\u0438 \u0440\u0435\u043B\u0438\u0437\u0430."
                    } else {
                        "Could not load tracks for this release."
                    },
                )
            }
        }
    }

    fun playRelease(release: DesktopMediaItem) {
        scope.launch {
            runTrackAction(navigator, strings.t("recents.playback_failed", "Could not start playback")) {
                val loaded = (albumDetails[release.uri] as? DiscographyAlbumTracksState.Loaded)?.page
                val tracks = loaded?.tracks.orEmpty()
                val playingThis = playback.isPlaying && (
                    playback.currentTrack?.albumUri == release.uri ||
                        tracks.any { playback.currentTrack.matchesTrack(it) }
                    )
                when {
                    playingThis -> services.playback.togglePlayPause()
                    release.uri.startsWith("local:") -> {
                        val localTracks = tracks.ifEmpty { services.library.loadContext(release.uri).tracks }
                        if (localTracks.isNotEmpty()) {
                            services.playback.play(localTracks.first(), localTracks)
                        }
                    }
                    tracks.isNotEmpty() -> services.playback.playContext(uri = release.uri, preloadedTracks = tracks)
                    else -> playMediaItem(release, services)
                }
            }
        }
    }

    val currentPage = page
    val artistName = currentPage?.artistName?.ifBlank { route.artistName } ?: route.artistName
    val allReleases = currentPage?.releases.orEmpty()
    val appearsOn = currentPage?.appearsOn.orEmpty()
    val filterTabs = remember(allReleases, appearsOn) { availableDiscographyPageFilters(allReleases, appearsOn) }
    val activeFilter = remember(selectedFilter, filterTabs) {
        when {
            filterTabs.isEmpty() -> DesktopDiscographyFilter.ALL
            filterTabs.any { it.first == selectedFilter } -> selectedFilter
            else -> filterTabs.first().first
        }
    }
    val displayedReleases = remember(allReleases, appearsOn, activeFilter, sortOrder) {
        filterAndSortDiscography(allReleases, appearsOn, activeFilter, sortOrder)
    }
    val latestReleaseUri = remember(allReleases) { findLatestReleaseUri(allReleases) }

    val overlayInsets = LocalDesktopOverlayInsets.current
    val layoutDir = LocalLayoutDirection.current
    val startInset = overlayInsets.calculateStartPadding(layoutDir)
    val endInset = overlayInsets.calculateEndPadding(layoutDir)
    val topInset = overlayInsets.calculateTopPadding()
    val bottomInset = overlayInsets.calculateBottomPadding()
    val canvasColor = resolveContextDetailCanvasColor(palette)
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()

    BoxWithConstraints(modifier = modifier.fillMaxSize().background(canvasColor)) {
        val contentWidth = (maxWidth - startInset - endInset).coerceAtLeast(0.dp)
        val compact = contentWidth < 680.dp
        val horizontalPad = if (compact) 18.dp else 28.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = startInset + horizontalPad, end = endInset + horizontalPad, top = topInset + 20.dp),
        ) {
            if (artistName.isNotBlank()) {
                DiscographyArtistBackLink(
                    artistName = artistName,
                    onClick = {
                        navigator.navigate(
                            DesktopRoute.ContextDetail(
                                uri = route.artistUri,
                                kind = MediaKind.ARTIST,
                                titleHint = artistName,
                            ),
                        )
                    },
                )
                Spacer(Modifier.height(6.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = strings.t("hero.discography"),
                        color = palette.textPrimary,
                        fontSize = if (compact) 26.sp else 32.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-0.5).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val shownCount = displayedReleases.size
                    if (!loading || shownCount > 0) {
                        Text(
                            text = formatReleaseCount(shownCount, strings),
                            color = palette.textSecondary,
                            fontSize = 13.sp,
                            style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DiscographySortButton(
                        sort = sortOrder,
                        onToggle = {
                            sortOrder = if (sortOrder == DesktopDiscographySort.NEWEST_FIRST) {
                                DesktopDiscographySort.OLDEST_FIRST
                            } else {
                                DesktopDiscographySort.NEWEST_FIRST
                            }
                        },
                    )
                    DiscographyViewModeToggle(mode = viewMode, onSelect = { viewMode = it })
                    DesktopIconButton(
                        icon = Icons.Rounded.Refresh,
                        contentDescription = strings.t("common.refresh", "Refresh"),
                        enabled = !loading,
                        onClick = { refreshNonce += 1 },
                        size = 36.dp,
                        iconSize = 19.dp,
                    )
                }
            }

            if (filterTabs.size > 1) {
                Spacer(Modifier.height(14.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    filterTabs.forEach { (filter, count) ->
                        DesktopFilterPill(
                            label = formatDiscographyFilterLabel(filter, strings),
                            count = count,
                            selected = activeFilter == filter,
                            onClick = { selectedFilter = filter },
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    loading && currentPage == null -> {
                        if (viewMode == DesktopDiscographyViewMode.LIST) {
                            DesktopListSkeleton(rowCount = 6, modifier = Modifier.padding(end = 12.dp))
                        } else {
                            DesktopCardGridSkeleton(rows = 3, modifier = Modifier.padding(end = 12.dp))
                        }
                    }

                    loadError != null && allReleases.isEmpty() && appearsOn.isEmpty() -> {
                        DesktopErrorState(
                            title = artistName.ifBlank { strings.t("hero.discography") },
                            message = loadError.orEmpty(),
                            onRetry = { refreshNonce += 1 },
                            retryLabel = strings.t("common.retry"),
                        )
                    }

                    displayedReleases.isEmpty() -> {
                        val isFiltered = activeFilter != DesktopDiscographyFilter.ALL && allReleases.isNotEmpty()
                        DesktopEmptyState(
                            title = if (isFiltered) {
                                formatDiscographyFilterLabel(activeFilter, strings)
                            } else {
                                strings.t("hero.discography")
                            },
                            detail = if (isFiltered) {
                                if (strings.isRussian) {
                                    "\u0412 \u044D\u0442\u043E\u0439 \u043A\u0430\u0442\u0435\u0433\u043E\u0440\u0438\u0438 \u0443 \u0438\u0441\u043F\u043E\u043B\u043D\u0438\u0442\u0435\u043B\u044F \u043D\u0435\u0442 \u0440\u0435\u043B\u0438\u0437\u043E\u0432."
                                } else {
                                    "There are no releases in this category for this artist."
                                }
                            } else {
                                if (strings.isRussian) {
                                    "\u0423 \u044D\u0442\u043E\u0433\u043E \u0438\u0441\u043F\u043E\u043B\u043D\u0438\u0442\u0435\u043B\u044F \u043F\u043E\u043A\u0430 \u043D\u0435\u0442 \u0434\u043E\u0441\u0442\u0443\u043F\u043D\u044B\u0445 \u0440\u0435\u043B\u0438\u0437\u043E\u0432."
                                } else {
                                    "No releases are available for this artist yet."
                                }
                            },
                            actionLabel = if (isFiltered) strings.t("sidebar.all_items", "All") else strings.t("common.refresh"),
                            onAction = { if (isFiltered) selectedFilter = DesktopDiscographyFilter.ALL else refreshNonce += 1 },
                            icon = Icons.Rounded.Album,
                        )
                    }

                    viewMode == DesktopDiscographyViewMode.LIST -> {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(end = 14.dp, bottom = 36.dp + bottomInset),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            items(
                                items = displayedReleases,
                                key = { "discog-list:${activeFilter.name}:${it.uri}" },
                            ) { release ->
                                val isExpanded = expandedUris[release.uri] == true
                                val state = albumDetails[release.uri]
                                val loadedTracks = (state as? DiscographyAlbumTracksState.Loaded)?.page?.tracks.orEmpty()
                                val isPlayingThis = playback.isPlaying && (
                                    playback.currentTrack?.albumUri == release.uri ||
                                        loadedTracks.any { playback.currentTrack.matchesTrack(it) }
                                    )
                                DiscographyReleaseBlock(
                                    item = release,
                                    artistName = artistName,
                                    isLatest = activeFilter != DesktopDiscographyFilter.APPEARS_ON && release.uri == latestReleaseUri,
                                    isPlayingRelease = isPlayingThis,
                                    expanded = isExpanded,
                                    albumState = state,
                                    currentTrack = playback.currentTrack,
                                    playbackPlaying = playback.isPlaying,
                                    playbackBuffering = playback.isBuffering,
                                    likedBase = likedBase,
                                    likedOverrides = likedOverrides,
                                    downloadsByKey = downloadsByKey,
                                    audioSources = audioSources,
                                    services = services,
                                    navigator = navigator,
                                    compact = compact,
                                    onOpenAlbum = { scope.launch { openMediaItem(release, services, navigator) } },
                                    onPlayRelease = { playRelease(release) },
                                    onToggleExpand = {
                                        val next = !isExpanded
                                        expandedUris[release.uri] = next
                                        if (next) loadAlbumInline(release)
                                    },
                                    onRetryExpand = { loadAlbumInline(release, force = true) },
                                    onPlayTrack = { track, all ->
                                        scope.launch {
                                            runTrackAction(navigator, strings.t("recents.playback_failed", "Could not start playback")) {
                                                if (release.uri.startsWith("spotify:")) {
                                                    services.playback.playContext(
                                                        uri = release.uri,
                                                        startTrackUri = track.uri,
                                                        preloadedTracks = all,
                                                    )
                                                } else {
                                                    services.playback.play(track, all)
                                                }
                                            }
                                        }
                                    },
                                    onToggleTrackLike = { track ->
                                        scope.launch {
                                            runTrackAction(navigator, "Could not update liked state") {
                                                likedOverrides[track.uri] = services.library.toggleLike(track)
                                            }
                                        }
                                    },
                                )
                            }
                        }
                        VerticalScrollbar(
                            adapter = rememberScrollbarAdapter(listState),
                            style = desktopScrollbarStyle(palette),
                            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                        )
                    }

                    else -> {
                        LazyVerticalGrid(
                            state = gridState,
                            columns = GridCells.Adaptive(184.dp),
                            contentPadding = PaddingValues(end = 14.dp, bottom = 36.dp + bottomInset),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            lazyGridItems(
                                items = displayedReleases,
                                key = { "discog-grid:${activeFilter.name}:${it.uri}" },
                            ) { release ->
                                val cardItem = remember(release, strings) {
                                    release.copy(subtitle = formatGridReleaseSubtitle(release, strings))
                                }
                                DesktopMediaCard(
                                    item = cardItem,
                                    services = services,
                                    localCoverPath = if (release.uri.startsWith("local:")) release.imageUrl else null,
                                    onClick = { scope.launch { openMediaItem(release, services, navigator) } },
                                    onPlay = { playRelease(release) },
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
            }
        }
    }
}

@Composable
private fun DiscographyArtistBackLink(
    artistName: String,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val tint by animateColorAsState(
        targetValue = if (hovered || focused) palette.textPrimary else palette.textSecondary,
        animationSpec = if (palette.liteGpuMode) snap() else tween(140, easing = ReveraEaseOut),
        label = "discogBackTint",
    )
    val bg by animateColorAsState(
        targetValue = if (hovered) palette.surfaceHover else Color.Transparent,
        animationSpec = if (palette.liteGpuMode) snap() else tween(140, easing = ReveraEaseOut),
        label = "discogBackBg",
    )
    Row(
        modifier = Modifier
            .heightIn(min = 34.dp)
            .semantics { role = Role.Button }
            .onFocusChanged { focused = it.isFocused }
            .clip(BackLinkShape)
            .background(bg)
            .then(if (isKeyboardFocusVisible(focused)) Modifier.border(2.dp, palette.accent, BackLinkShape) else Modifier)
            .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(DesktopReveraIcons.Back, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        Text(
            text = artistName,
            color = tint,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
