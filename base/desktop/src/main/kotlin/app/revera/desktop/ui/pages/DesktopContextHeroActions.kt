/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraGlyphSwap
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.launch

private val HeroTooltipShape = RoundedCornerShape(6.dp)
private val InlineFilterShape = RoundedCornerShape(999.dp)

@Composable
internal fun ContextDetailTrackItem(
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
    Box(modifier = Modifier.fillMaxWidth().padding(start = 28.dp, end = 32.dp, top = 1.dp, bottom = 1.dp)) {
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

@Composable
internal fun HeroCreatorRow(
    avatarUrl: String?,
    creatorName: String,
    trailingMeta: List<String>,
    services: DesktopAppServices,
    onClickCreator: (() -> Unit)?,
) {
    val palette = LocalReveraPalette.current
    val hoverInteraction = remember { MutableInteractionSource() }
    val hovered by hoverInteraction.collectIsHoveredAsState()
    val clickInteraction = remember { MutableInteractionSource() }
    val nameMod = if (onClickCreator != null) {
        Modifier
            .hoverable(hoverInteraction)
            .clickable(interactionSource = clickInteraction, indication = null, onClick = onClickCreator)
            .pointerHoverIcon(PointerIcon.Hand)
    } else {
        Modifier
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        DesktopArtworkBox(avatarUrl, null, services, creatorName, Modifier.size(24.dp), CircleShape, MediaKind.ARTIST)
        Spacer(Modifier.width(8.dp))
        Text(
            text = creatorName,
            color = palette.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            textDecoration = if (hovered && onClickCreator != null) TextDecoration.Underline else TextDecoration.None,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = nameMod,
        )
        if (trailingMeta.isNotEmpty()) {
            Text(
                text = " · ${trailingMeta.joinToString(" · ")}",
                color = palette.textSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}

@Composable
internal fun HeroMenuItem(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val colors = if (destructive) {
        MenuDefaults.itemColors(textColor = palette.destructive, leadingIconColor = palette.destructive)
    } else {
        MenuDefaults.itemColors(textColor = palette.textPrimary, leadingIconColor = palette.textSecondary)
    }
    DropdownMenuItem(
        text = { Text(label, fontSize = 13.sp) },
        leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(17.dp)) },
        enabled = enabled,
        colors = colors,
        onClick = onClick,
    )
}

@Composable
internal fun HeroPlayButton(isPlaying: Boolean, tooltip: String, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val container by animateColorAsState(
        targetValue = if (hovered) palette.accent.copy(alpha = 0.90f) else palette.accent,
        animationSpec = if (palette.liteGpuMode) snap() else tween(140),
        label = "heroPlayBg",
    )
    HeroTooltip(text = tooltip) {
        Surface(
            shape = CircleShape,
            color = container,
            contentColor = palette.onAccent,
            shadowElevation = if (palette.liteGpuMode) 0.dp else 10.dp,
            modifier = Modifier
                .size(54.dp)
                .reveraPressable(pressedScale = 0.94f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
                .hoverable(interaction)
                .pointerHoverIcon(PointerIcon.Hand),
        ) {
            Box(contentAlignment = Alignment.Center) {
                ReveraGlyphSwap(targetState = isPlaying, liteGpuMode = palette.liteGpuMode) { playing ->
                    Icon(
                        imageVector = if (playing) DesktopReveraIcons.Pause else DesktopReveraIcons.Play,
                        contentDescription = tooltip,
                        tint = palette.onAccent,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HeroTooltip(text: String, content: @Composable () -> Unit) {
    val palette = LocalReveraPalette.current
    TooltipArea(
        tooltip = {
            Surface(
                color = palette.surfaceRaised,
                shape = HeroTooltipShape,
                border = BorderStroke(1.dp, palette.border),
                shadowElevation = 4.dp,
            ) {
                Text(
                    text = text,
                    color = palette.textPrimary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                )
            }
        },
        delayMillis = 450,
        tooltipPlacement = TooltipPlacement.CursorPoint(offset = DpOffset(0.dp, 16.dp)),
        content = content,
    )
}

@Composable
internal fun HeroActionIconButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit,
    isToggle: Boolean = false,
    accentWhenActive: Boolean = true,
    showActiveDot: Boolean = false,
    iconSize: Dp = 21.dp,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val useAccent = active && accentWhenActive
    val fillColor by animateColorAsState(
        targetValue = when {
            hovered -> Color.White.copy(alpha = 0.11f)
            active && !accentWhenActive -> Color.White.copy(alpha = 0.10f)
            else -> Color.Transparent
        },
        animationSpec = if (palette.liteGpuMode) snap() else tween(140),
        label = "heroIconBtnBg",
    )
    val tintColor = when {
        useAccent -> palette.accent
        hovered || active -> palette.textPrimary
        else -> palette.textSecondary
    }
    HeroTooltip(text = contentDescription) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
                .clip(CircleShape)
                .background(fillColor)
                .hoverable(interaction)
                .pointerHoverIcon(PointerIcon.Hand)
                .semantics { if (isToggle) stateDescription = if (active) "On" else "Off" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tintColor,
                modifier = Modifier.size(iconSize),
            )
            if (showActiveDot && useAccent) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 3.dp)
                        .size(4.dp)
                        .clip(CircleShape)
                        .background(palette.accent),
                )
            }
        }
    }
}

@Composable
internal fun HeroFollowButton(label: String, saved: Boolean, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bgColor by animateColorAsState(
        targetValue = when {
            saved && hovered -> palette.accent.copy(alpha = 0.22f)
            saved -> palette.accent.copy(alpha = 0.14f)
            hovered -> Color.White.copy(alpha = 0.12f)
            else -> Color.Transparent
        },
        animationSpec = if (palette.liteGpuMode) snap() else tween(140),
        label = "heroFollowBg",
    )
    val strokeColor = when {
        saved -> palette.accent.copy(alpha = 0.70f)
        hovered -> Color.White.copy(alpha = 0.72f)
        else -> Color.White.copy(alpha = 0.32f)
    }
    Row(
        modifier = Modifier
            .height(34.dp)
            .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .clip(CircleShape)
            .background(bgColor)
            .border(1.dp, strokeColor, CircleShape)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            text = label,
            color = if (saved) palette.accent else palette.textPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun HeroInlineFilterField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    var focused by remember { mutableStateOf(false) }
    val displayPlaceholder = placeholder.replace("...", "…")
    val accessibleLabel = displayPlaceholder.trimEnd('…', '.', ' ').ifBlank { "Filter list" }
    val fillColor by animateColorAsState(
        targetValue = when {
            focused -> Color.White.copy(alpha = 0.13f)
            value.isNotEmpty() -> Color.White.copy(alpha = 0.10f)
            else -> Color.White.copy(alpha = 0.06f)
        },
        animationSpec = if (palette.liteGpuMode) snap() else tween(140),
        label = "heroInlineFilterBg",
    )

    Row(
        modifier = modifier
            .height(36.dp)
            .clip(InlineFilterShape)
            .background(fillColor)
            .border(
                width = 1.dp,
                color = if (focused) palette.accent.copy(alpha = 0.65f) else Color.White.copy(alpha = 0.08f),
                shape = InlineFilterShape,
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = DesktopReveraIcons.Search,
            contentDescription = null,
            tint = if (focused || value.isNotEmpty()) palette.textPrimary else palette.textSecondary,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(8.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(
                    text = displayPlaceholder,
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(
                    fontFamily = LocalTextStyle.current.fontFamily,
                    color = palette.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                ),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = accessibleLabel }
                    .onFocusChanged { focused = it.isFocused }
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key == Key.Escape && value.isNotEmpty()) {
                            onValueChange("")
                            true
                        } else {
                            false
                        }
                    },
            )
        }
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(4.dp))
            DesktopIconButton(
                icon = DesktopReveraIcons.Close,
                contentDescription = "Clear search",
                onClick = { onValueChange("") },
                size = 22.dp,
                iconSize = 14.dp,
            )
        }
    }
}
