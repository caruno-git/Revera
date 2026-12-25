/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraGlyphSwap
import app.revera.desktop.ui.look.reveraLiquidGlass
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.isActive

private val CoverTileShape = RoundedCornerShape(12.dp)
private val MotionControlShape = RoundedCornerShape(10.dp)
private const val COVERS_PER_COLUMN = 6
private const val SEAMLESS_CYCLES = 2

private data class SleevePalette(
    val top: Color,
    val mid: Color,
    val bottom: Color,
    val accent: Color,
    val motif: Int,
)

private val CuratedSleeves = listOf(
    SleevePalette(Color(0xFF1DB954), Color(0xFF134E35), Color(0xFF091B14), Color(0xFF8EF5B2), 0),
    SleevePalette(Color(0xFFFF4F7B), Color(0xFF7B1F4E), Color(0xFF230A1A), Color(0xFFFFB2C7), 4),
    SleevePalette(Color(0xFF3A7BD5), Color(0xFF1B3A6B), Color(0xFF0A1428), Color(0xFF7CE8FF), 2),
    SleevePalette(Color(0xFFFF8C42), Color(0xFF8C2F1C), Color(0xFF280D08), Color(0xFFFFD166), 3),
    SleevePalette(Color(0xFF7C3AED), Color(0xFF3E1C78), Color(0xFF130924), Color(0xFFE0B3FF), 5),
    SleevePalette(Color(0xFF14B8A6), Color(0xFF0F4C5C), Color(0xFF071A21), Color(0xFF72F2EB), 1),
    SleevePalette(Color(0xFFE63946), Color(0xFF6B1628), Color(0xFF1F070E), Color(0xFFFFB4A2), 0),
    SleevePalette(Color(0xFFF59E0B), Color(0xFF78350F), Color(0xFF241205), Color(0xFFFDE68A), 3),
    SleevePalette(Color(0xFFEC4899), Color(0xFF5B21B6), Color(0xFF180932), Color(0xFFFBCFE8), 4),
    SleevePalette(Color(0xFF06B6D4), Color(0xFF1E3A8A), Color(0xFF0A1330), Color(0xFFA5F3FC), 2),
    SleevePalette(Color(0xFF84CC16), Color(0xFF2E5918), Color(0xFF102008), Color(0xFFD9F99D), 1),
    SleevePalette(Color(0xFFFB7185), Color(0xFF9F1239), Color(0xFF2B0714), Color(0xFFFFE4E6), 5),
    SleevePalette(Color(0xFF6366F1), Color(0xFF312E81), Color(0xFF0F0E2B), Color(0xFFC7D2FE), 0),
    SleevePalette(Color(0xFF22C55E), Color(0xFF115E59), Color(0xFF062020), Color(0xFFA7F3D0), 4),
    SleevePalette(Color(0xFFF97316), Color(0xFF9A3412), Color(0xFF2B0E06), Color(0xFFFED7AA), 2),
    SleevePalette(Color(0xFF38BDF8), Color(0xFF0369A1), Color(0xFF082032), Color(0xFFBAE6FD), 5),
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
        val gap = 11.dp
        val span = if (maxWidth > maxHeight * 0.65f) maxWidth else maxHeight * 0.65f
        val tileSize = (span * 1.40f / columns - gap).coerceAtLeast(90.dp)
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
                val speedPx = with(density) { (12 + col * 4).dp.toPx() }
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
                        VibrantSleeveTile(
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
                0.0f to pageColor.copy(alpha = 0.08f),
                0.58f to pageColor.copy(alpha = 0.34f),
                0.86f to pageColor.copy(alpha = 0.84f),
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
                    .padding(18.dp),
            )
        } else {
            Text(
                text = "Lite GPU: cover motion paused",
                color = palette.textSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(18.dp)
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
    var focused by remember { mutableStateOf(false) }
    val label = if (paused) "Resume cover wall motion" else "Pause cover wall motion"

    val surfaceModifier = if (palette.isImmersive) {
        Modifier.reveraLiquidGlass(
            shape = MotionControlShape,
            tint = palette.glassFill,
            hovered = hovered,
            liteGpuMode = palette.liteGpuMode,
        )
    } else {
        Modifier
            .clip(MotionControlShape)
            .background(if (hovered) palette.surfaceRaised else palette.surface.copy(alpha = 0.86f))
            .border(1.dp, palette.border, MotionControlShape)
    }

    Row(
        modifier = modifier
            .then(surfaceModifier)
            .then(if (focused) Modifier.border(1.5.dp, palette.accent, MotionControlShape) else Modifier)
            .hoverable(interactionSource)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = label }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(
                pressedScale = 0.95f,
                liteGpuMode = palette.liteGpuMode,
                onClick = onToggle,
            )
            .padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ReveraGlyphSwap(
            targetState = paused,
            liteGpuMode = palette.liteGpuMode,
        ) { isPaused ->
            Icon(
                imageVector = if (isPaused) DesktopReveraIcons.Play else DesktopReveraIcons.Pause,
                contentDescription = null,
                tint = palette.textPrimary,
                modifier = Modifier.size(13.dp),
            )
        }
        Text(
            text = if (paused) "Resume motion" else "Pause motion",
            color = palette.textSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun VibrantSleeveTile(
    sleeve: SleevePalette,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val minDim = minOf(w, h)

        drawRect(
            brush = Brush.linearGradient(
                colorStops = arrayOf(
                    0.0f to sleeve.top,
                    0.52f to sleeve.mid,
                    1.0f to sleeve.bottom,
                ),
                start = Offset(0f, 0f),
                end = Offset(w, h),
            ),
        )

        // Soft ambient top-left glow to give each album tile photographic depth.
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(sleeve.accent.copy(alpha = 0.34f), Color.Transparent),
                center = Offset(w * 0.22f, h * 0.18f),
                radius = minDim * 0.72f,
            ),
            radius = minDim * 0.72f,
            center = Offset(w * 0.22f, h * 0.18f),
        )

        when (sleeve.motif) {
            0 -> {
                val center = Offset(w * 0.60f, h * 0.54f)
                val outerRadius = minDim * 0.42f
                drawCircle(color = Color.Black.copy(alpha = 0.38f), radius = outerRadius, center = center)
                drawCircle(color = Color.White.copy(alpha = 0.16f), radius = outerRadius * 0.78f, center = center, style = Stroke(minDim * 0.014f))
                drawCircle(color = Color.White.copy(alpha = 0.12f), radius = outerRadius * 0.58f, center = center, style = Stroke(minDim * 0.012f))
                drawCircle(color = sleeve.accent.copy(alpha = 0.90f), radius = outerRadius * 0.29f, center = center)
                drawCircle(color = sleeve.bottom, radius = outerRadius * 0.08f, center = center)
            }

            1 -> {
                val barCount = 5
                val barGap = w * 0.055f
                val barWidth = (w * 0.64f - barGap * (barCount - 1)) / barCount
                val startX = w * 0.18f
                val heights = floatArrayOf(0.28f, 0.58f, 0.42f, 0.70f, 0.36f)
                val barCorner = CornerRadius(barWidth * 0.4f, barWidth * 0.4f)
                for (i in 0 until barCount) {
                    val barH = h * heights[i]
                    val x = startX + i * (barWidth + barGap)
                    val color = if (i == 3) sleeve.accent.copy(alpha = 0.92f) else Color.White.copy(alpha = 0.26f)
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(x, h * 0.84f - barH),
                        size = Size(barWidth, barH),
                        cornerRadius = barCorner,
                    )
                }
            }

            2 -> {
                val radii = floatArrayOf(0.88f, 0.65f, 0.42f)
                for (index in radii.indices) {
                    val r = minDim * radii[index]
                    val color = if (index == 1) sleeve.accent.copy(alpha = 0.76f) else Color.White.copy(alpha = 0.20f)
                    drawCircle(
                        color = color,
                        radius = r,
                        center = Offset(w * 0.15f, h * 0.88f),
                        style = Stroke(width = minDim * 0.055f),
                    )
                }
            }

            3 -> {
                drawRect(color = Color.Black.copy(alpha = 0.26f), topLeft = Offset(0f, h * 0.62f), size = Size(w, h * 0.38f))
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(sleeve.accent, sleeve.top.copy(alpha = 0.70f)),
                        center = Offset(w * 0.50f, h * 0.42f),
                        radius = minDim * 0.27f,
                    ),
                    radius = minDim * 0.26f,
                    center = Offset(w * 0.50f, h * 0.42f),
                )
                drawRoundRect(color = Color.White.copy(alpha = 0.28f), topLeft = Offset(w * 0.16f, h * 0.73f), size = Size(w * 0.46f, h * 0.052f), cornerRadius = CornerRadius(4f, 4f))
                drawRoundRect(color = Color.White.copy(alpha = 0.16f), topLeft = Offset(w * 0.16f, h * 0.83f), size = Size(w * 0.30f, h * 0.040f), cornerRadius = CornerRadius(4f, 4f))
            }

            4 -> {
                // Diagonal prism ribbon with luminous core orb.
                val beam = Path().apply {
                    moveTo(w * 0.08f, h * 0.86f)
                    lineTo(w * 0.72f, h * 0.08f)
                    lineTo(w * 0.96f, h * 0.26f)
                    lineTo(w * 0.32f, h * 0.98f)
                    close()
                }
                drawPath(
                    path = beam,
                    brush = Brush.linearGradient(
                        colors = listOf(sleeve.accent.copy(alpha = 0.52f), Color.White.copy(alpha = 0.14f)),
                        start = Offset(w * 0.15f, h * 0.85f),
                        end = Offset(w * 0.85f, h * 0.15f),
                    ),
                )
                drawCircle(color = Color.White.copy(alpha = 0.82f), radius = minDim * 0.13f, center = Offset(w * 0.64f, h * 0.36f))
            }

            else -> {
                // Minimalist stacked horizon stripes and luminous accent badge.
                drawCircle(color = sleeve.accent.copy(alpha = 0.28f), radius = minDim * 0.36f, center = Offset(w * 0.72f, h * 0.32f))
                drawCircle(color = sleeve.accent.copy(alpha = 0.88f), radius = minDim * 0.15f, center = Offset(w * 0.72f, h * 0.32f))
                for (band in 0..2) {
                    val y = h * (0.64f + band * 0.10f)
                    val widthFactor = 0.62f - band * 0.12f
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.26f - band * 0.05f),
                        topLeft = Offset(w * 0.16f, y),
                        size = Size(w * widthFactor, h * 0.048f),
                        cornerRadius = CornerRadius(4f, 4f),
                    )
                }
            }
        }

        // Subtle laminated sleeve specular top highlight.
        drawRect(
            brush = Brush.verticalGradient(
                colorStops = arrayOf(
                    0.0f to Color.White.copy(alpha = 0.18f),
                    0.22f to Color.Transparent,
                ),
            ),
        )
    }
}
