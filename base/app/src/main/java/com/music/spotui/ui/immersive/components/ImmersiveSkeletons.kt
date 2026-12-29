/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/components/Skeletons.kt at edc1e6f. Modified for Myspoti, 2026-10.
 */
package com.music.spotui.ui.immersive.components

import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import com.music.spotui.ui.components.leavingPlaceholder
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.look.rememberReduceMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/*
 * Grey stand-ins for content still on the wire, laid out to the same metrics as the real rows and
 * cards so nothing jumps when the data lands.
 */

/** How long one highlight sweep takes to cross a placeholder. */
private const val SHIMMER_PERIOD_MS = 1400L

/** Tick cadence for the shared skeleton sweep (~30 fps instead of 20 independent 60 fps transitions). */
private const val SHIMMER_STEP_MS = 32L

/**
 * Single shared sweep clock for all visible [ImmersiveShimmerBox] placeholders so a loading feed
 * runs one composition-scoped frame loop instead of 15-20 separate Compose InfiniteTransitions.
 *
 * One active subscriber's Compose [CoroutineScope] drives [withInfiniteAnimationFrameMillis], so
 * Choreographer VSYNC paces production ticks, Compose's test frame clock and
 * InfiniteAnimationPolicy control UI tests cleanly under both autoAdvance modes, and disposing or
 * tearing down a composition stops all work automatically without process-global coroutine leaks.
 */
private object SharedShimmerClock {
    private const val UNSET_FRAME_MS = Long.MIN_VALUE

    private class DriverHandle(val owner: Any, val job: Job)

    private class DriverTransition(
        val jobToCancel: Job? = null,
        val nextDriver: DriverHandle? = null,
    )

    private val lock = Any()
    private val progress = mutableFloatStateOf(0f)
    private val subscribers = LinkedHashMap<Any, CoroutineScope>()
    private var driverOwner: Any? = null
    private var driverJob: Job? = null
    private var suppressedByPolicy = false
    private var originFrameMs = UNSET_FRAME_MS
    private var lastPublishedFrameMs = UNSET_FRAME_MS

    val state: State<Float> get() = progress

    val subscriberCountForTest: Int
        get() = synchronized(lock) {
            pruneInactiveLocked()
            subscribers.size
        }

    val hasActiveDriverForTest: Boolean
        get() = synchronized(lock) {
            pruneInactiveLocked()
            val owner = driverOwner
            owner != null && owner in subscribers && driverJob?.isActive == true
        }

    val driverOwnerForTest: Any?
        get() = synchronized(lock) {
            pruneInactiveLocked()
            driverOwner?.takeIf { it in subscribers }
        }

    fun subscribe(token: Any, scope: CoroutineScope) {
        val transition = synchronized(lock) {
            pruneInactiveLocked()
            if (!scope.isActive) return
            subscribers[token] = scope
            ensureDriverLocked()
        }
        applyTransition(transition)
    }

    fun unsubscribe(token: Any) {
        val transition = synchronized(lock) {
            subscribers.remove(token)
            pruneInactiveLocked()
            ensureDriverLocked()
        }
        applyTransition(transition)
    }

    fun resetForTest() {
        val jobToCancel = synchronized(lock) {
            val previousJob = driverJob
            subscribers.clear()
            driverOwner = null
            driverJob = null
            suppressedByPolicy = false
            resetClockLocked()
            previousJob
        }
        jobToCancel?.cancel()
    }

    private fun pruneInactiveLocked() {
        val iterator = subscribers.entries.iterator()
        while (iterator.hasNext()) {
            if (!iterator.next().value.isActive) {
                iterator.remove()
            }
        }
    }

    private fun ensureDriverLocked(): DriverTransition {
        val currentScope = driverOwner?.let { subscribers[it] }
        if (currentScope != null && currentScope.isActive) {
            if (driverJob?.isActive == true || suppressedByPolicy) {
                return DriverTransition()
            }
        }
        val previousJob = driverJob
        driverOwner = null
        driverJob = null
        suppressedByPolicy = false

        val nextEntry = subscribers.entries.firstOrNull()
        if (nextEntry == null) {
            resetClockLocked()
            return DriverTransition(jobToCancel = previousJob)
        }

        val nextOwner = nextEntry.key
        val nextScope = nextEntry.value
        val nextJob = nextScope.launch(start = CoroutineStart.LAZY) {
            runClockLoop(nextOwner)
        }
        driverOwner = nextOwner
        driverJob = nextJob
        return DriverTransition(
            jobToCancel = previousJob,
            nextDriver = DriverHandle(nextOwner, nextJob),
        )
    }

    private fun applyTransition(transition: DriverTransition) {
        transition.jobToCancel?.cancel()
        val next = transition.nextDriver ?: return
        next.job.invokeOnCompletion {
            onDriverFinished(next.owner, next.job)
        }
        next.job.start()
    }

    private suspend fun runClockLoop(owner: Any) {
        while (currentCoroutineContext().isActive) {
            val keepRunning = withInfiniteAnimationFrameMillis { frameTimeMs ->
                onFrame(owner, frameTimeMs)
            }
            if (!keepRunning) break
        }
    }

    private fun onFrame(owner: Any, frameTimeMs: Long): Boolean =
        synchronized(lock) {
            if (driverOwner !== owner || subscribers.isEmpty()) return@synchronized false
            if (originFrameMs == UNSET_FRAME_MS || frameTimeMs < originFrameMs || frameTimeMs < lastPublishedFrameMs) {
                originFrameMs = frameTimeMs
                lastPublishedFrameMs = frameTimeMs
                progress.floatValue = 0f
                return@synchronized true
            }
            if (frameTimeMs - lastPublishedFrameMs >= SHIMMER_STEP_MS) {
                lastPublishedFrameMs = frameTimeMs
                val elapsed = frameTimeMs - originFrameMs
                progress.floatValue = (elapsed % SHIMMER_PERIOD_MS).toFloat() / SHIMMER_PERIOD_MS.toFloat()
            }
            true
        }

    private fun onDriverFinished(owner: Any, finishedJob: Job) {
        val transition = synchronized(lock) {
            if (driverOwner !== owner || driverJob !== finishedJob) return
            val ownerScope = subscribers[owner]
            if (ownerScope != null && ownerScope.isActive) {
                // InfiniteAnimationPolicy cancelled only this job (for example Compose test autoAdvance = true).
                driverJob = null
                suppressedByPolicy = true
                return
            }
            subscribers.remove(owner)
            pruneInactiveLocked()
            driverOwner = null
            driverJob = null
            suppressedByPolicy = false
            ensureDriverLocked()
        }
        applyTransition(transition)
    }

    private fun resetClockLocked() {
        originFrameMs = UNSET_FRAME_MS
        lastPublishedFrameMs = UNSET_FRAME_MS
        progress.floatValue = 0f
    }
}

/** Resets shared shimmer clock state between tests. */
internal fun resetSharedShimmerClockForTest() {
    SharedShimmerClock.resetForTest()
}

internal fun sharedShimmerSubscriberCountForTest(): Int = SharedShimmerClock.subscriberCountForTest

internal fun sharedShimmerHasActiveDriverForTest(): Boolean = SharedShimmerClock.hasActiveDriverForTest

internal fun sharedShimmerDriverOwnerForTest(): Any? = SharedShimmerClock.driverOwnerForTest

internal fun sharedShimmerProgressForTest(): Float = SharedShimmerClock.state.value

private val BlockShape = RoundedCornerShape(6.dp)
private val LineShape = RoundedCornerShape(4.dp)

// Ragged widths, so a run of rows reads as text rather than as a barcode.
private val TitleWidths = listOf(0.68f, 0.46f, 0.58f, 0.74f, 0.52f)
private val SubtitleWidths = listOf(0.34f, 0.44f, 0.27f, 0.38f, 0.31f)

/**
 * One placeholder block, with a highlight sweeping across it.
 *
 * The sweep is read inside the draw block rather than the composable body: a screenful of these
 * would otherwise recompose on every animation frame, and all any of them needs per frame is a
 * fresh gradient.
 */
@Composable
fun ImmersiveShimmerBox(modifier: Modifier = Modifier, shape: Shape = BlockShape) {
    val base = Immersive.Raised
    val highlight = Immersive.Text.copy(alpha = 0.10f).compositeOver(base)
    val reduceMotion = rememberReduceMotion()
    // Under "reduce motion" the band stays off the block: a flat placeholder, nothing endless running.
    if (!reduceMotion) {
        val scope = rememberCoroutineScope()
        val token = remember { Any() }
        DisposableEffect(token, scope) {
            SharedShimmerClock.subscribe(token, scope)
            onDispose { SharedShimmerClock.unsubscribe(token) }
        }
    }
    val sweep = if (reduceMotion) null else SharedShimmerClock.state
    Box(
        modifier
            .clip(shape)
            .drawWithCache {
                val band = size.width * 0.5f
                val bandSize = Size(band, size.height)
                val brush = Brush.horizontalGradient(
                    colors = listOf(base, highlight, base),
                    startX = 0f,
                    endX = band,
                )
                onDrawBehind {
                    drawRect(base)
                    val s = sweep ?: return@onDrawBehind
                    val startX = -band + s.value * (size.width + band * 2f)
                    if (startX + band > 0f && startX < size.width) {
                        translate(left = startX) {
                            drawRect(brush, topLeft = Offset.Zero, size = bandSize)
                        }
                    }
                }
            },
    )
}

/** A placeholder for one line of text, sized as a fraction of its parent. */
@Composable
private fun SkeletonLine(fraction: Float, height: Dp, modifier: Modifier = Modifier) {
    ImmersiveShimmerBox(
        modifier = modifier.fillMaxWidth(fraction).height(height),
        shape = LineShape,
    )
}

/** Stands in for a [SectionHeader]. Only the title line is drawn: most shelves have no subtitle. */
@Composable
fun ImmersiveSectionHeaderSkeleton(index: Int = 0) {
    Column(Modifier.padding(horizontal = Immersive.Gutter, vertical = 10.dp)) {
        SkeletonLine(fraction = TitleWidths[index % TitleWidths.size] * 0.7f, height = 20.dp)
    }
}

/**
 * Stands in for one [ImmersiveSongRow], down to the 52 dp cover and the gutter. [circular] matches
 * rows of artists, drawn as circles.
 */
@Composable
fun ImmersiveSongRowSkeleton(index: Int = 0, circular: Boolean = false, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Immersive.Gutter, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ImmersiveShimmerBox(Modifier.size(52.dp), if (circular) CircleShape else Immersive.CoverSmall)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            SkeletonLine(fraction = TitleWidths[index % TitleWidths.size], height = 14.dp)
            Spacer(Modifier.height(7.dp))
            SkeletonLine(fraction = SubtitleWidths[index % SubtitleWidths.size], height = 11.dp)
        }
    }
}

/** A run of track-row placeholders, for search hits and release track lists. */
fun LazyListScope.immersiveSongListSkeleton(
    count: Int = 8,
    keyPrefix: String = "skeleton:song",
    circular: Boolean = false,
    alpha: Float = 1f,
) {
    items(count, key = { "$keyPrefix:$it" }) { index ->
        Box(Modifier.graphicsLayer { this.alpha = alpha }) {
            ImmersiveSongRowSkeleton(index = index, circular = circular)
        }
    }
}

/**
 * The lead shelf on Home: near-page-width cards that page sideways. Built on a [LazyRow] with
 * scrolling off rather than a plain Row, so a card running past the right edge is measured and
 * clipped exactly as the real shelf's is — which is the whole point of a skeleton.
 */
@Composable
fun ImmersiveHeroShelfSkeleton() {
    Column(Modifier.padding(bottom = 26.dp)) {
        ImmersiveSectionHeaderSkeleton()
        BoxWithConstraints {
            val cardWidth = immersiveHeroCardWidth(maxWidth)
            LazyRow(
                contentPadding = PaddingValues(horizontal = Immersive.Gutter),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                userScrollEnabled = false,
            ) {
                items(2) {
                    ImmersiveShimmerBox(
                        modifier = Modifier.width(cardWidth).aspectRatio(ImmersiveHeroCardRatio),
                        shape = Immersive.Card,
                    )
                }
            }
        }
    }
}

/** The compact carousel of square cards used by every shelf below the first. */
@Composable
fun ImmersiveShelfSkeleton(
    index: Int = 0,
    cardWidth: Dp = ImmersiveShelfCardWidth,
    cardShape: Shape = Immersive.CoverMedium,
) {
    Column(Modifier.padding(bottom = 26.dp)) {
        ImmersiveSectionHeaderSkeleton(index = index)
        LazyRow(
            contentPadding = PaddingValues(horizontal = Immersive.Gutter),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            userScrollEnabled = false,
        ) {
            items(3) { card ->
                Column(Modifier.width(cardWidth)) {
                    ImmersiveShimmerBox(
                        modifier = Modifier.width(cardWidth).aspectRatio(1f),
                        shape = cardShape,
                    )
                    Spacer(Modifier.height(12.dp))
                    SkeletonLine(fraction = TitleWidths[card % TitleWidths.size], height = 13.dp)
                    Spacer(Modifier.height(6.dp))
                    SkeletonLine(fraction = SubtitleWidths[card % SubtitleWidths.size], height = 11.dp)
                }
            }
        }
    }
}

/** Home while the first page of shelves is still loading; it fades out as the shelves fade in. */
fun LazyListScope.immersiveFeedSkeleton(shelves: Int = 3, firstIsHero: Boolean = true) {
    if (firstIsHero) {
        item(key = "skeleton:hero") { Box(leavingPlaceholder()) { ImmersiveHeroShelfSkeleton() } }
        items(shelves - 1, key = { "skeleton:shelf:$it" }) { index ->
            Box(leavingPlaceholder()) { ImmersiveShelfSkeleton(index = index + 1) }
        }
    } else {
        items(shelves, key = { "skeleton:shelf:$it" }) { index ->
            Box(leavingPlaceholder()) { ImmersiveShelfSkeleton(index = index) }
        }
    }
}

/** The signed-in library: saved collections, then a run of rows. */
fun LazyListScope.immersiveLibrarySkeleton() {
    item(key = "skeleton:library:shelf") { ImmersiveShelfSkeleton() }
    item(key = "skeleton:library:header") { ImmersiveSectionHeaderSkeleton(index = 1) }
    immersiveSongListSkeleton(count = 7, keyPrefix = "skeleton:library:song")
}

/** The Play / Shuffle pair, which only appears once there is something to play. */
@Composable
fun ImmersivePlayShuffleSkeleton(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            // Matches the real pair's inset, height and corner, so the header above them does not
            // shift when the track list lands.
            .padding(horizontal = Immersive.Gutter),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ImmersiveShimmerBox(Modifier.weight(1f).height(ImmersiveActionButtonHeight), Immersive.Button)
        ImmersiveShimmerBox(Modifier.weight(1f).height(ImmersiveActionButtonHeight), Immersive.Button)
    }
}

/**
 * An album, playlist or artist page below its header — the header itself is drawn from what the
 * row that was tapped already knew, so it never waits.
 */
fun LazyListScope.immersiveDetailSkeleton(isArtist: Boolean) {
    item(key = "skeleton:detail:actions") {
        Column(Modifier.graphicsLayer { alpha = 0.4f }) {
            ImmersivePlayShuffleSkeleton()
            Spacer(Modifier.height(if (isArtist) 22.dp else 20.dp))
        }
    }
    if (isArtist) {
        item(key = "skeleton:detail:top") {
            Column(Modifier.graphicsLayer { alpha = 0.4f }) {
                ImmersiveSectionHeaderSkeleton()
                repeat(4) { index -> ImmersiveSongRowSkeleton(index) }
            }
        }
        item(key = "skeleton:detail:sections") {
            Box(Modifier.graphicsLayer { alpha = 0.4f }) {
                ImmersiveShelfSkeleton(index = 2)
            }
        }
    } else {
        immersiveSongListSkeleton(count = 8, keyPrefix = "skeleton:detail:song", alpha = 0.4f)
    }
}
