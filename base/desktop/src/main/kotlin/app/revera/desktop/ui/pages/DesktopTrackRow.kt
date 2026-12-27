/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.runtime.buildDesktopShareUrl
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraNowPlayingBars
import app.revera.desktop.ui.player.DesktopTrackSourceOption
import app.revera.desktop.ui.player.DesktopTrackSourceSubmenuItems
import app.revera.desktop.ui.player.buildTrackSourceOptionsSnapshot
import app.revera.desktop.ui.player.canSwitchTrackSource
import app.revera.desktop.ui.player.executeTrackSourceSelection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val TrackRowShape = RoundedCornerShape(8.dp)
private val TrackRowArtworkShape = RoundedCornerShape(6.dp)
private val TrackOverflowMenuShape = RoundedCornerShape(10.dp)
private val TrackRowHoverFill = Color.White.copy(alpha = 0.08f)
private val TrackRowFocusBorder = Color.White.copy(alpha = 0.45f)
private val TrackHeartHoverFill = Color.White.copy(alpha = 0.10f)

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
    showAddedAt: Boolean = false,
    showSource: Boolean = true,
    onOpenAlbum: ((DesktopAudioTrack) -> Unit)? = null,
    onOpenArtist: ((DesktopAudioTrack) -> Unit)? = null,
    onRemoveFromPlaylist: (() -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var hoverRevealed by remember { mutableStateOf(false) }
    LaunchedEffect(hovered) {
        if (hovered) { delay(70L); hoverRevealed = true } else hoverRevealed = false
    }
    var rowFocused by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var menuEverOpened by remember { mutableStateOf(false) }
    var showSourcePicker by remember { mutableStateOf(false) }
    val revealActions = hoverRevealed || menuExpanded || rowFocused
    val downloadState = downloadItem?.state
    val isDownloadActive = downloadState.isActiveDownload()
    val showDownloadAction = isDownloadActive || downloadState == DesktopDownloadState.COMPLETED || revealActions

    val latestOnPlay by rememberUpdatedState(onPlay)
    val latestOnToggleLike by rememberUpdatedState(onToggleLike)
    val latestOnOpenAlbum by rememberUpdatedState(onOpenAlbum)
    val latestOnOpenArtist by rememberUpdatedState(onOpenArtist)
    val latestOnRemove by rememberUpdatedState(onRemoveFromPlaylist)

    val revealPath = track.localPath?.takeIf { it.isNotBlank() } ?: downloadItem?.outputPath?.takeIf { it.isNotBlank() }
    val enqueueTrack: (Boolean) -> Unit = remember(scope, services, navigator, track) {
        { playNext ->
            scope.launch {
                runTrackAction(navigator, "Failed to update queue") {
                    services.playback.enqueue(track, playNext = playNext)
                    navigator.showStatus(if (playNext) "Playing next: ${track.title}" else "Added to queue: ${track.title}")
                }
            }
        }
    }
    val downloadTrack: () -> Unit = remember(scope, services, navigator, track) {
        {
            scope.launch {
                runTrackAction(navigator, "Failed to enqueue download") {
                    services.downloads.enqueue(track)
                    navigator.showStatus("Queued download: ${track.title}")
                }
            }
        }
    }
    val startRadioAction: () -> Unit = remember(scope, services, navigator, track.uri) {
        {
            scope.launch {
                val radio = runTrackAction(navigator, "Could not start track radio") {
                    services.library.startRadioFrom(track.uri)
                }
                if (radio != null) {
                    if (radio.uri.isNotBlank()) {
                        navigator.navigate(DesktopRoute.ContextDetail(radio.uri, radio.kind, radio.title))
                    } else if (radio.tracks.isNotEmpty()) {
                        services.playback.play(radio.tracks.first(), radio.tracks)
                    }
                } else {
                    navigator.showStatus("Track radio is unavailable for this item")
                }
            }
        }
    }
    val openAlbumAction = remember(navigator, track) {
        {
            val customHandler = latestOnOpenAlbum
            val albumUri = track.albumUri
            when {
                customHandler != null -> customHandler(track)
                !albumUri.isNullOrBlank() -> navigator.navigate(DesktopRoute.ContextDetail(albumUri, MediaKind.ALBUM, track.album))
                track.album.isNotBlank() -> navigator.navigate(DesktopRoute.Search(initialQuery = track.album))
            }
        }
    }
    val openArtistAction = remember(navigator, track) {
        {
            val customHandler = latestOnOpenArtist
            val artistUri = track.primaryArtistUri
            when {
                customHandler != null -> customHandler(track)
                !artistUri.isNullOrBlank() -> navigator.navigate(DesktopRoute.ContextDetail(artistUri, MediaKind.ARTIST, track.artist))
                track.artist.isNotBlank() -> navigator.navigate(DesktopRoute.Search(initialQuery = track.artist))
            }
        }
    }
    val revealFileAction: () -> Unit = remember(scope, services, navigator, revealPath) {
        {
            revealPath?.let { targetPath ->
                scope.launch {
                    val opened = withContext(Dispatchers.IO) { services.os.revealInFileManager(File(targetPath)) }
                    if (!opened) navigator.showStatus("Could not reveal file: $targetPath")
                }
            }
        }
    }
    val addToPlaylistAction = remember(navigator, track) { { navigator.openAddToPlaylist(track) } }
    val canShareTrack = remember(track.uri) { buildDesktopShareUrl(track.uri) != null }
    val shareTrackAction = remember(navigator, track.uri, strings) { { shareDesktopUri(track.uri, navigator, strings) } }

    val canOpenAlbum = track.album.isNotBlank() || !track.albumUri.isNullOrBlank()
    val canOpenArtist = track.artist.isNotBlank() || !track.primaryArtistUri.isNullOrBlank()
    val hasRemoveAction = onRemoveFromPlaylist != null
    // Build context menu lazily on right-click so scrolling tracks allocates zero menu lists.
    val contextItemsProvider: () -> List<ContextMenuItem> = remember(
        track.uri, isPlaying, isLiked, revealPath, audioSources,
        canOpenAlbum, canOpenArtist, canShareTrack, hasRemoveAction, strings,
    ) {
        {
            buildList {
                add(ContextMenuItem(if (isPlaying) strings.t("hero.pause") else strings.t("hero.play")) { latestOnPlay() })
                add(ContextMenuItem(strings.t("row.play_next")) { enqueueTrack(true) })
                add(ContextMenuItem(strings.t("row.add_to_queue")) { enqueueTrack(false) })
                add(ContextMenuItem(strings.t("row.add_to_playlist"), addToPlaylistAction))
                if (hasRemoveAction) add(ContextMenuItem(strings.t("row.remove_from_playlist")) { latestOnRemove?.invoke() })
                add(ContextMenuItem(if (isLiked) strings.t("player.unlike") else strings.t("player.like")) { latestOnToggleLike() })
                if (canShareTrack) add(ContextMenuItem(strings.t("row.share"), shareTrackAction))
                add(ContextMenuItem(strings.t("row.start_radio"), startRadioAction))
                add(ContextMenuItem(strings.t("row.view_credits")) { navigator.openTrackCredits(track.uri, track.title) })
                add(ContextMenuItem(strings.t("row.download"), downloadTrack))
                for (option in buildTrackSourceOptionsSnapshot(track, services, audioSources.map { it.first }).filter { it.sourceId != null }) {
                    add(ContextMenuItem("${strings.t("hero.play")} (${option.title})") {
                        scope.launch { executeTrackSourceSelection(track, option, services, navigator) }
                    })
                }
                if (canOpenAlbum) add(ContextMenuItem(strings.t("row.open_album"), openAlbumAction))
                if (canOpenArtist) add(ContextMenuItem(strings.t("row.open_artist"), openArtistAction))
                if (revealPath != null) add(ContextMenuItem(strings.t("row.reveal_file"), revealFileAction))
            }
        }
    }
    val qualityBadgeText = remember(track) { track.qualityBadge() }
    val addedAtText = remember(track.addedAt, strings) { if (showAddedAt) strings.formatAddedAt(track.addedAt) else "" }
    val durationText = remember(track.durationMs) { if (track.durationMs > 0L) formatDurationMs(track.durationMs) else "" }

    val rowBackground = when {
        revealActions -> TrackRowHoverFill
        isCurrentTrack -> palette.accent.copy(alpha = 0.14f)
        else -> Color.Transparent
    }

    ContextMenuArea(items = contextItemsProvider) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .onFocusChanged { rowFocused = it.hasFocus }
                .clip(TrackRowShape)
                .then(
                    if (rowFocused) Modifier.border(1.5.dp, TrackRowFocusBorder, TrackRowShape)
                    else Modifier,
                )
                .background(rowBackground)
                .hoverable(interaction)
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(interactionSource = interaction, indication = null, onClick = onPlay)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.width(34.dp), contentAlignment = Alignment.Center) {
                when {
                    hovered && isPlaying -> Icon(DesktopReveraIcons.Pause, strings.t("hero.pause"), tint = palette.accent, modifier = Modifier.size(18.dp))
                    hovered -> Icon(DesktopReveraIcons.Play, strings.t("hero.play"), tint = palette.textPrimary, modifier = Modifier.size(18.dp))
                    isCurrentTrack -> ReveraNowPlayingBars(playing = isPlaying, color = palette.accent, modifier = Modifier.size(16.dp))
                    else -> Text(index.toString(), color = palette.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
            Spacer(Modifier.width(8.dp))
            Row(modifier = Modifier.weight(2.6f), verticalAlignment = Alignment.CenterVertically) {
                DesktopArtworkBox(track.coverUrl, track.localPath, services, track.title, Modifier.size(42.dp), TrackRowArtworkShape, MediaKind.TRACK, maxDimensionPx = 96)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title.ifBlank { strings.t("hero.untitled") },
                        color = if (isCurrentTrack) palette.accent else palette.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = if (isCurrentTrack) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    TrackRowLinkText(
                        text = track.artist.ifBlank { strings.t("kind.artist") },
                        enabled = onOpenArtist != null || canOpenArtist,
                        fontSize = 12.sp,
                        onClick = openArtistAction,
                    )
                }
            }
            if (showAlbum) {
                Spacer(Modifier.width(12.dp))
                Box(modifier = Modifier.weight(1.45f), contentAlignment = Alignment.CenterStart) {
                    TrackRowLinkText(
                        text = track.album,
                        enabled = track.album.isNotBlank(),
                        fontSize = 13.sp,
                        onClick = openAlbumAction,
                    )
                }
            }
            if (showAddedAt) {
                Spacer(Modifier.width(12.dp))
                Box(modifier = Modifier.width(116.dp), contentAlignment = Alignment.CenterStart) {
                    Text(addedAtText, color = palette.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (showSource) {
                Spacer(Modifier.width(12.dp))
                Box(modifier = Modifier.width(136.dp)) {
                    Text(qualityBadgeText, color = palette.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = durationText,
                color = palette.textSecondary,
                fontSize = 12.sp,
                textAlign = TextAlign.End,
                modifier = Modifier.width(54.dp),
            )
            Spacer(Modifier.width(8.dp))
            Row(modifier = Modifier.width(120.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                if (isLiked || revealActions) {
                    TrackHeartButton(isLiked = isLiked, onToggleLike = onToggleLike)
                } else {
                    Spacer(Modifier.size(30.dp))
                }
                if (revealActions) {
                    TrackRowActionIcon(Icons.AutoMirrored.Rounded.PlaylistAdd, strings.t("row.add_to_playlist"), addToPlaylistAction)
                } else {
                    Spacer(Modifier.size(30.dp))
                }
                if (showDownloadAction) {
                    TrackDownloadButton(downloadState = downloadState, isActive = isDownloadActive, onDownload = downloadTrack)
                } else {
                    Spacer(Modifier.size(30.dp))
                }
                Box(modifier = Modifier.size(30.dp), contentAlignment = Alignment.Center) {
                    if (revealActions) {
                        TrackRowActionIcon(
                            icon = Icons.Rounded.MoreHoriz,
                            contentDescription = strings.t("row.more_actions"),
                            onClick = { showSourcePicker = false; menuEverOpened = true; menuExpanded = true },
                        )
                    }
                    if (menuExpanded || menuEverOpened) {
                        TrackOverflowMenu(
                            expanded = menuExpanded,
                            showSourcePicker = showSourcePicker,
                            onDismiss = { menuExpanded = false; showSourcePicker = false },
                            onToggleSourcePicker = { showSourcePicker = !showSourcePicker },
                            track = track,
                            services = services,
                            audioSources = audioSources,
                            revealPath = revealPath,
                            hasRemoveFromPlaylist = hasRemoveAction,
                            onPlayNext = { menuExpanded = false; enqueueTrack(true) },
                            onAddToQueue = { menuExpanded = false; enqueueTrack(false) },
                            onAddToPlaylist = { menuExpanded = false; addToPlaylistAction() },
                            onRemoveFromPlaylist = { menuExpanded = false; latestOnRemove?.invoke() },
                            onStartRadio = { menuExpanded = false; startRadioAction() },
                            onViewCredits = { menuExpanded = false; navigator.openTrackCredits(track.uri, track.title) },
                            onSelectSource = { option ->
                                menuExpanded = false; showSourcePicker = false
                                scope.launch { executeTrackSourceSelection(track, option, services, navigator) }
                            },
                            onDownload = { menuExpanded = false; downloadTrack() },
                            onOpenAlbum = { menuExpanded = false; openAlbumAction() },
                            onOpenArtist = { menuExpanded = false; openArtistAction() },
                            onShare = if (canShareTrack) ({ menuExpanded = false; shareTrackAction() }) else null,
                            onReveal = { menuExpanded = false; revealFileAction() },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackRowLinkText(
    text: String,
    enabled: Boolean,
    fontSize: TextUnit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    if (!enabled) {
        Text(
            text = text,
            color = palette.textSecondary,
            fontSize = fontSize,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier,
        )
        return
    }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Text(
        text = text,
        color = if (hovered) palette.textPrimary else palette.textSecondary,
        fontSize = fontSize,
        textDecoration = if (hovered) TextDecoration.Underline else TextDecoration.None,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand),
    )
}

@Composable
private fun TrackHeartButton(isLiked: Boolean, onToggleLike: () -> Unit) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(if (hovered) TrackHeartHoverFill else Color.Transparent)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onToggleLike),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (isLiked) DesktopReveraIcons.FavoriteFilled else DesktopReveraIcons.Favorite,
            contentDescription = if (isLiked) strings.t("player.unlike") else strings.t("player.like"),
            tint = if (isLiked) palette.accent else if (hovered) palette.textPrimary else palette.textSecondary,
            modifier = Modifier.size(17.dp),
        )
    }
}

private fun DesktopDownloadState?.isActiveDownload(): Boolean =
    this == DesktopDownloadState.QUEUED ||
        this == DesktopDownloadState.RESOLVING ||
        this == DesktopDownloadState.DOWNLOADING ||
        this == DesktopDownloadState.TAGGING

@Composable
private fun TrackDownloadButton(downloadState: DesktopDownloadState?, isActive: Boolean, onDownload: () -> Unit) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    if (isActive) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .semantics { contentDescription = strings.t("row.download") },
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(color = palette.accent, trackColor = palette.surfaceRaised, strokeWidth = 2.dp, modifier = Modifier.size(15.dp))
        }
    } else {
        TrackRowActionIcon(
            icon = if (downloadState == DesktopDownloadState.COMPLETED) Icons.Rounded.DownloadDone else DesktopReveraIcons.Downloads,
            contentDescription = if (downloadState == DesktopDownloadState.COMPLETED) strings.t("row.downloaded") else strings.t("row.download"),
            tint = if (downloadState == DesktopDownloadState.COMPLETED) palette.accent else null,
            onClick = onDownload,
            iconSize = 17,
        )
    }
}

@Composable
private fun TrackRowActionIcon(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    tint: Color? = null,
    iconSize: Int = 18,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(if (hovered) TrackHeartHoverFill else Color.Transparent)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint ?: if (hovered) palette.textPrimary else palette.textSecondary,
            modifier = Modifier.size(iconSize.dp),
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
    services: DesktopAppServices,
    audioSources: List<Pair<String, String>>,
    revealPath: String?,
    hasRemoveFromPlaylist: Boolean,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onRemoveFromPlaylist: () -> Unit,
    onStartRadio: () -> Unit,
    onViewCredits: () -> Unit,
    onSelectSource: (DesktopTrackSourceOption) -> Unit,
    onDownload: () -> Unit,
    onOpenAlbum: () -> Unit,
    onOpenArtist: () -> Unit,
    onShare: (() -> Unit)?,
    onReveal: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val itemColors = MenuDefaults.itemColors(textColor = palette.textPrimary, leadingIconColor = palette.textSecondary)
    val canPickSource = canSwitchTrackSource(track)

    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, containerColor = palette.surfaceRaised, shape = TrackOverflowMenuShape) {
        DropdownMenuItem(text = { Text(strings.t("row.play_next"), fontSize = 13.sp) }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, Modifier.size(17.dp)) }, colors = itemColors, onClick = onPlayNext)
        DropdownMenuItem(text = { Text(strings.t("row.add_to_queue"), fontSize = 13.sp) }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, Modifier.size(17.dp)) }, colors = itemColors, onClick = onAddToQueue)
        DropdownMenuItem(text = { Text(strings.t("row.add_to_playlist"), fontSize = 13.sp) }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, null, Modifier.size(17.dp)) }, colors = itemColors, onClick = onAddToPlaylist)
        if (hasRemoveFromPlaylist) {
            DropdownMenuItem(text = { Text(strings.t("row.remove_from_playlist"), fontSize = 13.sp, color = palette.destructive) }, leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = palette.destructive, modifier = Modifier.size(17.dp)) }, colors = itemColors, onClick = onRemoveFromPlaylist)
        }
        DropdownMenuItem(text = { Text(strings.t("row.start_radio"), fontSize = 13.sp) }, leadingIcon = { Icon(DesktopReveraIcons.Radio, null, Modifier.size(17.dp)) }, colors = itemColors, onClick = onStartRadio)
        DropdownMenuItem(text = { Text(strings.t("row.view_credits"), fontSize = 13.sp) }, leadingIcon = { Icon(Icons.Rounded.Info, null, Modifier.size(17.dp)) }, colors = itemColors, onClick = onViewCredits)
        if (canPickSource) {
            DropdownMenuItem(text = { Text(if (showSourcePicker) strings.t("row.hide_audio_source") else strings.t("row.audio_source"), fontSize = 13.sp) }, leadingIcon = { Icon(Icons.Rounded.Tune, null, Modifier.size(17.dp)) }, colors = itemColors, onClick = onToggleSourcePicker)
            if (showSourcePicker) {
                DesktopTrackSourceSubmenuItems(track, services, audioSources.map { it.first }, onSelectSource)
            }
        }
        HorizontalDivider(color = palette.separator)
        DropdownMenuItem(text = { Text(strings.t("row.download"), fontSize = 13.sp) }, leadingIcon = { Icon(DesktopReveraIcons.Downloads, null, Modifier.size(17.dp)) }, colors = itemColors, onClick = onDownload)
        if (onShare != null) {
            DropdownMenuItem(text = { Text(strings.t("row.share"), fontSize = 13.sp) }, leadingIcon = { Icon(Icons.Rounded.Share, null, Modifier.size(17.dp)) }, colors = itemColors, onClick = onShare)
        }
        if (track.album.isNotBlank() || !track.albumUri.isNullOrBlank()) {
            DropdownMenuItem(text = { Text(strings.t("row.open_album"), fontSize = 13.sp) }, leadingIcon = { Icon(DesktopReveraIcons.Albums, null, Modifier.size(17.dp)) }, colors = itemColors, onClick = onOpenAlbum)
        }
        if (track.artist.isNotBlank() || !track.primaryArtistUri.isNullOrBlank()) {
            DropdownMenuItem(text = { Text(strings.t("row.open_artist"), fontSize = 13.sp) }, leadingIcon = { Icon(DesktopReveraIcons.Artists, null, Modifier.size(17.dp)) }, colors = itemColors, onClick = onOpenArtist)
        }
        if (revealPath != null) {
            DropdownMenuItem(text = { Text(strings.t("row.reveal_file"), fontSize = 13.sp) }, leadingIcon = { Icon(Icons.Rounded.FolderOpen, null, Modifier.size(17.dp)) }, colors = itemColors, onClick = onReveal)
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
