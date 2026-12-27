/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.player.DesktopTrackSourceOption
import app.revera.desktop.ui.player.DesktopTrackSourceSubmenuItems
import app.revera.desktop.ui.player.canSwitchTrackSource
import kotlinx.coroutines.CancellationException

private val TrackOverflowMenuShape = RoundedCornerShape(10.dp)
private val TrackHeartHoverFill = Color.White.copy(alpha = 0.10f)

@Composable
internal fun TrackRowLinkText(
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
internal fun TrackHeartButton(isLiked: Boolean, onToggleLike: () -> Unit) {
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

@Composable
internal fun TrackDownloadButton(downloadState: DesktopDownloadState?, isActive: Boolean, onDownload: () -> Unit) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    if (isActive) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .semantics { contentDescription = strings.t("row.download") },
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
internal fun TrackRowActionIcon(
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
internal fun TrackOverflowMenu(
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
