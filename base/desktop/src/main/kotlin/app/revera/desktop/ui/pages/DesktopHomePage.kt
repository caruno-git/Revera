/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.contracts.DesktopHomeChip
import app.revera.desktop.contracts.DesktopHomeShelf
import app.revera.desktop.contracts.DesktopLocalAlbum
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopHomeFeedSkeleton
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.LocalDesktopOverlayInsets
import app.revera.desktop.ui.look.ReveraNowPlayingBars
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalTime

private val JoinedChipStart = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp, topEnd = 4.dp, bottomEnd = 4.dp)
private val JoinedChipEnd = RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp, topEnd = 8.dp, bottomEnd = 8.dp)
private val HomeTooltipShape = RoundedCornerShape(4.dp)

@Composable
fun DesktopHomePage(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenWelcome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val homeFeed by services.library.homeFeed.collectAsState()
    val fallbackShelves by services.library.homeShelves.collectAsState()
    val fallbackLoading by services.library.homeLoading.collectAsState()
    val fallbackError by services.library.homeError.collectAsState()
    val localLibrary by services.library.localLibrary.collectAsState()
    val downloadItems by services.downloads.items.collectAsState()
    val accountMode by services.auth.accountMode.collectAsState()
    val authState by services.auth.state.collectAsState()
    val playback by rememberTrackPlaybackSlice(services.playback)
    val settings by services.settings.settings.collectAsState()

    val rawShelves = if (homeFeed.shelves.isNotEmpty()) homeFeed.shelves else fallbackShelves
    val isLoading = homeFeed.loading || fallbackLoading
    val feedError = homeFeed.error ?: fallbackError
    val filteredShelves = remember(rawShelves, settings.hidePodcasts, settings.hideAudiobooks, settings.hideDj) {
        filterShelvesByPreferences(rawShelves, settings)
    }
    val shortcutShelf = remember(filteredShelves) { filteredShelves.firstOrNull { it.isShortcutGrid } }
    val carouselShelves = remember(filteredShelves) { filteredShelves.filterNot { it.isShortcutGrid } }
    val completedDownloads = remember(downloadItems) {
        downloadItems.filter { it.state == DesktopDownloadState.COMPLETED && !it.outputPath.isNullOrBlank() }
    }
    val completedTracks = remember(completedDownloads) { completedDownloads.map(::downloadItemToTrack) }

    val currentTrack = playback.currentTrack
    val currentArtwork = rememberDesktopArtwork(currentTrack?.coverUrl, currentTrack?.localPath, services)
    val playingTint = remember(currentTrack?.uri, currentArtwork) { DesktopArtworkLoader.extractAccentColor(currentTrack?.uri, currentArtwork) }
    var hoveredShortcutTint by remember { mutableStateOf<Color?>(null) }
    val animatedAmbient by animateColorAsState(
        targetValue = DesktopArtworkLoader.headerTint(hoveredShortcutTint ?: playingTint ?: palette.accent, darkenAmount = 0.28f),
        animationSpec = if (palette.liteGpuMode) snap() else tween(durationMillis = 800),
        label = "homeAmbientTint",
    )

    LaunchedEffect(hoveredShortcutTint) { navigator.setAmbientTint(hoveredShortcutTint) }
    DisposableEffect(Unit) { onDispose { navigator.setAmbientTint(null) } }
    LaunchedEffect(accountMode) {
        if (accountMode != DesktopAccountMode.NONE && rawShelves.isEmpty()) {
            try {
                services.library.refreshHome(force = false)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Feed errors surface via homeFeed.error.
            }
        }
    }

    val greeting = remember(homeFeed.greeting, strings) { localizeGreeting(homeFeed.greeting, strings) }
    val isOfflineMode = accountMode == DesktopAccountMode.NONE
    val effectiveChips = remember(accountMode, homeFeed.chips, settings.hidePodcasts, settings.hideAudiobooks) {
        resolveHomeChips(accountMode, homeFeed.chips, settings)
    }

    val pickAndScanFolder: () -> Unit = {
        scope.launch {
            val picked = withContext(Dispatchers.IO) { services.os.pickDirectory("Select Music Folder") } ?: return@launch
            try {
                services.library.addLocalFolder(picked.absolutePath)
                navigator.showStatus("Added folder: ${picked.name}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                navigator.showStatus(e.message ?: "Failed to add local folder")
            }
        }
    }
    val refreshAction: () -> Unit = {
        scope.launch {
            try {
                if (!isOfflineMode) services.library.refreshHome(force = true)
                if (settings.localMusicDirectories.isNotEmpty()) services.library.scanLocalFolders()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                navigator.showStatus(e.message ?: "Refresh failed")
            }
        }
    }
    val selectFacetAction: (String) -> Unit = { chipId ->
        scope.launch {
            try {
                services.library.selectHomeFacet(chipId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                navigator.showStatus(e.message ?: "Could not switch home filter")
            }
        }
    }

    val listState = rememberLazyListState()
    val overlayInsets = LocalDesktopOverlayInsets.current
    val layoutDir = LocalLayoutDirection.current
    val startInset = overlayInsets.calculateStartPadding(layoutDir)
    val endInset = overlayInsets.calculateEndPadding(layoutDir)
    val ambientAlpha = when {
        palette.isAmoled -> 0.14f
        palette.isImmersive -> 0.18f
        palette.hasWallpaper -> 0.22f
        else -> 0.24f
    }
    Box(modifier = modifier.fillMaxSize().background(palette.pageFill)) {
        Box(
            modifier = Modifier.fillMaxWidth().height(260.dp).background(
                Brush.verticalGradient(0f to animatedAmbient.copy(alpha = ambientAlpha), 0.56f to animatedAmbient.copy(alpha = ambientAlpha * 0.28f), 1f to Color.Transparent),
            ),
        )

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                start = 26.dp + startInset,
                end = 30.dp + endInset,
                top = 18.dp + overlayInsets.calculateTopPadding(),
                bottom = 32.dp + overlayInsets.calculateBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(26.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = "home-top-bar") {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            text = greeting,
                            color = palette.textPrimary,
                            fontSize = 32.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.6).sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (isLoading || localLibrary.scanning) {
                            CircularProgressIndicator(color = palette.accent, strokeWidth = 2.dp, modifier = Modifier.padding(end = 8.dp).size(18.dp))
                        }
                        HomeRefreshTooltip(strings.t("home.refresh")) {
                            DesktopIconButton(DesktopReveraIcons.Refresh, strings.t("home.refresh"), refreshAction, enabled = !isLoading, size = 36.dp, iconSize = 20.dp)
                        }
                    }
                    if (!isOfflineMode && effectiveChips.isNotEmpty()) {
                        HomeFilterChipsRow(effectiveChips, homeFeed.activeFacet, accountMode == DesktopAccountMode.YTMUSIC, selectFacetAction)
                    }
                }
            }

            val awaitingHomeContent = !isOfflineMode && filteredShelves.isEmpty() && feedError == null &&
                (isLoading || authState is DesktopAuthState.LaunchingBrowser || authState is DesktopAuthState.Connected)
            val needsAccountSignIn = !isOfflineMode && filteredShelves.isEmpty() && feedError == null &&
                (authState is DesktopAuthState.AwaitingLogin || authState is DesktopAuthState.SignedOut || authState is DesktopAuthState.Error)

            if (awaitingHomeContent) {
                item(key = "home-loading") {
                    DesktopHomeFeedSkeleton()
                }
            } else if (needsAccountSignIn) {
                item(key = "home-signin") {
                    DesktopEmptyState(
                        title = strings.t("library.signin_title"),
                        detail = strings.t("welcome.session_expired"),
                        actionLabel = strings.t("library.connect_account"),
                        onAction = onOpenWelcome,
                        secondaryActionLabel = strings.t("library.open_local_files"),
                        onSecondaryAction = { navigator.navigate(DesktopRoute.LocalFiles) },
                        icon = Icons.Rounded.AccountCircle,
                    )
                }
            } else if (!isOfflineMode && feedError != null && filteredShelves.isEmpty()) {
                item(key = "home-error") {
                    DesktopErrorState("Could not load home feed", feedError, onRetry = refreshAction, secondaryLabel = "Account Setup", onSecondary = onOpenWelcome)
                }
            }

            if (shortcutShelf != null && shortcutShelf.items.isNotEmpty()) {
                item(key = "home-shortcut-grid") {
                    HomeShortcutGridSection(shortcutShelf.items.take(8), services, navigator) { tint ->
                        if (tint != null) hoveredShortcutTint = tint
                    }
                }
            }

            if (carouselShelves.isNotEmpty()) {
                items(items = carouselShelves, key = { "shelf:${it.id}:${it.title}" }) { shelf ->
                    if (shelf.items.isNotEmpty()) {
                        val shelfTitle = if (shelf.title.equals("Quick Picks", ignoreCase = true)) strings.t("home.quick_picks") else shelf.title
                        DesktopHorizontalShelf(title = shelfTitle) {
                            items(items = shelf.items, key = { "${shelf.id}:${it.uri}" }) { item ->
                                DesktopMediaCard(item, services, onClick = { scope.launch { openMediaItem(item, services, navigator) } }, onPlay = { scope.launch { playMediaItem(item, services) } }, modifier = Modifier.width(180.dp))
                            }
                        }
                    }
                }
            }

            if (isOfflineMode) {
                item(key = "home-offline-strip") {
                    val stripShape = RoundedCornerShape(6.dp)
                    Row(
                        modifier = Modifier.fillMaxWidth().clip(stripShape).background(palette.surface).padding(horizontal = 18.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DesktopPrimaryButton(if (settings.localMusicDirectories.isNotEmpty()) strings.t("local.rescan") else strings.t("local.add_folder"), onClick = { if (settings.localMusicDirectories.isEmpty()) pickAndScanFolder() else refreshAction() }, icon = Icons.Rounded.CreateNewFolder)
                        DesktopSecondaryButton(strings.t("nav.extensions"), icon = Icons.Rounded.Extension, onClick = { navigator.navigate(DesktopRoute.Extensions) })
                        DesktopSecondaryButton(strings.t("library.connect_account"), icon = Icons.Rounded.AccountCircle, onClick = onOpenWelcome)
                    }
                }

                if (localLibrary.albums.isNotEmpty() && carouselShelves.none { it.title.equals("Local Albums", ignoreCase = true) }) {
                    item(key = "home-local-albums") {
                        LocalAlbumsCarousel(localLibrary.albums.take(18), localLibrary.albums.size, services, { navigator.navigate(DesktopRoute.LocalFiles) }) { album ->
                            val tracks = album.tracks.map { it.toAudioTrack() }
                            if (tracks.isNotEmpty()) scope.launch { services.playback.play(tracks.first(), tracks) }
                        }
                    }
                }

                if (completedDownloads.isNotEmpty()) {
                    item(key = "home-downloads-hdr") {
                        DesktopSectionHeader(
                            title = strings.t("nav.offline_library"),
                            subtitle = if (completedDownloads.size == 1) strings.t("nav.offline_track_one") else strings.tf("nav.offline_track_many", completedDownloads.size),
                            trailing = { DesktopSecondaryButton(strings.t("nav.downloads"), onClick = { navigator.navigate(DesktopRoute.Downloads) }) },
                        )
                    }
                    itemsIndexed(items = completedDownloads.take(8), key = { idx, item -> "dl-quick:${item.trackId}:$idx" }) { idx, dlItem ->
                        val track = completedTracks[idx]
                        val isCurrent = playback.currentTrack?.let { it.id == track.id || it.uri == track.uri } == true
                        OfflineQuickTrackRow(dlItem, services, isCurrent, isCurrent && playback.isPlaying, { scope.launch { if (isCurrent) services.playback.togglePlayPause() else services.playback.play(track, completedTracks) } }) {
                            dlItem.outputPath?.takeIf { it.isNotBlank() }?.let { p -> scope.launch { withContext(Dispatchers.IO) { services.os.revealInFileManager(File(p)) } } }
                        }
                    }
                }

                if (localLibrary.albums.isEmpty() && completedDownloads.isEmpty() && !localLibrary.scanning) {
                    item(key = "home-offline-empty") {
                        DesktopEmptyState(
                            title = strings.t("local.empty"),
                            detail = strings.t("library.signin_detail"),
                            actionLabel = strings.t("local.add_folder"),
                            onAction = pickAndScanFolder,
                            secondaryActionLabel = strings.t("library.connect_account"),
                            onSecondaryAction = onOpenWelcome,
                            icon = Icons.Rounded.CreateNewFolder,
                        )
                    }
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

@Composable
private fun HomeFilterChipsRow(
    chips: List<DesktopHomeChip>,
    activeFacet: String,
    isYtm: Boolean,
    onSelectFacet: (String) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val scrollState = rememberScrollState()
    val activeParent = remember(chips, activeFacet) {
        if (activeFacet.isBlank()) null
        else chips.firstOrNull { chip -> chip.id == activeFacet || chip.subChips.any { it.id == activeFacet } }
    }

    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(scrollState), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (isYtm || activeParent == null || activeParent.subChips.isEmpty()) {
            DesktopFilterPill("All", selected = activeFacet.isBlank(), onClick = { onSelectFacet("") })
            chips.forEach { chip ->
                DesktopFilterPill(chip.label, selected = activeFacet == chip.id, onClick = { onSelectFacet(if (activeFacet == chip.id) "" else chip.id) })
            }
        } else {
            val resetMod = Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.10f))
            Box(
                modifier = Modifier.size(34.dp).reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode) { onSelectFacet("") }.then(resetMod).pointerHoverIcon(PointerIcon.Hand),
                contentAlignment = Alignment.Center,
            ) {
                Icon(DesktopReveraIcons.Close, "Reset filter", tint = palette.textPrimary, modifier = Modifier.size(16.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                DesktopFilterPill(activeParent.label, selected = activeFacet == activeParent.id, shape = JoinedChipStart, onClick = { onSelectFacet(activeParent.id) })
                activeParent.subChips.forEachIndexed { idx, sub ->
                    val isLast = idx == activeParent.subChips.lastIndex
                    val shown = remember(sub.id) { MutableTransitionState(false).apply { targetState = true } }
                    AnimatedVisibility(visibleState = shown, enter = expandHorizontally(expandFrom = Alignment.Start) + fadeIn()) {
                        DesktopFilterPill(
                            label = sub.label,
                            selected = activeFacet == sub.id,
                            shape = if (isLast) JoinedChipEnd else RoundedCornerShape(4.dp),
                            onClick = { onSelectFacet(if (activeFacet == sub.id) activeParent.id else sub.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeShortcutGridSection(
    items: List<DesktopMediaItem>,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onHoverTint: (Color?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val cols = if (maxWidth >= 860.dp) 4 else 2
        val rows = remember(items, cols) { items.chunked(cols) }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            rows.forEach { rowItems ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    rowItems.forEach { item ->
                        DesktopShortcutTile(
                            item = item,
                            services = services,
                            onClick = { scope.launch { openMediaItem(item, services, navigator) } },
                            onPlay = { scope.launch { playMediaItem(item, services) } },
                            onHoverTint = onHoverTint,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(cols - rowItems.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun LocalAlbumsCarousel(
    albums: List<DesktopLocalAlbum>,
    totalCount: Int,
    services: DesktopAppServices,
    onOpenLocalFiles: () -> Unit,
    onPlayAlbum: (DesktopLocalAlbum) -> Unit,
) {
    val strings = LocalReveraStrings.current
    DesktopHorizontalShelf(
        title = strings.t("nav.local_files"),
        subtitle = "$totalCount",
        trailing = { DesktopSecondaryButton(strings.t("library.open_local_files"), onClick = onOpenLocalFiles) },
    ) {
        items(items = albums, key = { "local-album:${it.id}" }) { album ->
            val mediaItem = DesktopMediaItem("local:album:${album.id}", MediaKind.ALBUM, album.name, album.artist.ifBlank { strings.tf("hero.track_many", album.tracks.size) }, source = DesktopTrackSource.LOCAL_FILE)
            DesktopMediaCard(mediaItem, services, onClick = onOpenLocalFiles, onPlay = { onPlayAlbum(album) }, modifier = Modifier.width(180.dp), localCoverPath = album.coverTrackPath)
        }
    }
}

@Composable
private fun OfflineQuickTrackRow(
    item: DesktopDownloadItem,
    services: DesktopAppServices,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onReveal: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp))
            .background(when { hovered -> palette.surfaceHover; isCurrent -> palette.accent.copy(alpha = 0.12f); else -> Color.Transparent })
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onPlay)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DesktopArtworkBox(item.coverUrl, item.outputPath, services, item.title, Modifier.size(42.dp), RoundedCornerShape(4.dp), MediaKind.TRACK)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(item.title, color = if (isCurrent) palette.accent else palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.artist.ifBlank { item.album }, color = palette.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val quality = item.qualityLabel?.takeIf { it.isNotBlank() } ?: item.sourceName
        if (!quality.isNullOrBlank()) {
            Spacer(Modifier.width(10.dp))
            DesktopStatusTag(quality, palette.textSecondary)
        }
        if (item.durationMs > 0L) {
            Spacer(Modifier.width(12.dp))
            Text(formatDurationMs(item.durationMs), color = palette.textSecondary, fontSize = 12.sp)
        }
        Spacer(Modifier.width(10.dp))
        if (isCurrent) {
            ReveraNowPlayingBars(playing = isPlaying, color = palette.accent, modifier = Modifier.size(16.dp))
        } else {
            Icon(DesktopReveraIcons.Play, strings.t("hero.play"), tint = palette.textSecondary, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(4.dp))
        DesktopIconButton(Icons.Rounded.FolderOpen, strings.t("row.reveal_file"), onReveal, size = 28.dp, iconSize = 16.dp)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeRefreshTooltip(text: String, content: @Composable () -> Unit) {
    val palette = LocalReveraPalette.current
    TooltipArea(
        tooltip = {
            Box(Modifier.shadow(4.dp, HomeTooltipShape).clip(HomeTooltipShape).background(palette.surfaceRaised).border(1.dp, palette.border, HomeTooltipShape).padding(horizontal = 8.dp, vertical = 5.dp)) {
                Text(text, color = palette.textPrimary, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
        },
        delayMillis = 400,
        tooltipPlacement = TooltipPlacement.ComponentRect(anchor = Alignment.BottomCenter, alignment = Alignment.BottomCenter, offset = DpOffset(0.dp, 6.dp)),
        content = content,
    )
}

private fun resolveHomeChips(accountMode: DesktopAccountMode, feedChips: List<DesktopHomeChip>, settings: DesktopSettings): List<DesktopHomeChip> {
    val base = if (feedChips.isNotEmpty()) {
        feedChips
    } else if (accountMode == DesktopAccountMode.SPOTIFY) {
        listOf(
            DesktopHomeChip("music-chip", "Music", listOf(DesktopHomeChip("music-following-chip", "Following"))),
            DesktopHomeChip("podcasts-chip", "Podcasts"),
            DesktopHomeChip("audiobooks-chip", "Audiobooks"),
        )
    } else {
        emptyList()
    }
    return base.filterNot { chip ->
        (settings.hidePodcasts && chip.id.contains("podcast", ignoreCase = true)) ||
            (settings.hideAudiobooks && chip.id.contains("audiobook", ignoreCase = true))
    }
}

private fun filterShelvesByPreferences(shelves: List<DesktopHomeShelf>, settings: DesktopSettings): List<DesktopHomeShelf> {
    if (!settings.hidePodcasts && !settings.hideAudiobooks && !settings.hideDj) return shelves
    return shelves.mapNotNull { shelf ->
        val kept = shelf.items.filterNot { item ->
            (settings.hidePodcasts && (item.kind == MediaKind.SHOW || item.kind == MediaKind.EPISODE)) ||
                (settings.hideAudiobooks && (item.kind == MediaKind.AUDIOBOOK || item.kind == MediaKind.CHAPTER)) ||
                (settings.hideDj && (item.uri.contains(":dj", ignoreCase = true) || item.title.equals("DJ", ignoreCase = true)))
        }
        if (kept.isEmpty()) null else shelf.copy(items = kept)
    }
}

private fun localizeGreeting(raw: String, strings: ReveraStrings): String {
    val trimmed = raw.trim()
    return when {
        trimmed.isBlank() -> timeOfDayGreeting(strings)
        trimmed.equals("Good morning", ignoreCase = true) -> strings.t("home.good_morning")
        trimmed.equals("Good afternoon", ignoreCase = true) -> strings.t("home.good_afternoon")
        trimmed.equals("Good evening", ignoreCase = true) -> strings.t("home.good_evening")
        else -> trimmed
    }
}

private fun timeOfDayGreeting(strings: ReveraStrings): String = when (LocalTime.now().hour) {
    in 5..11 -> strings.t("home.good_morning")
    in 12..17 -> strings.t("home.good_afternoon")
    else -> strings.t("home.good_evening")
}
