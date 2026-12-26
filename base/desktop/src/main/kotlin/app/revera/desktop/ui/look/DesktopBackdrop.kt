/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.look

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.skiaPaint
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toIntSize
import kotlinx.coroutines.launch
import org.jetbrains.skia.FilterBlurMode
import org.jetbrains.skia.ImageFilter as SkiaImageFilter
import org.jetbrains.skia.MaskFilter
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil

private const val HIGHLIGHT_WIDTH_DP = 0.80f
private const val HIGHLIGHT_BLUR_DP = 0.40f
private const val HIGHLIGHT_ALPHA = 0.38f
private const val GLASS_REFRESH_MIN_INTERVAL_NANOS = 80_000_000L

val LocalDesktopBackdrop = compositionLocalOf<DesktopLayerBackdrop?> { null }
val LocalDesktopOverlayInsets = compositionLocalOf { PaddingValues(0.dp) }

@Composable
fun rememberDesktopLayerBackdrop(): DesktopLayerBackdrop = remember { DesktopLayerBackdrop() }

@Stable
class DesktopLayerBackdrop internal constructor() {
    internal class Source {
        var coordinates: LayoutCoordinates? = null
        var layer: GraphicsLayer? = null
    }

    private val sources = ArrayList<Source>(2)
    private val glassNodes = ArrayList<DesktopBackdropGlassNode>(4)
    private val moveVersion = mutableIntStateOf(0)
    internal var clearColor: Color = Color.Black
    internal var contentGeneration: Int = 0
        private set
    internal var sourceRecordCount: Int = 0
    internal var glassBackdropRecordCount: Int = 0
    internal var glassDrawCount: Int = 0

    internal val moves: Int get() = moveVersion.intValue
    internal val activeSourceLayerCount: Int
        get() = sources.count { val layer = it.layer; layer != null && !layer.isReleased }
    internal val activeGlassLayerCount: Int
        get() = glassNodes.sumOf { it.activeLayerCount() }

    internal fun addSource(source: Source) {
        if (sources.none { it === source }) sources.add(source)
        contentGeneration += 1
        signalChange()
    }

    internal fun removeSource(source: Source) {
        sources.removeAll { it === source }
        contentGeneration += 1
        signalChange()
    }

    internal fun registerGlassNode(node: DesktopBackdropGlassNode) {
        if (glassNodes.none { it === node }) glassNodes.add(node)
    }

    internal fun unregisterGlassNode(node: DesktopBackdropGlassNode) {
        glassNodes.removeAll { it === node }
    }

    internal fun onSourceRecorded() {
        contentGeneration += 1
        sourceRecordCount += 1
    }

    internal fun sourceCount(): Int = sources.size

    internal fun sourceOffsetAt(index: Int, target: LayoutCoordinates): Offset {
        val source = sources.getOrNull(index) ?: return Offset.Unspecified
        val srcCoords = source.coordinates ?: return Offset.Unspecified
        val layer = source.layer ?: return Offset.Unspecified
        if (!srcCoords.isAttached || layer.isReleased || layer.size.width <= 0) return Offset.Unspecified
        return resolveOffset(srcCoords, target)
    }

    internal fun signalChange() {
        moveVersion.intValue += 1
    }

    internal fun isInsideSource(target: LayoutCoordinates): Boolean = sources.any { source ->
        var node: LayoutCoordinates? = target
        while (node != null) {
            if (node === source.coordinates) return@any true
            node = node.parentCoordinates
        }
        false
    }

    internal fun canSample(target: LayoutCoordinates?): Boolean {
        if (target == null || !target.isAttached) return false
        if (isInsideSource(target)) return false
        return sources.any { source ->
            val coords = source.coordinates
            val layer = source.layer
            coords != null && coords.isAttached && layer != null && !layer.isReleased && layer.size.width > 0
        }
    }

    internal fun drawInto(scope: DrawScope, target: LayoutCoordinates) {
        for (index in sources.indices) {
            val source = sources[index]
            val srcCoords = source.coordinates ?: continue
            val layer = source.layer ?: continue
            if (!srcCoords.isAttached || layer.isReleased || layer.size.width <= 0) continue
            val offset = resolveOffset(srcCoords, target)
            with(scope) {
                withTransform({ translate(-offset.x, -offset.y) }) {
                    drawLayer(layer)
                }
            }
        }
    }

    private fun resolveOffset(srcCoords: LayoutCoordinates, target: LayoutCoordinates): Offset = try {
        srcCoords.localPositionOf(target)
    } catch (_: Exception) {
        target.positionInWindow() - srcCoords.positionInWindow()
    }
}

fun Modifier.desktopBackdropSource(
    backdrop: DesktopLayerBackdrop,
    clearColor: Color = Color.Black,
): Modifier = this
    .graphicsLayer()
    .then(DesktopBackdropSourceElement(backdrop, clearColor))

private class DesktopBackdropSourceElement(
    val backdrop: DesktopLayerBackdrop,
    val clearColor: Color,
) : ModifierNodeElement<DesktopBackdropSourceNode>() {
    override fun create(): DesktopBackdropSourceNode = DesktopBackdropSourceNode(backdrop, clearColor)

    override fun update(node: DesktopBackdropSourceNode) {
        if (node.backdrop !== backdrop) node.swapBackdrop(backdrop)
        node.clearColor = clearColor
        backdrop.clearColor = clearColor
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() { name = "desktopBackdropSource" }

    override fun equals(other: Any?): Boolean =
        this === other || (other is DesktopBackdropSourceElement && backdrop === other.backdrop && clearColor == other.clearColor)

    override fun hashCode(): Int = 31 * backdrop.hashCode() + clearColor.hashCode()
}

private class DesktopBackdropSourceNode(
    var backdrop: DesktopLayerBackdrop,
    var clearColor: Color,
) : DrawModifierNode, GlobalPositionAwareModifierNode, Modifier.Node() {
    private val source = DesktopLayerBackdrop.Source()
    private val pendingNotify = AtomicBoolean(false)
    @Volatile private var cooldownActive = false
    @Volatile private var skippedDuringCooldown = false
    private var lastRecordedSize = IntSize.Zero
    private var lastPosInWindow = Offset.Unspecified
    private var lastSize = IntSize.Zero

    override fun onAttach() {
        backdrop.clearColor = clearColor
        source.layer = requireGraphicsContext().createGraphicsLayer()
        backdrop.addSource(source)
    }

    fun swapBackdrop(next: DesktopLayerBackdrop) {
        backdrop.removeSource(source)
        backdrop = next
        backdrop.clearColor = clearColor
        backdrop.addSource(source)
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        val pos = coordinates.positionInWindow()
        val sz = coordinates.size
        val changed = source.coordinates !== coordinates || pos != lastPosInWindow || sz != lastSize
        source.coordinates = coordinates
        if (changed) {
            lastPosInWindow = pos
            lastSize = sz
            backdrop.signalChange()
        }
    }

    override fun ContentDrawScope.draw() {
        val layer = source.layer
        val targetSize = size.toIntSize()
        if (size.width < 1f || size.height < 1f || layer == null || layer.isReleased) {
            drawContent()
            return
        }
        val mustRecord = !cooldownActive || lastRecordedSize != targetSize || backdrop.sourceRecordCount == 0
        if (!mustRecord) {
            skippedDuringCooldown = true
            drawContent()
            return
        }
        skippedDuringCooldown = false
        lastRecordedSize = targetSize
        val recorded = runCatching {
            val drawDensity = requireDensity()
            layer.record(targetSize) {
                val prevDensity = drawContext.density
                drawContext.density = drawDensity
                try {
                    drawRect(color = clearColor)
                    this@draw.drawContent()
                } finally {
                    drawContext.density = prevDensity
                }
            }
            drawLayer(layer)
        }.isSuccess
        if (!recorded) {
            drawContent()
        } else {
            cooldownActive = true
            backdrop.onSourceRecorded()
            scheduleGlassRefresh()
        }
    }

    private fun scheduleGlassRefresh() {
        if (!isAttached || !pendingNotify.compareAndSet(false, true)) return
        coroutineScope.launch {
            try {
                // Signal glass on the next frame, then hold cooldown (~12.5 Hz max) so rapid
                // scrolling draws content directly without re-recording the full window every frame.
                val startNanos = withFrameNanos { it }
                if (isAttached) backdrop.signalChange()
                var now = startNanos
                while (isAttached && now - startNanos < GLASS_REFRESH_MIN_INTERVAL_NANOS) {
                    now = withFrameNanos { it }
                }
                cooldownActive = false
                if (isAttached && skippedDuringCooldown) {
                    skippedDuringCooldown = false
                    invalidateDraw()
                }
            } finally {
                cooldownActive = false
                pendingNotify.set(false)
            }
        }
    }

    override fun onDetach() {
        backdrop.removeSource(source)
        source.coordinates = null
        cooldownActive = false
        skippedDuringCooldown = false
        lastRecordedSize = IntSize.Zero
        lastPosInWindow = Offset.Unspecified
        lastSize = IntSize.Zero
        source.layer?.let { layer ->
            requireGraphicsContext().releaseGraphicsLayer(layer)
            source.layer = null
        }
    }
}

internal fun Modifier.desktopBackdropGlass(
    backdrop: DesktopLayerBackdrop,
    shape: Shape,
    tint: Color,
    adaptiveTint: Boolean,
    refraction: Boolean,
    rim: Boolean,
    pressScale: Float = 1f,
): Modifier = this
    .graphicsLayer {
        clip = true
        this.shape = shape
        scaleX = pressScale
        scaleY = pressScale
    }
    .then(DesktopBackdropGlassElement(backdrop, shape, tint, adaptiveTint, refraction, rim))

private class DesktopBackdropGlassElement(
    val backdrop: DesktopLayerBackdrop,
    val shape: Shape,
    val tint: Color,
    val adaptiveTint: Boolean,
    val refraction: Boolean,
    val rim: Boolean,
) : ModifierNodeElement<DesktopBackdropGlassNode>() {
    override fun create(): DesktopBackdropGlassNode =
        DesktopBackdropGlassNode(backdrop, shape, tint, adaptiveTint, refraction, rim)

    override fun update(node: DesktopBackdropGlassNode) {
        val invalidateHighlight = node.shape != shape || node.rim != rim
        if (node.backdrop !== backdrop) node.swapBackdrop(backdrop)
        node.shape = shape
        node.tint = tint
        node.adaptiveTint = adaptiveTint
        node.refraction = refraction
        node.rim = rim
        if (invalidateHighlight) node.resetCaches()
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "desktopBackdropGlass"
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is DesktopBackdropGlassElement &&
            backdrop === other.backdrop && shape == other.shape && tint == other.tint &&
            adaptiveTint == other.adaptiveTint && refraction == other.refraction && rim == other.rim)

    override fun hashCode(): Int {
        var result = backdrop.hashCode()
        result = 31 * result + shape.hashCode()
        result = 31 * result + tint.hashCode()
        result = 31 * result + adaptiveTint.hashCode()
        result = 31 * result + refraction.hashCode()
        return 31 * result + rim.hashCode()
    }
}

private data class BackdropRecordStamp(
    val backdrop: DesktopLayerBackdrop, val contentGen: Int, val primaryOffset: Offset,
    val scaledW: Int, val scaledH: Int, val clearColor: Color, val filter: SkiaImageFilter?,
    val density: Float, val fontScale: Float,
)

internal class DesktopBackdropGlassNode(
    var backdrop: DesktopLayerBackdrop, var shape: Shape, var tint: Color,
    var adaptiveTint: Boolean, var refraction: Boolean, var rim: Boolean,
) : DrawModifierNode, GlobalPositionAwareModifierNode, Modifier.Node() {
    private var backdropLayer: GraphicsLayer? = null
    private var highlightLayer: GraphicsLayer? = null
    private val highlightPaint = Paint().apply { style = PaintingStyle.Stroke }
    private val rasterCache = DesktopGlassRasterCache()
    private var cachedBlurredBitmap: ImageBitmap? = null
    private var cachedHighlightBitmap: ImageBitmap? = null
    private var clipPath = Path()
    private var coordinates: LayoutCoordinates? = null
    private var lastCoordsPosInWindow = Offset.Unspecified
    private var lastCoordsSize = IntSize.Zero

    private var lastHighlightOutline: Outline? = null
    private var lastHighlightSize = Size.Unspecified
    private var lastHighlightDensity = Float.NaN
    private var lastHighlightDir: LayoutDirection? = null
    private var lastBlurPx = Float.NaN
    private var lastEffectSize = Size.Unspecified
    private var lastEffectDensity = Float.NaN
    private var lastEffectRefraction = false
    private var lastEffectShape: Shape? = null
    private var lastEffectDir: LayoutDirection? = null
    private var cachedSkiaFilter: SkiaImageFilter? = null
    private var lastRecordStamp: BackdropRecordStamp? = null

    fun activeLayerCount(): Int =
        (if (backdropLayer?.isReleased == false) 1 else 0) + (if (highlightLayer?.isReleased == false) 1 else 0)

    fun swapBackdrop(next: DesktopLayerBackdrop) {
        if (isAttached) backdrop.unregisterGlassNode(this)
        backdrop = next
        if (isAttached) backdrop.registerGlassNode(this)
        lastRecordStamp = null
        cachedBlurredBitmap = null
    }

    fun resetCaches() {
        lastHighlightOutline = null
        lastHighlightSize = Size.Unspecified
        lastEffectSize = Size.Unspecified
        cachedSkiaFilter = null
        lastRecordStamp = null
        cachedBlurredBitmap = null
        cachedHighlightBitmap = null
    }

    override fun onAttach() {
        val ctx = requireGraphicsContext()
        backdropLayer = ctx.createGraphicsLayer()
        highlightLayer = ctx.createGraphicsLayer()
        backdrop.registerGlassNode(this)
    }

    override fun onDetach() {
        val ctx = requireGraphicsContext()
        backdropLayer?.let { ctx.releaseGraphicsLayer(it) }
        highlightLayer?.let { ctx.releaseGraphicsLayer(it) }
        backdropLayer = null
        highlightLayer = null
        backdrop.unregisterGlassNode(this)
        coordinates = null
        lastCoordsPosInWindow = Offset.Unspecified
        lastCoordsSize = IntSize.Zero
        rasterCache.release()
        resetCaches()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        val pos = coordinates.positionInWindow()
        val sz = coordinates.size
        val changed = this.coordinates !== coordinates || pos != lastCoordsPosInWindow || sz != lastCoordsSize
        this.coordinates = coordinates
        if (changed) {
            lastCoordsPosInWindow = pos
            lastCoordsSize = sz
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        backdrop.glassDrawCount += 1
        val layer = backdropLayer
        val coords = coordinates
        val moveTick = backdrop.moves
        val usable = layer != null && coords != null && !layer.isReleased &&
            size.width > 1f && size.height > 1f &&
            backdrop.canSample(coords) && moveTick >= 0

        if (usable) {
            val scaleFactor = DESKTOP_GLASS_SCALE
            val scaledW = (size.width * scaleFactor).toInt().coerceAtLeast(1)
            val scaledH = (size.height * scaleFactor).toInt().coerceAtLeast(1)
            val scaledSize = Size(scaledW.toFloat(), scaledH.toFloat())
            val minDp = size.minDimension / density
            val depth = ((minDp - THIN_SURFACE_DP) / (LARGE_SURFACE_DP - THIN_SURFACE_DP)).coerceIn(0f, 1f)
            val blurSigma = lerpGlassFloat(11f, 16f, depth) * density * scaleFactor

            if (lastEffectSize != scaledSize || lastEffectDensity != density ||
                lastEffectRefraction != refraction || lastEffectShape != shape || lastEffectDir != layoutDirection
            ) {
                lastEffectSize = scaledSize
                lastEffectDensity = density
                lastEffectRefraction = refraction
                lastEffectShape = shape
                lastEffectDir = layoutDirection
                cachedSkiaFilter = DesktopLiquidGlassShaders.buildGlassImageFilter(
                    this, shape, scaledSize, blurSigma, depth, minDp, scaleFactor, refraction = false,
                )
            }

            val drawDensity = requireDensity()
            val clearCol = backdrop.clearColor
            val targetStamp = if (backdrop.sourceCount() == 1) {
                BackdropRecordStamp(
                    backdrop, backdrop.contentGeneration, backdrop.sourceOffsetAt(0, coords),
                    scaledW, scaledH, clearCol, cachedSkiaFilter, drawDensity.density, drawDensity.fontScale,
                )
            } else null

            var blurredBmp = if (targetStamp != null && lastRecordStamp == targetStamp) cachedBlurredBitmap else null
            if (blurredBmp == null) {
                blurredBmp = rasterCache.rasterizeBlurredBackdrop(
                    scaledW, scaledH, drawDensity, layoutDirection, clearCol, scaleFactor, cachedSkiaFilter, backdrop, coords,
                )
                cachedBlurredBitmap = blurredBmp
                if (blurredBmp != null) {
                    backdrop.glassBackdropRecordCount += 1
                    lastRecordStamp = targetStamp
                } else {
                    lastRecordStamp = null
                }
            }

            if (blurredBmp != null) {
                val dstSize = IntSize(ceil(size.width).toInt().coerceAtLeast(1), ceil(size.height).toInt().coerceAtLeast(1))
                drawImage(image = blurredBmp, dstSize = dstSize, filterQuality = FilterQuality.Low)
                val resolvedAlpha = if (adaptiveTint) lerpGlassFloat(tint.alpha, 0.52f, depth) else tint.alpha
                drawRect(color = tint.copy(alpha = resolvedAlpha), size = size)
            } else {
                drawRect(color = tint.copy(alpha = (tint.alpha + 0.18f).coerceAtMost(0.92f)), size = size)
            }
        } else {
            lastRecordStamp = null
            cachedBlurredBitmap = null
            drawRect(color = tint.copy(alpha = (tint.alpha + 0.22f).coerceAtMost(0.94f)), size = size)
        }

        drawContent()
        if (rim) drawSpecularHighlight()
    }

    private fun DrawScope.drawSpecularHighlight() {
        val layer = highlightLayer ?: return
        if (layer.isReleased || size.width <= 1f || size.height <= 1f) return
        val outline = shape.createOutline(size, layoutDirection, this)
        val needsRecord = cachedHighlightBitmap == null ||
            outline is Outline.Generic ||
            lastHighlightOutline != outline ||
            lastHighlightSize != size ||
            lastHighlightDensity != density ||
            lastHighlightDir != layoutDirection

        if (needsRecord) {
            lastHighlightOutline = outline
            lastHighlightSize = size
            lastHighlightDensity = density
            lastHighlightDir = layoutDirection

            val safeW = (ceil(size.width).toInt() + 2).coerceAtLeast(2)
            val safeH = (ceil(size.height).toInt() + 2).coerceAtLeast(2)
            val widthPx = ceil((HIGHLIGHT_WIDTH_DP.dp.toPx()).coerceAtMost(size.minDimension * 0.5f)) * 2f
            val blurPx = HIGHLIGHT_BLUR_DP.dp.toPx()

            highlightPaint.color = Color.White
            highlightPaint.strokeWidth = widthPx
            val skiaPaint = highlightPaint.skiaPaint
            if (lastBlurPx != blurPx) {
                skiaPaint.maskFilter = if (blurPx > 0f) MaskFilter.makeBlur(FilterBlurMode.NORMAL, blurPx, true) else null
                lastBlurPx = blurPx
            }
            val shader = DesktopLiquidGlassShaders.buildHighlightShader(this, shape, size)
            skiaPaint.shader = shader
            if (shader == null) highlightPaint.color = Color.White.copy(alpha = 0.24f)

            clipPath.reset()
            clipPath.addOutline(outline)
            cachedHighlightBitmap = rasterCache.rasterizeHighlight(safeW, safeH, clipPath, outline, highlightPaint)
        }

        cachedHighlightBitmap?.let { bmp ->
            drawImage(
                image = bmp,
                dstOffset = IntOffset(-1, -1),
                alpha = HIGHLIGHT_ALPHA,
                blendMode = BlendMode.Plus,
                filterQuality = FilterQuality.Low,
            )
        }
    }
}
