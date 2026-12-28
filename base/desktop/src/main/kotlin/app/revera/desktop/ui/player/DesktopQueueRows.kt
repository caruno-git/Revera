/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraNowPlayingBars
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature

internal val QUEUE_ROW_HEIGHT = 56.dp
internal val QUEUE_ROW_SPACING = 2.dp
private val QueueMenuShape = RoundedCornerShape(10.dp)

@Composable
internal fun NowPlayingQueueCard(
    track: DesktopAudioTrack,
    services: DesktopAppServices,
    isPlaying: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val unresolved = remember(track) { isUnresolvedQueueTrack(track) }
    val pulseAlpha = if (unresolved) rememberQueuePlaceholderAlpha() else 1f

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SidePanelRowShape)
            .background(sidePanelTonalFill(palette))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (unresolved) {
            QueuePlaceholderArtwork(
                size = 44.dp,
                cornerRadius = SidePanelArtworkCorner,
                pulseAlpha = pulseAlpha,
            )
            QueuePlaceholderMeta(
                seedKey = track.id.ifBlank { track.uri },
                pulseAlpha = pulseAlpha,
                modifier = Modifier.weight(1f),
            )
        } else {
            DesktopTrackArtwork(
                coverUrl = track.coverUrl,
                localPath = track.localPath,
                services = services,
                size = 44.dp,
                cornerRadius = SidePanelArtworkCorner,
                contentDescription = "Now playing artwork for ${track.title}",
                borderColor = Color.Transparent,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = track.title,
                    color = palette.textPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = track.artist.ifBlank { track.album }
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        ReveraNowPlayingBars(
            playing = isPlaying,
            color = palette.accent,
            modifier = Modifier.size(14.dp),
        )

        if (track.durationMs > 0L) {
            Text(
                text = formatDurationMs(track.durationMs),
                color = palette.textMuted,
                style = TextStyle(
                    fontSize = 11.5.sp,
                    fontFeatureSettings = DesktopTabularNumsFeature,
                ),
            )
        } else if (unresolved) {
            QueuePlaceholderDuration(pulseAlpha = pulseAlpha)
        }
    }
}

@Composable
internal fun UpNextQueueRow(
    track: DesktopAudioTrack,
    services: DesktopAppServices,
    isDragging: Boolean,
    translationY: Float,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onPlay: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
    onDragStart: () -> Unit,
    onDragDelta: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var rowSelfFocused by remember { mutableStateOf(false) }
    var rowHasFocus by remember { mutableStateOf(false) }
    val showSelfFocus = isKeyboardFocusVisible(rowSelfFocused)
    val showRowFocus = isKeyboardFocusVisible(rowHasFocus)
    var menuExpanded by remember { mutableStateOf(false) }
    var handleCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var startRootY by remember { mutableFloatStateOf(0f) }
    var hasStartRootY by remember { mutableStateOf(false) }

    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDragDelta by rememberUpdatedState(onDragDelta)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
    val currentOnDragCancel by rememberUpdatedState(onDragCancel)

    val unresolved = remember(track) { isUnresolvedQueueTrack(track) }
    val accessibleName = remember(track) { queueTrackAccessibleName(track) }
    val pulseAlpha = if (unresolved) rememberQueuePlaceholderAlpha() else 1f
    val showActions = hovered || showRowFocus || isDragging || menuExpanded

    val bgColor = when {
        isDragging -> sidePanelPressedFill()
        showActions -> sidePanelHoverFill()
        else -> Color.Transparent
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(QUEUE_ROW_HEIGHT)
            .zIndex(if (isDragging) 1f else 0f)
            .graphicsLayer {
                this.translationY = translationY
                this.shadowElevation = if (isDragging && !palette.liteGpuMode) 8f else 0f
            }
            .onFocusChanged { focusState ->
                rowSelfFocused = focusState.isFocused
                rowHasFocus = focusState.hasFocus
            }
            .clip(SidePanelRowShape)
            .background(bgColor)
            .then(
                when {
                    showSelfFocus -> Modifier.border(2.dp, palette.accent, SidePanelRowShape)
                    isDragging -> Modifier.border(1.dp, Color.White.copy(alpha = 0.22f), SidePanelRowShape)
                    else -> Modifier
                },
            )
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onPlay,
            )
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (unresolved) {
            QueuePlaceholderArtwork(
                size = 40.dp,
                cornerRadius = SidePanelArtworkCorner,
                pulseAlpha = pulseAlpha,
            )
            QueuePlaceholderMeta(
                seedKey = track.id.ifBlank { track.uri },
                pulseAlpha = pulseAlpha,
                modifier = Modifier.weight(1f),
            )
        } else {
            DesktopTrackArtwork(
                coverUrl = track.coverUrl,
                localPath = track.localPath,
                services = services,
                size = 40.dp,
                cornerRadius = SidePanelArtworkCorner,
                contentDescription = "Artwork for ${track.title}",
                borderColor = Color.Transparent,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = track.title,
                    color = palette.textPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = track.artist.ifBlank { track.album }
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (showActions) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // Track root Y on the drag handle so layer translation never feeds back into pointer deltas.
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(SidePanelButtonShape)
                        .onGloballyPositioned { handleCoords = it }
                        .pointerHoverIcon(PointerIcon.Hand)
                        .pointerInput(track.id) {
                            var cumulativeDelta = 0f
                            detectVerticalDragGestures(
                                onDragStart = { offset ->
                                    val coords = handleCoords
                                    if (coords != null && coords.isAttached) {
                                        startRootY = coords.localToRoot(offset).y
                                        hasStartRootY = true
                                    } else {
                                        hasStartRootY = false
                                    }
                                    cumulativeDelta = 0f
                                    currentOnDragStart()
                                },
                                onVerticalDrag = { change, dragAmount ->
                                    change.consume()
                                    val coords = handleCoords
                                    cumulativeDelta = if (hasStartRootY && coords != null && coords.isAttached) {
                                        coords.localToRoot(change.position).y - startRootY
                                    } else {
                                        cumulativeDelta + dragAmount
                                    }
                                    currentOnDragDelta(cumulativeDelta)
                                },
                                onDragEnd = {
                                    hasStartRootY = false
                                    currentOnDragEnd()
                                },
                                onDragCancel = {
                                    hasStartRootY = false
                                    currentOnDragCancel()
                                },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DragHandle,
                        contentDescription = if (s.isRussian) {
                            "\u041F\u0435\u0440\u0435\u0442\u0430\u0449\u0438\u0442\u044C $accessibleName"
                        } else {
                            "Drag to reorder $accessibleName"
                        },
                        tint = if (isDragging) palette.textPrimary else palette.textSecondary,
                        modifier = Modifier.size(17.dp),
                    )
                }

                Box {
                    SidePanelIconButton(
                        icon = DesktopReveraIcons.More,
                        contentDescription = s.t("row.more_actions"),
                        onClick = { menuExpanded = true },
                        size = 32.dp,
                        iconSize = 17.dp,
                    )
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        containerColor = if (palette.isImmersive) palette.glassFill.copy(alpha = 0.94f) else palette.surfaceRaised,
                        shape = QueueMenuShape,
                        border = BorderStroke(0.5.dp, if (palette.isImmersive) palette.glassEdge else palette.border),
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (s.isRussian) "\u041F\u043E\u0434\u043D\u044F\u0442\u044C \u0432\u044B\u0448\u0435" else "Move up",
                                    color = if (canMoveUp) palette.textPrimary else palette.textMuted,
                                    fontSize = 12.5.sp,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.KeyboardArrowUp,
                                    contentDescription = null,
                                    tint = if (canMoveUp) palette.textSecondary else palette.textMuted,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                            enabled = canMoveUp,
                            onClick = {
                                menuExpanded = false
                                onMoveUp()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (s.isRussian) "\u041E\u043F\u0443\u0441\u0442\u0438\u0442\u044C \u043D\u0438\u0436\u0435" else "Move down",
                                    color = if (canMoveDown) palette.textPrimary else palette.textMuted,
                                    fontSize = 12.5.sp,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.KeyboardArrowDown,
                                    contentDescription = null,
                                    tint = if (canMoveDown) palette.textSecondary else palette.textMuted,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                            enabled = canMoveDown,
                            onClick = {
                                menuExpanded = false
                                onMoveDown()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (s.isRussian) "\u0423\u0434\u0430\u043B\u0438\u0442\u044C \u0438\u0437 \u043E\u0447\u0435\u0440\u0435\u0434\u0438" else "Remove from queue",
                                    color = palette.destructive,
                                    fontSize = 12.5.sp,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    tint = palette.destructive,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onRemove()
                            },
                        )
                    }
                }
            }
        } else if (track.durationMs > 0L) {
            Text(
                text = formatDurationMs(track.durationMs),
                color = palette.textMuted,
                style = TextStyle(
                    fontSize = 11.5.sp,
                    fontFeatureSettings = DesktopTabularNumsFeature,
                ),
            )
        } else if (unresolved) {
            QueuePlaceholderDuration(pulseAlpha = pulseAlpha)
        }
    }
}

@Composable
internal fun PreviousQueueRow(
    track: DesktopAudioTrack,
    services: DesktopAppServices,
    onPlay: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)
    val unresolved = remember(track) { isUnresolvedQueueTrack(track) }
    val pulseAlpha = if (unresolved) rememberQueuePlaceholderAlpha() else 1f

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SidePanelRowShape)
            .background(if (hovered || showFocus) sidePanelHoverFill() else Color.Transparent)
            .sidePanelFocusRing(focused, SidePanelRowShape, palette.accent)
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onPlay,
            )
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (unresolved) {
            QueuePlaceholderArtwork(
                size = 38.dp,
                cornerRadius = SidePanelArtworkCorner,
                pulseAlpha = pulseAlpha,
            )
            QueuePlaceholderMeta(
                seedKey = track.id.ifBlank { track.uri },
                pulseAlpha = pulseAlpha,
                compact = true,
                modifier = Modifier.weight(1f),
            )
        } else {
            DesktopTrackArtwork(
                coverUrl = track.coverUrl,
                localPath = track.localPath,
                services = services,
                size = 38.dp,
                cornerRadius = SidePanelArtworkCorner,
                contentDescription = "Artwork for ${track.title}",
                borderColor = Color.Transparent,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = track.title,
                    color = palette.textSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = track.artist.ifBlank { track.album }
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        color = palette.textMuted,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (track.durationMs > 0L) {
            Text(
                text = formatDurationMs(track.durationMs),
                color = palette.textMuted,
                style = TextStyle(
                    fontSize = 11.5.sp,
                    fontFeatureSettings = DesktopTabularNumsFeature,
                ),
            )
        } else if (unresolved) {
            QueuePlaceholderDuration(pulseAlpha = pulseAlpha)
        }
    }
}
