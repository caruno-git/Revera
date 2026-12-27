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
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.delay
import kotlin.math.abs

internal val LIKED_SONGS_ACCENT = Color(0xFFFF4F7B)
private val DefaultArtworkShape = RoundedCornerShape(4.dp)
private val ImmersiveCardCoverShape = RoundedCornerShape(6.dp)
private val ClassicMediaCardShape = RoundedCornerShape(6.dp)
private val ImmersiveMediaCardShape = RoundedCornerShape(6.dp)
private val MediaCardFabShape = RoundedCornerShape(6.dp)
private val ClassicShortcutTileShape = RoundedCornerShape(4.dp)
private val ImmersiveShortcutTileShape = RoundedCornerShape(6.dp)
private val ClassicShortcutArtShape = RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp)
private val ImmersiveShortcutArtShape = RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp)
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
    val strings = LocalReveraStrings.current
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
    val coverShape = when {
        isArtist -> CircleShape
        palette.isImmersive -> ImmersiveCardCoverShape
        else -> DefaultArtworkShape
    }
    val cardShape = if (palette.isImmersive) ImmersiveMediaCardShape else ClassicMediaCardShape
    val cardBg = when {
        hovered && palette.isImmersive -> ImmersiveCardHoverWash
        hovered -> palette.surfaceHover
        else -> Color.Transparent
    }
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
                add(ContextMenuItem(strings.t("menu.copy_uri", "Copy URI")) { copyToDesktopClipboard(item.uri) })
            }
        }
    }

    Box(modifier = modifier) {
        ContextMenuArea(items = contextItemsProvider) {
            Column(
                horizontalAlignment = if (isArtist) Alignment.CenterHorizontally else Alignment.Start,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(cardBg)
                    .hoverable(interaction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(interactionSource = interaction, indication = null, onClick = onClick)
                    .padding(6.dp),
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
                            color = if (isPinned) Color.White else palette.page.copy(alpha = 0.84f),
                            contentColor = if (isPinned) Color(0xFF0A0A0D) else palette.textPrimary,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(6.dp)
                                .size(28.dp)
                                .clickable(onClick = onTogglePin)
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
                    if (hoverSettled) {
                        Surface(
                            shape = MediaCardFabShape,
                            color = palette.accent,
                            contentColor = palette.onAccent,
                            shadowElevation = 6.dp,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(8.dp)
                                .size(44.dp)
                                .clickable(onClick = onPlay)
                                .pointerHoverIcon(PointerIcon.Hand),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(DesktopReveraIcons.Play, "${strings.t("hero.play", "Play")} ${item.title}", tint = palette.onAccent, modifier = Modifier.size(22.dp))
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

    val tileShape = if (palette.isImmersive) ImmersiveShortcutTileShape else ClassicShortcutTileShape
    val leftShape = if (palette.isImmersive) ImmersiveShortcutArtShape else ClassicShortcutArtShape
    val tileBg = if (hovered) palette.surfaceHover else palette.surfaceRaised
    val latestOnClick by rememberUpdatedState(onClick)
    val latestOnPlay by rememberUpdatedState(onPlay)
    val contextItemsProvider: () -> List<ContextMenuItem> = remember(item.uri, strings) {
        {
            listOf(
                ContextMenuItem(strings.t("hero.play", "Play")) { latestOnPlay() },
                ContextMenuItem(strings.t("menu.open", "Open")) { latestOnClick() },
                ContextMenuItem(strings.t("menu.copy_uri", "Copy URI")) { copyToDesktopClipboard(item.uri) },
            )
        }
    }

    Box(modifier = modifier) {
        ContextMenuArea(items = contextItemsProvider) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .clip(tileShape)
                    .background(tileBg)
                    .hoverable(interaction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(interactionSource = interaction, indication = null, onClick = onClick),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isLiked) {
                    DesktopLikedSongsCover(size = 56.dp, shape = leftShape)
                } else {
                    DesktopArtworkBox(item.imageUrl, null, services, item.title, Modifier.size(56.dp), leftShape, item.kind, maxDimensionPx = 96)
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
                if (hoverSettled) {
                    Surface(
                        shape = CircleShape,
                        color = palette.accent,
                        shadowElevation = 4.dp,
                        modifier = Modifier
                            .padding(end = 10.dp)
                            .size(36.dp)
                            .clickable(onClick = onPlay)
                            .pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(DesktopReveraIcons.Play, "${strings.t("hero.play", "Play")} ${item.title}", tint = palette.onAccent, modifier = Modifier.size(18.dp))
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
