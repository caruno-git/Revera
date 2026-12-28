/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Extension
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.look.DesktopHomeFeedSkeleton
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.LocalDesktopOverlayInsets
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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
            runTrackAction(navigator, "Failed to add local folder") {
                services.library.addLocalFolder(picked.absolutePath)
                navigator.showStatus("Added folder: ${picked.name}")
            }
        }
    }
    val refreshAction: () -> Unit = {
        scope.launch {
            runTrackAction(navigator, "Refresh failed") {
                if (!isOfflineMode) services.library.refreshHome(force = true)
                if (settings.localMusicDirectories.isNotEmpty()) services.library.scanLocalFolders()
            }
        }
    }
    val selectFacetAction: (String) -> Unit = { chipId ->
        scope.launch {
            runTrackAction(navigator, "Could not switch home filter") {
                services.library.selectHomeFacet(chipId)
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
                Brush.verticalGradient(
                    0f to animatedAmbient.copy(alpha = ambientAlpha),
                    0.56f to animatedAmbient.copy(alpha = ambientAlpha * 0.28f),
                    1f to Color.Transparent,
                ),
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
            verticalArrangement = Arrangement.spacedBy(28.dp),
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
                        val busy = isLoading || localLibrary.scanning
                        HomeRefreshTooltip(strings.t("home.refresh")) {
                            DesktopIconButton(
                                icon = DesktopReveraIcons.Refresh,
                                contentDescription = strings.t("home.refresh"),
                                onClick = refreshAction,
                                tint = if (busy) palette.textMuted.copy(alpha = 0.55f) else null,
                                enabled = !isLoading,
                                size = 36.dp,
                                iconSize = 20.dp,
                            )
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
                item(key = "home-loading") { DesktopHomeFeedSkeleton() }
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
                    DesktopErrorState(
                        title = if (strings.isRussian) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0437\u0430\u0433\u0440\u0443\u0437\u0438\u0442\u044C \u0433\u043B\u0430\u0432\u043D\u0443\u044E" else "Could not load home feed",
                        message = feedError,
                        onRetry = refreshAction,
                        secondaryLabel = if (strings.isRussian) "\u041D\u0430\u0441\u0442\u0440\u043E\u0439\u043A\u0430 \u0430\u043A\u043A\u0430\u0443\u043D\u0442\u0430" else "Account Setup",
                        onSecondary = onOpenWelcome,
                    )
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
                                DesktopMediaCard(
                                    item = item,
                                    services = services,
                                    onClick = { scope.launch { openMediaItem(item, services, navigator) } },
                                    onPlay = { scope.launch { playMediaItem(item, services) } },
                                    modifier = Modifier.width(180.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (isOfflineMode) {
                item(key = "home-offline-strip") {
                    val stripShape = RoundedCornerShape(14.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(stripShape)
                            .background(palette.surface)
                            .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, stripShape) else Modifier)
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DesktopPrimaryButton(
                            label = if (settings.localMusicDirectories.isNotEmpty()) strings.t("local.rescan") else strings.t("local.add_folder"),
                            onClick = { if (settings.localMusicDirectories.isEmpty()) pickAndScanFolder() else refreshAction() },
                            icon = Icons.Rounded.CreateNewFolder,
                        )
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
                        val isCurrent = playback.currentTrack.matchesTrack(track)
                        OfflineQuickTrackRow(
                            item = dlItem,
                            services = services,
                            isCurrent = isCurrent,
                            isPlaying = isCurrent && playback.isPlaying,
                            onPlay = { scope.launch { if (isCurrent) services.playback.togglePlayPause() else services.playback.play(track, completedTracks) } },
                            onReveal = {
                                dlItem.outputPath?.takeIf { it.isNotBlank() }?.let { p ->
                                    scope.launch { withContext(Dispatchers.IO) { services.os.revealInFileManager(File(p)) } }
                                }
                            },
                        )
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
