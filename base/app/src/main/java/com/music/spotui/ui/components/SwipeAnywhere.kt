package com.music.spotui.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Where a swipe that went [dragged] px at [velocity] px/s lands: 1 the next song, -1 the one before, 0 back where it was. */
internal fun swipeStep(dragged: Float, velocity: Float, threshold: Float, flingVelocity: Float, flingMinDrag: Float): Int = when {
    abs(dragged) >= threshold -> if (dragged < 0f) 1 else -1
    abs(velocity) >= flingVelocity && abs(dragged) >= flingMinDrag && (velocity < 0f) == (dragged < 0f) -> if (dragged < 0f) 1 else -1
    else -> 0
}

/**
 * A horizontal swipe anywhere on this element changes the song, as on the cover itself. The covers'
 * [pager] follows the finger where it is on screen ([pagerShown]) and changes the song when it lands
 * on another page; [onSwiped] is told before it moves. To a side it can not [canGo] it springs back. Without it (a music video) [onStep] does.
 * What drags sideways itself (the seek bar) comes first and keeps its gesture.
 */
@Composable
internal fun Modifier.swipeAnywhere(
    enabled: Boolean,
    pager: PagerState,
    pagerShown: Boolean,
    onSwiped: () -> Unit,
    canGo: (Int) -> Boolean = { true },
    onStep: (Int) -> Unit,
): Modifier {
    val on by rememberUpdatedState(enabled)
    val shown by rememberUpdatedState(pagerShown)
    val goes by rememberUpdatedState(canGo)
    val swiped by rememberUpdatedState(onSwiped)
    val step by rememberUpdatedState(onStep)
    val scope = rememberCoroutineScope()
    return pointerInput(pager) {
        val fling = 900.dp.toPx()
        val flingMin = 36.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (!on) return@awaitEachGesture
            var dragged = 0f
            val start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over -> dragged = over; change.consume() }
                ?: return@awaitEachGesture
            val velocity = VelocityTracker()
            velocity.addPointerInputChange(start)
            val moves = Channel<Float>(Channel.UNLIMITED)
            val landing = arrayOf(0)
            val follows = shown
            if (follows) {
                swiped()
                scope.launch {
                    // One scroll from the first move to the landing: the page counts as settled only then.
                    pager.scroll(MutatePriority.UserInput) {
                        var at = 0f
                        for (dx in moves) at += scrollBy(-dx)
                        val page = pager.layoutInfo.run { pageSize + pageSpacing }.toFloat()
                        animate(at, landing[0] * page, animationSpec = spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = 1f)) { value, _ -> at += scrollBy(value - at) }
                    }
                }
            }
            try {
                moves.trySend(dragged)
                val finished = horizontalDrag(start.id) { change ->
                    velocity.addPointerInputChange(change)
                    val dx = change.positionChange().x
                    dragged += dx
                    moves.trySend(dx)
                    change.consume()
                }
                if (finished) landing[0] = swipeStep(dragged, velocity.calculateVelocity().x, maxOf(96.dp.toPx(), size.width * 0.3f), fling, flingMin).takeIf(goes) ?: 0
            } finally {
                moves.close() // Also when the player goes away under the finger: the pager must not wait on.
            }
            if (!follows && landing[0] != 0) step(landing[0])
        }
    }
}
