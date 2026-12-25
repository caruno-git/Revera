/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.rememberDesktopArtwork
import java.util.Locale
import kotlin.math.abs

@Composable
fun DesktopArtworkBox(
    coverUrl: String?,
    localPath: String?,
    services: DesktopAppServices,
    fallbackLabel: String,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(8.dp),
) {
    val palette = LocalReveraPalette.current
    val bitmap = rememberDesktopArtwork(
        coverUrl = coverUrl,
        localPath = localPath,
        services = services,
    )
    val monogram = remember(fallbackLabel) { buildMonogram(fallbackLabel) }
    val tileTint = remember(fallbackLabel, palette.surfaceRaised) {
        monogramBackground(fallbackLabel, palette.surfaceRaised)
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(tileTint)
            .border(1.dp, palette.border.copy(alpha = 0.55f), shape),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = fallbackLabel.ifBlank { "Cover artwork" },
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (monogram.isNotEmpty()) {
            Text(
                text = monogram,
                color = palette.textSecondary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
fun DesktopMediaCard(
    item: DesktopMediaItem,
    services: DesktopAppServices,
    onClick: () -> Unit,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
    localCoverPath: String? = null,
    isPinned: Boolean = false,
    onTogglePin: (() -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val coverShape = if (item.kind == MediaKind.ARTIST) CircleShape else RoundedCornerShape(8.dp)

    val contextMenuItems = remember(item.uri, item.kind, isPinned, onTogglePin) {
        buildList {
            add(ContextMenuItem("Play") { onPlay() })
            if (item.kind != MediaKind.TRACK && item.kind != MediaKind.EPISODE) {
                add(ContextMenuItem("Open ${mediaKindLabel(item.kind)}") { onClick() })
            }
            if (onTogglePin != null) {
                add(ContextMenuItem(if (isPinned) "Unpin Playlist" else "Pin Playlist") { onTogglePin() })
            }
        }
    }

    ContextMenuArea(items = { contextMenuItems }) {
        Column(
            modifier = modifier
                .clip(RoundedCornerShape(10.dp))
                .background(if (hovered) palette.surfaceHover else palette.surface)
                .border(
                    width = 1.dp,
                    color = if (hovered) palette.border else palette.border.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(10.dp),
                )
                .hoverable(interaction)
                .clickable(onClick = onClick)
                .pointerHoverIcon(PointerIcon.Hand)
                .padding(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f),
            ) {
                DesktopArtworkBox(
                    coverUrl = item.imageUrl,
                    localPath = localCoverPath,
                    services = services,
                    fallbackLabel = item.title,
                    shape = coverShape,
                    modifier = Modifier.fillMaxSize(),
                )
                if (onTogglePin != null && (hovered || isPinned)) {
                    Surface(
                        onClick = onTogglePin,
                        shape = CircleShape,
                        color = if (isPinned) palette.accent else palette.page.copy(alpha = 0.85f),
                        contentColor = if (isPinned) palette.onAccent else palette.textPrimary,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(28.dp)
                            .pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.PushPin,
                                contentDescription = if (isPinned) "Unpin playlist" else "Pin playlist",
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                }
                if (hovered) {
                    Surface(
                        onClick = onPlay,
                        shape = CircleShape,
                        color = palette.accent,
                        contentColor = palette.onAccent,
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp)
                            .size(40.dp)
                            .pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Play ${item.title}",
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Text(
                text = item.title,
                color = palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val subtitleText = item.subtitle?.takeIf { it.isNotBlank() } ?: mediaKindLabel(item.kind)
            Spacer(Modifier.height(3.dp))
            Text(
                text = subtitleText,
                color = palette.textSecondary,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 16.sp,
            )
        }
    }
}

@Composable
fun DesktopEmptyState(
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    icon: ImageVector = Icons.Rounded.MusicNote,
) {
    val palette = LocalReveraPalette.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 36.dp, horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                .padding(horizontal = 28.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = title,
                color = palette.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = detail,
                color = palette.textSecondary,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center,
            )
            if ((actionLabel != null && onAction != null) || (secondaryActionLabel != null && onSecondaryAction != null)) {
                Spacer(Modifier.height(18.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (actionLabel != null && onAction != null) {
                        DesktopPrimaryButton(label = actionLabel, onClick = onAction)
                    }
                    if (secondaryActionLabel != null && onSecondaryAction != null) {
                        DesktopSecondaryButton(label = secondaryActionLabel, onClick = onSecondaryAction)
                    }
                }
            }
        }
    }
}

@Composable
fun DesktopLoadingState(
    label: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
) {
    val palette = LocalReveraPalette.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 48.dp, horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CircularProgressIndicator(
                color = palette.accent,
                trackColor = palette.surfaceRaised,
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(28.dp),
            )
            Text(
                text = label,
                color = palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            if (!detail.isNullOrBlank()) {
                Text(
                    text = detail,
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
fun DesktopErrorState(
    title: String,
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    retryLabel: String = "Retry",
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 36.dp, horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 500.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(palette.surface)
                .border(1.dp, palette.destructive.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                .padding(horizontal = 26.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = palette.destructive,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = title,
                color = palette.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = message.ifBlank { "The request did not complete. Check your connection and try again." },
                color = palette.textSecondary,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DesktopPrimaryButton(
                    label = retryLabel,
                    icon = Icons.Rounded.Refresh,
                    onClick = onRetry,
                )
                if (secondaryLabel != null && onSecondary != null) {
                    DesktopSecondaryButton(
                        label = secondaryLabel,
                        onClick = onSecondary,
                    )
                }
            }
        }
    }
}

private fun buildMonogram(label: String): String {
    val words = label.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return ""
    return when (words.size) {
        1 -> words[0].take(2).uppercase(Locale.ROOT)
        else -> "${words[0].first()}${words[1].first()}".uppercase(Locale.ROOT)
    }
}

private val MONOGRAM_TINTS = listOf(
    Color(0xFF1F272B),
    Color(0xFF23252D),
    Color(0xFF282328),
    Color(0xFF222A25),
    Color(0xFF2A261F),
    Color(0xFF1E262E),
)

private fun monogramBackground(label: String, fallback: Color): Color {
    if (label.isBlank()) return fallback
    val index = abs(label.hashCode()) % MONOGRAM_TINTS.size
    return MONOGRAM_TINTS[index]
}
