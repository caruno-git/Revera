/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.isActive

private val CoverTileShape = RoundedCornerShape(10.dp)
private val MotionControlShape = RoundedCornerShape(8.dp)
private const val COVERS_PER_COLUMN = 6
private const val SEAMLESS_CYCLES = 2

private data class SleevePalette(
    val base: Color,
    val secondary: Color,
    val accent: Color,
    val motif: Int,
)

private val CuratedSleeves = listOf(
    SleevePalette(Color(0xFF15382B), Color(0xFF0B1F18), Color(0xFF1DB954), 0),
    SleevePalette(Color(0xFF7A301F), Color(0xFF3E160E), Color(0xFFE7A24A), 1),
    SleevePalette(Color(0xFF1E3246), Color(0xFF0E1924), Color(0xFF63B3D1), 2),
    SleevePalette(Color(0xFF4F2B1D), Color(0xFF23130D), Color(0xFFD96D43), 3),
    SleevePalette(Color(0xFF2B3A26), Color(0xFF141C12), Color(0xFFA9C96B), 0),
    SleevePalette(Color(0xFF5A212B), Color(0xFF260D12), Color(0xFFE5786E), 1),
    SleevePalette(Color(0xFF233738), Color(0xFF101B1C), Color(0xFF4AC2B5), 2),
    SleevePalette(Color(0xFF5E471E), Color(0xFF281E0B), Color(0xFFEBC35D), 3),
    SleevePalette(Color(0xFF262A34), Color(0xFF12141A), Color(0xFFC5CCD8), 0),
    SleevePalette(Color(0xFF6B2D36), Color(0xFF2E1217), Color(0xFFF09D65), 1),
    SleevePalette(Color(0xFF183D3B), Color(0xFF0A1D1C), Color(0xFF5CE0A8), 2),
    SleevePalette(Color(0xFF463325), Color(0xFF1F1610), Color(0xFFD6A874), 3),
)

internal fun computeDriftTranslationY(
    seconds: Float,
    speedPx: Float,
    cyclePx: Float,
    moveUp: Boolean,
): Float {
    if (cyclePx <= 0f || speedPx <= 0f) return 0f
    val raw = (seconds * speedPx) % cyclePx
    val shift = if (raw < 0f) raw + cyclePx else raw
    val halfCycle = cyclePx * 0.5f
    return if (moveUp) halfCycle - shift else shift - halfCycle
}

@Composable
internal fun DesktopWelcomeCoverWall(
    liteGpuMode: Boolean,
    pageColor: Color,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    var motionPaused by remember { mutableStateOf(false) }
    val animate = !liteGpuMode && !motionPaused
    var elapsedSeconds by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(animate) {
        if (!animate) return@LaunchedEffect
        var lastFrameNanos = 0L
        while (isActive) {
            withFrameNanos { now ->
                if (lastFrameNanos != 0L) {
                    elapsedSeconds += (now - lastFrameNanos) / 1_000_000_000f
                }
                lastFrameNanos = now
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .background(pageColor)
            .clipToBounds(),
    ) {
        val density = LocalDensity.current
        val columns = if (liteGpuMode) 3 else 4
        val gap = 10.dp
        val span = if (maxWidth > maxHeight * 0.65f) maxWidth else maxHeight * 0.65f
        val tileSize = (span * 1.38f / columns - gap).coerceAtLeast(88.dp)
        val stepPx = with(density) { (tileSize + gap).toPx() }
        val cyclePx = stepPx * COVERS_PER_COLUMN
        val tilesPerColumn = COVERS_PER_COLUMN * SEAMLESS_CYCLES

        Row(
            horizontalArrangement = Arrangement.spacedBy(gap),
            modifier = Modifier
                .align(Alignment.Center)
                .requiredWidth(tileSize * columns + gap * (columns - 1))
                .graphicsLayer { rotationZ = -12f },
        ) {
            repeat(columns) { col ->
                val speedPx = with(density) { (11 + col * 4).dp.toPx() }
                val moveUp = col % 2 == 0
                Column(
                    verticalArrangement = Arrangement.spacedBy(gap),
                    modifier = Modifier
                        .wrapContentHeight(unbounded = true)
                        .graphicsLayer {
                            // Layer-only translation keeps animation off the recomposition path.
                            translationY = computeDriftTranslationY(
                                seconds = elapsedSeconds,
                                speedPx = speedPx,
                                cyclePx = cyclePx,
                                moveUp = moveUp,
                            )
                        },
                ) {
                    repeat(tilesPerColumn) { rowIndex ->
                        val slot = (rowIndex + col * 3) % COVERS_PER_COLUMN
                        val sleeve = CuratedSleeves[(col * COVERS_PER_COLUMN + slot) % CuratedSleeves.size]
                        GeometricSleeveTile(
                            sleeve = sleeve,
                            modifier = Modifier
                                .size(tileSize)
                                .clip(CoverTileShape),
                        )
                    }
                }
            }
        }

        val edgeFade = remember(pageColor) {
            Brush.horizontalGradient(
                0.0f to pageColor.copy(alpha = 0.20f),
                0.60f to pageColor.copy(alpha = 0.48f),
                0.88f to pageColor.copy(alpha = 0.88f),
                1.0f to pageColor,
            )
        }
        Box(Modifier.fillMaxSize().background(edgeFade))

        if (!liteGpuMode) {
            WallMotionToggleButton(
                paused = motionPaused,
                onToggle = { motionPaused = !motionPaused },
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(16.dp),
            )
        } else {
            Text(
                text = "Lite GPU: cover motion paused",
                color = palette.textSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(16.dp)
                    .clip(MotionControlShape)
                    .background(palette.surface.copy(alpha = 0.88f))
                    .border(1.dp, palette.border, MotionControlShape)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun WallMotionToggleButton(
    paused: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()
    val label = if (paused) "Resume cover wall motion" else "Pause cover wall motion"

    Row(
        modifier = modifier
            .clip(MotionControlShape)
            .background(if (hovered) palette.surfaceRaised else palette.surface.copy(alpha = 0.88f))
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) palette.accent else palette.border,
                shape = MotionControlShape,
            )
            .semantics { contentDescription = label }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onToggle,
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
            contentDescription = null,
            tint = palette.textPrimary,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = if (paused) "Resume motion" else "Pause motion",
            color = palette.textSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun GeometricSleeveTile(
    sleeve: SleevePalette,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val minDim = minOf(w, h)
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(sleeve.base, sleeve.secondary),
                start = Offset.Zero,
                end = Offset(w, h),
            ),
        )

        when (sleeve.motif) {
            0 -> {
                // Vinyl disc silhouette with subtle groove rings and label center.
                val center = Offset(w * 0.62f, h * 0.54f)
                val outerRadius = minDim * 0.42f
                drawCircle(color = Color.Black.copy(alpha = 0.34f), radius = outerRadius, center = center)
                drawCircle(
                    color = Color.White.copy(alpha = 0.14f),
                    radius = outerRadius * 0.76f,
                    center = center,
                    style = Stroke(width = minDim * 0.014f),
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.10f),
                    radius = outerRadius * 0.56f,
                    center = center,
                    style = Stroke(width = minDim * 0.012f),
                )
                drawCircle(color = sleeve.accent.copy(alpha = 0.85f), radius = outerRadius * 0.28f, center = center)
                drawCircle(color = sleeve.secondary, radius = outerRadius * 0.07f, center = center)
            }

            1 -> {
                // Acoustic bar sequence anchored to the lower edge.
                val barCount = 5
                val barGap = w * 0.06f
                val barWidth = (w * 0.62f - barGap * (barCount - 1)) / barCount
                val startX = w * 0.19f
                val heights = floatArrayOf(0.28f, 0.54f, 0.40f, 0.66f, 0.34f)
                for (i in 0 until barCount) {
                    val barH = h * heights[i]
                    val x = startX + i * (barWidth + barGap)
                    val color = if (i == 3) sleeve.accent.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.22f)
                    drawRect(
                        color = color,
                        topLeft = Offset(x, h * 0.84f - barH),
                        size = Size(barWidth, barH),
                    )
                }
            }

            2 -> {
                // Concentric modernist quarter-arcs from bottom-left sleeve corner.
                val radii = floatArrayOf(0.86f, 0.64f, 0.42f)
                for (index in radii.indices) {
                    val r = minDim * radii[index]
                    val color = if (index == 1) sleeve.accent.copy(alpha = 0.68f) else Color.White.copy(alpha = 0.16f)
                    drawCircle(
                        color = color,
                        radius = r,
                        center = Offset(w * 0.16f, h * 0.88f),
                        style = Stroke(width = minDim * 0.055f),
                    )
                }
            }

            else -> {
                // Split sleeve geometry with warm accent disk and matte lower band.
                drawRect(
                    color = Color.Black.copy(alpha = 0.22f),
                    topLeft = Offset(0f, h * 0.62f),
                    size = Size(w, h * 0.38f),
                )
                drawCircle(
                    color = sleeve.accent.copy(alpha = 0.82f),
                    radius = minDim * 0.24f,
                    center = Offset(w * 0.50f, h * 0.42f),
                )
                drawRect(
                    color = Color.White.copy(alpha = 0.20f),
                    topLeft = Offset(w * 0.16f, h * 0.74f),
                    size = Size(w * 0.44f, h * 0.05f),
                )
                drawRect(
                    color = Color.White.copy(alpha = 0.12f),
                    topLeft = Offset(w * 0.16f, h * 0.83f),
                    size = Size(w * 0.28f, h * 0.04f),
                )
            }
        }
    }
}
