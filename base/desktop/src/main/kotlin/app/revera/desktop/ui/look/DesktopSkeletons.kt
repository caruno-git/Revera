/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.look

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val SHIMMER_PERIOD_MS = 1_350L
private const val SHIMMER_STEP_MS = 32L

private val SkeletonBlockShape = RoundedCornerShape(8.dp)
private val SkeletonLineShape = RoundedCornerShape(6.dp)
private val SkeletonCardShape = RoundedCornerShape(12.dp)
private val TitleFractions = listOf(0.72f, 0.54f, 0.64f, 0.78f, 0.58f, 0.68f)
private val SubtitleFractions = listOf(0.42f, 0.34f, 0.48f, 0.36f, 0.44f, 0.32f)

/**
 * Single shared lightweight sweep clock for all visible [DesktopShimmerBox] skeletons so loading
 * feeds run at most one coroutine (~30 fps) instead of dozens of independent Compose transitions.
 */
private object DesktopShimmerClock {
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val progress = mutableFloatStateOf(0f)
    private var subscribers = 0
    private var job: Job? = null

    val state: State<Float> get() = progress

    fun subscribe() {
        synchronized(lock) {
            subscribers += 1
            if (subscribers == 1 && job == null) {
                val startNs = System.nanoTime()
                job = scope.launch {
                    while (isActive) {
                        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                        progress.floatValue = (elapsedMs % SHIMMER_PERIOD_MS).toFloat() / SHIMMER_PERIOD_MS.toFloat()
                        delay(SHIMMER_STEP_MS)
                    }
                }
            }
        }
    }

    fun unsubscribe() {
        synchronized(lock) {
            subscribers = (subscribers - 1).coerceAtLeast(0)
            if (subscribers == 0) {
                job?.cancel()
                job = null
            }
        }
    }
}

@Composable
fun DesktopShimmerBox(
    modifier: Modifier = Modifier,
    shape: Shape = SkeletonBlockShape,
) {
    val palette = LocalReveraPalette.current
    val windowVisible = LocalDesktopWindowVisible.current
    val animate = !palette.liteGpuMode && windowVisible
    val base = if (palette.isImmersive) Color(0xFF1A1A22) else palette.surfaceRaised
    val highlight = Color.White.copy(alpha = 0.11f).compositeOver(base)

    if (animate) {
        DisposableEffect(Unit) {
            DesktopShimmerClock.subscribe()
            onDispose { DesktopShimmerClock.unsubscribe() }
        }
    }
    val sweep = if (animate) DesktopShimmerClock.state else null

    Box(
        modifier = modifier
            .clip(shape)
            .drawWithCache {
                val band = (size.width * 0.55f).coerceAtLeast(32f)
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

@Composable
private fun SkeletonTextLine(
    widthFraction: Float,
    height: Dp,
    modifier: Modifier = Modifier,
) {
    DesktopShimmerBox(
        modifier = modifier
            .fillMaxWidth(widthFraction.coerceIn(0.15f, 1f))
            .height(height),
        shape = SkeletonLineShape,
    )
}

@Composable
fun DesktopHomeFeedSkeleton(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        // Shortcut tiles 2x4 grid skeleton.
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val cols = if (maxWidth >= 860.dp) 4 else 2
            val rows = if (cols == 4) 2 else 3
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                repeat(rows) { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        repeat(cols) { col ->
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(58.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                DesktopShimmerBox(
                                    modifier = Modifier.size(60.dp),
                                    shape = RoundedCornerShape(10.dp),
                                )
                                SkeletonTextLine(
                                    widthFraction = TitleFractions[(row * cols + col) % TitleFractions.size],
                                    height = 14.dp,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Two horizontal card shelves skeleton.
        repeat(2) { shelfIdx ->
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                DesktopShimmerBox(
                    modifier = Modifier.width(if (shelfIdx == 0) 210.dp else 170.dp).height(22.dp),
                    shape = SkeletonLineShape,
                )
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val visibleCards = (maxWidth / 196.dp).toInt().coerceIn(2, 6)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        repeat(visibleCards) { cardIdx ->
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                DesktopShimmerBox(
                                    modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                                    shape = SkeletonCardShape,
                                )
                                SkeletonTextLine(
                                    widthFraction = TitleFractions[(shelfIdx + cardIdx) % TitleFractions.size],
                                    height = 13.dp,
                                )
                                SkeletonTextLine(
                                    widthFraction = SubtitleFractions[(shelfIdx + cardIdx) % SubtitleFractions.size],
                                    height = 11.dp,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DesktopLibrarySkeleton(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val cols = (maxWidth / 196.dp).toInt().coerceIn(2, 5)
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                repeat(2) { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        repeat(cols) { col ->
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                DesktopShimmerBox(
                                    modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                                    shape = SkeletonCardShape,
                                )
                                SkeletonTextLine(
                                    widthFraction = TitleFractions[(row * cols + col) % TitleFractions.size],
                                    height = 13.dp,
                                )
                                SkeletonTextLine(
                                    widthFraction = SubtitleFractions[(row * cols + col) % SubtitleFractions.size],
                                    height = 11.dp,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DesktopContextDetailSkeleton(
    circularArtwork: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 26.dp, vertical = 26.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            DesktopShimmerBox(
                modifier = Modifier.size(200.dp),
                shape = if (circularArtwork) CircleShape else RoundedCornerShape(14.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DesktopShimmerBox(modifier = Modifier.width(86.dp).height(12.dp), shape = SkeletonLineShape)
                DesktopShimmerBox(modifier = Modifier.fillMaxWidth(0.62f).height(34.dp), shape = SkeletonBlockShape)
                DesktopShimmerBox(modifier = Modifier.fillMaxWidth(0.38f).height(14.dp), shape = SkeletonLineShape)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DesktopShimmerBox(modifier = Modifier.size(48.dp), shape = CircleShape)
                    DesktopShimmerBox(modifier = Modifier.size(38.dp), shape = CircleShape)
                    DesktopShimmerBox(modifier = Modifier.size(38.dp), shape = CircleShape)
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            repeat(7) { idx ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DesktopShimmerBox(modifier = Modifier.size(44.dp), shape = RoundedCornerShape(8.dp))
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SkeletonTextLine(widthFraction = TitleFractions[idx % TitleFractions.size], height = 13.dp)
                        SkeletonTextLine(widthFraction = SubtitleFractions[idx % SubtitleFractions.size], height = 11.dp)
                    }
                    DesktopShimmerBox(modifier = Modifier.width(42.dp).height(12.dp), shape = SkeletonLineShape)
                }
            }
        }
    }
}

@Composable
fun DesktopSearchSkeleton(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier.weight(0.42f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DesktopShimmerBox(modifier = Modifier.width(120.dp).height(18.dp), shape = SkeletonLineShape)
                DesktopShimmerBox(modifier = Modifier.fillMaxWidth().height(208.dp), shape = SkeletonCardShape)
            }
            Column(
                modifier = Modifier.weight(0.58f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DesktopShimmerBox(modifier = Modifier.width(100.dp).height(18.dp), shape = SkeletonLineShape)
                repeat(4) { idx ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DesktopShimmerBox(modifier = Modifier.size(42.dp), shape = RoundedCornerShape(8.dp))
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SkeletonTextLine(widthFraction = TitleFractions[idx % TitleFractions.size], height = 13.dp)
                            SkeletonTextLine(widthFraction = SubtitleFractions[idx % SubtitleFractions.size], height = 11.dp)
                        }
                        DesktopShimmerBox(modifier = Modifier.width(38.dp).height(12.dp), shape = SkeletonLineShape)
                    }
                }
            }
        }
        DesktopLibrarySkeleton()
    }
}

@Composable
fun DesktopListSkeleton(
    rowCount: Int = 6,
    showLeadingArtwork: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        repeat(rowCount.coerceIn(1, 12)) { idx ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (showLeadingArtwork) {
                    DesktopShimmerBox(modifier = Modifier.size(44.dp), shape = RoundedCornerShape(8.dp))
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SkeletonTextLine(widthFraction = TitleFractions[idx % TitleFractions.size], height = 13.dp)
                    SkeletonTextLine(widthFraction = SubtitleFractions[idx % SubtitleFractions.size], height = 11.dp)
                }
                DesktopShimmerBox(modifier = Modifier.width(44.dp).height(12.dp), shape = SkeletonLineShape)
            }
        }
    }
}

@Composable
fun DesktopCardGridSkeleton(
    rows: Int = 2,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val cols = (maxWidth / 196.dp).toInt().coerceIn(2, 5)
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            repeat(rows.coerceIn(1, 4)) { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    repeat(cols) { col ->
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            DesktopShimmerBox(
                                modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                                shape = SkeletonCardShape,
                            )
                            SkeletonTextLine(
                                widthFraction = TitleFractions[(row * cols + col) % TitleFractions.size],
                                height = 13.dp,
                            )
                            SkeletonTextLine(
                                widthFraction = SubtitleFractions[(row * cols + col) % SubtitleFractions.size],
                                height = 11.dp,
                            )
                        }
                    }
                }
            }
        }
    }
}
