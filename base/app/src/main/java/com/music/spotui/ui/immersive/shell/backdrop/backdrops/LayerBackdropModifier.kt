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
package com.music.spotui.ui.immersive.shell.backdrop.backdrops
import app.myspoti.host.android.AppLog

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import com.music.spotui.ui.immersive.shell.backdrop.BackdropSafeMode
import com.music.spotui.ui.immersive.shell.backdrop.internal.recordLayer
import kotlinx.coroutines.launch

fun Modifier.layerBackdrop(backdrop: LayerBackdrop): Modifier =
    this then LayerBackdropElement(backdrop)

private class LayerBackdropElement(
    val backdrop: LayerBackdrop
) : ModifierNodeElement<LayerBackdropNode>() {

    override fun create(): LayerBackdropNode {
        return LayerBackdropNode(backdrop)
    }

    override fun update(node: LayerBackdropNode) {
        if (node.backdrop != backdrop) {
            node.backdrop.layerCoordinates = null
            node.backdrop = backdrop
        }
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "layerBackdrop"
        properties["backdrop"] = backdrop
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LayerBackdropElement) return false

        if (backdrop != other.backdrop) return false

        return true
    }

    override fun hashCode(): Int {
        return backdrop.hashCode()
    }
}

private class LayerBackdropNode(
    var backdrop: LayerBackdrop
) : DrawModifierNode, GlobalPositionAwareModifierNode, androidx.compose.ui.node.CompositionLocalConsumerModifierNode,
    androidx.compose.ui.node.PointerInputModifierNode, Modifier.Node() {

    /** Until when the page counts as being used (a touch on it, see [onPointerEvent]): the glass follows it closely. */
    private var activeUntil = 0L
    private var pointerDown = false
    private var wasRecording = false

    // Seen first and never consumed: a scroll, a swipe of a row of cards or a tap is what changes the
    // page without it redrawing itself, so the glass is refreshed quickly for a while after one.
    override fun onPointerEvent(
        pointerEvent: androidx.compose.ui.input.pointer.PointerEvent,
        pass: androidx.compose.ui.input.pointer.PointerEventPass,
        bounds: androidx.compose.ui.unit.IntSize,
    ) {
        if (pass == androidx.compose.ui.input.pointer.PointerEventPass.Initial) {
            pointerDown = when (pointerEvent.type) {
                PointerEventType.Release, PointerEventType.Exit -> false
                PointerEventType.Press, PointerEventType.Move -> true
                else -> pointerEvent.changes.any { it.pressed }
            }
            activeUntil = android.os.SystemClock.uptimeMillis() + ACTIVE_MS
        }
    }

    override fun onCancelPointerInput() {
        pointerDown = false
    }

    override fun ContentDrawScope.draw() {
        // Vendored change: record once and composite, rather than upstream's
        // draw-then-record.
        //
        // Upstream draws the content to the screen and then draws all of it a
        // second time into the layer, which puts the entire app through the draw
        // pass twice on every frame the glass is switched on — and this node
        // wraps the whole page, so "the entire app" is what that is. Recording
        // first and then blitting the finished layer to the screen produces the
        // same pixels off one pass.
        //
        // The layer is the node's own size, so this does clip anything a child
        // paints outside its bounds. Nothing here does — the pages are lists
        // inside a full-screen container — but a child that grew a shadow past
        // the edge would lose it, which upstream would not.
        // A degenerate size would record an empty layer, and unlike upstream there
        // is no direct draw left to fall back on — the page would simply vanish.
        if (size.width < 1f || size.height < 1f) {
            wasRecording = false
            drawContent()
            return
        }
        // Skip recording entirely while no glass surface is attached to this backdrop
        // (for example, the full-screen player while no glass sheet is open).
        if (!backdrop.hasReaders) {
            wasRecording = false
            drawContent()
            return
        }
        // One recording per source, read in the draw phase so every frame of a transition redraws it.
        val layer = source.layer
        if (layer == null || layer.isReleased) {
            wasRecording = false
            if (layer != null) AppLog.d("glass: backdrop source drawn after release, drawing the page directly")
            return drawContent()
        }
        val drawn = runCatching {
            recordLayer(this@LayerBackdropNode, layer) { backdrop.onDraw(this@draw) }
            drawLayer(layer)
        }.onFailure { err ->
            BackdropSafeMode.recordRenderFailure("layerBackdrop", err)
        }.isSuccess
        if (!drawn) {
            wasRecording = false
            drawContent()
        } else if (!wasRecording) {
            wasRecording = true
            (registeredIn ?: backdrop).signalChange()
        }
    }

    private val source = LayerBackdrop.Source()
    private var registeredIn: LayerBackdrop? = null

    override fun onAttach() {
        registeredIn = backdrop
        val graphicsContext = requireGraphicsContext()
        source.layer = graphicsContext.createGraphicsLayer()
        source.alpha = currentValueOf(LocalBackdropSourceAlpha)
        backdrop.addSource(source)
        if (backdrop.hasReaders) backdrop.signalChange()
        // Keep late-loading covers and scrolling child lists reflected in floating glass without
        // burning 60 FPS redraws during page load or hammering idle screens after a tap.
        coroutineScope.launch {
            val end = android.os.SystemClock.uptimeMillis() + SETTLE_MS
            while (android.os.SystemClock.uptimeMillis() < end) {
                kotlinx.coroutines.delay(SETTLE_REFRESH_MS)
                val target = registeredIn ?: backdrop
                if (target.hasReaders) {
                    androidx.compose.runtime.withFrameNanos { }
                    target.signalChange()
                }
            }
            activeUntil = android.os.SystemClock.uptimeMillis() + ACTIVE_MS
            while (true) {
                val target = registeredIn ?: backdrop
                val active = pointerDown || android.os.SystemClock.uptimeMillis() < activeUntil
                kotlinx.coroutines.delay(
                    when {
                        !target.hasReaders -> IDLE_REFRESH_MS
                        active -> REFRESH_MS
                        else -> IDLE_REFRESH_MS
                    },
                )
                if (target.hasReaders) {
                    androidx.compose.runtime.withFrameNanos { }
                    target.signalChange()
                }
            }
        }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (coordinates.isAttached) {
            source.coordinates = coordinates
            // The backdrop may have been swapped by update(): follow it.
            if (registeredIn !== backdrop) {
                registeredIn?.retire(source)
                registeredIn = backdrop
                backdrop.addSource(source)
            }
            backdrop.publish(source)
        }
    }

    override fun onDetach() {
        registeredIn?.retire(source)
        registeredIn = null
        wasRecording = false
        pointerDown = false
        source.coordinates = null
        val graphicsContext = requireGraphicsContext()
        source.layer?.let { graphicsContext.releaseGraphicsLayer(it) }
        source.layer = null
    }
}

/** How long a page that just arrived refreshes the glass at [SETTLE_REFRESH_MS] as covers fill in. */
private const val SETTLE_MS = 1_500L

/** Refresh interval while a newly arrived page settles (10 Hz instead of 60 Hz). */
private const val SETTLE_REFRESH_MS = 100L

/** How often, once settled, the glass is refreshed while the page is actively touched or flinging. */
private const val REFRESH_MS = 100L

/** How often at rest (nothing touched for [ACTIVE_MS]). */
private const val IDLE_REFRESH_MS = 2_000L

/** How long after a touch or release the page stays in active refresh to follow fling decay. */
private const val ACTIVE_MS = 2_500L
