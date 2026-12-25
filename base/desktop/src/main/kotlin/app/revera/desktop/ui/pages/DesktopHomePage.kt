/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.contracts.DesktopHomeShelf
import app.revera.desktop.contracts.DesktopLocalAlbum
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.formatDurationMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalTime

@Composable
fun DesktopHomePage(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenWelcome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()

    val shelves by services.library.homeShelves.collectAsState()
    val homeLoading by services.library.homeLoading.collectAsState()
    val homeError by services.library.homeError.collectAsState()
    val localLibrary by services.library.localLibrary.collectAsState()
    val downloadItems by services.downloads.items.collectAsState()
    val accountMode by services.auth.accountMode.collectAsState()
    val authState by services.auth.state.collectAsState()
    val playback by services.playback.playback.collectAsState()
    val settings by services.settings.settings.collectAsState()

    val completedDownloads = remember(downloadItems) {
        downloadItems.filter { it.state == DesktopDownloadState.COMPLETED && !it.outputPath.isNullOrBlank() }
    }
    val completedTracks = remember(completedDownloads) {
        completedDownloads.map(::downloadItemToTrack)
    }

    LaunchedEffect(accountMode) {
        if (accountMode != DesktopAccountMode.NONE && shelves.isEmpty()) {
            try {
                services.library.refreshHome(force = false)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Error surface is published via services.library.homeError.
            }
        }
    }

    val greeting = remember { timeOfDayGreeting() }
    val accountLabel = when (val state = authState) {
        is DesktopAuthState.Connected -> "${accountModeLabel(state.mode)}: ${state.accountName}"
        else -> accountModeLabel(accountMode)
    }

    val pickAndScanFolder: () -> Unit = {
        scope.launch {
            val picked = withContext(Dispatchers.IO) {
                services.os.pickDirectory("Select Music Folder")
            }
            if (picked != null) {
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
    }

    val listState = rememberLazyListState()
    val showOfflineSections = accountMode == DesktopAccountMode.NONE || shelves.isEmpty()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(palette.page),
    ) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = 24.dp, end = 30.dp, top = 22.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = "home-header") {
                HomeHeaderBar(
                    greeting = greeting,
                    providerLabel = accountLabel,
                    refreshing = homeLoading || localLibrary.scanning,
                    onRefresh = {
                        scope.launch {
                            try {
                                if (accountMode != DesktopAccountMode.NONE) {
                                    services.library.refreshHome(force = true)
                                }
                                if (settings.localMusicDirectories.isNotEmpty()) {
                                    services.library.scanLocalFolders()
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                navigator.showStatus(e.message ?: "Refresh failed")
                            }
                        }
                    },
                )
            }

            if (accountMode != DesktopAccountMode.NONE && homeLoading && shelves.isEmpty()) {
                item(key = "home-loading") {
                    DesktopLoadingState(
                        label = "Loading your home feed...",
                        detail = "Fetching shelves from ${accountModeLabel(accountMode)}",
                    )
                }
            } else if (accountMode != DesktopAccountMode.NONE && homeError != null && shelves.isEmpty()) {
                item(key = "home-error") {
                    DesktopErrorState(
                        title = "Could not load home feed",
                        message = homeError.orEmpty(),
                        onRetry = {
                            scope.launch {
                                try {
                                    services.library.refreshHome(force = true)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    navigator.showStatus(e.message ?: "Retry failed")
                                }
                            }
                        },
                        secondaryLabel = "Account Setup",
                        onSecondary = onOpenWelcome,
                    )
                }
            }

            if (shelves.isNotEmpty()) {
                items(items = shelves, key = { "shelf:${it.id}:${it.title}" }) { shelf ->
                    HomeMediaShelfSection(
                        shelf = shelf,
                        services = services,
                        navigator = navigator,
                    )
                }
            }

            if (showOfflineSections) {
                item(key = "home-quick-actions") {
                    OfflineActionsBar(
                        hasLocalFolders = settings.localMusicDirectories.isNotEmpty(),
                        isSignedOut = accountMode == DesktopAccountMode.NONE,
                        onAddOrScanFolder = {
                            if (settings.localMusicDirectories.isEmpty()) {
                                pickAndScanFolder()
                            } else {
                                scope.launch {
                                    try {
                                        services.library.scanLocalFolders()
                                        navigator.showStatus("Rescanned local music folders")
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        navigator.showStatus(e.message ?: "Local scan failed")
                                    }
                                }
                            }
                        },
                        onOpenExtensions = { navigator.navigate(DesktopRoute.Extensions) },
                        onConnectAccount = onOpenWelcome,
                    )
                }

                if (localLibrary.albums.isNotEmpty() &&
                    shelves.none { it.title.equals("Local Albums", ignoreCase = true) }
                ) {
                    item(key = "home-local-albums") {
                        LocalAlbumsShelf(
                            albums = localLibrary.albums.take(18),
                            totalCount = localLibrary.albums.size,
                            services = services,
                            onOpenLocalFiles = { navigator.navigate(DesktopRoute.LocalFiles) },
                            onPlayAlbum = { album ->
                                val albumTracks = album.tracks.map { it.toAudioTrack() }
                                if (albumTracks.isNotEmpty()) {
                                    scope.launch {
                                        services.playback.play(albumTracks.first(), albumTracks)
                                    }
                                }
                            },
                        )
                    }
                }

                if (completedDownloads.isNotEmpty()) {
                    item(key = "home-downloads-header") {
                        DesktopSectionHeader(
                            title = "Downloaded Offline Tracks",
                            subtitle = "${completedDownloads.size} ready without network",
                            trailing = {
                                DesktopSecondaryButton(
                                    label = "Open Downloads",
                                    onClick = { navigator.navigate(DesktopRoute.Downloads) },
                                )
                            },
                        )
                    }
                    itemsIndexed(
                        items = completedDownloads.take(8),
                        key = { idx, item -> "dl-quick:${item.trackId}:$idx" },
                    ) { idx, dlItem ->
                        val track = completedTracks[idx]
                        val isCurrent = playback.currentTrack?.let {
                            it.id == track.id || it.uri == track.uri
                        } == true
                        OfflineQuickTrackRow(
                            item = dlItem,
                            services = services,
                            isCurrent = isCurrent,
                            isPlaying = isCurrent && playback.isPlaying,
                            onPlay = {
                                scope.launch {
                                    if (isCurrent) {
                                        services.playback.togglePlayPause()
                                    } else {
                                        services.playback.play(track, completedTracks)
                                    }
                                }
                            },
                            onReveal = {
                                val path = dlItem.outputPath
                                if (!path.isNullOrBlank()) {
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            services.os.revealInFileManager(File(path))
                                        }
                                    }
                                }
                            },
                        )
                    }
                }

                if (
                    accountMode == DesktopAccountMode.NONE &&
                    localLibrary.albums.isEmpty() &&
                    completedDownloads.isEmpty() &&
                    !localLibrary.scanning
                ) {
                    item(key = "home-no-account-empty") {
                        DesktopEmptyState(
                            title = "No local or offline music indexed yet",
                            detail = "You are in No-Account Mode. Add a local music folder to build your library, install extension sources, or connect Spotify or YouTube Music.",
                            actionLabel = "Add Local Folder",
                            onAction = pickAndScanFolder,
                            secondaryActionLabel = "Connect Account",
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
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 3.dp),
        )
    }
}

@Composable
private fun HomeHeaderBar(
    greeting: String,
    providerLabel: String,
    refreshing: Boolean,
    onRefresh: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = greeting,
                color = palette.textPrimary,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = providerLabel,
                color = palette.textSecondary,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        DesktopSecondaryButton(
            label = if (refreshing) "Refreshing..." else "Refresh",
            icon = Icons.Rounded.Refresh,
            enabled = !refreshing,
            onClick = onRefresh,
        )
    }
}

@Composable
private fun HomeMediaShelfSection(
    shelf: DesktopHomeShelf,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
) {
    val scope = rememberCoroutineScope()
    if (shelf.items.isEmpty()) return

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DesktopSectionHeader(title = shelf.title)
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(
                items = shelf.items,
                key = { "${shelf.id}:${it.uri}" },
            ) { item ->
                DesktopMediaCard(
                    item = item,
                    services = services,
                    onClick = { scope.launch { openMediaItem(item, services, navigator) } },
                    onPlay = { scope.launch { playMediaItem(item, services) } },
                    modifier = Modifier.width(176.dp),
                )
            }
        }
    }
}

@Composable
private fun OfflineActionsBar(
    hasLocalFolders: Boolean,
    isSignedOut: Boolean,
    onAddOrScanFolder: () -> Unit,
    onOpenExtensions: () -> Unit,
    onConnectAccount: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(palette.surface)
            .border(1.dp, palette.border, RoundedCornerShape(10.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DesktopPrimaryButton(
            label = if (hasLocalFolders) "Scan Local Folder" else "Add Local Folder",
            icon = Icons.Rounded.CreateNewFolder,
            onClick = onAddOrScanFolder,
        )
        DesktopSecondaryButton(
            label = "Open Extensions",
            icon = Icons.Rounded.Extension,
            onClick = onOpenExtensions,
        )
        if (isSignedOut) {
            DesktopSecondaryButton(
                label = "Connect Account",
                icon = Icons.Rounded.AccountCircle,
                onClick = onConnectAccount,
            )
        }
    }
}

@Composable
private fun LocalAlbumsShelf(
    albums: List<DesktopLocalAlbum>,
    totalCount: Int,
    services: DesktopAppServices,
    onOpenLocalFiles: () -> Unit,
    onPlayAlbum: (DesktopLocalAlbum) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DesktopSectionHeader(
            title = "Local Albums",
            subtitle = "$totalCount indexed on disk",
            trailing = {
                DesktopSecondaryButton(
                    label = "Browse Local Files",
                    onClick = onOpenLocalFiles,
                )
            },
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(items = albums, key = { "local-album:${it.id}" }) { album ->
                val mediaItem = DesktopMediaItem(
                    uri = "local:album:${album.id}",
                    kind = MediaKind.ALBUM,
                    title = album.name,
                    subtitle = album.artist.ifBlank { "${album.tracks.size} tracks" },
                    source = DesktopTrackSource.LOCAL_FILE,
                )
                DesktopMediaCard(
                    item = mediaItem,
                    services = services,
                    localCoverPath = album.coverTrackPath,
                    onClick = onOpenLocalFiles,
                    onPlay = { onPlayAlbum(album) },
                    modifier = Modifier.width(176.dp),
                )
            }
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
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(
                when {
                    hovered -> palette.surfaceHover
                    isCurrent -> palette.accent.copy(alpha = 0.10f)
                    else -> palette.surface
                },
            )
            .border(1.dp, palette.border.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
            .hoverable(interaction)
            .clickable(onClick = onPlay)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DesktopArtworkBox(
            coverUrl = item.coverUrl,
            localPath = item.outputPath,
            services = services,
            fallbackLabel = item.title,
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.size(40.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                color = if (isCurrent) palette.accent else palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = item.artist.ifBlank { item.album },
                color = palette.textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val quality = item.qualityLabel?.takeIf { it.isNotBlank() } ?: item.sourceName
        if (!quality.isNullOrBlank()) {
            Spacer(Modifier.width(10.dp))
            DesktopStatusTag(label = quality, color = palette.textSecondary)
        }
        if (item.durationMs > 0L) {
            Spacer(Modifier.width(12.dp))
            Text(
                text = formatDurationMs(item.durationMs),
                color = palette.textSecondary,
                fontSize = 12.sp,
            )
        }
        Spacer(Modifier.width(10.dp))
        Icon(
            imageVector = if (isPlaying) Icons.Rounded.GraphicEq else Icons.Rounded.PlayArrow,
            contentDescription = if (isPlaying) "Playing" else "Play",
            tint = if (isCurrent) palette.accent else palette.textSecondary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(4.dp))
        DesktopIconButton(
            icon = Icons.Rounded.FolderOpen,
            contentDescription = "Reveal offline file",
            onClick = onReveal,
            size = 28.dp,
            iconSize = 16.dp,
        )
    }
}

private fun timeOfDayGreeting(): String = when (LocalTime.now().hour) {
    in 5..11 -> "Good morning"
    in 12..17 -> "Good afternoon"
    else -> "Good evening"
}
