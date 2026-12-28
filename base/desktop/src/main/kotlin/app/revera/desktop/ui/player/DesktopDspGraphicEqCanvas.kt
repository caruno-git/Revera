/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.audio.DesktopEqBands
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private val EqShortLabels = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
private val EqFullLabels = listOf(
    "31 Hz", "62 Hz", "125 Hz", "250 Hz", "500 Hz",
    "1 kHz", "2 kHz", "4 kHz", "8 kHz", "16 kHz",
)

private const val DOUBLE_CLICK_MS = 320L
private const val MAGNETIC_ZERO_SNAP_DB = 0.45f
private val EqPlotVerticalInset = 10.dp
private val EqYAxisWidth = 28.dp

@Composable
internal fun DesktopDspGraphicEqCanvas(
    bands: List<Float>,
    enabled: Boolean,
    activeSourceLabel: String?,
    onBandChange: (bandIndex: Int, gainDb: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val focusSource = remember { MutableInteractionSource() }
    val focused by focusSource.collectIsFocusedAsState()

    var draggingBand by remember { mutableIntStateOf(-1) }
    var hoveredBand by remember { mutableIntStateOf(-1) }
    var focusedBand by remember { mutableIntStateOf(0) }
    var lastTapBand by remember { mutableIntStateOf(-1) }
    var lastTapMs by remember { mutableLongStateOf(0L) }

    val latestBands by rememberUpdatedState(bands)
    val latestEnabled by rememberUpdatedState(enabled)
    val latestOnBandChange by rememberUpdatedState(onBandChange)

    val minDb = DesktopEqBands.MIN_DB
    val maxDb = DesktopEqBands.MAX_DB
    val activeBand = when {
        draggingBand in 0 until DesktopEqBands.COUNT -> draggingBand
        hoveredBand in 0 until DesktopEqBands.COUNT -> hoveredBand
        focused -> focusedBand.coerceIn(0, DesktopEqBands.COUNT - 1)
        else -> -1
    }
    val hasNonZeroBand = remember(bands) { bands.any { abs(it) > 0.05f } }

    val readoutText = when {
        activeBand in 0 until DesktopEqBands.COUNT -> {
            val gain = bands.getOrElse(activeBand) { 0f }
            val gainStr = if (abs(gain) < 0.05f) "0.0 dB" else String.format(Locale.ROOT, "%+.1f dB", gain)
            "${EqFullLabels[activeBand]}  $gainStr"
        }
        hasNonZeroBand -> if (s.isRussian) "\u0414\u0432\u043E\u0439\u043D\u043E\u0439 \u043A\u043B\u0438\u043A \u0434\u043B\u044F \u0441\u0431\u0440\u043E\u0441\u0430" else "Double-click band to reset"
        else -> if (s.isRussian) "\u0420\u043E\u0432\u043D\u043E  0.0 dB" else "Flat  0.0 dB"
    }
    val readoutColor = when {
        draggingBand >= 0 && enabled -> palette.accent
        activeBand >= 0 && enabled -> palette.textPrimary
        else -> palette.textMuted
    }
    val curveColor = if (enabled) palette.accent else palette.textMuted.copy(alpha = 0.45f)
    val capRimColor = dspBayFill(palette)
    val showBayBorder = palette.isAmoled || palette.isImmersive

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(DspBayShape)
            .background(dspBayFill(palette))
            .then(if (showBayBorder) Modifier.border(0.5.dp, palette.border, DspBayShape) else Modifier)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = activeSourceLabel ?: if (s.isRussian) "10-\u043F\u043E\u043B\u043E\u0441\u043D\u0430\u044F \u043A\u0440\u0438\u0432\u0430\u044F" else "10-Band Response",
                color = palette.textSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            Text(
                text = readoutText,
                color = readoutColor,
                style = TextStyle(
                    fontSize = 11.5.sp,
                    fontWeight = if (activeBand >= 0) FontWeight.SemiBold else FontWeight.Medium,
                    fontFeatureSettings = DesktopTabularNumsFeature,
                ),
                maxLines = 1,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().height(164.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.width(EqYAxisWidth).fillMaxHeight().padding(vertical = 4.dp),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End,
            ) {
                EqAxisTick("+12", palette.textMuted)
                EqAxisTick("0", palette.textSecondary.copy(alpha = 0.72f))
                EqAxisTick("-12", palette.textMuted)
            }

            Spacer(Modifier.width(4.dp))

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(DspControlShape)
                    .dspFocusRing(focused, DspControlShape, dspFocusRingColor(palette))
                    .focusable(enabled = enabled, interactionSource = focusSource)
                    .semantics {
                        contentDescription = "10-band graphic equalizer. Arrow keys select and adjust bands, 0 resets."
                    }
                    .onPreviewKeyEvent { event ->
                        if (!latestEnabled || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        val step = if (event.isShiftPressed) 1.0f else 0.5f
                        val idx = focusedBand.coerceIn(0, DesktopEqBands.COUNT - 1)
                        val cur = latestBands.getOrElse(idx) { 0f }
                        when (event.key) {
                            Key.DirectionLeft -> { focusedBand = (idx - 1).coerceAtLeast(0); true }
                            Key.DirectionRight -> { focusedBand = (idx + 1).coerceAtMost(DesktopEqBands.COUNT - 1); true }
                            Key.DirectionUp -> { latestOnBandChange(idx, (cur + step).coerceIn(minDb, maxDb)); true }
                            Key.DirectionDown -> { latestOnBandChange(idx, (cur - step).coerceIn(minDb, maxDb)); true }
                            Key.Zero, Key.NumPad0, Key.Delete, Key.Backspace -> { latestOnBandChange(idx, 0f); true }
                            else -> false
                        }
                    }
                    .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                    .pointerInput(enabled) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                when (event.type) {
                                    PointerEventType.Move, PointerEventType.Enter -> {
                                        val x = event.changes.firstOrNull()?.position?.x
                                        if (x != null && size.width > 0) {
                                            val colW = size.width.toFloat() / DesktopEqBands.COUNT
                                            hoveredBand = (x / colW).toInt().coerceIn(0, DesktopEqBands.COUNT - 1)
                                        }
                                    }
                                    PointerEventType.Exit -> hoveredBand = -1
                                    else -> Unit
                                }
                            }
                        }
                    }
                    .pointerInput(enabled) {
                        if (!enabled) return@pointerInput
                        val insetPx = EqPlotVerticalInset.toPx()
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (!latestEnabled || size.width <= 0 || size.height <= 0) return@awaitEachGesture

                            val colW = size.width.toFloat() / DesktopEqBands.COUNT
                            val bandIdx = (down.position.x / colW).toInt().coerceIn(0, DesktopEqBands.COUNT - 1)
                            val nowMs = System.currentTimeMillis()
                            val isDoubleClick = bandIdx == lastTapBand && (nowMs - lastTapMs) <= DOUBLE_CLICK_MS

                            focusedBand = bandIdx
                            down.consume()

                            if (isDoubleClick) {
                                lastTapBand = -1
                                lastTapMs = 0L
                                latestOnBandChange(bandIdx, 0f)
                                return@awaitEachGesture
                            }

                            lastTapBand = bandIdx
                            lastTapMs = nowMs
                            draggingBand = bandIdx

                            val plotTop = insetPx
                            val plotBottom = (size.height - insetPx).coerceAtLeast(plotTop + 1f)
                            latestOnBandChange(bandIdx, yToSnappedDb(down.position.y, plotTop, plotBottom, minDb, maxDb))

                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!pointer.pressed) {
                                        pointer.consume()
                                        break
                                    }
                                    if (pointer.positionChanged()) {
                                        latestOnBandChange(bandIdx, yToSnappedDb(pointer.position.y, plotTop, plotBottom, minDb, maxDb))
                                        pointer.consume()
                                    }
                                }
                            } finally {
                                draggingBand = -1
                            }
                        }
                    },
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    // Capture DrawScope dimensions before any list/array work to avoid shadowing by MutableList.size.
                    val canvasWidth = size.width
                    val canvasHeight = size.height
                    if (canvasWidth <= 1f || canvasHeight <= 1f) return@Canvas

                    val insetPx = EqPlotVerticalInset.toPx()
                    val plotTop = insetPx
                    val plotBottom = (canvasHeight - insetPx).coerceAtLeast(plotTop + 1f)
                    val plotHeight = (plotBottom - plotTop).coerceAtLeast(1f)
                    val zeroY = plotTop + plotHeight * 0.5f
                    val colWidth = canvasWidth / DesktopEqBands.COUNT
                    val span = (maxDb - minDb).takeIf { it > 0f } ?: 24f

                    val gridFractions = floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)
                    for (idx in gridFractions.indices) {
                        val y = plotTop + plotHeight * gridFractions[idx]
                        val isZero = idx == 2
                        val alpha = if (isZero) 0.14f else if (idx == 0 || idx == 4) 0.07f else 0.04f
                        drawLine(
                            color = Color.White.copy(alpha = alpha),
                            start = Offset(0f, y),
                            end = Offset(canvasWidth, y),
                            strokeWidth = if (isZero) 1.dp.toPx() else 0.5.dp.toPx(),
                        )
                    }

                    val xs = FloatArray(DesktopEqBands.COUNT) { i -> colWidth * (i + 0.5f) }
                    val ys = FloatArray(DesktopEqBands.COUNT) { i ->
                        val g = bands.getOrElse(i) { 0f }.coerceIn(minDb, maxDb)
                        plotBottom - ((g - minDb) / span).coerceIn(0f, 1f) * plotHeight
                    }

                    for (i in 0 until DesktopEqBands.COUNT) {
                        drawLine(
                            color = Color.White.copy(alpha = if (i == activeBand) 0.18f else 0.07f),
                            start = Offset(xs[i], plotTop),
                            end = Offset(xs[i], plotBottom),
                            strokeWidth = 1.5.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                        if (abs(ys[i] - zeroY) > 1f) {
                            drawLine(
                                color = curveColor.copy(alpha = if (enabled) 0.55f else 0.25f),
                                start = Offset(xs[i], zeroY),
                                end = Offset(xs[i], ys[i]),
                                strokeWidth = 2.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                        }
                    }

                    drawEqSplineCurve(
                        xs = xs,
                        ys = ys,
                        canvasWidth = canvasWidth,
                        plotTop = plotTop,
                        plotBottom = plotBottom,
                        zeroY = zeroY,
                        curveColor = curveColor,
                        fillAlpha = if (enabled) 0.16f else 0.06f,
                        strokeWidthPx = 2.dp.toPx(),
                    )

                    for (i in 0 until DesktopEqBands.COUNT) {
                        val center = Offset(xs[i], ys[i])
                        val isActive = i == activeBand
                        if (isActive && enabled) {
                            drawCircle(color = curveColor.copy(alpha = 0.26f), radius = 7.5.dp.toPx(), center = center)
                        }
                        val capRadius = (if (isActive) 5.dp else 4.dp).toPx()
                        drawCircle(color = capRimColor, radius = capRadius + 1.5.dp.toPx(), center = center)
                        drawCircle(
                            color = if (enabled) Color.White else palette.textMuted.copy(alpha = 0.6f),
                            radius = capRadius,
                            center = center,
                        )
                    }
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.width(EqYAxisWidth + 4.dp))
            Row(modifier = Modifier.weight(1f)) {
                for (i in 0 until DesktopEqBands.COUNT) {
                    val isActive = i == activeBand
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                            .pointerInput(enabled, i) {
                                if (!enabled) return@pointerInput
                                detectTapGestures(onDoubleTap = { latestOnBandChange(i, 0f) })
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = EqShortLabels[i],
                            color = when {
                                !enabled -> palette.textMuted.copy(alpha = 0.55f)
                                isActive -> palette.textPrimary
                                else -> palette.textMuted
                            },
                            style = TextStyle(
                                fontSize = 11.sp,
                                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                                fontFeatureSettings = DesktopTabularNumsFeature,
                                textAlign = TextAlign.Center,
                            ),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EqAxisTick(label: String, color: Color) {
    Text(
        text = label,
        color = color,
        style = TextStyle(
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            fontFeatureSettings = DesktopTabularNumsFeature,
            textAlign = TextAlign.End,
        ),
        maxLines = 1,
        softWrap = false,
    )
}

internal fun DrawScope.drawEqSplineCurve(
    xs: FloatArray,
    ys: FloatArray,
    canvasWidth: Float,
    plotTop: Float,
    plotBottom: Float,
    zeroY: Float,
    curveColor: Color,
    fillAlpha: Float,
    strokeWidthPx: Float,
) {
    val strokePath = buildMonotoneEqSplinePath(xs, ys, canvasWidth)
    val fillPath = Path().apply {
        addPath(strokePath)
        lineTo(canvasWidth, zeroY)
        lineTo(0f, zeroY)
        close()
    }
    drawPath(
        path = fillPath,
        brush = Brush.verticalGradient(
            0f to curveColor.copy(alpha = fillAlpha),
            0.5f to curveColor.copy(alpha = 0.02f),
            1f to curveColor.copy(alpha = fillAlpha),
            startY = plotTop,
            endY = plotBottom,
        ),
    )
    drawPath(
        path = strokePath,
        color = curveColor,
        style = Stroke(width = strokeWidthPx, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
}

private fun yToSnappedDb(y: Float, plotTop: Float, plotBottom: Float, minDb: Float, maxDb: Float): Float {
    val norm = ((plotBottom - y) / (plotBottom - plotTop).coerceAtLeast(1f)).coerceIn(0f, 1f)
    val raw = minDb + norm * (maxDb - minDb)
    if (abs(raw) <= MAGNETIC_ZERO_SNAP_DB) return 0f
    return ((raw * 2f).roundToInt() / 2f).coerceIn(minDb, maxDb)
}

// Fritsch-Carlson monotone cubic Hermite spline prevents overshoot between flat and boosted bands.
private fun buildMonotoneEqSplinePath(xs: FloatArray, ys: FloatArray, canvasWidth: Float): Path {
    val count = xs.size
    val path = Path()
    if (count == 0) return path
    path.moveTo(0f, ys[0])
    path.lineTo(xs[0], ys[0])
    if (count == 1) {
        path.lineTo(canvasWidth, ys[0])
        return path
    }

    val secants = FloatArray(count - 1) { i ->
        (ys[i + 1] - ys[i]) / (xs[i + 1] - xs[i]).coerceAtLeast(1e-4f)
    }
    val tangents = FloatArray(count)
    tangents[0] = secants[0]
    tangents[count - 1] = secants[count - 2]
    for (i in 1 until count - 1) {
        tangents[i] = if (secants[i - 1] * secants[i] <= 0f) 0f else (secants[i - 1] + secants[i]) * 0.5f
    }

    for (i in 0 until count - 1) {
        val d = secants[i]
        if (abs(d) < 1e-6f) {
            tangents[i] = 0f
            tangents[i + 1] = 0f
        } else {
            val alpha = tangents[i] / d
            val beta = tangents[i + 1] / d
            val mag = hypot(alpha, beta)
            if (mag > 3f) {
                val scale = 3f / mag
                tangents[i] = scale * alpha * d
                tangents[i + 1] = scale * beta * d
            }
        }
    }

    for (i in 0 until count - 1) {
        val dx = xs[i + 1] - xs[i]
        path.cubicTo(
            xs[i] + dx / 3f,
            ys[i] + tangents[i] * dx / 3f,
            xs[i + 1] - dx / 3f,
            ys[i + 1] - tangents[i + 1] * dx / 3f,
            xs[i + 1],
            ys[i + 1],
        )
    }
    path.lineTo(canvasWidth, ys[count - 1])
    return path
}
