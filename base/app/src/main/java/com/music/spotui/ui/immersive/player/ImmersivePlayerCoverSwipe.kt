/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/NowPlayingScreen.kt at edc1e6f.
 * Modified for Myspoti / Revera.
 */
package com.music.spotui.ui.immersive.player

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.dp
import app.myspoti.host.android.Covers
import com.music.spotui.di.Haptics
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

private val TRACK_SWIPE_MIN_THRESHOLD = 96.dp
internal val TRACK_SWIPE_CARD_GAP = 20.dp
private val TRACK_SWIPE_FLING_VELOCITY = 900.dp
private val TRACK_SWIPE_FLING_MIN_DRAG = 36.dp

internal class CoverSwipeController(private val scope: CoroutineScope) {
    val offsetX = Animatable(0f)
    val enterAlpha = Animatable(1f)
    val creditsOffsetX = Animatable(0f)
    val creditsAlpha = Animatable(1f)
    var outgoingCoverUrl by mutableStateOf<String?>(null)
    var incomingCoverUrl by mutableStateOf<String?>(null)
    var overrideCoverUrl by mutableStateOf<String?>(null)
    var spanPx: Float = 0f
    private var latestActualCoverUrl: String = ""
    private var lockedOutCovers: Set<String> = emptySet()
    private var lastRewindAtMs: Long = 0L
    private var settleJob: Job? = null

    fun onActualCoverChanged(actualUrl: String) {
        latestActualCoverUrl = actualUrl
        if (actualUrl.isBlank()) return
        if (outgoingCoverUrl != null && incomingCoverUrl.isNullOrBlank() && actualUrl != outgoingCoverUrl && actualUrl !in lockedOutCovers) {
            incomingCoverUrl = actualUrl
        }
        if (lockedOutCovers.isNotEmpty() && actualUrl !in lockedOutCovers) {
            lockedOutCovers = emptySet()
            if (outgoingCoverUrl == null) {
                overrideCoverUrl = null
            }
        } else if (overrideCoverUrl != null && actualUrl == overrideCoverUrl) {
            overrideCoverUrl = null
        }
    }

    fun dragTo(rawDelta: Float, currentSpanPx: Float) {
        settleJob?.cancel()
        outgoingCoverUrl = null
        incomingCoverUrl = null
        val limit = currentSpanPx.coerceAtLeast(1f)
        spanPx = limit
        val free = limit * 0.55f
        val damped = if (abs(rawDelta) <= free) {
            rawDelta
        } else {
            val extra = abs(rawDelta) - free
            sign(rawDelta) * (free + extra / (1f + extra / (limit * 0.65f)))
        }
        val frac = (abs(damped) / limit).coerceIn(0f, 1f)
        scope.launch {
            enterAlpha.snapTo(1f)
            offsetX.snapTo(damped)
            creditsOffsetX.snapTo(damped * 0.14f)
            creditsAlpha.snapTo(1f - 0.35f * frac)
        }
    }

    fun springBack() {
        settleJob?.cancel()
        outgoingCoverUrl = null
        incomingCoverUrl = null
        settleJob = scope.launch {
            enterAlpha.snapTo(1f)
            launch {
                creditsAlpha.animateTo(1f, tween(durationMillis = 180, easing = FastOutSlowInEasing))
            }
            launch {
                creditsOffsetX.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow))
            }
            offsetX.animateTo(
                0f,
                spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
            )
        }
    }

    fun stepByButton(
        direction: Int,
        fallbackSpanPx: Float,
        currentCover: String,
        neighborCover: String?,
        positionMs: Long,
        trigger: () -> Unit,
    ) {
        val effectiveSpan = spanPx.takeIf { it > 1f } ?: fallbackSpanPx.coerceAtLeast(1f)
        val now = SystemClock.elapsedRealtime()
        if (direction > 0 && positionMs > 3_000L && now - lastRewindAtMs > 3_000L) {
            lastRewindAtMs = now
            settleJob?.cancel()
            outgoingCoverUrl = null
            incomingCoverUrl = null
            trigger()
            settleJob = scope.launch {
                enterAlpha.snapTo(1f)
                launch {
                    creditsOffsetX.snapTo(0f)
                    creditsOffsetX.animateTo(effectiveSpan * 0.04f, tween(85, easing = FastOutSlowInEasing))
                    creditsOffsetX.animateTo(0f, spring(dampingRatio = 0.65f, stiffness = 520f))
                }
                offsetX.snapTo(0f)
                offsetX.animateTo(effectiveSpan * 0.12f, tween(90, easing = FastOutSlowInEasing))
                offsetX.animateTo(0f, spring(dampingRatio = 0.64f, stiffness = 500f))
            }
            return
        }
        lastRewindAtMs = 0L
        val baseCover = if (outgoingCoverUrl != null) {
            incomingCoverUrl ?: overrideCoverUrl ?: latestActualCoverUrl.ifBlank { currentCover }
        } else {
            currentCover
        }
        commit(
            direction = direction,
            currentSpanPx = effectiveSpan,
            currentCover = baseCover,
            neighborCover = neighborCover,
            fromButton = true,
            trigger = trigger,
        )
    }

    fun commit(
        direction: Int,
        currentSpanPx: Float,
        currentCover: String,
        neighborCover: String?,
        fromButton: Boolean = false,
        trigger: () -> Unit,
    ) {
        settleJob?.cancel()
        val effectiveSpan = currentSpanPx.coerceAtLeast(1f)
        spanPx = effectiveSpan
        val cleanNeighbor = neighborCover?.takeIf { it.isNotBlank() && it != currentCover }
        if (currentCover.isNotBlank()) {
            lockedOutCovers = lockedOutCovers + currentCover
        }
        outgoingCoverUrl = currentCover
        incomingCoverUrl = cleanNeighbor
        val targetX = direction * effectiveSpan
        val slideMs = if (fromButton) 265 else 200
        trigger()
        settleJob = scope.launch {
            if (fromButton) {
                offsetX.snapTo(0f)
                enterAlpha.snapTo(1f)
            }
            launch {
                creditsAlpha.animateTo(0.18f, tween(durationMillis = slideMs / 2, easing = FastOutSlowInEasing))
            }
            launch {
                creditsOffsetX.animateTo(direction * effectiveSpan * 0.08f, tween(durationMillis = slideMs / 2, easing = FastOutSlowInEasing))
                creditsOffsetX.snapTo(-direction * effectiveSpan * 0.07f)
                launch {
                    creditsAlpha.animateTo(1f, tween(durationMillis = 190, easing = FastOutSlowInEasing))
                }
                creditsOffsetX.animateTo(0f, spring(dampingRatio = 0.82f, stiffness = 480f))
            }
            offsetX.animateTo(
                targetX,
                tween(durationMillis = slideMs, easing = FastOutSlowInEasing),
            )
            val landedCover = incomingCoverUrl
            outgoingCoverUrl = null
            incomingCoverUrl = null
            val actualReady = latestActualCoverUrl.isNotBlank() && latestActualCoverUrl !in lockedOutCovers
            if (actualReady) {
                lockedOutCovers = emptySet()
                overrideCoverUrl = null
                offsetX.snapTo(0f)
                enterAlpha.snapTo(1f)
            } else if (!landedCover.isNullOrBlank()) {
                overrideCoverUrl = landedCover
                offsetX.snapTo(0f)
                enterAlpha.snapTo(1f)
                delay(1_400)
                overrideCoverUrl = null
                lockedOutCovers = emptySet()
            } else {
                enterAlpha.snapTo(0f)
                offsetX.snapTo(-direction * effectiveSpan * 0.50f)
                var waited = 0
                while (lockedOutCovers.isNotEmpty() && waited < 260) {
                    delay(20)
                    waited += 20
                }
                lockedOutCovers = emptySet()
                overrideCoverUrl = null
                launch {
                    enterAlpha.animateTo(1f, tween(durationMillis = 210, easing = FastOutSlowInEasing))
                }
                offsetX.animateTo(
                    0f,
                    spring(dampingRatio = 0.82f, stiffness = 460f),
                )
            }
        }
    }
}

@Composable
internal fun rememberCoverSwipeController(actualCoverUrl: String): CoverSwipeController {
    val scope = rememberCoroutineScope()
    val controller = remember(scope) { CoverSwipeController(scope) }
    LaunchedEffect(actualCoverUrl) {
        controller.onActualCoverChanged(actualCoverUrl)
    }
    return controller
}

@Composable
internal fun rememberNeighborCovers(): Pair<String?, String?> {
    val np by SongPlayer.nowPlaying
    val queue by SongPlayer.engineQueue
    val prevRaw = np.prev?.coverUri?.takeIf { it.isNotBlank() }
    val nextRaw = queue.queued.firstOrNull()?.song?.coverUri?.takeIf { it.isNotBlank() }
        ?: queue.nextUp.firstOrNull()?.song?.coverUri?.takeIf { it.isNotBlank() }
        ?: np.next?.coverUri?.takeIf { it.isNotBlank() }
    val prev = prevRaw?.let(Covers::large)
    val next = nextRaw?.let(Covers::large)
    return prev to next
}

@Composable
internal fun Modifier.swipeToChangeTrack(
    enabled: Boolean,
    actions: ImmersivePlayerActions,
    swipe: CoverSwipeController,
    currentCoverUrl: String,
    prevCoverUrl: String?,
    nextCoverUrl: String?,
): Modifier {
    val on by rememberUpdatedState(enabled)
    val current by rememberUpdatedState(actions)
    val curCover by rememberUpdatedState(currentCoverUrl)
    val prevCover by rememberUpdatedState(prevCoverUrl)
    val nextCover by rememberUpdatedState(nextCoverUrl)
    return pointerInput(swipe) {
        val minThreshold = TRACK_SWIPE_MIN_THRESHOLD.toPx()
        val gapPx = TRACK_SWIPE_CARD_GAP.toPx()
        val flingVel = TRACK_SWIPE_FLING_VELOCITY.toPx()
        val flingMinDrag = TRACK_SWIPE_FLING_MIN_DRAG.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (!on) return@awaitEachGesture
            val slopped = awaitTouchSlopOrCancellation(down.id) { change, _ ->
                val moved = change.position - down.position
                if (abs(moved.x) > abs(moved.y)) change.consume()
            } ?: return@awaitEachGesture
            val sidePx = size.width.toFloat().coerceAtLeast(1f)
            val spanPx = sidePx + gapPx
            val threshold = maxOf(minThreshold, sidePx * 0.30f)
            val velocity = VelocityTracker()
            velocity.addPointerInputChange(down)
            velocity.addPointerInputChange(slopped)
            var dragged = (slopped.position - down.position).x
            var armedDir = 0
            swipe.dragTo(dragged, spanPx)
            val finished = drag(slopped.id) { change ->
                velocity.addPointerInputChange(change)
                dragged += change.positionChange().x
                change.consume()
                swipe.dragTo(dragged, spanPx)
                val nowDir = when {
                    dragged <= -threshold -> -1
                    dragged >= threshold -> 1
                    else -> 0
                }
                if (nowDir != armedDir) {
                    armedDir = nowDir
                    Haptics.tick()
                }
            }
            if (!finished) {
                swipe.springBack()
                return@awaitEachGesture
            }
            val vx = velocity.calculateVelocity().x
            val commitDir = when {
                dragged <= -threshold || (vx <= -flingVel && dragged <= -flingMinDrag) -> -1
                dragged >= threshold || (vx >= flingVel && dragged >= flingMinDrag) -> 1
                else -> 0
            }
            when (commitDir) {
                -1 -> swipe.commit(-1, spanPx, curCover, nextCover) { current.next() }
                1 -> swipe.commit(1, spanPx, curCover, prevCover) { current.swipePrevious() }
                else -> swipe.springBack()
            }
        }
    }
}
