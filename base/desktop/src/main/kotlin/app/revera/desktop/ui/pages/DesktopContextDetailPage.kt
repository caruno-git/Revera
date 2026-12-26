/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.myspoti.api.PlaylistAccess
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.runtime.buildDesktopShareUrl
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopContextDetailSkeleton
import app.revera.desktop.ui.look.LocalDesktopOverlayInsets
import app.revera.desktop.ui.shell.copyTextToDesktopClipboard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Immutable
private data class ContextPlaybackSlice(
    val currentTrack: DesktopAudioTrack?,
    val isPlaying: Boolean,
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
            .map { ContextPlaybackSlice(it.currentTrack, it.isPlaying, it.shuffle) }
            .distinctUntilChanged()
    }
    val playback by playbackFlow.collectAsState(
        initial = services.playback.playback.value.let { ContextPlaybackSlice(it.currentTrack, it.isPlaying, it.shuffle) },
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
        } catch (e: Exception) {
            loadError = e.message ?: "Failed to load ${strings.kindLabel(route.kind).lowercase(strings.locale)}."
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
            downloadItems.forEach { put(it.trackId, it); put(it.uri, it) }
        }
    }
    val audioSources = remember(extensions) {
        services.extensions.audioSourceIds().map { id -> id to (extensions.firstOrNull { it.id == id }?.name ?: id) }
    }

    val rawTracks = currentPage?.tracks.orEmpty()
    val uidByTrackUri = remember(currentPage?.tracks, currentPage?.trackUids) {
        val tracksList = currentPage?.tracks.orEmpty()
        val uidsList = currentPage?.trackUids.orEmpty()
        buildMap<String, String> {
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
    val showSourceCol = remember(displayedTracks) {
        hasMeaningfulQualityColumn(displayedTracks)
    }
    val isPlayingThisContext = remember(playback.currentTrack, playback.isPlaying, rawTracks) {
        val cur = playback.currentTrack ?: return@remember false
        playback.isPlaying && rawTracks.any { it.uri == cur.uri || (it.id.isNotBlank() && it.id == cur.id) }
    }
    val listState = rememberLazyListState()
    val overlayInsets = LocalDesktopOverlayInsets.current
    val layoutDir = LocalLayoutDirection.current
    val startInset = overlayInsets.calculateStartPadding(layoutDir)
    val endInset = overlayInsets.calculateEndPadding(layoutDir)

    Box(modifier = modifier.fillMaxSize().background(palette.pageFill)) {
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
                        val effectivePublic = publicOverride ?: currentPage.playlistAccess?.let { it != PlaylistAccess.PRIVATE }
                        val effectivePublished = publishedOverride ?: currentPage.playlistPublished
                        val shareable = buildDesktopShareUrl(currentPage.uri) != null
                        DesktopContextHero(
                            topInset = overlayInsets.calculateTopPadding(),
                            page = currentPage,
                            services = services,
                            isPlayingContext = isPlayingThisContext,
                            shuffleActive = playback.shuffle,
                            savedState = savedOverride ?: currentPage.saved,
                            isPinned = isPinned,
                            refreshing = loading,
                            descriptionExpanded = descriptionExpanded,
                            onToggleDescription = { descriptionExpanded = !descriptionExpanded },
                            onPlay = {
                                scope.launch {
                                    if (isPlayingThisContext) {
                                        services.playback.togglePlayPause()
                                    } else if (currentPage.uri.startsWith("spotify:") && !isUser && displayedTracks.isNotEmpty()) {
                                        val customOrder = trimmedFilter.isNotBlank() || sortState.column != DesktopTrackSortColumn.INDEX || !sortState.ascending
                                        val uris = displayedTracks.map { it.uri }
                                        services.playback.playContext(currentPage.uri, if (playback.shuffle) null else uris.first(), if (customOrder) uris else null)
                                    } else if (displayedTracks.isNotEmpty()) {
                                        val queue = if (playback.shuffle) displayedTracks.shuffled() else displayedTracks
                                        services.playback.play(queue.first(), queue)
                                    } else if (!isUser) {
                                        services.playback.playContext(currentPage.uri)
                                    }
                                }
                            },
                            onToggleShuffle = { scope.launch { services.playback.setShuffle(!playback.shuffle) } },
                            onToggleFollow = {
                                scope.launch {
                                    runTrackAction(navigator, "Could not update library state") {
                                        val nowSaved = services.library.toggleFollowContext(currentPage.uri, currentPage.kind)
                                        savedOverride = nowSaved
                                        navigator.showStatus(if (nowSaved) "Saved ${currentPage.title}" else "Removed ${currentPage.title}")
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
                                        } catch (e: Exception) {
                                            services.logger.warn("ContextDetail", "Download enqueue skipped for ${track.uri}: ${e.message}")
                                        }
                                    }
                                    navigator.showStatus("Queued $queued track(s) for download")
                                }
                            },
                            onStartRadio = {
                                scope.launch {
                                    val radio = runTrackAction(navigator, "Could not start radio") { services.library.startRadioFrom(currentPage.uri) }
                                    if (radio != null && radio.uri.isNotBlank()) navigator.navigate(DesktopRoute.ContextDetail(radio.uri, radio.kind, radio.title))
                                    else if (radio != null && radio.tracks.isNotEmpty()) services.playback.play(radio.tracks.first(), radio.tracks)
                                    else navigator.showStatus("Radio is unavailable for this item")
                                }
                            },
                            onTogglePin = { scope.launch { runTrackAction(navigator, "Failed to update pin") { services.library.togglePinPlaylist(currentPage.uri) } } },
                            onRenamePlaylist = { nextName ->
                                scope.launch {
                                    runTrackAction(navigator, "Could not rename playlist") {
                                        services.library.renamePlaylist(currentPage.uri, nextName); refreshNonce += 1
                                    }
                                }
                            },
                            onUpdatePlaylistDetails = { nextName, nextDesc, coverEdit ->
                                scope.launch {
                                    runTrackAction(navigator, "Could not update playlist details") {
                                        if (nextName != currentPage.title || nextDesc != currentPage.description.orEmpty()) {
                                            services.library.updatePlaylistDetails(currentPage.uri, nextName, nextDesc)
                                        }
                                        when (coverEdit) {
                                            is PlaylistCoverEdit.Replace -> {
                                                coverReplacedFromUrl = currentPage.imageUrl
                                                localCoverOverride = coverEdit.preview
                                                services.library.setPlaylistCover(currentPage.uri, coverEdit.jpeg)
                                            }
                                            PlaylistCoverEdit.Remove -> {
                                                coverReplacedFromUrl = null
                                                localCoverOverride = null
                                                services.library.setPlaylistCover(currentPage.uri, null)
                                            }
                                            PlaylistCoverEdit.Keep -> Unit
                                        }
                                        refreshNonce += 1
                                    }
                                }
                            },
                            localCoverOverride = localCoverOverride,
                            onSetPlaylistCover = if (isSpotifyPlaylist && currentPage.editable) ({ jpeg, preview ->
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
                                    runTrackAction(navigator, "Could not delete playlist") { services.library.deletePlaylist(currentPage.uri); navigator.back() }
                                }
                            },
                            onRefresh = { refreshNonce += 1 },
                            onOpenArtist = { uri, name ->
                                if (!uri.isNullOrBlank()) {
                                    val kind = if (uri.startsWith("spotify:user:")) MediaKind.USER else MediaKind.ARTIST
                                    navigator.navigate(DesktopRoute.ContextDetail(uri, kind, name))
                                } else if (name.isNotBlank()) {
                                    navigator.navigate(DesktopRoute.Search(initialQuery = name))
                                }
                            },
                            isPlaylistPublic = effectivePublic,
                            isPlaylistPublished = effectivePublished,
                            onShare = if (shareable) ({ shareDesktopUri(currentPage.uri, navigator, strings) }) else null,
                            onTogglePublic = if (isSpotifyPlaylist && currentPage.editable) ({ nextPublic ->
                                publicOverride = nextPublic
                                if (!nextPublic) publishedOverride = false
                                scope.launch {
                                    val ok = runTrackAction(navigator, "Could not update playlist privacy") {
                                        services.library.setPlaylistPublic(currentPage.uri, nextPublic)
                                        navigator.showStatus(strings.t(if (nextPublic) "hero.now_public" else "hero.now_private"))
                                        true
                                    }
                                    if (ok != true) { publicOverride = null; publishedOverride = null }
                                }
                            }) else null,
                            onTogglePublished = if (isSpotifyPlaylist && currentPage.editable) ({ nextPublished ->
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
                            onInviteCollaborators = if (isSpotifyPlaylist && currentPage.editable) ({
                                scope.launch {
                                    runTrackAction(navigator, "Could not create collaborator invite") {
                                        val inviteUrl = services.library.createPlaylistInviteLink(currentPage.uri)
                                        if (!inviteUrl.isNullOrBlank()) {
                                            copyTextToDesktopClipboard(inviteUrl)
                                            navigator.showStatus(strings.t("hero.invite_copied"))
                                        }
                                    }
                                }
                            }) else null,
                        )
                    }

                    if (rawTracks.isNotEmpty()) {
                        item(key = "ctx-controls") {
                            val totalLabel = if (rawTracks.size == 1) strings.t("hero.track_one") else strings.tf("hero.track_many", rawTracks.size)
                            val trackCountLabel = if (trimmedFilter.isNotBlank()) strings.tf("hero.tracks_filtered", displayedTracks.size, totalLabel) else totalLabel
                            Column(modifier = Modifier.padding(start = 26.dp, end = 32.dp, top = 4.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (isArtist) {
                                    DesktopSectionHeader(strings.t("hero.popular"))
                                } else if (isUser) {
                                    DesktopSectionHeader(strings.t("profile.top_tracks"))
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    DesktopSearchInput(
                                        value = filterQuery,
                                        onValueChange = { filterQuery = it },
                                        placeholder = strings.t("hero.find_in_list"),
                                        modifier = Modifier.width(260.dp),
                                    )
                                    Text(
                                        text = trackCountLabel,
                                        color = palette.textSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                    )
                                }
                                if (displayedTracks.isNotEmpty()) {
                                    DesktopTrackTableHeader(
                                        showAlbum = showAlbumCol,
                                        showAddedAt = showAddedAtCol,
                                        showSource = showSourceCol,
                                        sortState = sortState,
                                        onSortColumn = { col -> sortState = sortState.toggle(col) },
                                    )
                                    HorizontalDivider(color = palette.separator)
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
                                    showAlbum = showAlbumCol,
                                    showAddedAt = showAddedAtCol,
                                    showSource = showSourceCol,
                                    editablePlaylistUri = if (currentPage.editable) currentPage.uri else null,
                                    trackUid = uidByTrackUri[track.uri],
                                    playbackCurrent = playback.currentTrack,
                                    playbackPlaying = playback.isPlaying,
                                    isLiked = likedOverrides[track.uri] ?: (track.uri in likedBase),
                                    downloadItem = downloadsByKey[track.id] ?: downloadsByKey[track.uri],
                                    audioSources = audioSources,
                                    services = services,
                                    navigator = navigator,
                                    onLikeChanged = { likedOverrides[track.uri] = it },
                                    onRemoved = { refreshNonce += 1 },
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
                                title = strings.kindLabel(currentPage.kind),
                                detail = currentPage.title.ifBlank { strings.t("hero.untitled") },
                                actionLabel = strings.t("common.refresh"),
                                onAction = { refreshNonce += 1 },
                            )
                        }
                    }

                    if (isArtist && currentPage.releases.isNotEmpty()) {
                        item(key = "ctx-releases") {
                            ContextCarouselBlock(strings.t("hero.discography"), currentPage.releases, services, navigator)
                        }
                    }
                    if (isArtist && currentPage.relatedArtists.isNotEmpty()) {
                        item(key = "ctx-fans-like") {
                            ContextCarouselBlock(strings.t("hero.fans_also_like"), currentPage.relatedArtists, services, navigator)
                        }
                    }
                    if (isArtist && currentPage.appearsOn.isNotEmpty()) {
                        item(key = "ctx-appears-on") {
                            ContextCarouselBlock(strings.t("hero.appears_on"), currentPage.appearsOn, services, navigator)
                        }
                    }
                    if (isArtist && !currentPage.description.isNullOrBlank()) {
                        item(key = "ctx-about") {
                            ArtistAboutCard(currentPage)
                        }
                    }

                    if (isUser && currentPage.relatedArtists.isNotEmpty()) {
                        item(key = "ctx-user-top-artists") {
                            ContextCarouselBlock(strings.t("profile.top_artists"), currentPage.relatedArtists, services, navigator)
                        }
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
                            ContextCarouselBlock(
                                title = relatedTitle,
                                items = currentPage.relatedItems,
                                services = services,
                                navigator = navigator,
                            )
                        }
                    }
                }

                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(listState),
                    style = desktopScrollbarStyle(palette),
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .padding(
                            top = overlayInsets.calculateTopPadding(),
                            bottom = overlayInsets.calculateBottomPadding(),
                            end = 3.dp + endInset,
                        ),
                )
            }
        }
    }
}

@Composable
private fun ContextDetailTrackItem(
    index: Int,
    track: DesktopAudioTrack,
    allTracks: List<DesktopAudioTrack>,
    contextUri: String,
    customOrder: Boolean,
    showAlbum: Boolean,
    showAddedAt: Boolean,
    showSource: Boolean,
    editablePlaylistUri: String?,
    trackUid: String?,
    playbackCurrent: DesktopAudioTrack?,
    playbackPlaying: Boolean,
    isLiked: Boolean,
    downloadItem: DesktopDownloadItem?,
    audioSources: List<Pair<String, String>>,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onLikeChanged: (Boolean) -> Unit,
    onRemoved: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val isCurrent = playbackCurrent?.let { it.uri == track.uri || (it.id.isNotBlank() && it.id == track.id) } == true
    val removeAction: (() -> Unit)? = if (editablePlaylistUri != null && trackUid != null) {
        {
            scope.launch {
                runTrackAction(navigator, "Could not remove track from playlist") {
                    services.library.removeTrackFromPlaylist(editablePlaylistUri, trackUid)
                    navigator.showStatus("Removed \"${track.title}\" from playlist")
                    onRemoved()
                }
            }
        }
    } else {
        null
    }
    Box(modifier = Modifier.padding(start = 26.dp, end = 32.dp)) {
        DesktopTrackRow(
            index = index,
            track = track,
            services = services,
            navigator = navigator,
            isCurrentTrack = isCurrent,
            isPlaying = isCurrent && playbackPlaying,
            isLiked = isLiked,
            downloadItem = downloadItem,
            audioSources = audioSources,
            showAlbum = showAlbum,
            showAddedAt = showAddedAt,
            showSource = showSource,
            onPlay = {
                scope.launch {
                    if (isCurrent) {
                        services.playback.togglePlayPause()
                    } else if (contextUri.startsWith("spotify:") && !contextUri.startsWith("spotify:user:")) {
                        services.playback.playContext(contextUri, track.uri, if (customOrder) allTracks.map { it.uri } else null)
                    } else {
                        services.playback.play(track, allTracks)
                    }
                }
            },
            onToggleLike = { scope.launch { runTrackAction(navigator, "Failed to update like") { services.library.toggleLike(track) }?.let(onLikeChanged) } },
            onRemoveFromPlaylist = removeAction,
        )
    }
}
