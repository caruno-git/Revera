/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * app/src/main/java/com/music/bitchord/ui/components/floatingtabbar/GlassSelectionPill.kt at edc1e6f.
 * Modified for Myspoti, 2026-10: the physics ([GlassPillMotion]) is unchanged; the lens that
 * refracts the recorded page ([GlassSelectionPill]) is drawn while Liquid Glass is on, and a
 * plain lifted pill ([LiftedSelectionPill]) stands in for it otherwise.
 */

/*
 * The selection pill's motion — the travel spring, the held lift, the
 * acceleration squash and the glass-to-flat hand-off, with their constants —
 * is ported from liquid_glass_easy's LiquidGlassAnimatedNavBar and
 * LiquidGlassLensMotion (pub.dev/packages/liquid_glass_easy, 4.3.4).
 * Copyright (c) 2025 Ahmed Gamil, MIT License.
 */
package com.music.spotui.ui.immersive.shell

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.immersive.shell.backdrop.Backdrop
import com.music.spotui.ui.immersive.shell.backdrop.BackdropEffectScope
import com.music.spotui.ui.immersive.shell.backdrop.backdrops.LayerBackdrop
import com.music.spotui.ui.immersive.shell.backdrop.drawBackdrop
import com.music.spotui.ui.immersive.shell.backdrop.effects.lens
import com.music.spotui.ui.immersive.shell.backdrop.highlight.Highlight
import com.music.spotui.ui.immersive.shell.backdrop.shadow.Shadow
import kotlin.math.roundToInt

/**
 * Places a pill-sized child centred on [center] at [size], inside a parent it
 * matches the size of — so the pill can move and grow past that parent's
 * edges without ever changing its measured size. Both read on layout, not
 * composition, so a frame of motion is a relayout and nothing more.
 */
internal fun Modifier.pillPlacement(center: () -> Offset, size: () -> Size): Modifier =
    layout { measurable, constraints ->
        val s = size()
        val w = s.width.roundToInt().coerceAtLeast(1)
        val h = s.height.roundToInt().coerceAtLeast(1)
        val placeable = measurable.measure(Constraints.fixed(w, h))
        layout(constraints.minWidth, constraints.minHeight) {
            val c = center()
            placeable.place((c.x - w / 2f).roundToInt(), (c.y - h / 2f).roundToInt())
        }
    }

/** The flat pill: a fill and nothing else. */
@Composable
internal fun FlatSelectionPill(
    color: Color,
    modifier: Modifier,
) {
    val shape = remember { RoundedCornerShape(percent = 50) }
    Box(modifier.background(color, shape))
}

/**
 * The lifted pill: the selection fill gives way to a brighter body with a rim and a contact
 * shadow while the pill is picked up, drawn above the bar and free to stand past its edges.
 *
 * Stands in for BitChord's refracting lens (it needs a recorded backdrop that Myspoti does not
 * have). The rim and the shadow are the first things shed on landing, and at the end of that the
 * body is exactly the [fillColor], which is what [FlatSelectionPill] under the tabs draws.
 */
@Composable
internal fun LiftedSelectionPill(
    motion: GlassPillMotion,
    fillColor: Color,
    modifier: Modifier,
) {
    val shape = remember { RoundedCornerShape(percent = 50) }
    val liftedBody = remember(fillColor) { Color.White.copy(alpha = LIFTED_BODY_ALPHA) }
    Box(
        modifier
            .graphicsLayer {
                val rim = motion.material * rimOf(motion.glassPresence)
                shadowElevation = rim * LIFTED_SHADOW.toPx()
                this.shape = shape
                clip = false
            }
            .drawWithCache {
                val outline = shape.createOutline(size, layoutDirection, this)
                val rimStroke = Stroke(1.dp.toPx())
                onDrawBehind {
                    val body = lerp(fillColor, liftedBody, motion.material)
                    drawOutline(outline, color = body)
                    val rim = motion.material * rimOf(motion.glassPresence)
                    if (rim > 0f) {
                        drawOutline(outline, color = Color.White.copy(alpha = LIFTED_RIM_ALPHA * rim), style = rimStroke)
                    }
                }
            },
    )
}

/** The rim and its shadow are gone by the time the hand-off is 55% through. */
private fun rimOf(presence: Float): Float = ((presence - 0.45f) / 0.55f).coerceIn(0f, 1f)

private val LIFTED_SHADOW = 10.dp
private const val LIFTED_BODY_ALPHA = 0.20f
private const val LIFTED_RIM_ALPHA = 0.38f

/**
 * The lifted pill with Liquid Glass on (BitChord's GlassSelectionPill): a lens over the tab bar
 * that refracts the bar's own glass and its tab row, drawn above both and free to stand past the
 * bar's edges.
 *
 * Clear while it is lifted (the selection fill fades out as the material comes on and back in as
 * it goes), with a rim and a contact shadow that are the first things shed on landing, and
 * refraction that eases out behind them. At the end of that it is drawing the bar, the fill and
 * the tabs with no lens, which is exactly what [FlatSelectionPill] under the tabs draws.
 */
@Composable
internal fun GlassSelectionPill(
    motion: GlassPillMotion,
    fillColor: Color,
    page: LayerBackdrop,
    barGlass: LayerBackdrop,
    tabRow: LayerBackdrop,
    modifier: Modifier,
) {
    val shape = remember { RoundedCornerShape(percent = 50) }
    val shapeProvider = remember(shape) { { shape } }
    val backdrop = remember(page, barGlass, tabRow, fillColor) {
        SelectionPillBackdrop(PageBackdrop(page), barGlass, tabRow) {
            fillColor.copy(alpha = fillColor.alpha * (1f - motion.material))
        }
    }
    val effects = remember(motion) {
        val block: BackdropEffectScope.() -> Unit = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                lens(
                    refractionHeight = LENS_HEIGHT.toPx() * motion.glassPresence,
                    refractionAmount = LENS_AMOUNT.toPx() * motion.material,
                    chromaticAberration = true,
                )
            }
        }
        block
    }
    val highlight = remember(motion) {
        {
            val alpha = motion.material * rimOf(motion.glassPresence)
            if (alpha > 0f) Highlight.Default.copy(alpha = alpha) else null
        }
    }
    val shadow = remember(motion) {
        {
            val alpha = motion.material * rimOf(motion.glassPresence)
            if (alpha > 0f) PILL_SHADOW.copy(alpha = alpha) else null
        }
    }
    Box(
        modifier.drawBackdrop(
            backdrop = backdrop,
            shape = shapeProvider,
            effects = effects,
            highlight = highlight,
            shadow = shadow,
        ),
    )
}

private val LENS_HEIGHT = 12.dp
private val LENS_AMOUNT = 14.dp

private val PILL_SHADOW = Shadow(
    radius = 12.dp,
    offset = DpOffset(0.dp, 2.dp),
    color = Color.Black.copy(alpha = 0.3f),
)

/**
 * What the pill refracts, bottom to top: the page, the bar's glass, the selection fill, and the
 * tab row. The fill sits under the tabs here for the same reason the flat pill does: over them it
 * would grey the glyphs.
 */
private class SelectionPillBackdrop(
    private val page: Backdrop,
    private val bar: Backdrop,
    private val tabs: Backdrop,
    private val fill: () -> Color,
) : Backdrop {

    override val isCoordinatesDependent: Boolean = true

    override fun onAttachReader() {
        page.onAttachReader()
        bar.onAttachReader()
        tabs.onAttachReader()
    }

    override fun onDetachReader() {
        page.onDetachReader()
        bar.onDetachReader()
        tabs.onDetachReader()
    }

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        with(page) { drawBackdrop(density, coordinates, layerBlock) }
        with(bar) { drawBackdrop(density, coordinates, layerBlock) }
        val color = fill()
        if (color.alpha > 0f) {
            // Past every edge: the recorded area includes the lens's padding.
            drawRect(color = color, topLeft = Offset(-size.width, -size.height), size = Size(size.width * 3, size.height * 3))
        }
        with(tabs) { drawBackdrop(density, coordinates, layerBlock) }
    }
}
