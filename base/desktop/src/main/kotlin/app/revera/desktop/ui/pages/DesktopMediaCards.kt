/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.copyToDesktopClipboard
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.delay
import kotlin.math.abs

internal val LIKED_SONGS_ACCENT = Color(0xFFFF4F7B)
private val DefaultArtworkShape = RoundedCornerShape(10.dp)
private val MediaCardShape = RoundedCornerShape(12.dp)
private val MediaCardCoverShape = RoundedCornerShape(10.dp)
private val ShortcutTileShape = RoundedCornerShape(10.dp)
private val ShortcutArtShape = RoundedCornerShape(8.dp)
private val LikedSongsGradientBrush = Brush.linearGradient(listOf(Color(0xFF281720), Color(0xFF140F15)))
private val LikedSongsBorderColor = LIKED_SONGS_ACCENT.copy(alpha = 0.24f)
private val FallbackArtworkIconTint = Color.White.copy(alpha = 0.62f)

@Composable
fun DesktopLikedSongsCover(
    size: Dp,
    modifier: Modifier = Modifier,
    shape: Shape = DefaultArtworkShape,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(LikedSongsGradientBrush)
            .then(if (palette.isAmoled) Modifier.border(1.dp, LikedSongsBorderColor, shape) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = DesktopReveraIcons.FavoriteFilled,
            contentDescription = strings.t("nav.liked_songs", "Liked Songs"),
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
    maxDimensionPx: Int = 224,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val bitmap = rememberDesktopArtwork(coverUrl = coverUrl, localPath = localPath, services = services, maxDimensionPx = maxDimensionPx)
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = fallbackLabel.ifBlank { strings.t("media.cover_artwork", "Cover artwork") },
            contentScale = ContentScale.Crop,
            filterQuality = FilterQuality.Low,
            modifier = modifier.clip(shape),
        )
    } else {
        val gradientColors = remember(fallbackLabel, palette.surfaceRaised) { fallbackArtworkGradient(fallbackLabel, palette.surfaceRaised) }
        val gradientBrush = remember(gradientColors) { Brush.linearGradient(gradientColors) }
        val fallbackIcon = remember(fallbackKind) { fallbackArtworkIcon(fallbackKind) }
        Box(modifier = modifier.clip(shape).background(gradientBrush), contentAlignment = Alignment.Center) {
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
    val strings = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var hoverSettled by remember { mutableStateOf(false) }
    LaunchedEffect(hovered) {
        if (hovered) {
            delay(70L)
            hoverSettled = true
        } else {
            hoverSettled = false
        }
    }
    val isArtist = item.kind == MediaKind.ARTIST
    val isLiked = item.uri == LIKED_SONGS_URI
    val coverShape = if (isArtist) CircleShape else MediaCardCoverShape
    val cardBg by animateColorAsState(
        targetValue = when {
            hovered -> palette.surfaceHover
            palette.isImmersive -> palette.surface.copy(alpha = 0.72f)
            else -> palette.surface
        },
        animationSpec = if (palette.liteGpuMode) snap() else tween(150, easing = ReveraEaseOut),
        label = "mediaCardBg",
    )
    val fabProgress by animateFloatAsState(
        targetValue = if (hoverSettled) 1f else 0f,
        animationSpec = if (palette.liteGpuMode) snap() else tween(180, easing = ReveraEaseOut),
        label = "mediaCardFabProgress",
    )
    val latestOnClick by rememberUpdatedState(onClick)
    val latestOnPlay by rememberUpdatedState(onPlay)
    val latestOnTogglePin by rememberUpdatedState(onTogglePin)
    val hasPinHandler = onTogglePin != null
    val contextItemsProvider: () -> List<ContextMenuItem> = remember(item.uri, item.kind, isPinned, hasPinHandler, strings) {
        {
            buildList {
                add(ContextMenuItem(strings.t("hero.play", "Play")) { latestOnPlay() })
                if (item.kind != MediaKind.TRACK && item.kind != MediaKind.EPISODE) {
                    add(ContextMenuItem(strings.tf("menu.open_kind", strings.kindLabel(item.kind))) { latestOnClick() })
                }
                if (hasPinHandler) {
                    add(ContextMenuItem(if (isPinned) strings.t("hero.unpin", "Unpin Playlist") else strings.t("hero.pin", "Pin Playlist")) { latestOnTogglePin?.invoke() })
                }
                add(ContextMenuItem(strings.t("hero.copy_link", "Copy Link")) { copyToDesktopClipboard(item.uri) })
            }
        }
    }

    Box(modifier = modifier) {
        ContextMenuArea(items = contextItemsProvider) {
            Column(
                horizontalAlignment = if (isArtist) Alignment.CenterHorizontally else Alignment.Start,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MediaCardShape)
                    .background(cardBg)
                    .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, MediaCardShape) else Modifier)
                    .hoverable(interaction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(interactionSource = interaction, indication = null, onClick = onClick)
                    .padding(10.dp),
            ) {
                Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
                    val artMod = Modifier.fillMaxSize()
                    if (isLiked) {
                        DesktopLikedSongsCover(size = 156.dp, shape = coverShape, modifier = artMod)
                    } else {
                        DesktopArtworkBox(item.imageUrl, localCoverPath, services, item.title, artMod, coverShape, item.kind)
                    }
                    if (onTogglePin != null && (hoverSettled || isPinned)) {
                        Surface(
                            shape = CircleShape,
                            color = if (isPinned) palette.textPrimary else palette.page.copy(alpha = 0.86f),
                            contentColor = if (isPinned) palette.page else palette.textPrimary,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(6.dp)
                                .size(30.dp)
                                .reveraPressable(pressedScale = 0.94f, liteGpuMode = palette.liteGpuMode, onClick = onTogglePin)
                                .pointerHoverIcon(PointerIcon.Hand),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Rounded.PushPin,
                                    if (isPinned) strings.t("hero.unpin", "Unpin Playlist") else strings.t("hero.pin", "Pin Playlist"),
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                    }
                    if (fabProgress > 0.02f) {
                        Surface(
                            shape = CircleShape,
                            color = palette.accent,
                            contentColor = palette.onAccent,
                            shadowElevation = if (palette.liteGpuMode) 0.dp else 6.dp,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(8.dp)
                                .size(44.dp)
                                .graphicsLayer {
                                    alpha = fabProgress.coerceIn(0f, 1f)
                                    val s = if (palette.liteGpuMode) 1f else 0.90f + 0.10f * fabProgress
                                    scaleX = s
                                    scaleY = s
                                    if (!palette.liteGpuMode) {
                                        translationY = (1f - fabProgress) * 6f
                                    }
                                }
                                .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode, onClick = onPlay)
                                .pointerHoverIcon(PointerIcon.Hand),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    DesktopReveraIcons.Play,
                                    "${strings.t("hero.play", "Play")} ${item.title}",
                                    tint = palette.onAccent,
                                    modifier = Modifier.size(21.dp),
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
                    textAlign = if (isArtist) TextAlign.Center else TextAlign.Start,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = item.subtitle?.takeIf { it.isNotBlank() } ?: strings.kindLabel(item.kind),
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
    val strings = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var hoverSettled by remember { mutableStateOf(false) }
    LaunchedEffect(hovered) {
        if (hovered) {
            delay(70L)
            hoverSettled = true
        } else {
            hoverSettled = false
        }
    }
    val isLiked = item.uri == LIKED_SONGS_URI
    val bitmap = if (isLiked) null else rememberDesktopArtwork(coverUrl = item.imageUrl, localPath = null, services = services, maxDimensionPx = 96)
    val extractedTint = remember(item.uri, bitmap, isLiked) {
        if (isLiked) LIKED_SONGS_ACCENT else DesktopArtworkLoader.extractAccentColor(item.uri, bitmap)
    }
    LaunchedEffect(hoverSettled, extractedTint, onHoverTint) {
        if (hoverSettled && onHoverTint != null) onHoverTint(extractedTint)
    }

    val tileBg by animateColorAsState(
        targetValue = when {
            hovered -> palette.surfaceHover
            palette.isImmersive -> palette.surface.copy(alpha = 0.78f)
            else -> palette.surface
        },
        animationSpec = if (palette.liteGpuMode) snap() else tween(150, easing = ReveraEaseOut),
        label = "shortcutTileBg",
    )
    val tileFabProgress by animateFloatAsState(
        targetValue = if (hoverSettled) 1f else 0f,
        animationSpec = if (palette.liteGpuMode) snap() else tween(180, easing = ReveraEaseOut),
        label = "shortcutTileFabProgress",
    )
    val latestOnClick by rememberUpdatedState(onClick)
    val latestOnPlay by rememberUpdatedState(onPlay)
    val contextItemsProvider: () -> List<ContextMenuItem> = remember(item.uri, strings) {
        {
            listOf(
                ContextMenuItem(strings.t("hero.play", "Play")) { latestOnPlay() },
                ContextMenuItem(strings.t("menu.open", "Open")) { latestOnClick() },
                ContextMenuItem(strings.t("hero.copy_link", "Copy Link")) { copyToDesktopClipboard(item.uri) },
            )
        }
    }

    Box(modifier = modifier) {
        ContextMenuArea(items = contextItemsProvider) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp)
                    .clip(ShortcutTileShape)
                    .background(tileBg)
                    .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, ShortcutTileShape) else Modifier)
                    .hoverable(interaction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(interactionSource = interaction, indication = null, onClick = onClick),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 4.dp, top = 4.dp, bottom = 4.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isLiked) {
                        DesktopLikedSongsCover(size = 52.dp, shape = ShortcutArtShape)
                    } else {
                        DesktopArtworkBox(item.imageUrl, null, services, item.title, Modifier.size(52.dp), ShortcutArtShape, item.kind, maxDimensionPx = 96)
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = item.title,
                        color = palette.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 17.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (tileFabProgress > 0.02f) {
                    Surface(
                        shape = CircleShape,
                        color = palette.accent,
                        contentColor = palette.onAccent,
                        shadowElevation = if (palette.liteGpuMode) 0.dp else 4.dp,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 8.dp)
                            .size(44.dp)
                            .graphicsLayer {
                                alpha = tileFabProgress.coerceIn(0f, 1f)
                                val s = if (palette.liteGpuMode) 1f else 0.90f + 0.10f * tileFabProgress
                                scaleX = s
                                scaleY = s
                            }
                            .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode, onClick = onPlay)
                            .pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                DesktopReveraIcons.Play,
                                "${strings.t("hero.play", "Play")} ${item.title}",
                                tint = palette.onAccent,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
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
