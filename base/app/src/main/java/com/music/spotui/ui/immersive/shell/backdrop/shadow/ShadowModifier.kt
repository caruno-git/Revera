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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.music.spotui.ui.immersive.shell.backdrop.internal.ShapeProvider
import com.music.spotui.ui.immersive.shell.backdrop.internal.blur
import kotlin.math.ceil

internal class ShadowRecordCache {
    private var hasRecord = false
    private var lastOutline: Outline? = null
    private var lastSize = Size.Unspecified
    private var lastDensity = Float.NaN
    private var lastLayoutDirection: LayoutDirection? = null
    private var lastRadius = Float.NaN
    private var lastOffsetX = Float.NaN
    private var lastOffsetY = Float.NaN
    private var lastColor = Color.Unspecified

    fun needsRecord(
        outline: Outline,
        size: Size,
        density: Float,
        layoutDirection: LayoutDirection,
        radius: Float,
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
            lastRadius == radius &&
            lastOffsetX == offsetX &&
            lastOffsetY == offsetY &&
            lastColor == color
        if (hit) return false
        hasRecord = true
        lastOutline = outline
        lastSize = size
        lastDensity = density
        lastLayoutDirection = layoutDirection
        lastRadius = radius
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
        lastRadius = Float.NaN
        lastOffsetX = Float.NaN
        lastOffsetY = Float.NaN
        lastColor = Color.Unspecified
    }
}

internal class ShadowElement(
    val shapeProvider: ShapeProvider,
    val shadow: () -> Shadow?,
    val drawEnabled: (() -> Boolean)? = null
) : ModifierNodeElement<ShadowNode>() {

    override fun create(): ShadowNode {
        return ShadowNode(shapeProvider, shadow, drawEnabled)
    }

    override fun update(node: ShadowNode) {
        node.shapeProvider = shapeProvider
        node.shadow = shadow
        node.drawEnabled = drawEnabled
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "shadow"
        properties["shapeProvider"] = shapeProvider
        properties["shadow"] = shadow
        properties["drawEnabled"] = drawEnabled
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ShadowElement) return false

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

internal class ShadowNode(
    var shapeProvider: ShapeProvider,
    var shadow: () -> Shadow?,
    var drawEnabled: (() -> Boolean)? = null
) : DrawModifierNode, Modifier.Node() {

    override val shouldAutoInvalidate: Boolean = false

    private var shadowLayer: GraphicsLayer? = null

    private val paint = Paint()
    private val recordCache = ShadowRecordCache()
    private var prevBlurPx = Float.NaN

    override fun ContentDrawScope.draw() {
        if (drawEnabled?.invoke() == false) {
            return drawContent()
        }
        val shadow = shadow() ?: return drawContent()

        val shadowLayer = shadowLayer
        if (shadowLayer != null) {
            val size = size
            val density: Density = this
            val layoutDirection = layoutDirection

            val radius = shadow.radius.toPx()
            val offsetX = shadow.offset.x.toPx()
            val offsetY = shadow.offset.y.toPx()
            val outline = shapeProvider.shape.createOutline(size, layoutDirection, density)

            if (
                recordCache.needsRecord(
                    outline = outline,
                    size = size,
                    density = density.density,
                    layoutDirection = layoutDirection,
                    radius = radius,
                    offsetX = offsetX,
                    offsetY = offsetY,
                    color = shadow.color
                )
            ) {
                val shadowSize = IntSize(
                    ceil(size.width + radius * 4f + offsetX).toInt(),
                    ceil(size.height + radius * 4f + offsetY).toInt()
                )

                configurePaint(shadow, radius)

                shadowLayer.record(shadowSize) {
                    translate(radius * 2f + offsetX, radius * 2f + offsetY) {
                        val canvas = drawContext.canvas
                        canvas.drawOutline(outline, paint)
                        canvas.translate(-offsetX, -offsetY)
                        canvas.drawOutline(outline, ShadowMaskPaint)
                        canvas.translate(offsetX, offsetY)
                    }
                }
            }

            shadowLayer.alpha = shadow.alpha
            shadowLayer.blendMode = shadow.blendMode

            translate(-radius * 2f, -radius * 2f) {
                drawLayer(shadowLayer)
            }
        }

        drawContent()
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
        recordCache.reset()
        prevBlurPx = Float.NaN
    }

    private fun configurePaint(shadow: Shadow, radius: Float) {
        paint.color = shadow.color
        if (prevBlurPx != radius) {
            paint.blur(radius)
            prevBlurPx = radius
        }
    }
}

private val ShadowMaskPaint = Paint().apply {
    blendMode = BlendMode.Clear
}
