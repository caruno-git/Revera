/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.look

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.skiaPaint
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toIntSize
import kotlinx.coroutines.launch
import org.jetbrains.skia.FilterBlurMode
import org.jetbrains.skia.MaskFilter
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil

private const val HIGHLIGHT_WIDTH_DP = 0.85f
private const val HIGHLIGHT_BLUR_DP = 0.45f
private const val HIGHLIGHT_ALPHA = 0.82f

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
    private val moveVersion = mutableIntStateOf(0)
    internal var clearColor: Color = Color.Black

    internal val moves: Int
        get() = moveVersion.intValue

    internal fun addSource(source: Source) {
        if (sources.none { it === source }) {
            sources.add(source)
        }
        signalChange()
    }

    internal fun removeSource(source: Source) {
        sources.removeAll { it === source }
        signalChange()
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
            val offset = try {
                srcCoords.localPositionOf(target)
            } catch (_: Exception) {
                target.positionInWindow() - srcCoords.positionInWindow()
            }
            with(scope) {
                withTransform({ translate(-offset.x, -offset.y) }) {
                    drawLayer(layer)
                }
            }
        }
    }
}

fun Modifier.desktopBackdropSource(
    backdrop: DesktopLayerBackdrop,
    clearColor: Color = Color.Black,
): Modifier = this then DesktopBackdropSourceElement(backdrop, clearColor)

private class DesktopBackdropSourceElement(
    val backdrop: DesktopLayerBackdrop,
    val clearColor: Color,
) : ModifierNodeElement<DesktopBackdropSourceNode>() {
    override fun create(): DesktopBackdropSourceNode = DesktopBackdropSourceNode(backdrop, clearColor)

    override fun update(node: DesktopBackdropSourceNode) {
        if (node.backdrop !== backdrop) {
            node.swapBackdrop(backdrop)
        }
        node.clearColor = clearColor
        backdrop.clearColor = clearColor
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "desktopBackdropSource"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DesktopBackdropSourceElement) return false
        return backdrop === other.backdrop && clearColor == other.clearColor
    }

    override fun hashCode(): Int = 31 * backdrop.hashCode() + clearColor.hashCode()
}

private class DesktopBackdropSourceNode(
    var backdrop: DesktopLayerBackdrop,
    var clearColor: Color,
) : DrawModifierNode, GlobalPositionAwareModifierNode, Modifier.Node() {
    private val source = DesktopLayerBackdrop.Source()
    private val pendingNotify = AtomicBoolean(false)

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
        if (coordinates.isAttached) {
            source.coordinates = coordinates
            backdrop.signalChange()
        }
    }

    override fun ContentDrawScope.draw() {
        if (size.width < 1f || size.height < 1f) {
            drawContent()
            return
        }
        val layer = source.layer
        if (layer == null || layer.isReleased) {
            drawContent()
            return
        }
        val recorded = runCatching {
            val density = requireDensity()
            layer.record(size.toIntSize()) {
                val prevDensity = drawContext.density
                drawContext.density = density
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
            scheduleGlassRefresh()
        }
    }

    private fun scheduleGlassRefresh() {
        if (!isAttached || !pendingNotify.compareAndSet(false, true)) return
        coroutineScope.launch {
            try {
                withFrameNanos { }
                if (isAttached) {
                    backdrop.signalChange()
                }
            } finally {
                pendingNotify.set(false)
            }
        }
    }

    override fun onDetach() {
        backdrop.removeSource(source)
        source.coordinates = null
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
): Modifier = this then DesktopBackdropGlassElement(
    backdrop = backdrop,
    shape = shape,
    tint = tint,
    adaptiveTint = adaptiveTint,
    refraction = refraction,
    rim = rim,
    pressScale = pressScale,
)

private class DesktopBackdropGlassElement(
    val backdrop: DesktopLayerBackdrop,
    val shape: Shape,
    val tint: Color,
    val adaptiveTint: Boolean,
    val refraction: Boolean,
    val rim: Boolean,
    val pressScale: Float,
) : ModifierNodeElement<DesktopBackdropGlassNode>() {
    override fun create(): DesktopBackdropGlassNode = DesktopBackdropGlassNode(
        backdrop = backdrop,
        shape = shape,
        tint = tint,
        adaptiveTint = adaptiveTint,
        refraction = refraction,
        rim = rim,
        pressScale = pressScale,
    )

    override fun update(node: DesktopBackdropGlassNode) {
        val invalidateHighlight = node.shape != shape || node.rim != rim
        val needsPlacement = node.shape != shape || node.pressScale != pressScale
        node.backdrop = backdrop
        node.shape = shape
        node.tint = tint
        node.adaptiveTint = adaptiveTint
        node.refraction = refraction
        node.rim = rim
        node.pressScale = pressScale
        if (invalidateHighlight) {
            node.resetCaches()
        }
        if (needsPlacement) {
            node.invalidatePlacement()
        }
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "desktopBackdropGlass"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DesktopBackdropGlassElement) return false
        return backdrop === other.backdrop &&
            shape == other.shape &&
            tint == other.tint &&
            adaptiveTint == other.adaptiveTint &&
            refraction == other.refraction &&
            rim == other.rim &&
            pressScale == other.pressScale
    }

    override fun hashCode(): Int {
        var result = backdrop.hashCode()
        result = 31 * result + shape.hashCode()
        result = 31 * result + tint.hashCode()
        result = 31 * result + adaptiveTint.hashCode()
        result = 31 * result + refraction.hashCode()
        result = 31 * result + rim.hashCode()
        result = 31 * result + pressScale.hashCode()
        return result
    }
}

private class DesktopBackdropGlassNode(
    var backdrop: DesktopLayerBackdrop,
    var shape: Shape,
    var tint: Color,
    var adaptiveTint: Boolean,
    var refraction: Boolean,
    var rim: Boolean,
    var pressScale: Float,
) : LayoutModifierNode, DrawModifierNode, GlobalPositionAwareModifierNode, Modifier.Node() {
    private var backdropLayer: GraphicsLayer? = null
    private var highlightLayer: GraphicsLayer? = null
    private val highlightPaint = Paint().apply { style = PaintingStyle.Stroke }
    private var clipPath = Path()
    private var coordinates: LayoutCoordinates? by mutableStateOf(null, neverEqualPolicy())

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
    private var cachedComposeEffect: RenderEffect? = null

    private val layerBlock: GraphicsLayerScope.() -> Unit = {
        clip = true
        this.shape = this@DesktopBackdropGlassNode.shape
        compositingStrategy = CompositingStrategy.Offscreen
        scaleX = pressScale
        scaleY = pressScale
    }

    fun resetCaches() {
        lastHighlightOutline = null
        lastHighlightSize = Size.Unspecified
        lastEffectSize = Size.Unspecified
        cachedComposeEffect = null
    }

    override fun onAttach() {
        val ctx = requireGraphicsContext()
        backdropLayer = ctx.createGraphicsLayer()
        highlightLayer = ctx.createGraphicsLayer()
    }

    override fun onDetach() {
        val ctx = requireGraphicsContext()
        backdropLayer?.let { ctx.releaseGraphicsLayer(it) }
        highlightLayer?.let { ctx.releaseGraphicsLayer(it) }
        backdropLayer = null
        highlightLayer = null
        coordinates = null
        resetCaches()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (coordinates.isAttached) {
            this.coordinates = coordinates
        }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(IntOffset.Zero, layerBlock = layerBlock)
        }
    }

    override fun ContentDrawScope.draw() {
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
            val blurSigma = lerpGlassFloat(6f, 14f, depth) * density * scaleFactor

            if (
                lastEffectSize != scaledSize ||
                lastEffectDensity != density ||
                lastEffectRefraction != refraction ||
                lastEffectShape != shape ||
                lastEffectDir != layoutDirection
            ) {
                lastEffectSize = scaledSize
                lastEffectDensity = density
                lastEffectRefraction = refraction
                lastEffectShape = shape
                lastEffectDir = layoutDirection
                cachedComposeEffect = DesktopLiquidGlassShaders.buildGlassImageFilter(
                    scope = this,
                    shape = shape,
                    scaledSize = scaledSize,
                    blurSigma = blurSigma,
                    depth = depth,
                    minDp = minDp,
                    scaleFactor = scaleFactor,
                    refraction = refraction,
                )?.asComposeRenderEffect()
            }
            layer.renderEffect = cachedComposeEffect
            layer.topLeft = IntOffset.Zero

            val drawn = runCatching {
                val drawDensity = requireDensity()
                layer.record(IntSize(scaledW, scaledH)) {
                    val prevDensity = drawContext.density
                    drawContext.density = drawDensity
                    try {
                        drawRect(color = backdrop.clearColor)
                        scale(scaleX = scaleFactor, scaleY = scaleFactor, pivot = Offset.Zero) {
                            backdrop.drawInto(this, coords)
                        }
                    } finally {
                        drawContext.density = prevDensity
                    }
                }
                scale(scaleX = 1f / scaleFactor, scaleY = 1f / scaleFactor, pivot = Offset.Zero) {
                    drawLayer(layer)
                }
            }.isSuccess

            if (!drawn) {
                drawRect(color = tint.copy(alpha = (tint.alpha + 0.18f).coerceAtMost(0.92f)), size = size)
            } else {
                val resolvedAlpha = if (adaptiveTint) lerpGlassFloat(tint.alpha, 0.70f, depth) else tint.alpha
                drawRect(color = tint.copy(alpha = resolvedAlpha), size = size)
            }
        } else {
            drawRect(color = tint.copy(alpha = (tint.alpha + 0.22f).coerceAtMost(0.94f)), size = size)
        }

        drawContent()

        if (rim) {
            drawSpecularHighlight()
        }
    }

    private fun DrawScope.drawSpecularHighlight() {
        val layer = highlightLayer ?: return
        if (layer.isReleased || size.width <= 1f || size.height <= 1f) return
        val outline = shape.createOutline(size, layoutDirection, this)
        val needsRecord = outline is Outline.Generic ||
            lastHighlightOutline != outline ||
            lastHighlightSize != size ||
            lastHighlightDensity != density ||
            lastHighlightDir != layoutDirection

        if (needsRecord) {
            lastHighlightOutline = outline
            lastHighlightSize = size
            lastHighlightDensity = density
            lastHighlightDir = layoutDirection

            val safeSize = IntSize(ceil(size.width).toInt() + 2, ceil(size.height).toInt() + 2)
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
            if (shader == null) {
                highlightPaint.color = Color.White.copy(alpha = 0.24f)
            }

            clipPath.reset()
            clipPath.addOutline(outline)

            val recorded = runCatching {
                layer.record(safeSize) {
                    translate(1f, 1f) {
                        val canvas = drawContext.canvas
                        canvas.save()
                        canvas.clipPath(clipPath)
                        canvas.drawOutline(outline, highlightPaint)
                        canvas.restore()
                    }
                }
            }.isSuccess
            if (!recorded) {
                resetCaches()
                return
            }
        }

        layer.alpha = HIGHLIGHT_ALPHA
        layer.blendMode = BlendMode.Plus
        translate(-1f, -1f) {
            drawLayer(layer)
        }
    }
}
