/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopTrackCanvas
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraAnimatedArtwork
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable

private const val CANVAS_FADE_MS = 320
private val CanvasToggleShape = RoundedCornerShape(6.dp)
private val CanvasHeroShape = RoundedCornerShape(12.dp)

@Composable
internal fun NowPlayingCanvasHeroCard(
    canvas: DesktopTrackCanvas,
    coverBitmap: ImageBitmap?,
    title: String,
    isPlaying: Boolean,
    onOpenFullscreen: () -> Unit,
    onSwitchToCover: () -> Unit,
    modifier: Modifier = Modifier,
    fullBleed: Boolean = false,
    bottomFadeColor: Color = Color.Black,
    topControlsPadding: Dp = 10.dp,
    bottomOverlay: @Composable BoxScope.() -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    var firstFrameReady by remember(canvas.sequenceFile.absolutePath) { mutableStateOf(false) }
    var heroFocused by remember { mutableStateOf(false) }
    val showHeroFocus = isKeyboardFocusVisible(heroFocused)
    val videoAlpha by animateFloatAsState(
        targetValue = if (firstFrameReady) 1f else 0f,
        animationSpec = tween(durationMillis = if (palette.liteGpuMode) 0 else CANVAS_FADE_MS, easing = FastOutSlowInEasing),
        label = "nowPlayingCanvasAlpha",
    )
    val focusRing = nowPlayingFocusRing(onDarkSurface = true)
    val heroBoxModifier = if (fullBleed) {
        modifier
            .fillMaxWidth()
            .aspectRatio(0.64f)
            .then(if (showHeroFocus) Modifier.border(1.5.dp, focusRing) else Modifier)
    } else {
        modifier
            .fillMaxWidth()
            .aspectRatio(0.68f)
            .clip(CanvasHeroShape)
            .background(palette.surfaceRaised)
            .then(if (showHeroFocus) Modifier.border(1.5.dp, focusRing, CanvasHeroShape) else Modifier)
    }

    Box(modifier = heroBoxModifier) {
        val useOffscreenFade = fullBleed && !palette.liteGpuMode
        val mediaMaskModifier = if (useOffscreenFade) {
            Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.00f to Color.Black,
                            0.56f to Color.Black,
                            0.78f to Color.Black.copy(alpha = 0.48f),
                            0.93f to Color.Black.copy(alpha = 0.12f),
                            1.00f to Color.Transparent,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                }
        } else {
            Modifier.fillMaxSize()
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onFocusChanged { heroFocused = it.isFocused }
                .reveraPressable(pressedScale = 0.992f, liteGpuMode = palette.liteGpuMode, onClick = onOpenFullscreen)
                .pointerHoverIcon(PointerIcon.Hand)
                .semantics { role = Role.Button },
            contentAlignment = Alignment.Center,
        ) {
            Box(modifier = mediaMaskModifier, contentAlignment = Alignment.Center) {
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

                DesktopCanvasVideoSurface(
                    canvas = canvas,
                    isPlaying = isPlaying,
                    contentDescription = title,
                    onFirstFrameReady = { firstFrameReady = true },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = videoAlpha },
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        if (useOffscreenFade) {
                            Brush.verticalGradient(
                                0.00f to Color.Black.copy(alpha = 0.48f),
                                0.20f to Color.Transparent,
                                0.56f to Color.Transparent,
                                0.80f to Color.Black.copy(alpha = 0.44f),
                                1.00f to Color.Transparent,
                            )
                        } else {
                            Brush.verticalGradient(
                                0.00f to Color.Black.copy(alpha = 0.48f),
                                0.24f to Color.Transparent,
                                0.58f to Color.Black.copy(alpha = 0.24f),
                                0.85f to bottomFadeColor.copy(alpha = 0.88f),
                                1.00f to bottomFadeColor,
                            )
                        },
                    ),
            )
        }

        if (fullBleed) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CanvasModeTogglePill(
                    icon = Icons.Rounded.Album,
                    label = s.t("canvas.show_cover"),
                    onClick = onSwitchToCover,
                )
                Box(modifier = Modifier.fillMaxWidth(), content = bottomOverlay)
            }
        } else {
            CanvasModeTogglePill(
                icon = Icons.Rounded.Album,
                label = s.t("canvas.show_cover"),
                onClick = onSwitchToCover,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = topControlsPadding, end = 12.dp),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                content = bottomOverlay,
            )
        }
    }
}

@Composable
internal fun ImmersiveArtworkOrCanvas(
    canvas: DesktopTrackCanvas?,
    showCanvas: Boolean,
    coverBitmap: ImageBitmap?,
    artworkKey: Any?,
    isPlaying: Boolean,
    contentDescription: String,
    artSize: Dp,
    shape: Shape,
    coverGlowColor: Color,
    liteGpu: Boolean,
    onToggleCanvas: () -> Unit,
    fallback: @Composable () -> Unit,
) {
    val s = LocalReveraStrings.current
    if (canvas != null && showCanvas) {
        var firstFrameReady by remember(canvas.sequenceFile.absolutePath) { mutableStateOf(false) }
        val videoAlpha by animateFloatAsState(
            targetValue = if (firstFrameReady) 1f else 0f,
            animationSpec = tween(durationMillis = if (liteGpu) 0 else CANVAS_FADE_MS, easing = FastOutSlowInEasing),
            label = "immersiveCanvasAlpha",
        )
        Box(
            modifier = Modifier
                .size(width = (artSize * 0.86f), height = (artSize * 1.12f))
                .shadow(
                    elevation = if (liteGpu) 0.dp else 20.dp,
                    shape = shape,
                    clip = false,
                    ambientColor = coverGlowColor,
                    spotColor = Color.Black.copy(alpha = 0.80f),
                )
                .clip(shape)
                .background(Color.Black)
                .border(0.5.dp, Color.White.copy(alpha = 0.12f), shape),
            contentAlignment = Alignment.Center,
        ) {
            if (coverBitmap != null) {
                Image(
                    bitmap = coverBitmap,
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.Medium,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                fallback()
            }
            DesktopCanvasVideoSurface(
                canvas = canvas,
                isPlaying = isPlaying,
                contentDescription = contentDescription,
                onFirstFrameReady = { firstFrameReady = true },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = videoAlpha },
            )
            CanvasModeTogglePill(
                icon = Icons.Rounded.Album,
                label = s.t("canvas.show_cover"),
                onClick = onToggleCanvas,
                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
            )
        }
    } else {
        Box(contentAlignment = Alignment.Center) {
            ReveraAnimatedArtwork(
                bitmap = coverBitmap,
                artworkKey = artworkKey,
                isPlaying = isPlaying,
                contentDescription = contentDescription,
                shape = shape,
                modifier = Modifier
                    .size(artSize)
                    .shadow(
                        elevation = if (liteGpu) 0.dp else 20.dp,
                        shape = shape,
                        clip = false,
                        ambientColor = coverGlowColor,
                        spotColor = Color.Black.copy(alpha = 0.80f),
                    ),
                pauseShrink = true,
                liteGpuMode = liteGpu,
                fallback = fallback,
            )
            if (canvas != null) {
                CanvasModeTogglePill(
                    icon = Icons.Rounded.SlowMotionVideo,
                    label = s.t("canvas.show_video"),
                    onClick = onToggleCanvas,
                    modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
                )
            }
        }
    }
}

@Composable
internal fun CanvasModeTogglePill(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)
    val bg = if (hovered) Color.Black.copy(alpha = 0.74f) else Color.Black.copy(alpha = 0.56f)
    val focusRing = nowPlayingFocusRing(onDarkSurface = true)

    Row(
        modifier = modifier
            .clip(CanvasToggleShape)
            .background(bg)
            .then(if (showFocus) Modifier.border(1.5.dp, focusRing, CanvasToggleShape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .semantics { role = Role.Button }
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}
