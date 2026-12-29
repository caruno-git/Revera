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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toIntSize
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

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
