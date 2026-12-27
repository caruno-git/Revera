/*
 * Vendored from Kyant0/backdrop v2.0.0 (io.github.kyant0:backdrop)
 * https://github.com/Kyant0/backdrop — Copyright 2025 Kyant0, Apache License 2.0
 *
 * Vendored so the library ships as source with this app (binary AARs compiled
 * against older Compose broke at runtime) and to add a backdrop resolution
 * scale for cheaper effect rendering. KMP expect/actual declarations were
 * merged into this single Android source set. Package renamed accordingly.
 * Myspoti copy taken from BitChord's vendored tree (github.com/kushagrasinghx/BitChord,
 * app/src/main/java/com/music/bitchord/ui/components/backdrop at edc1e6f), which adds
 * backdropScale and exportedBackdrop to drawBackdrop. Package renamed again for Myspoti.
 */
package com.music.spotui.ui.immersive.shell.backdrop.shadow

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.music.spotui.ui.immersive.shell.backdrop.internal.ShapeProvider
import com.music.spotui.ui.immersive.shell.backdrop.internal.clipOutline
import com.music.spotui.ui.immersive.shell.backdrop.isRenderEffectSupported

internal class InnerShadowRecordCache {
    private var hasRecord = false
    private var lastOutline: Outline? = null
    private var lastSize = Size.Unspecified
    private var lastDensity = Float.NaN
    private var lastLayoutDirection: LayoutDirection? = null
    private var lastOffsetX = Float.NaN
    private var lastOffsetY = Float.NaN
    private var lastColor = Color.Unspecified

    fun needsRecord(
        outline: Outline,
        size: Size,
        density: Float,
        layoutDirection: LayoutDirection,
        offsetX: Float,
        offsetY: Float,
        color: Color
    ): Boolean {
        if (outline is Outline.Generic) {
            hasRecord = false
            return true
        }
        val hit = hasRecord &&
            lastOutline == outline &&
            lastSize == size &&
            lastDensity == density &&
            lastLayoutDirection == layoutDirection &&
            lastOffsetX == offsetX &&
            lastOffsetY == offsetY &&
            lastColor == color
        if (hit) return false
        hasRecord = true
        lastOutline = outline
        lastSize = size
        lastDensity = density
        lastLayoutDirection = layoutDirection
        lastOffsetX = offsetX
        lastOffsetY = offsetY
        lastColor = color
        return true
    }

    fun reset() {
        hasRecord = false
        lastOutline = null
        lastSize = Size.Unspecified
        lastDensity = Float.NaN
        lastLayoutDirection = null
        lastOffsetX = Float.NaN
        lastOffsetY = Float.NaN
        lastColor = Color.Unspecified
    }
}

internal class InnerShadowElement(
    val shapeProvider: ShapeProvider,
    val shadow: () -> InnerShadow?,
    val drawEnabled: (() -> Boolean)? = null
) : ModifierNodeElement<InnerShadowNode>() {

    override fun create(): InnerShadowNode {
        return InnerShadowNode(shapeProvider, shadow, drawEnabled)
    }

    override fun update(node: InnerShadowNode) {
        node.shapeProvider = shapeProvider
        node.shadow = shadow
        node.drawEnabled = drawEnabled
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "innerShadow"
        properties["shapeProvider"] = shapeProvider
        properties["shadow"] = shadow
        properties["drawEnabled"] = drawEnabled
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is InnerShadowElement) return false

        if (shapeProvider != other.shapeProvider) return false
        if (shadow != other.shadow) return false
        if (drawEnabled != other.drawEnabled) return false

        return true
    }

    override fun hashCode(): Int {
        var result = shapeProvider.hashCode()
        result = 31 * result + shadow.hashCode()
        result = 31 * result + (drawEnabled?.hashCode() ?: 0)
        return result
    }
}

internal class InnerShadowNode(
    var shapeProvider: ShapeProvider,
    var shadow: () -> InnerShadow?,
    var drawEnabled: (() -> Boolean)? = null
) : DrawModifierNode, Modifier.Node() {

    override val shouldAutoInvalidate: Boolean = false

    private var shadowLayer: GraphicsLayer? = null

    private val paint = Paint()
    private var clipPath: Path? = null
    private val recordCache = InnerShadowRecordCache()

    private var prevRadius = Float.NaN

    override fun ContentDrawScope.draw() {
        drawContent()

        if (drawEnabled?.invoke() == false) return
        if (!isRenderEffectSupported()) return

        val shadow = shadow() ?: return

        val shadowLayer = shadowLayer
        if (shadowLayer != null) {
            val size = size
            val density: Density = this
            val layoutDirection = layoutDirection

            val radius = shadow.radius.toPx()
            val offsetX = shadow.offset.x.toPx()
            val offsetY = shadow.offset.y.toPx()

            val outline = shapeProvider.shape.createOutline(size, layoutDirection, density)
            val clipPath =
                if (outline is Outline.Rounded) {
                    clipPath ?: Path().also { clipPath = it }
                } else {
                    null
                }

            if (
                recordCache.needsRecord(
                    outline = outline,
                    size = size,
                    density = density.density,
                    layoutDirection = layoutDirection,
                    offsetX = offsetX,
                    offsetY = offsetY,
                    color = shadow.color
                )
            ) {
                configurePaint(shadow)
                shadowLayer.record {
                    val canvas = drawContext.canvas
                    canvas.save()
                    canvas.clipOutline(outline, clipPath)
                    canvas.drawOutline(outline, paint)
                    canvas.translate(offsetX, offsetY)
                    canvas.drawOutline(outline, ShadowMaskPaint)
                    canvas.translate(-offsetX, -offsetY)
                    canvas.restore()
                }
            }

            shadowLayer.alpha = shadow.alpha
            shadowLayer.blendMode = shadow.blendMode
            if (prevRadius != radius) {
                shadowLayer.renderEffect =
                    if (radius > 0f) {
                        BlurEffect(radius, radius, TileMode.Decal)
                    } else {
                        null
                    }
                prevRadius = radius
            }

            val canvas = drawContext.canvas
            canvas.save()
            canvas.clipOutline(outline, clipPath)
            drawLayer(shadowLayer)
            canvas.restore()
        }
    }

    override fun onAttach() {
        val graphicsContext = requireGraphicsContext()
        shadowLayer =
            graphicsContext.createGraphicsLayer().apply {
                compositingStrategy = CompositingStrategy.Offscreen
            }
    }

    override fun onDetach() {
        val graphicsContext = requireGraphicsContext()
        shadowLayer?.let { layer ->
            graphicsContext.releaseGraphicsLayer(layer)
            shadowLayer = null
        }
        clipPath = null
        recordCache.reset()
        prevRadius = Float.NaN
    }

    private fun DrawScope.configurePaint(shadow: InnerShadow) {
        paint.color = shadow.color
    }
}

private val ShadowMaskPaint = Paint().apply {
    blendMode = BlendMode.Clear
}
