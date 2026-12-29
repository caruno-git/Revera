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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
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
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.runtime.buildDesktopShareUrl
import app.revera.desktop.ui.DesktopClickableArtistsRow
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraLoadingSpinner
import app.revera.desktop.ui.look.ReveraNowPlayingBars
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.openDesktopTrackArtist
import app.revera.desktop.ui.parseDesktopTrackArtists
import app.revera.desktop.ui.player.buildTrackSourceOptionsSnapshot
import app.revera.desktop.ui.player.executeTrackSourceSelection
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val TrackRowShape = RoundedCornerShape(10.dp)
private val TrackRowArtworkShape = RoundedCornerShape(8.dp)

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
    isBuffering: Boolean = false,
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
        if (hovered) {
            delay(70L)
            hoverRevealed = true
        } else {
            hoverRevealed = false
        }
    }
    var rowFocused by remember { mutableStateOf(false) }
    val showRowFocus = isKeyboardFocusVisible(rowFocused)
    var menuExpanded by remember { mutableStateOf(false) }
    var menuEverOpened by remember { mutableStateOf(false) }
    var showSourcePicker by remember { mutableStateOf(false) }
    val revealActions = hoverRevealed || menuExpanded || showRowFocus
    val downloadState = downloadItem?.state
    val isDownloadActive = downloadState.isActiveDownload()
    val showDownloadIndicator = isDownloadActive || downloadState == DesktopDownloadState.COMPLETED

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
                val trackArtists = parseDesktopTrackArtists(track)
                if (trackArtists.size > 1) {
                    trackArtists.forEach { entry ->
                        add(ContextMenuItem("${strings.t("row.open_artist")} \u00B7 ${entry.name}") {
                            scope.launch { openDesktopTrackArtist(entry, services, navigator) }
                        })
                    }
                } else if (canOpenArtist) {
                    add(ContextMenuItem(strings.t("row.open_artist"), openArtistAction))
                }
                if (revealPath != null) add(ContextMenuItem(strings.t("row.reveal_file"), revealFileAction))
            }
        }
    }
    val losslessBadgeText = remember(track, showSource) { if (showSource) inlineLosslessTag(track) else null }
    val addedAtText = remember(track.addedAt, strings) { if (showAddedAt) strings.formatAddedAt(track.addedAt) else "" }
    val durationText = remember(track.durationMs) { if (track.durationMs > 0L) formatDurationMs(track.durationMs) else "" }
    val tabularStyle = LocalTextStyle.current.copy(fontFeatureSettings = DesktopTabularNumsFeature)

    val rowBackground = when {
        isCurrentTrack && revealActions -> palette.surfaceHover
        revealActions -> palette.surfaceHover.copy(alpha = 0.72f)
        isCurrentTrack -> palette.surface.copy(alpha = 0.72f)
        else -> Color.Transparent
    }

    ContextMenuArea(items = contextItemsProvider) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .onFocusChanged { rowFocused = it.hasFocus }
                .clip(TrackRowShape)
                .then(
                    if (showRowFocus) Modifier.border(2.dp, palette.accent, TrackRowShape)
                    else Modifier,
                )
                .background(rowBackground)
                .hoverable(interaction)
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(interactionSource = interaction, indication = null, onClick = onPlay)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.width(36.dp), contentAlignment = Alignment.Center) {
                when {
                    isCurrentTrack && isBuffering -> ReveraLoadingSpinner(
                        color = palette.accent,
                        size = 16.dp,
                        strokeWidth = 2.dp,
                    )
                    hovered && isPlaying -> Icon(
                        imageVector = DesktopReveraIcons.Pause,
                        contentDescription = strings.t("hero.pause"),
                        tint = if (isCurrentTrack) palette.accent else palette.textPrimary,
                        modifier = Modifier.size(17.dp),
                    )
                    hovered -> Icon(
                        imageVector = DesktopReveraIcons.Play,
                        contentDescription = strings.t("hero.play"),
                        tint = if (isCurrentTrack) palette.accent else palette.textPrimary,
                        modifier = Modifier.size(17.dp),
                    )
                    isCurrentTrack -> ReveraNowPlayingBars(playing = isPlaying, color = palette.accent, modifier = Modifier.size(15.dp))
                    else -> Text(
                        text = index.toString(),
                        color = palette.textMuted,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        style = tabularStyle,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Row(modifier = Modifier.weight(2.8f), verticalAlignment = Alignment.CenterVertically) {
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
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val artistCount = remember(track.artist, track.artists, track.primaryArtistUri) {
                            parseDesktopTrackArtists(track).size
                        }
                        DesktopClickableArtistsRow(
                            track = track,
                            services = services,
                            navigator = navigator,
                            color = palette.textSecondary,
                            hoverColor = palette.textPrimary,
                            fontSize = 12.sp,
                            enabled = onOpenArtist != null || canOpenArtist,
                            fallbackText = strings.t("kind.artist"),
                            onArtistClick = if (onOpenArtist != null && artistCount <= 1) {
                                { _ -> latestOnOpenArtist?.invoke(track) }
                            } else {
                                { entry -> scope.launch { openDesktopTrackArtist(entry, services, navigator) } }
                            },
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (losslessBadgeText != null) {
                            TrackQualityTag(label = losslessBadgeText)
                        }
                    }
                }
            }
            if (showAlbum) {
                Spacer(Modifier.width(12.dp))
                Box(modifier = Modifier.weight(1.5f), contentAlignment = Alignment.CenterStart) {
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
                Box(modifier = Modifier.width(112.dp), contentAlignment = Alignment.CenterStart) {
                    Text(
                        text = addedAtText,
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        style = tabularStyle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = durationText,
                color = palette.textSecondary,
                fontSize = 12.sp,
                style = tabularStyle,
                textAlign = TextAlign.End,
                modifier = Modifier.width(54.dp),
            )
            Spacer(Modifier.width(8.dp))
            Row(modifier = Modifier.width(96.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                if (isLiked || revealActions) {
                    TrackHeartButton(isLiked = isLiked, onToggleLike = onToggleLike)
                } else {
                    Spacer(Modifier.size(36.dp))
                }
                if (showDownloadIndicator) {
                    TrackDownloadIndicator(downloadState = downloadState, isActive = isDownloadActive)
                } else {
                    Spacer(Modifier.size(24.dp))
                }
                Box(modifier = Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                    if (revealActions) {
                        TrackRowActionIcon(
                            icon = Icons.Rounded.MoreHoriz,
                            contentDescription = strings.t("row.more_actions"),
                            onClick = {
                                showSourcePicker = false
                                menuEverOpened = true
                                menuExpanded = true
                            },
                        )
                    }
                    if (menuExpanded || menuEverOpened) {
                        TrackOverflowMenu(
                            expanded = menuExpanded,
                            showSourcePicker = showSourcePicker,
                            onDismiss = {
                                menuExpanded = false
                                showSourcePicker = false
                            },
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
                                menuExpanded = false
                                showSourcePicker = false
                                scope.launch { executeTrackSourceSelection(track, option, services, navigator) }
                            },
                            onDownload = { menuExpanded = false; downloadTrack() },
                            onOpenAlbum = { menuExpanded = false; openAlbumAction() },
                            onOpenArtist = { menuExpanded = false; openArtistAction() },
                            onOpenArtistEntry = { entry ->
                                menuExpanded = false
                                scope.launch { openDesktopTrackArtist(entry, services, navigator) }
                            },
                            onShare = if (canShareTrack) ({ menuExpanded = false; shareTrackAction() }) else null,
                            onReveal = { menuExpanded = false; revealFileAction() },
                        )
                    }
                }
            }
        }
    }
}
