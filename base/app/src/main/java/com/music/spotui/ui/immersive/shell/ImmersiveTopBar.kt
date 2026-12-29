/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * app/src/main/java/com/music/bitchord/ui/components/FrostedTopBar.kt at edc1e6f
 * (the large page heading is from sharedUi/.../ui/screens/HomeScreen.kt). Modified for Myspoti, 2026-10.
 */
package com.music.spotui.ui.immersive.shell

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.ui.components.titleMarquee
import com.music.spotui.ui.components.wideClickable
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.motion.ImmersiveMotion
import dev.chrisbanes.haze.HazeState

/**
 * The bar's own height, above whatever inset it is sitting under. The single source of truth for
 * it: the bar lays itself out to this, and everything that has to clear the bar measures from
 * [immersiveTopBarHeight] rather than from a copy of the number.
 */
val ImmersiveTopBarContentHeight = 52.dp

/** The breathing room between the bar's bottom edge and the first thing under it. */
val ImmersiveTopBarContentGap = 12.dp

/** The start of the bar the back button takes (gutter and disc), kept free of the title. */
private val TitleInset = 64.dp

/** The space between the title and the actions pill, which it truncates before. */
private val TitleGap = 8.dp

/**
 * The size of a top bar control right now: 44 dp, shrinking to small pills on a spring while the
 * chrome is minimized. Read by [ImmersiveBarAction]; a custom action in the bar can read it too.
 */
val LocalBarControlSize = compositionLocalOf { BarControlSize }

/**
 * How far down the window the bar actually ends: the status bar inset it is pinned under, plus
 * its own height. Read at composition because the inset is a property of the device, not the app.
 */
@Composable
fun immersiveTopBarHeight(): Dp =
    WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + ImmersiveTopBarContentHeight

/**
 * Where page content should start: clear of the bar, plus [ImmersiveTopBarContentGap]. Use it as
 * the top `contentPadding` of the page's list so its large title rests just under the bar.
 */
@Composable
fun immersiveTopContentPadding(): Dp = immersiveTopBarHeight() + ImmersiveTopBarContentGap

/**
 * The top bar of an Immersive page: a back chevron and actions on glass circles, and a small
 * centred [title] over a frosted strip — both fade in as [collapse] goes from 0 to 1. At 0 the bar
 * is transparent and the page's own [ImmersiveLargeTitle] is the heading; once the list has
 * scrolled the large title under the bar, the small one and the frost take over.
 *
 * Prefer the overloads taking the page's [LazyListState] or [ScrollState], which work [collapse]
 * out from the scroll offset. Draw it after (above) the scrolling content in a Box, and give the
 * content `immersiveTopContentPadding()` at the top:
 *
 * ```
 * val list = rememberLazyListState()
 * Box(Modifier.fillMaxSize()) {
 *     LazyColumn(state = list, contentPadding = PaddingValues(top = immersiveTopContentPadding())) {
 *         immersiveLargeTitle("Library")
 *         ...
 *     }
 *     ImmersiveTopBar("Library", list, onBack = { nav.popBackStack() }) {
 *         ImmersiveBarAction(Icons.Rounded.Add, "Add", onClick = ::add)
 *     }
 * }
 * ```
 *
 * @param collapse 0 = large title showing (bar transparent), 1 = collapsed (small title + frost).
 * Read inside draw layers only, so a scroll does not recompose anything.
 * @param onBack shows the back chevron when set.
 * @param hazeState the page to blur, [LocalImmersiveHaze] by default; null falls back to a solid fill.
 * @param actions trailing controls, laid out in one glass pill; see [ImmersiveBarAction].
 */
@Composable
fun ImmersiveTopBar(
    title: String,
    collapse: () -> Float,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    hazeState: HazeState? = LocalImmersiveHaze.current,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val controlScale = rememberBarControlScale()
    val titleShown by remember(collapse) { derivedStateOf { collapse() >= 0.99f } }
    Box(modifier = modifier.fillMaxWidth().holdsTouches()) {
        // The glass panel hanging from the top (rounded bottom corners), fading in with the collapse.
        ImmersiveTopGlass(collapse, Modifier.matchParentSize(), hazeState)
        Layout(
            contents = listOf<@Composable () -> Unit>(
                {
                    Text(
                        text = title,
                        style = Immersive.Headline.copy(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        // Scrolls once the title has faded in (it is invisible, and still, before).
                        modifier = Modifier.graphicsLayer { alpha = collapse() }.titleMarquee(enabled = titleShown, iterations = 3),
                    )
                },
                {
                    if (onBack != null) {
                        val backSource = remember { MutableInteractionSource() }
                        Box(
                            modifier = Modifier
                                .padding(start = Immersive.Gutter)
                                // Taps around the disc count too, out to the screen edge and the bar's height.
                                .wideClickable(horizontal = Immersive.Gutter, vertical = 12.dp, interactionSource = backSource, onClick = onBack)
                                .graphicsLayer {
                                    val s = controlScale()
                                    scaleX = s
                                    scaleY = s
                                }
                                .size(BarControlSize)
                                .immersiveGlassSurface(CircleShape, hazeState, interactionSource = backSource),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                                contentDescription = stringResource(R.string.immersive_shell_back),
                                tint = Immersive.Text,
                                modifier = Modifier.size(BarControlSize * 0.64f),
                            )
                        }
                    }
                },
                {
                    if (actions != null) {
                        Row(
                            modifier = Modifier
                                .padding(end = Immersive.Gutter)
                                .graphicsLayer {
                                    val s = controlScale()
                                    scaleX = s
                                    scaleY = s
                                    transformOrigin = TransformOrigin(1f, 0.5f)
                                }
                                .immersiveGlassSurface(CircleShape, hazeState)
                                // Keep the right edge fixed while a new action opens room to its left.
                                .animateContentSize(
                                    animationSpec = ImmersiveMotion.sizeSpring(),
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CompositionLocalProvider(LocalBarControlSize provides BarControlSize) { actions() }
                        }
                    }
                },
            ),
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(ImmersiveTopBarContentHeight),
        ) { (titles, backs, pills), constraints ->
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val back = backs.firstOrNull()?.measure(loose)
            // Measured here, in the layout pass, so the title follows the pill's size spring
            // frame by frame without a recomposition, and never sees a width from the frame before.
            val pill = pills.firstOrNull()?.measure(loose)
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val start = if (back != null) TitleInset.roundToPx() else Immersive.Gutter.roundToPx()
            val end = if (pill != null) pill.width + TitleGap.roundToPx() else Immersive.Gutter.roundToPx()
            val text = titles.first().measure(loose.copy(maxWidth = (width - start - end).coerceAtLeast(0)))
            layout(width, height) {
                // On the bar's centre while the title fits between equal insets; a longer one moves
                // towards the roomier end just enough to keep clear of the other, truncating at worst.
                val centred = (width - text.width) / 2
                val x = centred.coerceIn(start, (width - end - text.width).coerceAtLeast(start))
                text.placeRelative(x, (height - text.height) / 2)
                back?.placeRelative(0, (height - back.height) / 2)
                pill?.placeRelative(width - pill.width, (height - pill.height) / 2)
            }
        }
    }
}

/** [ImmersiveTopBar] collapsing as a [LazyListState] scrolls: [collapseDistance] of scroll takes it from 0 to 1. */
@Composable
fun ImmersiveTopBar(
    title: String,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    hazeState: HazeState? = LocalImmersiveHaze.current,
    collapseDistance: Dp = 40.dp,
    actions: (@Composable RowScope.() -> Unit)? = null,
) = ImmersiveTopBar(
    title = title,
    collapse = rememberTopBarCollapse(listState, collapseDistance),
    modifier = modifier,
    onBack = onBack,
    hazeState = hazeState,
    actions = actions,
)

/** [ImmersiveTopBar] collapsing as a [ScrollState] scrolls: [collapseDistance] of scroll takes it from 0 to 1. */
@Composable
fun ImmersiveTopBar(
    title: String,
    scrollState: ScrollState,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    hazeState: HazeState? = LocalImmersiveHaze.current,
    collapseDistance: Dp = 40.dp,
    actions: (@Composable RowScope.() -> Unit)? = null,
) = ImmersiveTopBar(
    title = title,
    collapse = rememberTopBarCollapse(scrollState, collapseDistance),
    modifier = modifier,
    onBack = onBack,
    hazeState = hazeState,
    actions = actions,
)

/** The collapse fraction (0..1) of a [LazyListState] page: 1 once past the first item. */
@Composable
fun rememberTopBarCollapse(state: LazyListState, distance: Dp = 40.dp): () -> Float {
    val distancePx = with(LocalDensity.current) { distance.toPx() }
    return remember(state, distancePx) {
        val fraction: () -> Float = {
            if (state.firstVisibleItemIndex > 0) 1f
            else (state.firstVisibleItemScrollOffset / distancePx).coerceIn(0f, 1f)
        }
        fraction
    }
}

/** The collapse fraction (0..1) of a [ScrollState] page. */
@Composable
fun rememberTopBarCollapse(state: ScrollState, distance: Dp = 40.dp): () -> Float {
    val distancePx = with(LocalDensity.current) { distance.toPx() }
    return remember(state, distancePx) {
        val fraction: () -> Float = { (state.value / distancePx).coerceIn(0f, 1f) }
        fraction
    }
}

/**
 * One 44 dp icon button for [ImmersiveTopBar]'s `actions` (several share one glass pill).
 *
 * @param tint the glyph colour; [Immersive.Accent] for an active toggle.
 */
@Composable
fun ImmersiveBarAction(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Immersive.Text,
) {
    val size = LocalBarControlSize.current
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(size * 0.5f))
    }
}

/**
 * A page's large heading (the first thing in its list), over the bar's small title that takes
 * over when it has scrolled away. [trailing] sits at the end of the line (a count, a sort button).
 *
 * In a `LazyColumn` use [immersiveLargeTitle]; in a `Column(verticalScroll(...))` put this first.
 */
@Composable
fun ImmersiveLargeTitle(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Immersive.Gutter, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = Immersive.LargeTitle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = Immersive.Subhead,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End, content = trailing)
        }
    }
}

/** [ImmersiveLargeTitle] as the next item of a lazy list. */
fun LazyListScope.immersiveLargeTitle(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    item(key = "immersive:large-title", contentType = "immersive:large-title") {
        ImmersiveLargeTitle(title = title, subtitle = subtitle, trailing = trailing)
    }
}
