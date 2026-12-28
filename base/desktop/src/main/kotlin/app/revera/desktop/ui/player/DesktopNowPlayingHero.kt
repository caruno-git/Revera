/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SlowMotionVideo
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.ui.DesktopClickableArtistsRow
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable

private val CoverArtworkShape = RoundedCornerShape(12.dp)
private val HeroActionShape = RoundedCornerShape(8.dp)
private val LinkFocusShape = RoundedCornerShape(6.dp)
internal val FloatingHeaderHeight = 52.dp

@Composable
internal fun FloatingNowPlayingHeader(
    title: String,
    albumUri: String?,
    overMedia: Boolean,
    scrolled: Boolean,
    onOpenAlbum: (() -> Unit)?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val isLight = nowPlayingIsLightSurface(palette)
    val scrolledFill = when {
        palette.isImmersive -> Color(0xD8111116)
        palette.isAmoled -> Color(0xE8000000)
        else -> palette.sidebar.copy(alpha = 0.94f)
    }
    val headerBg by animateColorAsState(
        targetValue = if (scrolled) scrolledFill else Color.Transparent,
        animationSpec = tween(durationMillis = if (palette.liteGpuMode) 0 else 180),
        label = "nowPlayingHeaderBg",
    )
    val closeInteraction = remember { MutableInteractionSource() }
    val closeHovered by closeInteraction.collectIsHoveredAsState()
    var closeFocused by remember { mutableStateOf(false) }
    val showCloseFocus = isKeyboardFocusVisible(closeFocused)
    val onDarkHeader = (overMedia && !scrolled) || !isLight
    val closeBg = when {
        closeHovered && onDarkHeader -> Color.White.copy(alpha = 0.14f)
        closeHovered -> Color.Black.copy(alpha = 0.08f)
        overMedia && !scrolled -> Color.Black.copy(alpha = 0.36f)
        else -> Color.Transparent
    }
    val titleColor = if (overMedia && !scrolled) Color.White else palette.textPrimary

    Box(modifier = modifier.fillMaxWidth().height(FloatingHeaderHeight).background(headerBg)) {
        if (overMedia && !scrolled) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.56f), 1f to Color.Transparent)),
            )
        }
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            HoverLinkText(
                text = title,
                color = titleColor,
                hoverColor = titleColor,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                accessibilityLabel = albumUri?.let { s.tf("player.open_album", title) },
                onClick = onOpenAlbum,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(HeroActionShape)
                    .background(closeBg)
                    .then(if (showCloseFocus) Modifier.border(2.dp, palette.accent, HeroActionShape) else Modifier)
                    .onFocusChanged { closeFocused = it.isFocused }
                    .hoverable(closeInteraction)
                    .reveraPressable(pressedScale = 0.94f, liteGpuMode = palette.liteGpuMode, onClick = onClose)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .semantics { role = Role.Button },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = DesktopReveraIcons.Close,
                    contentDescription = s.t("panel.close"),
                    tint = if (overMedia && !scrolled) Color.White else palette.textSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        if (scrolled) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(palette.separator),
            )
        }
    }
}

@Composable
internal fun NowPlayingCoverHero(
    coverBitmap: ImageBitmap?,
    title: String,
    hasCanvasAvailable: Boolean,
    onOpenFullscreen: () -> Unit,
    onShowCanvas: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val isLight = nowPlayingIsLightSurface(palette)
    val coverInteraction = remember { MutableInteractionSource() }
    val coverHovered by coverInteraction.collectIsHoveredAsState()
    var coverFocused by remember { mutableStateOf(false) }
    val showCoverFocus = isKeyboardFocusVisible(coverFocused)
    val expandAlpha by animateFloatAsState(
        targetValue = if (coverHovered || showCoverFocus) 1f else 0f,
        animationSpec = tween(durationMillis = if (palette.liteGpuMode) 0 else 160),
        label = "nowPlayingCoverExpandAlpha",
    )
    val coverRim = if (isLight) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.08f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .shadow(
                elevation = if (palette.liteGpuMode || palette.isAmoled) 0.dp else 12.dp,
                shape = CoverArtworkShape,
                clip = false,
                ambientColor = Color.Black.copy(alpha = 0.50f),
                spotColor = Color.Black.copy(alpha = 0.65f),
            )
            .clip(CoverArtworkShape)
            .background(palette.surfaceRaised)
            .border(
                width = if (showCoverFocus) 2.dp else 0.5.dp,
                color = if (showCoverFocus) palette.accent else coverRim,
                shape = CoverArtworkShape,
            )
            .hoverable(coverInteraction),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onFocusChanged { coverFocused = it.isFocused }
                .reveraPressable(pressedScale = 0.985f, liteGpuMode = palette.liteGpuMode, onClick = onOpenFullscreen)
                .pointerHoverIcon(PointerIcon.Hand)
                .semantics {
                    role = Role.Button
                    contentDescription = s.t("player.fullscreen_enter")
                },
            contentAlignment = Alignment.Center,
        ) {
            if (coverBitmap != null) {
                Image(
                    bitmap = coverBitmap,
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.Medium,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(DesktopReveraIcons.ReveraLogo, title, tint = palette.textMuted, modifier = Modifier.size(56.dp))
            }
            if (expandAlpha > 0.01f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp)
                        .size(30.dp)
                        .graphicsLayer { alpha = expandAlpha }
                        .clip(HeroActionShape)
                        .background(Color.Black.copy(alpha = 0.62f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = DesktopReveraIcons.FullscreenEnter,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
        if (hasCanvasAvailable) {
            CanvasModeTogglePill(
                icon = Icons.Rounded.SlowMotionVideo,
                label = s.t("canvas.show_video"),
                onClick = onShowCanvas,
                modifier = Modifier.align(Alignment.BottomStart).padding(12.dp),
            )
        }
    }
}

@Composable
internal fun NowPlayingTrackMetaRow(
    track: DesktopAudioTrack,
    isLiked: Boolean,
    onOpenAlbum: (() -> Unit)?,
    onOpenArtist: (() -> Unit)?,
    onToggleLike: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onShare: () -> Unit,
    onDarkCanvas: Boolean = false,
    services: DesktopAppServices? = null,
    navigator: DesktopNavigator? = null,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val onDark = onDarkCanvas || !nowPlayingIsLightSurface(palette)
    val primaryColor = if (onDarkCanvas) Color.White else palette.textPrimary
    val secondaryColor = if (onDarkCanvas) Color.White.copy(alpha = 0.80f) else palette.textSecondary
    val iconTint = if (onDarkCanvas) Color.White.copy(alpha = 0.88f) else null

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            HoverLinkText(
                text = track.title,
                color = primaryColor,
                hoverColor = primaryColor,
                fontSize = 20.sp,
                lineHeight = 25.sp,
                letterSpacing = (-0.3).sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                accessibilityLabel = if (onOpenAlbum != null && track.album.isNotBlank()) s.tf("player.open_album", track.album) else null,
                onClick = onOpenAlbum,
            )
            val artistLabel = track.artist.ifBlank { track.album }
            if (services != null && navigator != null && track.artist.isNotBlank()) {
                DesktopClickableArtistsRow(
                    track = track,
                    services = services,
                    navigator = navigator,
                    color = secondaryColor,
                    hoverColor = primaryColor,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    fallbackText = track.album,
                )
            } else if (artistLabel.isNotBlank()) {
                HoverLinkText(
                    text = artistLabel,
                    color = secondaryColor,
                    hoverColor = primaryColor,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    accessibilityLabel = if (onOpenArtist != null) s.tf("player.open_artist", artistLabel) else null,
                    onClick = onOpenArtist,
                )
            }
            if (services != null && navigator != null) {
                Spacer(Modifier.height(4.dp))
                if (track.isLive) {
                    DesktopQualityBadge(
                        label = track.qualityBadge(),
                        active = false,
                        isLive = true,
                        onClick = { navigator.toggleRightPanel(DesktopRightPanel.STATS) },
                    )
                } else {
                    DesktopTrackSourceSelector(
                        track = track,
                        services = services,
                        navigator = navigator,
                        pillStyle = false,
                        onDarkSurface = onDarkCanvas,
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            NowPlayingActionButton(
                icon = if (isLiked) DesktopReveraIcons.FavoriteFilled else DesktopReveraIcons.Favorite,
                contentDescription = if (isLiked) s.t("player.unlike") else s.t("player.like"),
                tint = when {
                    isLiked -> palette.accent
                    iconTint != null -> iconTint
                    else -> palette.textSecondary
                },
                hoverTint = if (isLiked) palette.accent else primaryColor,
                onDarkSurface = onDark,
                onClick = onToggleLike,
                iconSize = 19.dp,
            )
            NowPlayingActionButton(
                icon = DesktopReveraIcons.AddToPlaylist,
                contentDescription = s.t("player.add_to_playlist"),
                tint = iconTint ?: palette.textSecondary,
                hoverTint = primaryColor,
                onDarkSurface = onDark,
                onClick = onAddToPlaylist,
                iconSize = 18.dp,
            )
            NowPlayingActionButton(
                icon = DesktopReveraIcons.Share,
                contentDescription = s.t("hero.share"),
                tint = iconTint ?: palette.textSecondary,
                hoverTint = primaryColor,
                onDarkSurface = onDark,
                onClick = onShare,
                iconSize = 17.dp,
            )
        }
    }
}

@Composable
private fun NowPlayingActionButton(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    hoverTint: Color,
    onDarkSurface: Boolean,
    onClick: () -> Unit,
    iconSize: Dp,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)
    val hoverBg = if (onDarkSurface) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.07f)

    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(HeroActionShape)
            .background(if (hovered) hoverBg else Color.Transparent)
            .then(if (showFocus) Modifier.border(2.dp, palette.accent, HeroActionShape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .reveraPressable(pressedScale = 0.94f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .semantics { role = Role.Button },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (hovered) hoverTint else tint,
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
internal fun HoverLinkText(
    text: String,
    color: Color,
    hoverColor: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    lineHeight: TextUnit = TextUnit.Unspecified,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight = FontWeight.Normal,
    maxLines: Int = 1,
    accessibilityLabel: String? = null,
    onClick: (() -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)
    val focusRing = nowPlayingFocusRing(onDarkSurface = hoverColor.luminance() > 0.45f)
    val interactiveMod = if (onClick != null) {
        modifier
            .then(if (showFocus) Modifier.border(1.5.dp, focusRing, LinkFocusShape).padding(horizontal = 2.dp) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .let { base -> if (accessibilityLabel != null) base.semantics { contentDescription = accessibilityLabel } else base }
    } else {
        modifier
    }
    Text(
        text = text,
        color = if (onClick != null && (hovered || showFocus)) hoverColor else color,
        fontSize = fontSize,
        lineHeight = lineHeight,
        letterSpacing = letterSpacing,
        fontWeight = fontWeight,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        textDecoration = if (onClick != null && hovered) TextDecoration.Underline else TextDecoration.None,
        modifier = interactiveMod,
    )
}
