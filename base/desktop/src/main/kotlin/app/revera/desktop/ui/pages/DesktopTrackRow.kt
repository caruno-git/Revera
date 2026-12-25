/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.formatDurationMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun DesktopTrackRow(
    index: Int,
    track: DesktopAudioTrack,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    isCurrentTrack: Boolean,
    isPlaying: Boolean,
    isLiked: Boolean,
    downloadItem: DesktopDownloadItem?,
    audioSources: List<Pair<String, String>>,
    onPlay: () -> Unit,
    onToggleLike: () -> Unit,
    modifier: Modifier = Modifier,
    showAlbum: Boolean = true,
    showSource: Boolean = true,
    onOpenAlbum: ((DesktopAudioTrack) -> Unit)? = null,
    onOpenArtist: ((DesktopAudioTrack) -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var menuExpanded by remember { mutableStateOf(false) }
    var showSourcePicker by remember { mutableStateOf(false) }

    val revealPath = track.localPath?.takeIf { it.isNotBlank() }
        ?: downloadItem?.outputPath?.takeIf { it.isNotBlank() }

    val enqueueTrack: (Boolean) -> Unit = { playNext ->
        scope.launch {
            runTrackAction(navigator, "Failed to update queue") {
                services.playback.enqueue(track, playNext = playNext)
                navigator.showStatus(if (playNext) "Playing next: ${track.title}" else "Added to queue: ${track.title}")
            }
        }
    }
    val downloadTrack: () -> Unit = {
        scope.launch {
            runTrackAction(navigator, "Failed to enqueue download") {
                services.downloads.enqueue(track)
                navigator.showStatus("Queued download: ${track.title}")
            }
        }
    }
    val openAlbumAction: () -> Unit = {
        if (onOpenAlbum != null) {
            onOpenAlbum(track)
        } else if (track.album.isNotBlank()) {
            navigator.navigate(DesktopRoute.Search(initialQuery = track.album))
        }
    }
    val openArtistAction: () -> Unit = {
        if (onOpenArtist != null) {
            onOpenArtist(track)
        } else if (track.artist.isNotBlank()) {
            navigator.navigate(DesktopRoute.Search(initialQuery = track.artist))
        }
    }
    val revealFileAction: () -> Unit = {
        val targetPath = revealPath
        if (targetPath != null) {
            scope.launch {
                val opened = withContext(Dispatchers.IO) {
                    services.os.revealInFileManager(File(targetPath))
                }
                if (!opened) {
                    navigator.showStatus("Could not reveal file: $targetPath")
                }
            }
        }
    }

    val contextItems = remember(track.uri, isPlaying, isLiked, revealPath, audioSources, track.album, track.artist) {
        buildList {
            add(ContextMenuItem(if (isPlaying) "Pause" else "Play") { onPlay() })
            add(ContextMenuItem("Play Next") { enqueueTrack(true) })
            add(ContextMenuItem("Add to Queue") { enqueueTrack(false) })
            add(ContextMenuItem(if (isLiked) "Remove from Liked Songs" else "Save to Liked Songs") { onToggleLike() })
            add(ContextMenuItem("Download") { downloadTrack() })
            for ((extId, extName) in audioSources) {
                add(
                    ContextMenuItem("Play with $extName") {
                        scope.launch {
                            runTrackAction(navigator, "Failed to start playback with $extName") {
                                services.playback.playWithSource(track, extId)
                            }
                        }
                    },
                )
            }
            if (track.album.isNotBlank()) {
                add(ContextMenuItem("Open Album") { openAlbumAction() })
            }
            if (track.artist.isNotBlank()) {
                add(ContextMenuItem("Open Artist") { openArtistAction() })
            }
            if (revealPath != null) {
                add(ContextMenuItem("Reveal in File Manager") { revealFileAction() })
            }
        }
    }

    val rowBackground = when {
        hovered -> palette.surfaceHover
        isCurrentTrack -> palette.accent.copy(alpha = 0.10f)
        else -> Color.Transparent
    }

    ContextMenuArea(items = { contextItems }) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(rowBackground)
                .hoverable(interaction)
                .clickable(onClick = onPlay)
                .pointerHoverIcon(PointerIcon.Hand)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.width(38.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                when {
                    hovered && isPlaying -> Icon(
                        imageVector = Icons.Rounded.Pause,
                        contentDescription = "Pause",
                        tint = palette.accent,
                        modifier = Modifier.size(18.dp),
                    )
                    hovered -> Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "Play",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    isPlaying -> Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = "Currently playing",
                        tint = palette.accent,
                        modifier = Modifier.size(18.dp),
                    )
                    isCurrentTrack -> Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "Paused current track",
                        tint = palette.accent,
                        modifier = Modifier.size(18.dp),
                    )
                    else -> Text(
                        text = index.toString(),
                        color = palette.textSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Normal,
                    )
                }
            }

            Spacer(Modifier.width(8.dp))

            Row(
                modifier = Modifier.weight(2.4f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DesktopArtworkBox(
                    coverUrl = track.coverUrl,
                    localPath = track.localPath,
                    services = services,
                    fallbackLabel = track.title,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.size(40.dp),
                )
                Spacer(Modifier.width(11.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title.ifBlank { "Untitled Track" },
                        color = if (isCurrentTrack) palette.accent else palette.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = track.artist.ifBlank { "Unknown Artist" },
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (showAlbum) {
                Spacer(Modifier.width(12.dp))
                Text(
                    text = track.album.ifBlank { "" },
                    color = palette.textSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1.4f),
                )
            }

            if (showSource) {
                Spacer(Modifier.width(12.dp))
                Box(modifier = Modifier.width(142.dp)) {
                    Text(
                        text = track.qualityBadge(),
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.width(10.dp))
            Text(
                text = if (track.durationMs > 0L) formatDurationMs(track.durationMs) else "",
                color = palette.textSecondary,
                fontSize = 12.sp,
                textAlign = TextAlign.End,
                modifier = Modifier.width(62.dp),
            )

            Spacer(Modifier.width(10.dp))
            Row(
                modifier = Modifier.width(128.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DesktopIconButton(
                    icon = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = if (isLiked) "Remove from liked songs" else "Like track",
                    tint = if (isLiked) palette.accent else null,
                    onClick = onToggleLike,
                    size = 30.dp,
                    iconSize = 17.dp,
                )
                DesktopIconButton(
                    icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                    contentDescription = "Add to queue",
                    onClick = { enqueueTrack(false) },
                    size = 30.dp,
                    iconSize = 18.dp,
                )
                TrackDownloadButton(
                    downloadItem = downloadItem,
                    onDownload = downloadTrack,
                )
                Box {
                    DesktopIconButton(
                        icon = Icons.Rounded.MoreHoriz,
                        contentDescription = "More track actions",
                        onClick = {
                            showSourcePicker = false
                            menuExpanded = true
                        },
                        size = 30.dp,
                        iconSize = 18.dp,
                    )
                    TrackOverflowMenu(
                        expanded = menuExpanded,
                        showSourcePicker = showSourcePicker,
                        onDismiss = {
                            menuExpanded = false
                            showSourcePicker = false
                        },
                        onToggleSourcePicker = { showSourcePicker = !showSourcePicker },
                        track = track,
                        audioSources = audioSources,
                        revealPath = revealPath,
                        onPlayNext = {
                            menuExpanded = false
                            enqueueTrack(true)
                        },
                        onAddToQueue = {
                            menuExpanded = false
                            enqueueTrack(false)
                        },
                        onPlayWithSource = { sourceId ->
                            menuExpanded = false
                            showSourcePicker = false
                            scope.launch {
                                runTrackAction(navigator, "Failed to switch audio source") {
                                    services.playback.playWithSource(track, sourceId)
                                }
                            }
                        },
                        onDownload = {
                            menuExpanded = false
                            downloadTrack()
                        },
                        onOpenAlbum = {
                            menuExpanded = false
                            openAlbumAction()
                        },
                        onOpenArtist = {
                            menuExpanded = false
                            openArtistAction()
                        },
                        onReveal = {
                            menuExpanded = false
                            revealFileAction()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackDownloadButton(
    downloadItem: DesktopDownloadItem?,
    onDownload: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val state = downloadItem?.state
    val isActive = state == DesktopDownloadState.QUEUED ||
        state == DesktopDownloadState.RESOLVING ||
        state == DesktopDownloadState.DOWNLOADING ||
        state == DesktopDownloadState.TAGGING

    if (isActive) {
        Box(
            modifier = Modifier.size(30.dp),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(
                color = palette.accent,
                trackColor = palette.surfaceRaised,
                strokeWidth = 2.dp,
                modifier = Modifier.size(15.dp),
            )
        }
    } else {
        DesktopIconButton(
            icon = if (state == DesktopDownloadState.COMPLETED) Icons.Rounded.DownloadDone else Icons.Rounded.Download,
            contentDescription = if (state == DesktopDownloadState.COMPLETED) "Downloaded" else "Download track",
            tint = if (state == DesktopDownloadState.COMPLETED) palette.accent else null,
            onClick = onDownload,
            size = 30.dp,
            iconSize = 17.dp,
        )
    }
}

@Composable
private fun TrackOverflowMenu(
    expanded: Boolean,
    showSourcePicker: Boolean,
    onDismiss: () -> Unit,
    onToggleSourcePicker: () -> Unit,
    track: DesktopAudioTrack,
    audioSources: List<Pair<String, String>>,
    revealPath: String?,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onPlayWithSource: (String?) -> Unit,
    onDownload: () -> Unit,
    onOpenAlbum: () -> Unit,
    onOpenArtist: () -> Unit,
    onReveal: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val itemColors = MenuDefaults.itemColors(
        textColor = palette.textPrimary,
        leadingIconColor = palette.textSecondary,
    )

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceRaised,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, palette.border),
    ) {
        DropdownMenuItem(
            text = { Text("Play Next", fontSize = 13.sp) },
            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null, modifier = Modifier.size(17.dp)) },
            colors = itemColors,
            onClick = onPlayNext,
        )
        DropdownMenuItem(
            text = { Text("Add to Queue", fontSize = 13.sp) },
            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null, modifier = Modifier.size(17.dp)) },
            colors = itemColors,
            onClick = onAddToQueue,
        )
        DropdownMenuItem(
            text = { Text(if (showSourcePicker) "Hide Audio Sources" else "Play with Audio Source...", fontSize = 13.sp) },
            leadingIcon = { Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(17.dp)) },
            colors = itemColors,
            onClick = onToggleSourcePicker,
        )
        if (showSourcePicker) {
            DropdownMenuItem(
                text = { Text("  Default (Auto)", fontSize = 12.sp, color = palette.textSecondary) },
                colors = itemColors,
                onClick = { onPlayWithSource(null) },
            )
            for ((extId, extName) in audioSources) {
                DropdownMenuItem(
                    text = { Text("  $extName", fontSize = 12.sp, color = palette.textSecondary) },
                    colors = itemColors,
                    onClick = { onPlayWithSource(extId) },
                )
            }
        }
        HorizontalDivider(color = palette.border)
        DropdownMenuItem(
            text = { Text("Download", fontSize = 13.sp) },
            leadingIcon = { Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(17.dp)) },
            colors = itemColors,
            onClick = onDownload,
        )
        if (track.album.isNotBlank()) {
            DropdownMenuItem(
                text = { Text("Open Album", fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Rounded.Album, contentDescription = null, modifier = Modifier.size(17.dp)) },
                colors = itemColors,
                onClick = onOpenAlbum,
            )
        }
        if (track.artist.isNotBlank()) {
            DropdownMenuItem(
                text = { Text("Open Artist", fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Rounded.Person, contentDescription = null, modifier = Modifier.size(17.dp)) },
                colors = itemColors,
                onClick = onOpenArtist,
            )
        }
        if (revealPath != null) {
            DropdownMenuItem(
                text = { Text("Reveal in File Manager", fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(17.dp)) },
                colors = itemColors,
                onClick = onReveal,
            )
        }
    }
}

internal suspend fun <T> runTrackAction(
    navigator: DesktopNavigator,
    fallbackError: String,
    block: suspend () -> T,
): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    navigator.showStatus(e.message?.takeIf { it.isNotBlank() } ?: fallbackError)
    null
}
