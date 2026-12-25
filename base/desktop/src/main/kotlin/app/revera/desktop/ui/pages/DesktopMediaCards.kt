/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.sizeIn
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
import androidx.compose.material.icons.rounded.MusicNote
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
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
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraHoverLift
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.launch
import kotlin.math.abs

internal val LIKED_SONGS_ACCENT = Color(0xFFFF4F7B)
private val DefaultArtworkShape = RoundedCornerShape(8.dp)
private val ImmersiveCardCoverShape = RoundedCornerShape(12.dp)
private val ClassicMediaCardShape = RoundedCornerShape(10.dp)
private val ImmersiveMediaCardShape = RoundedCornerShape(14.dp)
private val MediaCardFabShape = RoundedCornerShape(12.dp)
private val ClassicShortcutTileShape = RoundedCornerShape(6.dp)
private val ImmersiveShortcutTileShape = RoundedCornerShape(10.dp)
private val ClassicShortcutArtShape = RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp)
private val ImmersiveShortcutArtShape = RoundedCornerShape(topStart = 10.dp, bottomStart = 10.dp)
private val FeedbackCardShape = RoundedCornerShape(14.dp)
private val LikedSongsGradientBrush = Brush.linearGradient(listOf(Color(0xFF1C161B), Color(0xFF110E12)))
private val LikedSongsBorderColor = LIKED_SONGS_ACCENT.copy(alpha = 0.28f)
private val FallbackArtworkIconTint = Color.White.copy(alpha = 0.62f)
private val ImmersiveCardHoverWash = Color.White.copy(alpha = 0.06f)

@Composable
fun DesktopLikedSongsCover(
    size: Dp,
    modifier: Modifier = Modifier,
    shape: Shape = DefaultArtworkShape,
) {
    // Deep obsidian editorial tile with subtle rose edge gives Liked Songs a distinct Revera mark.
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(LikedSongsGradientBrush)
            .border(width = 1.dp, color = LikedSongsBorderColor, shape = shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = DesktopReveraIcons.FavoriteFilled,
            contentDescription = "Liked Songs",
            tint = LIKED_SONGS_ACCENT,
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
    shape: Shape = DefaultArtworkShape,
    fallbackKind: MediaKind? = null,
) {
    val palette = LocalReveraPalette.current
    val bitmap = rememberDesktopArtwork(coverUrl = coverUrl, localPath = localPath, services = services)
    val gradientColors = remember(fallbackLabel, palette.surfaceRaised) { fallbackArtworkGradient(fallbackLabel, palette.surfaceRaised) }
    val gradientBrush = remember(gradientColors) { Brush.linearGradient(gradientColors) }
    val fallbackIcon = remember(fallbackKind) { fallbackArtworkIcon(fallbackKind) }

    Box(modifier = modifier.clip(shape).background(gradientBrush), contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = fallbackLabel.ifBlank { "Cover artwork" },
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.High,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = fallbackIcon,
                contentDescription = null,
                tint = FallbackArtworkIconTint,
                modifier = Modifier.fillMaxSize(0.42f).sizeIn(minWidth = 18.dp, minHeight = 18.dp, maxWidth = 68.dp, maxHeight = 68.dp),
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
    val isArtist = item.kind == MediaKind.ARTIST
    val isLiked = item.uri == LIKED_SONGS_URI
    val coverShape = when {
        isArtist -> CircleShape
        palette.isImmersive -> ImmersiveCardCoverShape
        else -> DefaultArtworkShape
    }
    val cardShape = if (palette.isImmersive) ImmersiveMediaCardShape else ClassicMediaCardShape
    val cardBg by animateColorAsState(
        targetValue = when {
            hovered && palette.isImmersive -> ImmersiveCardHoverWash
            hovered -> palette.surfaceHover
            else -> Color.Transparent
        },
        animationSpec = tween(150),
        label = "mediaCardBg",
    )
    val fabProgress by animateFloatAsState(
        targetValue = if (hovered) 1f else 0f,
        animationSpec = if (palette.liteGpuMode) snap() else spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow),
        label = "mediaCardFab",
    )
    val latestOnClick by rememberUpdatedState(onClick)
    val latestOnPlay by rememberUpdatedState(onPlay)
    val latestOnTogglePin by rememberUpdatedState(onTogglePin)
    val hasPinHandler = onTogglePin != null
    val contextMenuItems = remember(item.uri, item.kind, isPinned, hasPinHandler) {
        buildList {
            add(ContextMenuItem("Play") { latestOnPlay() })
            if (item.kind != MediaKind.TRACK && item.kind != MediaKind.EPISODE) {
                add(ContextMenuItem("Open ${mediaKindLabel(item.kind)}") { latestOnClick() })
            }
            if (hasPinHandler) {
                add(ContextMenuItem(if (isPinned) "Unpin Playlist" else "Pin Playlist") { latestOnTogglePin?.invoke() })
            }
            add(ContextMenuItem("Copy URI") { copyToDesktopClipboard(item.uri) })
        }
    }
    val contextItemsProvider = remember(contextMenuItems) { { contextMenuItems } }
    // Borderless covers sit directly on the ground plane; a quiet wash appears only on hover.
    val surfaceModifier = Modifier.clip(cardShape).background(cardBg)

    Box(modifier = modifier) {
        ContextMenuArea(items = contextItemsProvider) {
            Column(
                horizontalAlignment = if (isArtist) Alignment.CenterHorizontally else Alignment.Start,
                modifier = Modifier
                    .fillMaxWidth()
                    .reveraHoverLift(hovered = hovered, hoverScale = 1.015f, liteGpuMode = palette.liteGpuMode)
                    .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
                    .then(surfaceModifier)
                    .hoverable(interaction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .padding(6.dp),
            ) {
                Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
                    val artMod = Modifier.fillMaxSize()
                    if (isLiked) {
                        DesktopLikedSongsCover(size = 156.dp, shape = coverShape, modifier = artMod)
                    } else {
                        DesktopArtworkBox(item.imageUrl, localCoverPath, services, item.title, artMod, coverShape, item.kind)
                    }
                    if (onTogglePin != null && (hovered || isPinned)) {
                        Surface(
                            shape = CircleShape,
                            color = if (isPinned) Color.White else palette.page.copy(alpha = 0.84f),
                            contentColor = if (isPinned) Color(0xFF0A0A0D) else palette.textPrimary,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(6.dp)
                                .size(28.dp)
                                .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onTogglePin)
                                .pointerHoverIcon(PointerIcon.Hand),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.PushPin, if (isPinned) "Unpin playlist" else "Pin playlist", modifier = Modifier.size(15.dp))
                            }
                        }
                    }
                    if (fabProgress > 0.02f) {
                        Surface(
                            shape = MediaCardFabShape,
                            color = palette.accent,
                            contentColor = palette.onAccent,
                            shadowElevation = 8.dp,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(8.dp)
                                .size(44.dp)
                                .graphicsLayer {
                                    alpha = fabProgress.coerceIn(0f, 1f)
                                    translationY = (1f - fabProgress) * 14f
                                    val s = 0.84f + 0.16f * fabProgress
                                    scaleX = s
                                    scaleY = s
                                }
                                .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onPlay)
                                .pointerHoverIcon(PointerIcon.Hand),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(DesktopReveraIcons.Play, "Play ${item.title}", tint = palette.onAccent, modifier = Modifier.size(22.dp))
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

    val tileShape = if (palette.isImmersive) ImmersiveShortcutTileShape else ClassicShortcutTileShape
    val leftShape = if (palette.isImmersive) ImmersiveShortcutArtShape else ClassicShortcutArtShape
    val tileBg by animateColorAsState(
        targetValue = if (hovered) palette.surfaceHover else palette.surfaceRaised,
        animationSpec = tween(140),
        label = "shortcutTileBg",
    )
    val fabProgress by animateFloatAsState(
        targetValue = if (hovered) 1f else 0f,
        animationSpec = if (palette.liteGpuMode) snap() else spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow),
        label = "shortcutFab",
    )
    val latestOnClick by rememberUpdatedState(onClick)
    val latestOnPlay by rememberUpdatedState(onPlay)
    val contextItems = remember(item.uri) {
        listOf(
            ContextMenuItem("Play") { latestOnPlay() },
            ContextMenuItem("Open") { latestOnClick() },
            ContextMenuItem("Copy URI") { copyToDesktopClipboard(item.uri) },
        )
    }
    val contextItemsProvider = remember(contextItems) { { contextItems } }
    val surfaceModifier = Modifier.clip(tileShape).background(tileBg)

    Box(modifier = modifier) {
        ContextMenuArea(items = contextItemsProvider) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .reveraHoverLift(hovered = hovered, hoverScale = 1.022f, liteGpuMode = palette.liteGpuMode)
                    .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
                    .then(surfaceModifier)
                    .hoverable(interaction)
                    .pointerHoverIcon(PointerIcon.Hand),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isLiked) {
                    DesktopLikedSongsCover(size = 56.dp, shape = leftShape)
                } else {
                    DesktopArtworkBox(item.imageUrl, null, services, item.title, Modifier.size(56.dp), leftShape, item.kind)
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
                if (fabProgress > 0.02f) {
                    Surface(
                        shape = CircleShape,
                        color = palette.accent,
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .padding(end = 10.dp)
                            .size(36.dp)
                            .graphicsLayer {
                                alpha = fabProgress.coerceIn(0f, 1f)
                                val s = 0.84f + 0.16f * fabProgress
                                scaleX = s
                                scaleY = s
                            }
                            .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onPlay)
                            .pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(DesktopReveraIcons.Play, "Play ${item.title}", tint = palette.onAccent, modifier = Modifier.size(18.dp))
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
    val rowState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val hoverInteraction = remember { MutableInteractionSource() }
    val shelfHovered by hoverInteraction.collectIsHoveredAsState()
    val canScrollBackward by remember(rowState) { derivedStateOf { rowState.canScrollBackward } }
    val canScrollForward by remember(rowState) { derivedStateOf { rowState.canScrollForward } }
    val scrollBackward: () -> Unit = remember(scope, rowState) {
        {
            scope.launch { rowState.animateScrollToItem((rowState.firstVisibleItemIndex - 3).coerceAtLeast(0)) }
        }
    }
    val scrollForward: () -> Unit = remember(scope, rowState) {
        {
            scope.launch { rowState.animateScrollToItem(rowState.firstVisibleItemIndex + 3) }
        }
    }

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
                ShelfScrollArrow(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Scroll $title left", scrollBackward)
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = shelfHovered && canScrollForward,
                enter = fadeIn(tween(140)),
                exit = fadeOut(tween(140)),
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 4.dp),
            ) {
                ShelfScrollArrow(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Scroll $title right", scrollForward)
            }
        }
    }
}

@Composable
private fun ShelfScrollArrow(icon: ImageVector, contentDescription: String, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val baseMod = Modifier
        .size(36.dp)
        .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
        .shadow(6.dp, CircleShape)
        .clip(CircleShape)
        .background(palette.surfaceRaised.copy(alpha = 0.94f))
        .pointerHoverIcon(PointerIcon.Hand)
    Box(modifier = baseMod, contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription, tint = palette.textPrimary, modifier = Modifier.size(22.dp))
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
    val cardMod = Modifier.clip(FeedbackCardShape).background(palette.surface)
    Box(modifier = modifier.fillMaxWidth().padding(vertical = 36.dp, horizontal = 24.dp), contentAlignment = Alignment.Center) {
        Column(modifier = Modifier.widthIn(max = 460.dp).then(cardMod).padding(horizontal = 28.dp, vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(30.dp))
            Spacer(Modifier.height(12.dp))
            Text(title, color = palette.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            Text(detail, color = palette.textSecondary, fontSize = 13.sp, lineHeight = 19.sp, textAlign = TextAlign.Center)
            if ((actionLabel != null && onAction != null) || (secondaryActionLabel != null && onSecondaryAction != null)) {
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (actionLabel != null && onAction != null) DesktopPrimaryButton(label = actionLabel, onClick = onAction)
                    if (secondaryActionLabel != null && onSecondaryAction != null) DesktopSecondaryButton(label = secondaryActionLabel, onClick = onSecondaryAction)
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
            if (!detail.isNullOrBlank()) Text(detail, color = palette.textSecondary, fontSize = 12.sp, textAlign = TextAlign.Center)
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
            modifier = Modifier.widthIn(max = 500.dp).clip(FeedbackCardShape).background(palette.destructive.copy(alpha = 0.10f)).padding(horizontal = 28.dp, vertical = 24.dp),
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
                if (secondaryLabel != null && onSecondary != null) DesktopSecondaryButton(label = secondaryLabel, onClick = onSecondary)
            }
        }
    }
}

private val FALLBACK_GRADIENTS = listOf(
    listOf(Color(0xFF0E4D64), Color(0xFF1D9A6C)),
    listOf(Color(0xFF3E2470), Color(0xFFB4436C)),
    listOf(Color(0xFF7B2D26), Color(0xFFD97236)),
    listOf(Color(0xFF1A3A6E), Color(0xFF2E86AB)),
    listOf(Color(0xFF4F3422), Color(0xFFC5944E)),
    listOf(Color(0xFF14453D), Color(0xFF35A29F)),
)

private fun fallbackArtworkGradient(label: String, fallback: Color): List<Color> =
    if (label.isBlank()) listOf(fallback, fallback.copy(alpha = 0.72f))
    else FALLBACK_GRADIENTS[abs(label.hashCode()) % FALLBACK_GRADIENTS.size]

private fun fallbackArtworkIcon(kind: MediaKind?): ImageVector = when (kind) {
    MediaKind.ARTIST -> DesktopReveraIcons.Artists
    MediaKind.ALBUM -> DesktopReveraIcons.Albums
    MediaKind.PLAYLIST, MediaKind.COLLECTION, MediaKind.FOLDER -> DesktopReveraIcons.Playlists
    MediaKind.SHOW, MediaKind.EPISODE -> DesktopReveraIcons.Podcasts
    else -> DesktopReveraIcons.ReveraLogo
}
