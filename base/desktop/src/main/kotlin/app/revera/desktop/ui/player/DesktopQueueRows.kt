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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.formatDurationMs

internal val QUEUE_ROW_HEIGHT = 58.dp
internal val QUEUE_ROW_SPACING = 4.dp

@Composable
internal fun NowPlayingQueueCard(
    track: DesktopAudioTrack,
    services: DesktopAppServices,
) {
    val palette = LocalReveraPalette.current
    val shape = RoundedCornerShape(10.dp)
    Surface(
        color = palette.surfaceRaised,
        shape = shape,
        border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DesktopTrackArtwork(
                coverUrl = track.coverUrl,
                localPath = track.localPath,
                services = services,
                size = 44.dp,
                cornerRadius = 6.dp,
                contentDescription = "Now playing artwork for ${track.title}",
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    color = palette.accent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track.artist.ifBlank { track.album },
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = formatDurationMs(track.durationMs),
                color = palette.textMuted,
                fontSize = 11.sp,
            )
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
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var handleCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var startRootY by remember { mutableFloatStateOf(0f) }
    var hasStartRootY by remember { mutableStateOf(false) }

    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDragDelta by rememberUpdatedState(onDragDelta)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
    val currentOnDragCancel by rememberUpdatedState(onDragCancel)

    val shape = RoundedCornerShape(8.dp)
    val bgColor = when {
        isDragging -> palette.surfaceHover
        hovered -> palette.surfaceRaised
        else -> Color.Transparent
    }
    val borderColor = if (isDragging) palette.accent else Color.Transparent

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(QUEUE_ROW_HEIGHT)
            .zIndex(if (isDragging) 1f else 0f)
            .graphicsLayer {
                this.translationY = translationY
                this.shadowElevation = if (isDragging) 10f else 0f
            }
            .clip(shape)
            .background(bgColor)
            .border(1.dp, borderColor, shape)
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onPlay,
            )
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Track root Y on the drag handle so layer translation never feeds back into pointer deltas.
        Box(
            modifier = Modifier
                .size(26.dp)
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
                contentDescription = "Drag to reorder ${track.title}",
                tint = if (isDragging || hovered) palette.textSecondary else palette.textMuted.copy(alpha = 0.65f),
                modifier = Modifier.size(18.dp),
            )
        }

        DesktopTrackArtwork(
            coverUrl = track.coverUrl,
            localPath = track.localPath,
            services = services,
            size = 38.dp,
            cornerRadius = 5.dp,
            contentDescription = "Artwork for ${track.title}",
        )

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.artist.ifBlank { track.album },
                color = palette.textSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            DesktopIconButton(
                icon = Icons.Rounded.KeyboardArrowUp,
                contentDescription = "Move ${track.title} up",
                onClick = onMoveUp,
                enabled = canMoveUp,
                size = 24.dp,
                iconSize = 16.dp,
                tint = if (hovered) palette.textSecondary else palette.textMuted.copy(alpha = 0.6f),
            )
            DesktopIconButton(
                icon = Icons.Rounded.KeyboardArrowDown,
                contentDescription = "Move ${track.title} down",
                onClick = onMoveDown,
                enabled = canMoveDown,
                size = 24.dp,
                iconSize = 16.dp,
                tint = if (hovered) palette.textSecondary else palette.textMuted.copy(alpha = 0.6f),
            )
            DesktopIconButton(
                icon = Icons.Rounded.DeleteOutline,
                contentDescription = "Remove ${track.title} from queue",
                onClick = onRemove,
                size = 24.dp,
                iconSize = 15.dp,
                tint = if (hovered) palette.destructive else palette.textMuted.copy(alpha = 0.6f),
            )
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
    val shape = RoundedCornerShape(8.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (hovered) palette.surfaceRaised else Color.Transparent)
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
        DesktopTrackArtwork(
            coverUrl = track.coverUrl,
            localPath = track.localPath,
            services = services,
            size = 34.dp,
            cornerRadius = 5.dp,
            contentDescription = "Artwork for ${track.title}",
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                color = palette.textSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.artist.ifBlank { track.album },
                color = palette.textMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(4.dp))
        Text(
            text = formatDurationMs(track.durationMs),
            color = palette.textMuted,
            fontSize = 11.sp,
        )
    }
}
