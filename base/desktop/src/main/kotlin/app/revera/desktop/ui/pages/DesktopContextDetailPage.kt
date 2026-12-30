/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import app.myspoti.api.MediaKind
import app.myspoti.api.PlaylistAccess
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.runtime.buildDesktopShareUrl
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopContextDetailSkeleton
import app.revera.desktop.ui.look.LocalDesktopOverlayInsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Immutable
private data class ContextPlaybackSlice(
    val currentTrack: DesktopAudioTrack?,
    val isPlaying: Boolean,
    val isBuffering: Boolean,
    val shuffle: Boolean,
)

@Composable
fun DesktopContextDetailPage(
    route: DesktopRoute.ContextDetail,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val settings by services.settings.settings.collectAsState()
    val authState by services.auth.state.collectAsState()
    val playlists by services.library.playlists.collectAsState()
    val playbackFlow = remember(services.playback) {
        services.playback.playback
            .map { ContextPlaybackSlice(it.currentTrack, it.isPlaying, it.isBuffering, it.shuffle) }
            .distinctUntilChanged()
    }
    val playback by playbackFlow.collectAsState(
        initial = services.playback.playback.value.let { ContextPlaybackSlice(it.currentTrack, it.isPlaying, it.isBuffering, it.shuffle) },
    )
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
    var savedOverride by remember(route.uri) { mutableStateOf<Boolean?>(null) }
    var publicOverride by remember(route.uri) { mutableStateOf<Boolean?>(null) }
    var publishedOverride by remember(route.uri) { mutableStateOf<Boolean?>(null) }
    var localCoverOverride by remember(route.uri) { mutableStateOf<ImageBitmap?>(null) }
    var coverReplacedFromUrl by remember(route.uri) { mutableStateOf<String?>(null) }
    val authConnected = authState is DesktopAuthState.Connected

    LaunchedEffect(route.uri, refreshNonce, authConnected) {
        loading = true
        loadError = null
        try {
            val loaded = services.library.loadContext(route.uri)
            page = loaded
            loadError = loaded.error
            savedOverride = null
            publicOverride = null
            publishedOverride = null
            if (!loaded.imageUrl.isNullOrBlank() && loaded.imageUrl != coverReplacedFromUrl) localCoverOverride = null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            loadError = if (strings.isRussian) {
                "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0437\u0430\u0433\u0440\u0443\u0437\u0438\u0442\u044C \u044D\u0442\u043E\u0442 \u0440\u0430\u0437\u0434\u0435\u043B. \u041F\u0440\u043E\u0432\u0435\u0440\u044C\u0442\u0435 \u043F\u043E\u0434\u043A\u043B\u044E\u0447\u0435\u043D\u0438\u0435 \u0438 \u043F\u043E\u043F\u0440\u043E\u0431\u0443\u0439\u0442\u0435 \u0441\u043D\u043E\u0432\u0430."
            } else {
                "Could not load this ${strings.kindLabel(route.kind).lowercase(strings.locale)}. Check your connection and try again."
            }
        } finally {
            loading = false
        }
    }

    LaunchedEffect(route.uri, likedTracks) {
        val current = page ?: return@LaunchedEffect
        val isLikedRoute = route.uri == LIKED_SONGS_URI ||
            current.uri == LIKED_SONGS_URI ||
            (route.uri.startsWith("spotify:user:") && route.uri.endsWith(":collection"))
        if (isLikedRoute && current.error == null && likedTracks.isNotEmpty() && likedTracks.size != current.tracks.size) {
            page = current.copy(
                subtitle = "${likedTracks.size} liked tracks",
                imageUrl = current.imageUrl ?: likedTracks.firstOrNull()?.coverUrl,
                tracks = likedTracks,
                trackUids = List(likedTracks.size) { null },
            )
        }
    }

    val currentPage = page
    val isPinned = remember(route.uri, settings.pinnedPlaylistUris, playlists) {
        route.uri in settings.pinnedPlaylistUris || playlists.any { it.uri == route.uri && it.pinned }
    }
    val likedBase = remember(likedTracks) { likedTracks.mapTo(HashSet()) { it.uri } }
    val likedOverrides = remember(route.uri) { mutableStateMapOf<String, Boolean>() }
    val downloadsByKey = remember(downloadItems) { indexDownloadsByTrackKey(downloadItems) }
    val audioSources = remember(extensions) { resolveAudioSourceLabels(services, extensions) }

    val rawTracks = currentPage?.tracks.orEmpty()
    val uidByTrackUri = remember(currentPage?.tracks, currentPage?.trackUids) {
        val tracksList = currentPage?.tracks.orEmpty()
        val uidsList = currentPage?.trackUids.orEmpty()
        buildMap {
            tracksList.forEachIndexed { idx, track ->
                uidsList.getOrNull(idx)?.takeIf { it.isNotBlank() }?.let { uid -> put(track.uri, uid) }
            }
        }
    }
    val trimmedFilter = filterQuery.trim()
    val displayedTracks = remember(rawTracks, trimmedFilter, sortState) {
        val filtered = if (trimmedFilter.isBlank()) rawTracks else rawTracks.filter { tr ->
            tr.title.contains(trimmedFilter, true) || tr.artist.contains(trimmedFilter, true) || tr.album.contains(trimmedFilter, true)
        }
        sortDesktopTracks(filtered, sortState)
    }
    val showAlbumCol = remember(displayedTracks, currentPage?.kind) {
        currentPage?.kind != MediaKind.ALBUM && hasMeaningfulAlbumColumn(displayedTracks)
    }
    val showAddedAtCol = remember(displayedTracks, currentPage?.kind) {
        (currentPage?.kind == MediaKind.PLAYLIST || currentPage?.kind == MediaKind.COLLECTION) &&
            hasMeaningfulAddedAtColumn(displayedTracks)
    }
    val showSourceCol = remember(displayedTracks) { hasMeaningfulQualityColumn(displayedTracks) }
    val isPlayingThisContext = remember(playback.currentTrack, playback.isPlaying, rawTracks) {
        playback.isPlaying && rawTracks.any { playback.currentTrack.matchesTrack(it) }
    }
    var playClickPending by remember(route.uri) { mutableStateOf(false) }
    val isBufferingThisContext = remember(playback.currentTrack, playback.isBuffering, rawTracks, playClickPending) {
        playClickPending || (playback.isBuffering && rawTracks.any { playback.currentTrack.matchesTrack(it) })
    }
    val listState = rememberLazyListState()
    val pageInteraction = remember { MutableInteractionSource() }
    val pageHovered by pageInteraction.collectIsHoveredAsState()
    val scrollbarAlpha by animateFloatAsState(
        targetValue = if (pageHovered || listState.isScrollInProgress) 0.78f else 0f,
        animationSpec = tween(durationMillis = if (palette.liteGpuMode) 0 else 200),
        label = "contextPageScrollbarAlpha",
    )
    val canvasColor = resolveContextDetailCanvasColor(palette)
    val overlayInsets = LocalDesktopOverlayInsets.current
    val layoutDir = LocalLayoutDirection.current
    val startInset = overlayInsets.calculateStartPadding(layoutDir)
    val endInset = overlayInsets.calculateEndPadding(layoutDir)

    BoxWithConstraints(modifier = modifier.fillMaxSize().background(canvasColor).hoverable(pageInteraction)) {
        val contentWidth = (maxWidth - startInset - endInset).coerceAtLeast(0.dp)
        val compact = contentWidth < 680.dp
        val rowStart = if (compact) 20.dp else 28.dp
        val rowEnd = if (compact) 20.dp else 32.dp
        val responsiveCols = resolveResponsiveTrackColumns(
            availableWidth = contentWidth,
            wantAlbum = showAlbumCol,
            wantAddedAt = showAddedAtCol,
            wantSource = showSourceCol,
        )
        when {
            loading && currentPage == null -> Box(Modifier.fillMaxSize().padding(overlayInsets)) {
                DesktopContextDetailSkeleton(circularArtwork = route.kind == MediaKind.ARTIST || route.kind == MediaKind.USER)
            }

            loadError != null && (currentPage == null || (currentPage.tracks.isEmpty() && currentPage.relatedItems.isEmpty() && currentPage.releases.isEmpty())) ->
                Box(Modifier.fillMaxSize().padding(overlayInsets)) {
                    DesktopErrorState(
                        title = route.titleHint.ifBlank { strings.kindLabel(route.kind) },
                        message = loadError.orEmpty(),
                        onRetry = { refreshNonce += 1 },
                        retryLabel = strings.t("common.retry"),
                    )
                }

            currentPage != null -> {
                val isArtist = currentPage.kind == MediaKind.ARTIST
                val isUser = currentPage.kind == MediaKind.USER
                val hasNoContent = currentPage.tracks.isEmpty() && currentPage.releases.isEmpty() &&
                    currentPage.relatedArtists.isEmpty() && currentPage.appearsOn.isEmpty() && currentPage.relatedItems.isEmpty()

                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(
                        start = startInset,
                        end = endInset,
                        top = 0.dp,
                        bottom = 36.dp + overlayInsets.calculateBottomPadding(),
                    ),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item(key = "ctx-hero") {
                        val isSpotifyPlaylist = currentPage.kind == MediaKind.PLAYLIST && currentPage.uri.startsWith("spotify:playlist:")
                        val canManageSpotifyPlaylist = isSpotifyPlaylist && currentPage.editable
                        val effectivePublic = publicOverride ?: currentPage.playlistAccess?.let { it != PlaylistAccess.PRIVATE }
                        val effectivePublished = publishedOverride ?: currentPage.playlistPublished
                        val shareable = buildDesktopShareUrl(currentPage.uri) != null
                        DesktopContextHero(
                            topInset = overlayInsets.calculateTopPadding(),
                            page = currentPage,
                            services = services,
                            isPlayingContext = isPlayingThisContext,
                            isBufferingContext = isBufferingThisContext,
                            shuffleActive = playback.shuffle,
                            savedState = savedOverride ?: currentPage.saved,
                            isPinned = isPinned,
                            refreshing = loading,
                            descriptionExpanded = descriptionExpanded,
                            onToggleDescription = { descriptionExpanded = !descriptionExpanded },
                            onPlay = {
                                scope.launch {
                                    playClickPending = true
                                    try {
                                        playContextPage(currentPage, displayedTracks, trimmedFilter, sortState, isPlayingThisContext, playback.shuffle, services)
                                    } finally {
                                        playClickPending = false
                                    }
                                }
                            },
                            onToggleShuffle = { scope.launch { services.playback.setShuffle(!playback.shuffle) } },
                            onToggleFollow = {
                                val wasSaved = savedOverride ?: currentPage.saved
                                val isFollowKind = currentPage.kind == MediaKind.ARTIST || currentPage.kind == MediaKind.USER
                                val title = currentPage.title
                                val errorText = if (strings.isRussian) {
                                    if (isFollowKind) {
                                        "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0438\u0437\u043C\u0435\u043D\u0438\u0442\u044C \u043F\u043E\u0434\u043F\u0438\u0441\u043A\u0443 \u043D\u0430 $title"
                                    } else {
                                        "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043E\u0431\u043D\u043E\u0432\u0438\u0442\u044C \u00AB$title\u00BB \u0432 \u043C\u0435\u0434\u0438\u0430\u0442\u0435\u043A\u0435"
                                    }
                                } else {
                                    if (isFollowKind) {
                                        "Could not update subscription for $title"
                                    } else {
                                        "Could not update $title in Library"
                                    }
                                }
                                scope.launch {
                                    runTrackAction(navigator, errorText) {
                                        val nowSaved = services.library.toggleFollowContext(currentPage.uri, currentPage.kind)
                                        if (nowSaved == wasSaved) {
                                            navigator.showStatus(errorText)
                                            return@runTrackAction
                                        }
                                        savedOverride = nowSaved
                                        val statusText = when {
                                            isFollowKind && nowSaved -> if (strings.isRussian) {
                                                "\u0412\u044B \u043F\u043E\u0434\u043F\u0438\u0441\u0430\u043B\u0438\u0441\u044C \u043D\u0430 $title"
                                            } else {
                                                "Following $title"
                                            }
                                            isFollowKind -> if (strings.isRussian) {
                                                "\u0412\u044B \u043E\u0442\u043F\u0438\u0441\u0430\u043B\u0438\u0441\u044C \u043E\u0442 $title"
                                            } else {
                                                "Unfollowed $title"
                                            }
                                            nowSaved -> if (strings.isRussian) {
                                                "\u00AB$title\u00BB \u0434\u043E\u0431\u0430\u0432\u043B\u0435\u043D\u043E \u0432 \u043C\u0435\u0434\u0438\u0430\u0442\u0435\u043A\u0443"
                                            } else {
                                                "Saved $title to Library"
                                            }
                                            else -> if (strings.isRussian) {
                                                "\u00AB$title\u00BB \u0443\u0434\u0430\u043B\u0435\u043D\u043E \u0438\u0437 \u043C\u0435\u0434\u0438\u0430\u0442\u0435\u043A\u0438"
                                            } else {
                                                "Removed $title from Library"
                                            }
                                        }
                                        navigator.showStatus(statusText)
                                    }
                                }
                            },
                            onDownloadAll = { scope.launch { downloadAllContextTracks(currentPage, services, navigator, strings) } },
                            onStartRadio = { scope.launch { startContextRadio(currentPage.uri, services, navigator, strings) } },
                            onTogglePin = { scope.launch { runTrackAction(navigator, "Failed to update pin") { services.library.togglePinPlaylist(currentPage.uri) } } },
                            onRenamePlaylist = { nextName ->
                                scope.launch {
                                    runTrackAction(navigator, "Could not rename playlist") {
                                        services.library.renamePlaylist(currentPage.uri, nextName)
                                        refreshNonce += 1
                                    }
                                }
                            },
                            onUpdatePlaylistDetails = { nextName, nextDesc, coverEdit ->
                                scope.launch {
                                    updateContextPlaylistDetails(
                                        page = currentPage,
                                        nextName = nextName,
                                        nextDesc = nextDesc,
                                        coverEdit = coverEdit,
                                        services = services,
                                        navigator = navigator,
                                        strings = strings,
                                        onCoverPreviewChange = { replacedFrom, preview ->
                                            coverReplacedFromUrl = replacedFrom
                                            localCoverOverride = preview
                                        },
                                        onRefreshRequested = { refreshNonce += 1 },
                                    )
                                }
                            },
                            localCoverOverride = localCoverOverride,
                            onSetPlaylistCover = if (canManageSpotifyPlaylist) ({ jpeg, preview ->
                                val prevOverride = localCoverOverride
                                coverReplacedFromUrl = if (preview != null) currentPage.imageUrl else null
                                localCoverOverride = preview
                                scope.launch {
                                    val ok = runTrackAction(navigator, "Could not update playlist cover") {
                                        services.library.setPlaylistCover(currentPage.uri, jpeg)
                                        refreshNonce += 1
                                        true
                                    }
                                    if (ok != true) localCoverOverride = prevOverride
                                }
                            }) else null,
                            onDeletePlaylist = {
                                scope.launch {
                                    runTrackAction(navigator, "Could not delete playlist") {
                                        services.library.deletePlaylist(currentPage.uri)
                                        navigator.back()
                                    }
                                }
                            },
                            onRefresh = { refreshNonce += 1 },
                            onOpenArtist = { uri, name -> navigateToContextCreator(uri, name, navigator) },
                            isPlaylistPublic = effectivePublic,
                            isPlaylistPublished = effectivePublished,
                            onShare = if (shareable) ({ shareDesktopUri(currentPage.uri, navigator, strings) }) else null,
                            onTogglePublic = if (canManageSpotifyPlaylist) ({ nextPublic ->
                                publicOverride = nextPublic
                                if (!nextPublic) publishedOverride = false
                                scope.launch {
                                    val ok = runTrackAction(navigator, "Could not update playlist privacy") {
                                        services.library.setPlaylistPublic(currentPage.uri, nextPublic)
                                        navigator.showStatus(strings.t(if (nextPublic) "hero.now_public" else "hero.now_private"))
                                        true
                                    }
                                    if (ok != true) {
                                        publicOverride = null
                                        publishedOverride = null
                                    }
                                }
                            }) else null,
                            onTogglePublished = if (canManageSpotifyPlaylist) ({ nextPublished ->
                                publishedOverride = nextPublished
                                scope.launch {
                                    val ok = runTrackAction(navigator, "Could not update profile visibility") {
                                        services.library.setPlaylistPublished(currentPage.uri, nextPublished)
                                        navigator.showStatus(strings.t(if (nextPublished) "hero.added_to_profile" else "hero.removed_from_profile"))
                                        true
                                    }
                                    if (ok != true) publishedOverride = null
                                }
                            }) else null,
                            onInviteCollaborators = if (canManageSpotifyPlaylist) ({
                                scope.launch { createCollaboratorInvite(currentPage.uri, services, navigator, strings) }
                            }) else null,
                            filterQuery = filterQuery,
                            onFilterQueryChange = { filterQuery = it },
                            showFilterInput = rawTracks.isNotEmpty(),
                            filteredCountLabel = if (trimmedFilter.isNotBlank()) {
                                val totalLabel = if (rawTracks.size == 1) strings.t("hero.track_one") else strings.tf("hero.track_many", rawTracks.size)
                                strings.tf("hero.tracks_filtered", displayedTracks.size, totalLabel)
                            } else {
                                null
                            },
                            availableWidth = contentWidth,
                            sortState = if (rawTracks.isNotEmpty()) sortState else null,
                            onSortColumn = if (rawTracks.isNotEmpty()) ({ col -> sortState = sortState.toggle(col) }) else null,
                            showAlbumSort = showAlbumCol,
                            showAddedAtSort = showAddedAtCol,
                            showSourceSort = false,
                        )
                    }

                    if (rawTracks.isNotEmpty()) {
                        item(key = "ctx-controls") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = rowStart, end = rowEnd, top = 4.dp, bottom = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (isArtist) {
                                    DesktopSectionHeader(strings.t("hero.popular"))
                                } else if (isUser) {
                                    DesktopSectionHeader(strings.t("profile.top_tracks"))
                                }
                                if (displayedTracks.isNotEmpty()) {
                                    DesktopTrackTableHeader(
                                        showAlbum = responsiveCols.showAlbum,
                                        showAddedAt = responsiveCols.showAddedAt,
                                        sortState = sortState,
                                        onSortColumn = { col -> sortState = sortState.toggle(col) },
                                    )
                                    HorizontalDivider(color = palette.separator, thickness = 0.5.dp)
                                }
                            }
                        }

                        if (displayedTracks.isNotEmpty()) {
                            val customOrder = trimmedFilter.isNotBlank() ||
                                sortState.column != DesktopTrackSortColumn.INDEX ||
                                !sortState.ascending
                            itemsIndexed(
                                items = displayedTracks,
                                key = { idx, tr -> "ctx-tr:${tr.uri}:$idx" },
                                contentType = { _, _ -> "ctx-track-row" },
                            ) { idx, track ->
                                ContextDetailTrackItem(
                                    index = idx + 1,
                                    track = track,
                                    allTracks = displayedTracks,
                                    contextUri = currentPage.uri,
                                    customOrder = customOrder,
                                    showAlbum = responsiveCols.showAlbum,
                                    showAddedAt = responsiveCols.showAddedAt,
                                    showSource = responsiveCols.showSource,
                                    editablePlaylistUri = if (currentPage.editable) currentPage.uri else null,
                                    trackUid = uidByTrackUri[track.uri],
                                    playbackCurrent = playback.currentTrack,
                                    playbackPlaying = playback.isPlaying,
                                    playbackBuffering = playback.isBuffering,
                                    isLiked = likedOverrides[track.uri] ?: (track.uri in likedBase),
                                    downloadItem = downloadsByKey[track.id] ?: downloadsByKey[track.uri],
                                    audioSources = audioSources,
                                    services = services,
                                    navigator = navigator,
                                    onLikeChanged = { likedOverrides[track.uri] = it },
                                    onRemoved = { refreshNonce += 1 },
                                    horizontalStart = rowStart,
                                    horizontalEnd = rowEnd,
                                )
                            }
                        } else if (trimmedFilter.isNotBlank()) {
                            item(key = "ctx-filter-empty") {
                                DesktopEmptyState(
                                    title = "\"$trimmedFilter\"",
                                    detail = if (rawTracks.size == 1) strings.t("hero.track_one") else strings.tf("hero.track_many", rawTracks.size),
                                    actionLabel = strings.t("common.clear_filter"),
                                    onAction = { filterQuery = "" },
                                )
                            }
                        }
                    } else if (hasNoContent) {
                        item(key = "ctx-empty") {
                            DesktopEmptyState(
                                title = currentPage.title.ifBlank { strings.kindLabel(currentPage.kind) },
                                detail = if (strings.isRussian) {
                                    "\u0417\u0434\u0435\u0441\u044C \u043F\u043E\u043A\u0430 \u043D\u0435\u0442 \u0442\u0440\u0435\u043A\u043E\u0432 \u0438\u043B\u0438 \u0440\u0435\u043B\u0438\u0437\u043E\u0432. \u041F\u043E\u043F\u0440\u043E\u0431\u0443\u0439\u0442\u0435 \u043E\u0431\u043D\u043E\u0432\u0438\u0442\u044C \u0441\u0442\u0440\u0430\u043D\u0438\u0446\u0443 \u043F\u043E\u0437\u0436\u0435."
                                } else {
                                    "There are no tracks or releases here yet. Try refreshing in a moment."
                                },
                                actionLabel = strings.t("common.refresh"),
                                onAction = { refreshNonce += 1 },
                            )
                        }
                    }

                    if (isArtist && currentPage.releases.isNotEmpty()) {
                        item(key = "ctx-releases") {
                            ArtistDiscographySection(currentPage, services, navigator, rowStart, rowEnd)
                        }
                    }
                    if (isArtist && currentPage.relatedArtists.isNotEmpty()) {
                        item(key = "ctx-fans-like") { ContextCarouselBlock(strings.t("hero.fans_also_like"), currentPage.relatedArtists, services, navigator) }
                    }
                    if (isArtist && currentPage.appearsOn.isNotEmpty()) {
                        item(key = "ctx-appears-on") {
                            ArtistAppearsOnSection(currentPage, services, navigator)
                        }
                    }
                    if (isArtist && !currentPage.description.isNullOrBlank()) {
                        item(key = "ctx-about") { ArtistAboutCard(currentPage) }
                    }
                    if (isUser && currentPage.relatedArtists.isNotEmpty()) {
                        item(key = "ctx-user-top-artists") { ContextCarouselBlock(strings.t("profile.top_artists"), currentPage.relatedArtists, services, navigator) }
                    }

                    val showFallbackRelated = currentPage.relatedItems.isNotEmpty() &&
                        (!isArtist || (currentPage.releases.isEmpty() && currentPage.relatedArtists.isEmpty()))
                    if (showFallbackRelated) {
                        item(key = "ctx-related") {
                            val relatedTitle = when {
                                isUser -> strings.t("profile.public_playlists")
                                isArtist -> strings.t("hero.discography")
                                else -> strings.t("hero.related")
                            }
                            ContextCarouselBlock(relatedTitle, currentPage.relatedItems, services, navigator)
                        }
                    }
                }

                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(listState),
                    style = ScrollbarStyle(
                        minimalHeight = 32.dp,
                        thickness = 5.dp,
                        shape = CircleShape,
                        hoverDurationMillis = 180,
                        unhoverColor = Color.White.copy(alpha = 0.22f),
                        hoverColor = Color.White.copy(alpha = 0.50f),
                    ),
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .padding(
                            top = overlayInsets.calculateTopPadding(),
                            bottom = overlayInsets.calculateBottomPadding(),
                            end = 3.dp + endInset,
                        )
                        .graphicsLayer { alpha = scrollbarAlpha },
                )
            }
        }
    }
}
