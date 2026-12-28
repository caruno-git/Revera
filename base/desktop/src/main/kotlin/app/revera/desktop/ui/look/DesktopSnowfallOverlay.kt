package app.revera.desktop.ui.look

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ImageInfo
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

class DesktopSnowLedgeRegistry {
    private val boundsById = ConcurrentHashMap<String, RegisteredLedge>()
    @Volatile
    private var rootTopLeft: Offset = Offset.Zero
    @Volatile
    private var version: Long = 0L

    private data class RegisteredLedge(
        val id: String,
        val rectInRoot: Rect,
        val maxHeightPx: Float,
        val overhangPx: Float,
        val seedScale: Float,
    )

    fun updateRootCoordinates(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        val bounds = coordinates.boundsInRoot()
        if (abs(bounds.left - rootTopLeft.x) > 0.5f || abs(bounds.top - rootTopLeft.y) > 0.5f) {
            rootTopLeft = Offset(bounds.left, bounds.top)
            version++
        }
    }

    fun register(
        id: String,
        coordinates: LayoutCoordinates,
        maxHeightPx: Float,
        overhangPx: Float,
        seedScale: Float,
    ) {
        if (!coordinates.isAttached) return
        val rect = coordinates.boundsInRoot()
        if (rect.width < 24f || rect.height < 4f) return
        boundsById[id] = RegisteredLedge(
            id = id,
            rectInRoot = rect,
            maxHeightPx = maxHeightPx,
            overhangPx = overhangPx,
            seedScale = seedScale,
        )
        version++
    }

    fun unregister(id: String) {
        if (boundsById.remove(id) != null) {
            version++
        }
    }

    fun snapshotTargets(viewportWidth: Float, viewportHeight: Float, density: Float): List<SnowLedgeTarget> {
        val origin = rootTopLeft
        val list = ArrayList<SnowLedgeTarget>(boundsById.size + 1)
        for (entry in boundsById.values) {
            val left = (entry.rectInRoot.left - origin.x).coerceIn(0f, viewportWidth)
            val right = (entry.rectInRoot.right - origin.x).coerceIn(0f, viewportWidth)
            val topY = (entry.rectInRoot.top - origin.y).coerceIn(0f, viewportHeight)
            if (right - left >= 24f && topY in 4f..(viewportHeight - 2f)) {
                list.add(
                    SnowLedgeTarget(
                        id = entry.id,
                        left = left,
                        right = right,
                        topY = topY,
                        maxHeight = entry.maxHeightPx,
                        overhang = entry.overhangPx,
                        bottomDipCenter = false,
                        seedScale = entry.seedScale,
                    ),
                )
            }
        }
        if (viewportWidth > 24f && viewportHeight > 24f) {
            list.add(
                SnowLedgeTarget(
                    id = "window_bottom",
                    left = -8f,
                    right = viewportWidth + 8f,
                    topY = viewportHeight + 2f,
                    maxHeight = 12f * density,
                    overhang = 0f,
                    bottomDipCenter = true,
                    seedScale = 0.42f,
                ),
            )
        }
        return list
    }

    fun currentVersion(): Long = version
}

val LocalSnowLedgeRegistry = compositionLocalOf<DesktopSnowLedgeRegistry?> { null }

val LocalDesktopWindowShakeFeed = compositionLocalOf<DesktopWindowShakeFeed?> { null }

val LocalDesktopSnowfallSimulation = compositionLocalOf<DesktopSnowfallSimulation?> { null }

@Composable
fun Modifier.snowLedge(
    id: String,
    maxHeight: Dp = 14.dp,
    overhang: Dp = 2.dp,
    seedScale: Float = 0.40f,
): Modifier {
    val registry = LocalSnowLedgeRegistry.current ?: return this
    val density = LocalDensity.current
    val maxHeightPx = with(density) { maxHeight.toPx() }
    val overhangPx = with(density) { overhang.toPx() }

    DisposableEffect(registry, id) {
        onDispose { registry.unregister(id) }
    }

    return this.onGloballyPositioned { coords ->
        registry.register(
            id = id,
            coordinates = coords,
            maxHeightPx = maxHeightPx,
            overhangPx = overhangPx,
            seedScale = seedScale,
        )
    }
}

@Composable
fun DesktopSnowfallProvider(
    registry: DesktopSnowLedgeRegistry,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalSnowLedgeRegistry provides registry, content = content)
}

@Composable
fun DesktopSnowfallOverlay(
    enabled: Boolean,
    registry: DesktopSnowLedgeRegistry,
    simulation: DesktopSnowfallSimulation,
    liteGpuMode: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!enabled) return
    val density = LocalDensity.current.density
    val windowVisible = LocalDesktopWindowVisible.current
    val windowFocused = LocalDesktopWindowFocused.current
    val shakeFeed = LocalDesktopWindowShakeFeed.current
    val grainShaderBrush = remember { buildSnowGrainShaderBrush() }
    var frameTick by remember { mutableLongStateOf(0L) }
    val frontPath = remember { Path() }
    val crestPath = remember { Path() }

    LaunchedEffect(enabled, liteGpuMode, shakeFeed, windowVisible, windowFocused) {
        if (!windowVisible || liteGpuMode) return@LaunchedEffect
        var lastNanos = 0L
        val minStepNanos = when {
            !windowFocused -> 66_666_666L
            liteGpuMode -> 33_333_333L
            else -> 16_000_000L
        }
        while (true) {
            withFrameNanos { frameNanos ->
                shakeFeed?.drain()?.let { impulse ->
                    simulation.applyWindowShake(
                        dvx = impulse.dvx * density,
                        dvy = impulse.dvy * density,
                        winVx = impulse.winVx * density,
                        winVy = impulse.winVy * density,
                        shakeEnergy = impulse.shakeEnergy * density,
                    )
                }
                if (lastNanos == 0L) {
                    lastNanos = frameNanos
                    frameTick = frameNanos
                } else {
                    val deltaNanos = frameNanos - lastNanos
                    if (deltaNanos >= minStepNanos) {
                        lastNanos = frameNanos
                        simulation.step(deltaNanos / 1_000_000_000f)
                        frameTick = frameNanos
                    }
                }
            }
        }
    }

    Canvas(modifier = modifier) {
        if (size.width <= 1f || size.height <= 1f) return@Canvas
        val tick = frameTick
        if (tick < 0L) return@Canvas

        simulation.configureViewport(size.width, size.height)
        simulation.syncLedges(registry.snapshotTargets(size.width, size.height, density))

        val count = simulation.flakeX.size
        for (i in 0 until count) {
            val r = simulation.flakeRadius[i] * density
            val alpha = simulation.flakeAlpha[i]
            drawCircle(
                color = Color(0xFFF4F7FB).copy(alpha = alpha),
                radius = r,
                center = Offset(simulation.flakeX[i], simulation.flakeY[i]),
            )
        }

        val burstCount = simulation.burstX.size
        for (i in 0 until burstCount) {
            val life = simulation.burstLife[i]
            if (life <= 0f) continue
            val fade = (life / 0.8f).coerceIn(0f, 1f)
            drawCircle(
                color = Color(0xFFF7F9FC).copy(alpha = simulation.burstAlpha[i] * fade),
                radius = simulation.burstRadius[i] * density,
                center = Offset(simulation.burstX[i], simulation.burstY[i]),
            )
        }

        for (drift in simulation.drifts) {
            drawSnowDrift(
                drift = drift,
                density = density,
                grainBrush = grainShaderBrush,
                frontPath = frontPath,
                crestPath = crestPath,
            )
        }
    }
}

private fun DrawScope.drawSnowDrift(
    drift: SnowDriftField,
    density: Float,
    grainBrush: ShaderBrush,
    frontPath: Path,
    crestPath: Path,
) {
    val bins = drift.binCount
    if (bins < 3) return

    var maxFront = 0f
    for (i in 0 until bins) {
        if (drift.frontHeights[i] > maxFront) maxFront = drift.frontHeights[i]
    }
    if (maxFront < 0.8f) return

    buildDriftFillPath(frontPath, drift, drift.frontHeights, includeLip = !drift.bottomDipCenter, liftPx = 0f)
    buildDriftCrestPath(crestPath, drift, drift.frontHeights)

    val topBound = (drift.topY - maxFront - 2f).coerceAtLeast(0f)
    val bottomBound = drift.topY + drift.overhang + 4f

    drawPath(
        path = frontPath,
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFFF7F8FA), Color(0xFFEAECEF), Color(0xFFDCE0E6)),
            startY = topBound,
            endY = bottomBound,
        ),
    )

    clipPath(frontPath) {
        drawRect(
            brush = grainBrush,
            topLeft = Offset(drift.left - 8f, topBound),
            size = androidx.compose.ui.geometry.Size(
                (drift.right - drift.left) + 16f,
                (bottomBound - topBound).coerceAtLeast(1f),
            ),
            alpha = 0.52f,
        )
    }

    drawPath(
        path = crestPath,
        color = Color.White.copy(alpha = 0.82f),
        style = Stroke(width = 1.15f * density),
    )
}

private fun buildDriftFillPath(
    path: Path,
    drift: SnowDriftField,
    heights: FloatArray,
    includeLip: Boolean,
    liftPx: Float,
) {
    path.reset()
    val bins = drift.binCount
    if (bins < 2) return

    val baseY = drift.topY
    val startX = drift.xForBin(0)
    val startLip = if (includeLip) drift.lipOffsets[0] * (heights[0] / 6f).coerceIn(0f, 1f) else 0f
    path.moveTo(startX, baseY + startLip)

    val firstCrestY = baseY - heights[0] - liftPx
    path.lineTo(startX, firstCrestY)

    for (i in 0 until bins - 1) {
        val x0 = drift.xForBin(i)
        val y0 = baseY - heights[i] - liftPx
        val x1 = drift.xForBin(i + 1)
        val y1 = baseY - heights[i + 1] - liftPx
        val mx = (x0 + x1) * 0.5f
        val my = (y0 + y1) * 0.5f
        path.quadraticTo(x0, y0, mx, my)
    }

    val lastX = drift.xForBin(bins - 1)
    val lastCrestY = baseY - heights[bins - 1] - liftPx
    path.lineTo(lastX, lastCrestY)

    if (includeLip) {
        val lastLip = drift.lipOffsets[bins - 1] * (heights[bins - 1] / 6f).coerceIn(0f, 1f)
        path.lineTo(lastX, baseY + lastLip)
        for (i in bins - 1 downTo 1) {
            val x0 = drift.xForBin(i)
            val y0 = baseY + drift.lipOffsets[i] * (heights[i] / 6f).coerceIn(0f, 1f)
            val x1 = drift.xForBin(i - 1)
            val y1 = baseY + drift.lipOffsets[i - 1] * (heights[i - 1] / 6f).coerceIn(0f, 1f)
            val mx = (x0 + x1) * 0.5f
            val my = (y0 + y1) * 0.5f
            path.quadraticTo(x0, y0, mx, my)
        }
        path.lineTo(startX, baseY + startLip)
    } else {
        val tailDrop = if (drift.bottomDipCenter) 6f else 0f
        path.lineTo(lastX, baseY + tailDrop)
        path.lineTo(startX, baseY + tailDrop)
    }
    path.close()
}

private fun buildDriftCrestPath(
    path: Path,
    drift: SnowDriftField,
    heights: FloatArray,
) {
    path.reset()
    val bins = drift.binCount
    if (bins < 2) return
    val baseY = drift.topY
    var penDown = false
    for (i in 0 until bins - 1) {
        val h0 = heights[i]
        val h1 = heights[i + 1]
        if (h0 <= 0.6f && h1 <= 0.6f) {
            penDown = false
            continue
        }
        val x0 = drift.xForBin(i)
        val y0 = baseY - h0
        val x1 = drift.xForBin(i + 1)
        val y1 = baseY - h1
        if (!penDown) {
            path.moveTo(x0, y0)
            penDown = true
        }
        path.quadraticTo(x0, y0, (x0 + x1) * 0.5f, (y0 + y1) * 0.5f)
    }
    if (penDown && heights[bins - 1] > 0.6f) {
        path.lineTo(drift.xForBin(bins - 1), baseY - heights[bins - 1])
    }
}

private fun buildSnowGrainShaderBrush(): ShaderBrush {
    val size = 96
    val pixels = ByteArray(size * size * 4)
    var state = 0x51A7F9B3L
    for (i in 0 until size * size) {
        state = state * 1664525L + 1013904223L
        val v = ((state ushr 16) and 0xFFL).toInt()
        val off = i * 4
        val tone = when {
            v < 48 -> 158
            v < 118 -> 196
            v > 218 -> 255
            else -> 232
        }
        val alpha = when {
            v < 48 -> 94
            v < 118 -> 54
            v > 218 -> 112
            else -> 26
        }
        pixels[off] = (tone - 4).coerceAtLeast(0).toByte()
        pixels[off + 1] = tone.toByte()
        pixels[off + 2] = (tone + 4).coerceAtMost(255).toByte()
        pixels[off + 3] = alpha.toByte()
    }
    val bitmap = Bitmap()
    bitmap.allocPixels(ImageInfo.makeN32(size, size, ColorAlphaType.UNPREMUL))
    bitmap.installPixels(pixels)
    val composeBitmap: ImageBitmap = bitmap.asComposeImageBitmap()
    val shader = ImageShader(composeBitmap, TileMode.Repeated, TileMode.Repeated)
    return ShaderBrush(shader)
}
