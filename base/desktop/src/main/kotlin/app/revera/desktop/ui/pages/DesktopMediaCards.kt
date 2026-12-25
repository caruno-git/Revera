/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

internal val LIKED_SONGS_ACCENT = Color(0xFF5D3AF2)

@Composable
fun DesktopLikedSongsCover(
    size: Dp,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(8.dp),
) {
    val gradient = remember {
        Brush.linearGradient(colors = listOf(Color(0xFF450AF5), Color(0xFF7B61FF), Color(0xFF9EE6CF)))
    }
    Box(
        modifier = modifier.size(size).clip(shape).background(gradient),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.Favorite,
            contentDescription = "Liked Songs",
            tint = Color.White,
            modifier = Modifier.size((size * 0.44f).coerceIn(18.dp, 88.dp)),
        )
    }
}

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
    val bitmap = rememberDesktopArtwork(coverUrl = coverUrl, localPath = localPath, services = services)
    val monogram = remember(fallbackLabel) { buildMonogram(fallbackLabel) }
    val tileTint = remember(fallbackLabel, palette.surfaceRaised) { monogramBackground(fallbackLabel, palette.surfaceRaised) }

    Box(modifier = modifier.clip(shape).background(tileTint), contentAlignment = Alignment.Center) {
        when {
            bitmap != null -> Image(
                bitmap = bitmap,
                contentDescription = fallbackLabel.ifBlank { "Cover artwork" },
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            monogram.isNotEmpty() -> Text(monogram, color = palette.textSecondary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            else -> Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(22.dp))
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
    val isArtist = item.kind == MediaKind.ARTIST
    val isLiked = item.uri == LIKED_SONGS_URI
    val coverShape = if (isArtist) CircleShape else RoundedCornerShape(if (palette.isImmersive) 12.dp else 8.dp)
    val cardShape = RoundedCornerShape(if (palette.isImmersive) 14.dp else 10.dp)

    val cardBg by animateColorAsState(
        targetValue = when {
            palette.isImmersive && hovered -> palette.glassFill.copy(alpha = 0.86f)
            palette.isImmersive -> palette.glassFill.copy(alpha = 0.48f)
            hovered -> palette.surfaceHover
            else -> palette.surface
        },
        animationSpec = tween(160),
        label = "mediaCardBg",
    )
    val fabProgress by animateFloatAsState(
        targetValue = if (hovered) 1f else 0f,
        animationSpec = tween(170),
        label = "mediaCardFab",
    )

    val contextMenuItems = remember(item.uri, item.kind, isPinned, onTogglePin) {
        buildList {
            add(ContextMenuItem("Play") { onPlay() })
            if (item.kind != MediaKind.TRACK && item.kind != MediaKind.EPISODE) {
                add(ContextMenuItem("Open ${mediaKindLabel(item.kind)}") { onClick() })
            }
            if (onTogglePin != null) {
                add(ContextMenuItem(if (isPinned) "Unpin Playlist" else "Pin Playlist") { onTogglePin() })
            }
            add(ContextMenuItem("Copy URI") { copyToDesktopClipboard(item.uri) })
        }
    }

    Box(modifier = modifier) {
        ContextMenuArea(items = { contextMenuItems }) {
            Column(
                horizontalAlignment = if (isArtist) Alignment.CenterHorizontally else Alignment.Start,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(cardBg)
                    .hoverable(interaction)
                    .clickable(onClick = onClick)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .padding(12.dp),
            ) {
            Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
                val artModifier = Modifier.fillMaxSize().shadow(if (hovered) 10.dp else 4.dp, coverShape)
                if (isLiked) {
                    DesktopLikedSongsCover(size = 156.dp, shape = coverShape, modifier = artModifier)
                } else {
                    DesktopArtworkBox(
                        coverUrl = item.imageUrl,
                        localPath = localCoverPath,
                        services = services,
                        fallbackLabel = item.title,
                        shape = coverShape,
                        modifier = artModifier,
                    )
                }
                if (onTogglePin != null && (hovered || isPinned)) {
                    Surface(
                        onClick = onTogglePin,
                        shape = CircleShape,
                        color = if (isPinned) palette.accent else palette.page.copy(alpha = 0.84f),
                        contentColor = if (isPinned) palette.onAccent else palette.textPrimary,
                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(28.dp).pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.PushPin, if (isPinned) "Unpin playlist" else "Pin playlist", modifier = Modifier.size(15.dp))
                        }
                    }
                }
                if (fabProgress > 0.02f) {
                    Surface(
                        onClick = onPlay,
                        shape = CircleShape,
                        color = palette.accent,
                        contentColor = palette.onAccent,
                        shadowElevation = 8.dp,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp)
                            .size(44.dp)
                            .graphicsLayer {
                                alpha = fabProgress
                                translationY = (1f - fabProgress) * 10f
                                scaleX = 0.90f + 0.10f * fabProgress
                                scaleY = 0.90f + 0.10f * fabProgress
                            }
                            .pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.PlayArrow, "Play ${item.title}", tint = Color.Black, modifier = Modifier.size(24.dp))
                        }
                    }
                }
            }

            Spacer(Modifier.height(11.dp))
            Text(
                text = item.title,
                color = palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                textAlign = if (isArtist) TextAlign.Center else TextAlign.Start,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = item.subtitle?.takeIf { it.isNotBlank() } ?: mediaKindLabel(item.kind),
                color = palette.textSecondary,
                fontSize = 12.sp,
                textAlign = if (isArtist) TextAlign.Center else TextAlign.Start,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 16.sp,
                modifier = Modifier.fillMaxWidth(),
            )
            }
        }
    }
}

@Composable
fun DesktopShortcutTile(
    item: DesktopMediaItem,
    services: DesktopAppServices,
    onClick: () -> Unit,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
    onHoverTint: ((Color?) -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val isLiked = item.uri == LIKED_SONGS_URI
    val bitmap = if (isLiked) null else rememberDesktopArtwork(coverUrl = item.imageUrl, localPath = null, services = services)
    val extractedTint = remember(item.uri, bitmap, isLiked) {
        if (isLiked) LIKED_SONGS_ACCENT else DesktopArtworkLoader.extractAccentColor(item.uri, bitmap)
    }

    LaunchedEffect(hovered, extractedTint, onHoverTint) {
        if (hovered && onHoverTint != null) onHoverTint(extractedTint)
    }

    val tileBg by animateColorAsState(
        targetValue = when {
            palette.isImmersive && hovered -> palette.glassFill.copy(alpha = 0.85f)
            palette.isImmersive -> palette.glassFill.copy(alpha = 0.55f)
            hovered -> Color.White.copy(alpha = 0.16f)
            else -> Color.White.copy(alpha = 0.08f)
        },
        animationSpec = tween(150),
        label = "shortcutTileBg",
    )
    val fabAlpha by animateFloatAsState(targetValue = if (hovered) 1f else 0f, animationSpec = tween(150), label = "shortcutFab")
    val contextItems = remember(item.uri) {
        listOf(
            ContextMenuItem("Play") { onPlay() },
            ContextMenuItem("Open") { onClick() },
            ContextMenuItem("Copy URI") { copyToDesktopClipboard(item.uri) },
        )
    }

    Box(modifier = modifier) {
        ContextMenuArea(items = { contextItems }) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(tileBg)
                    .hoverable(interaction)
                    .clickable(onClick = onClick)
                    .pointerHoverIcon(PointerIcon.Hand),
                verticalAlignment = Alignment.CenterVertically,
            ) {
            val leftShape = RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp)
            if (isLiked) {
                DesktopLikedSongsCover(size = 56.dp, shape = leftShape)
            } else {
                DesktopArtworkBox(item.imageUrl, null, services, item.title, Modifier.size(56.dp), leftShape)
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = item.title,
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 6.dp),
            )
            if (fabAlpha > 0.02f) {
                Surface(
                    onClick = onPlay,
                    shape = CircleShape,
                    color = palette.accent,
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .padding(end = 10.dp)
                        .size(36.dp)
                        .graphicsLayer {
                            alpha = fabAlpha
                            scaleX = 0.88f + 0.12f * fabAlpha
                            scaleY = 0.88f + 0.12f * fabAlpha
                        }
                        .pointerHoverIcon(PointerIcon.Hand),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.PlayArrow, "Play ${item.title}", tint = Color.Black, modifier = Modifier.size(20.dp))
                    }
                }
            }
            }
        }
    }
}

@Composable
internal fun DesktopHorizontalShelf(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    contentSpacing: Dp = 14.dp,
    content: LazyListScope.() -> Unit,
) {
    val palette = LocalReveraPalette.current
    val rowState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val hoverInteraction = remember { MutableInteractionSource() }
    val shelfHovered by hoverInteraction.collectIsHoveredAsState()
    val canScrollBackward by remember(rowState) { derivedStateOf { rowState.canScrollBackward } }
    val canScrollForward by remember(rowState) { derivedStateOf { rowState.canScrollForward } }

    Column(modifier = modifier.fillMaxWidth().hoverable(hoverInteraction), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DesktopSectionHeader(title = title, subtitle = subtitle, trailing = trailing)
        Box(modifier = Modifier.fillMaxWidth()) {
            LazyRow(
                state = rowState,
                horizontalArrangement = Arrangement.spacedBy(contentSpacing),
                contentPadding = PaddingValues(end = 8.dp),
                modifier = Modifier.fillMaxWidth(),
                content = content,
            )
            androidx.compose.animation.AnimatedVisibility(
                visible = shelfHovered && canScrollBackward,
                enter = fadeIn(tween(140)),
                exit = fadeOut(tween(140)),
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 4.dp),
            ) {
                Surface(
                    onClick = { scope.launch { rowState.animateScrollToItem((rowState.firstVisibleItemIndex - 3).coerceAtLeast(0)) } },
                    shape = CircleShape,
                    color = palette.page.copy(alpha = 0.88f),
                    shadowElevation = 6.dp,
                    modifier = Modifier.size(36.dp).pointerHoverIcon(PointerIcon.Hand),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Scroll $title left", tint = palette.textPrimary, modifier = Modifier.size(22.dp))
                    }
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = shelfHovered && canScrollForward,
                enter = fadeIn(tween(140)),
                exit = fadeOut(tween(140)),
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 4.dp),
            ) {
                Surface(
                    onClick = { scope.launch { rowState.animateScrollToItem(rowState.firstVisibleItemIndex + 3) } },
                    shape = CircleShape,
                    color = palette.page.copy(alpha = 0.88f),
                    shadowElevation = 6.dp,
                    modifier = Modifier.size(36.dp).pointerHoverIcon(PointerIcon.Hand),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Scroll $title right", tint = palette.textPrimary, modifier = Modifier.size(22.dp))
                    }
                }
            }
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
    Box(modifier = modifier.fillMaxWidth().padding(vertical = 36.dp, horizontal = 24.dp), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (palette.isImmersive) palette.glassFill.copy(alpha = 0.65f) else palette.surface)
                .padding(horizontal = 28.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(icon, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(30.dp))
            Spacer(Modifier.height(12.dp))
            Text(title, color = palette.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            Text(detail, color = palette.textSecondary, fontSize = 13.sp, lineHeight = 19.sp, textAlign = TextAlign.Center)
            if ((actionLabel != null && onAction != null) || (secondaryActionLabel != null && onSecondaryAction != null)) {
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (actionLabel != null && onAction != null) DesktopPrimaryButton(label = actionLabel, onClick = onAction)
                    if (secondaryActionLabel != null && onSecondaryAction != null) {
                        DesktopSecondaryButton(label = secondaryActionLabel, onClick = onSecondaryAction)
                    }
                }
            }
        }
    }
}

@Composable
fun DesktopLoadingState(label: String, modifier: Modifier = Modifier, detail: String? = null) {
    val palette = LocalReveraPalette.current
    Box(modifier = modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(color = palette.accent, trackColor = palette.surfaceRaised, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
            Text(label, color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            if (!detail.isNullOrBlank()) {
                Text(detail, color = palette.textSecondary, fontSize = 12.sp, textAlign = TextAlign.Center)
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
    Box(modifier = modifier.fillMaxWidth().padding(vertical = 36.dp, horizontal = 24.dp), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .widthIn(max = 500.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(palette.destructive.copy(alpha = 0.10f))
                .padding(horizontal = 28.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = palette.destructive, modifier = Modifier.size(30.dp))
            Spacer(Modifier.height(10.dp))
            Text(title, color = palette.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            Text(
                text = message.ifBlank { "The request did not complete. Check your connection and try again." },
                color = palette.textSecondary,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                DesktopPrimaryButton(label = retryLabel, icon = Icons.Rounded.Refresh, onClick = onRetry)
                if (secondaryLabel != null && onSecondary != null) {
                    DesktopSecondaryButton(label = secondaryLabel, onClick = onSecondary)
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

private fun monogramBackground(label: String, fallback: Color): Color =
    if (label.isBlank()) fallback else MONOGRAM_TINTS[abs(label.hashCode()) % MONOGRAM_TINTS.size]
