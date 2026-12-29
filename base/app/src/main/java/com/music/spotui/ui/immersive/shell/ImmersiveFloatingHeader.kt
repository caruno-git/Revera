/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * app/src/main/java/com/music/bitchord/ui/components/FrostedTopBar.kt at edc1e6f.
 * Modified for Myspoti, 2026-10.
 */
package com.music.spotui.ui.immersive.shell

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.motion.ImmersiveMotion
import com.music.spotui.ui.look.rememberReduceMotion
import dev.chrisbanes.haze.HazeState

/** The back and action targets: a 44 dp circle, as the floating controls of the official bars. */
internal val BarControlSize = 44.dp

/** The same controls while the chrome is minimized ([LocalImmersiveChrome]): small glass pills. */
internal val BarControlSizeMinimized = 38.dp

/** The row of [ImmersiveFloatingHeader] under the status bar. */
val ImmersiveHeaderContentHeight = 56.dp

/** The rounded bottom corners of the top glass panel (the Immersive sheet radius). */
private val HeaderCorner = 28.dp

/** How far the glass panel extends above the screen, so only its bottom curve and rim are seen. */
private val HeaderOverscan = 32.dp

// Uniform corners let Skia use fast analytic GPU RRect rendering instead of SW Path Mask CPU uploads;
// the top corners sit HeaderOverscan (32 dp) above the screen edge and are never visible.
private val HeaderShape = RoundedCornerShape(HeaderCorner)

@Composable
private fun rememberBarControlSize(): Dp {
    val minimized = LocalImmersiveChrome.current?.minimized == true
    val size by animateDpAsState(
        targetValue = if (minimized) BarControlSizeMinimized else BarControlSize,
        animationSpec = ImmersiveMotion.chromeSpring(rememberReduceMotion()),
        label = "immersiveBarControlSize",
    )
    return size
}

/**
 * Draw-phase scale for glass top-bar controls so shrinking from [BarControlSize] to
 * [BarControlSizeMinimized] never resizes layout bounds or busts Shadow/Highlight/RenderEffect caches.
 */
@Composable
internal fun rememberBarControlScale(): () -> Float {
    val minimized = LocalImmersiveChrome.current?.minimized == true
    val target = if (minimized) BarControlSizeMinimized / BarControlSize else 1f
    val scale = animateFloatAsState(
        targetValue = target,
        animationSpec = ImmersiveMotion.chromeSpring(rememberReduceMotion()),
        label = "immersiveBarControlScale",
    )
    return remember(scale) { { scale.value } }
}

/**
 * The glass panel of the top bar and the floating header: Liquid Glass (lens, live blur of the page
 * scrolling under it, rim, tint) or the frost on Android < 13 / with the switch off, in a shape
 * with rounded bottom corners and a square top. The panel is laid out [HeaderOverscan] taller than
 * its slot and shifted above the screen, so its top edge, rim and top corners are never visible
 * and the lens bends along the bottom curve only. It is a sibling of the page (never inside the
 * recorded node), so it cannot sample itself. [visible] (0..1, read in the draw phase) fades it in
 * as content scrolls under; with "reduce motion" it snaps instead.
 */
@Composable
internal fun ImmersiveTopGlass(visible: () -> Float, modifier: Modifier, hazeState: HazeState?) {
    val lite = LocalLiteGlass.current
    val page = if (lite) null else LocalImmersiveBackdrop.current
    val reduce = rememberReduceMotion()
    val overscan = with(LocalDensity.current) { HeaderOverscan.roundToPx() }
    val shape = remember(overscan) { HeaderShape }
    val drawEnabled = remember(visible, reduce) {
        {
            val v = visible()
            if (reduce) v > 0.02f else v > 0.001f
        }
    }
    val glass = when {
        lite -> Modifier.background(Immersive.Page.copy(alpha = 0.94f), shape)
        page != null && hazeState != null && hazeState === LocalImmersiveHaze.current ->
            // Skip BlurMaskFilter shadow/highlight on the asymmetric full-width header shape,
            // which forced Skia SW Path Mask CPU uploads on scroll; keep a clean GPU rim border.
            Modifier
                .immersiveLiquidGlass(shape, page, rim = false, drawEnabled = drawEnabled)
                .border(0.75.dp, LiteGlassEdge, shape)
        hazeState != null -> Modifier.clip(shape).immersiveFrost(hazeState, tint = Immersive.Page.copy(alpha = 0.55f))
        else -> Modifier.background(Immersive.Page.copy(alpha = 0.94f), shape)
    }
    Box(
        modifier
            .layout { measurable, c ->
                val p = measurable.measure(Constraints.fixed(c.maxWidth, c.maxHeight + overscan))
                layout(c.maxWidth, c.maxHeight) { p.place(0, -overscan) }
            }
            .graphicsLayer {
                val v = visible()
                alpha = if (reduce) (if (v > 0.02f) 1f else 0f) else v
            }
            .then(glass),
    )
}

/**
 * Where a page under [ImmersiveFloatingHeader] should start: just under the glass, with the gap
 * the content needs to read as below it rather than cut by it.
 */
@Composable
fun immersiveHeaderContentPadding(): Dp =
    WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + ImmersiveHeaderContentHeight + 10.dp

/**
 * A tab's heading on floating glass, as Home in Apple Music: the title at the start and the
 * [trailing] controls at the end of one row, on a glass panel pinned to the top of the screen
 * (behind the status bar) with rounded bottom corners. The page scrolls under it, so give the
 * list `immersiveHeaderContentPadding()` at the top and no large title of its own:
 *
 * ```
 * Box(Modifier.fillMaxSize()) {
 *     LazyColumn(contentPadding = PaddingValues(top = immersiveHeaderContentPadding()), ...) { ... }
 *     ImmersiveFloatingHeader("Home") { ProfileButton() }
 * }
 * ```
 *
 * The glass is [immersiveGlassSurface] (Liquid Glass when it is on, frost otherwise). Controls in
 * [trailing] shrink with the chrome; read [LocalBarControlSize] for their size.
 */
@Composable
fun ImmersiveFloatingHeader(
    title: String,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = LocalImmersiveHaze.current,
    collapse: () -> Float = { 1f },
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Box(modifier.fillMaxWidth().holdsTouches()) {
        ImmersiveTopGlass(collapse, Modifier.matchParentSize(), hazeState)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(ImmersiveHeaderContentHeight)
                .padding(start = Immersive.Gutter, end = Immersive.Gutter - 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = Immersive.Title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // The row's height is fixed: a long greeting with large text ("Good evening" at 130 %
                // on a 320 dp phone) shrinks before it is cut, and only past that gets an ellipsis.
                autoSize = TextAutoSize.StepBased(
                    minFontSize = (Immersive.Title.fontSize.value * 0.7f).sp,
                    maxFontSize = Immersive.Title.fontSize,
                    stepSize = 0.5.sp,
                ),
                modifier = Modifier.weight(1f),
            )
            if (trailing != null) {
                AnimatedHeaderActions(trailing)
            }
        }
    }
}

@Composable
private fun RowScope.AnimatedHeaderActions(content: @Composable RowScope.() -> Unit) {
    val controlSize = rememberBarControlSize()
    CompositionLocalProvider(LocalBarControlSize provides controlSize) { content() }
}

/**
 * Keeps a tap on the bar's glass from reaching the page under it: being hit at all is what keeps
 * the page from being hit. Nothing is consumed: a button in the bar drops its tap when it sees the
 * finger's moves consumed, so consuming here made the bar's buttons miss most taps.
 */
internal fun Modifier.holdsTouches(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent()
    }
}
