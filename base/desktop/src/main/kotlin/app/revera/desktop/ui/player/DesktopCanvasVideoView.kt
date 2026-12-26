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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.canvas.DesktopCanvasSequenceCodec
import app.revera.desktop.canvas.DesktopCanvasSequenceIndex
import app.revera.desktop.canvas.DesktopCanvasSequenceReader
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopTrackCanvas
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.LocalDesktopWindowVisible
import app.revera.desktop.ui.look.ReveraAnimatedArtwork
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage

private const val CANVAS_PREFETCH_DELAY_MS = 1_200L
private const val CANVAS_FADE_MS = 320
private const val MIN_SLEEP_MS = 8L
private val CanvasTogglePillShape = RoundedCornerShape(999.dp)
private val CanvasHeroShape = RoundedCornerShape(10.dp)

@Composable
fun rememberTrackCanvas(
    trackUri: String?,
    nextTrackUri: String?,
    services: DesktopAppServices,
    enabled: Boolean,
): DesktopTrackCanvas? {
    val windowVisible = LocalDesktopWindowVisible.current
    var canvas by remember(trackUri, enabled) {
        mutableStateOf(
            if (enabled && !trackUri.isNullOrBlank()) services.canvas.peekReady(trackUri) else null,
        )
    }

    LaunchedEffect(trackUri, enabled) {
        if (!enabled || trackUri.isNullOrBlank()) {
            canvas = null
            return@LaunchedEffect
        }
        services.canvas.peekReady(trackUri)?.let { cached ->
            canvas = cached
            return@LaunchedEffect
        }
        try {
            canvas = services.canvas.resolveCanvas(trackUri)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            canvas = null
        }
    }

    LaunchedEffect(nextTrackUri, enabled, windowVisible) {
        if (!enabled || !windowVisible || nextTrackUri.isNullOrBlank()) return@LaunchedEffect
        if (!nextTrackUri.startsWith("spotify:track:")) return@LaunchedEffect
        delay(CANVAS_PREFETCH_DELAY_MS)
        try {
            services.canvas.warmTrackCanvas(nextTrackUri)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Prefetch is best-effort.
        }
    }

    return canvas
}

/**
 * Streams and loops a cached `.rcvs` Canvas frame pack one Skia bitmap at a time so looping video
 * stays inside Desktop's `-Xmx256m` memory budget and pauses with zero CPU when hidden or paused.
 */
@Composable
fun DesktopCanvasVideoSurface(
    canvas: DesktopTrackCanvas,
    isPlaying: Boolean,
    contentDescription: String,
    modifier: Modifier = Modifier,
    onFirstFrameReady: () -> Unit = {},
) {
    val windowVisible = LocalDesktopWindowVisible.current
    val readerHolder = remember(canvas.sequenceFile.absolutePath) { CanvasReaderHolder() }
    var activeBitmap by remember(canvas.sequenceFile.absolutePath) { mutableStateOf<ImageBitmap?>(null) }

    DisposableEffect(canvas.sequenceFile.absolutePath) {
        onDispose {
            readerHolder.close()
        }
    }

    LaunchedEffect(canvas.sequenceFile.absolutePath) {
        val firstBytes = withContext(Dispatchers.IO) {
            readerHolder.openAndReadFirstFrame(canvas.sequenceFile)
        } ?: return@LaunchedEffect
        val firstBitmap = withContext(Dispatchers.Default) { decodeCanvasFrame(firstBytes) }
        if (firstBitmap != null) {
            activeBitmap = firstBitmap
            onFirstFrameReady()
        }
    }

    LaunchedEffect(canvas.sequenceFile.absolutePath, isPlaying, windowVisible, activeBitmap != null) {
        if (!isPlaying || !windowVisible || activeBitmap == null) return@LaunchedEffect
        val index = readerHolder.index ?: return@LaunchedEffect
        val reader = readerHolder.reader ?: return@LaunchedEffect
        if (index.frameCount <= 1) return@LaunchedEffect

        var frameIdx = readerHolder.currentFrameIndex
        while (isActive) {
            val delayMs = index.frameDelayMs(frameIdx).toLong()
            val nextIdx = (frameIdx + 1) % index.frameCount
            val startNs = System.nanoTime()
            val nextBitmap = withContext(Dispatchers.Default) {
                val bytes = reader.readFrameBytes(nextIdx) ?: return@withContext null
                decodeCanvasFrame(bytes)
            }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            val sleepMs = (delayMs - elapsedMs).coerceAtLeast(MIN_SLEEP_MS)
            delay(sleepMs)
            if (nextBitmap != null) {
                activeBitmap = nextBitmap
                frameIdx = nextIdx
                readerHolder.currentFrameIndex = frameIdx
            }
        }
    }

    val frame = activeBitmap
    if (frame != null) {
        Image(
            bitmap = frame,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            filterQuality = FilterQuality.Medium,
            modifier = modifier.fillMaxSize(),
        )
    }
}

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
    val videoAlpha by animateFloatAsState(
        targetValue = if (firstFrameReady) 1f else 0f,
        animationSpec = tween(durationMillis = if (palette.liteGpuMode) 0 else CANVAS_FADE_MS, easing = FastOutSlowInEasing),
        label = "nowPlayingCanvasAlpha",
    )
    val heroBoxModifier = if (fullBleed) {
        modifier
            .fillMaxWidth()
            .aspectRatio(0.64f)
    } else {
        modifier
            .fillMaxWidth()
            .aspectRatio(0.68f)
            .clip(CanvasHeroShape)
            .background(palette.surfaceRaised)
    }

    Box(modifier = heroBoxModifier) {
        val mediaMaskModifier = if (fullBleed) {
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
                .reveraPressable(pressedScale = 0.992f, liteGpuMode = palette.liteGpuMode, onClick = onOpenFullscreen)
                .pointerHoverIcon(PointerIcon.Hand),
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
                        if (fullBleed) {
                            Brush.verticalGradient(
                                0.00f to Color.Black.copy(alpha = 0.46f),
                                0.20f to Color.Transparent,
                                0.56f to Color.Transparent,
                                0.80f to Color.Black.copy(alpha = 0.40f),
                                1.00f to Color.Transparent,
                            )
                        } else {
                            Brush.verticalGradient(
                                0.00f to Color.Black.copy(alpha = 0.45f),
                                0.25f to Color.Transparent,
                                0.60f to Color.Black.copy(alpha = 0.22f),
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
                    elevation = if (liteGpu) 0.dp else 28.dp,
                    shape = shape,
                    clip = false,
                    ambientColor = coverGlowColor,
                    spotColor = Color.Black.copy(alpha = 0.85f),
                )
                .clip(shape)
                .background(Color.Black)
                .border(1.dp, Color.White.copy(alpha = 0.16f), shape),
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
                        elevation = if (liteGpu) 0.dp else 28.dp,
                        shape = shape,
                        clip = false,
                        ambientColor = coverGlowColor,
                        spotColor = Color.Black.copy(alpha = 0.85f),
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
    val bg = if (hovered) Color.Black.copy(alpha = 0.72f) else Color.Black.copy(alpha = 0.48f)

    Row(
        modifier = modifier
            .clip(CanvasTogglePillShape)
            .background(bg)
            .border(1.dp, Color.White.copy(alpha = if (hovered) 0.34f else 0.18f), CanvasTogglePillShape)
            .hoverable(interaction)
            .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(14.dp))
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

internal fun decodeCanvasFrame(bytes: ByteArray): ImageBitmap? = runCatching {
    val decoded = SkiaImage.makeFromEncoded(bytes)
    try {
        decoded.toComposeImageBitmap()
    } finally {
        decoded.close()
    }
}.getOrNull()

private class CanvasReaderHolder {
    private val lock = Any()
    @Volatile var index: DesktopCanvasSequenceIndex? = null
    @Volatile var reader: DesktopCanvasSequenceReader? = null
    @Volatile var currentFrameIndex: Int = 0
    @Volatile private var disposed: Boolean = false

    fun openAndReadFirstFrame(file: java.io.File): ByteArray? {
        if (disposed) return null
        val parsed = DesktopCanvasSequenceCodec.readIndex(file) ?: return null
        val opened = runCatching { DesktopCanvasSequenceReader(parsed) }.getOrNull() ?: return null
        val attached = synchronized(lock) {
            if (disposed) {
                false
            } else {
                val prev = reader
                index = parsed
                reader = opened
                currentFrameIndex = 0
                prev?.close()
                true
            }
        }
        if (!attached) {
            opened.close()
            return null
        }
        val bytes = opened.readFrameBytes(0)
        if (bytes == null) {
            close()
        }
        return bytes
    }

    fun close() {
        val prev = synchronized(lock) {
            disposed = true
            val old = reader
            reader = null
            index = null
            currentFrameIndex = 0
            old
        }
        prev?.close()
    }
}
