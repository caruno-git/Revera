/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.dp
import kotlin.math.round

internal val WordRisePeak = 1.5.dp
private val WavefrontFeather = 28.dp
private val GlowBlurRadius = 4.dp
private const val GLOW_ALPHA = 0.16f
private val OffscreenLayerModifier = Modifier.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)

// Cache one gradient brush per feather width and text direction; draw-time scaling avoids frame allocations.
private class SweepBrushCache {
    private var lastQuantizedWidth = Float.NaN
    private var lastRtl = false
    private var cachedBrush: Brush? = null

    fun obtain(featherWidthPx: Float, rtl: Boolean): Brush {
        val quantized = (round(featherWidthPx * 4f) / 4f).coerceAtLeast(0.5f)
        val existing = cachedBrush
        if (existing != null && lastQuantizedWidth == quantized && lastRtl == rtl) {
            return existing
        }
        val endOffset = if (rtl) -quantized else quantized
        val created = Brush.horizontalGradient(
            0f to Color.White,
            1f to Color.Transparent,
            startX = 0f,
            endX = endOffset,
        )
        lastQuantizedWidth = quantized
        lastRtl = rtl
        cachedBrush = created
        return created
    }
}

@Composable
internal fun DesktopSweptLyricText(
    model: DesktopSweptLineModel,
    positionMsProvider: () -> Long,
    style: TextStyle,
    sungColor: Color,
    unsungColor: Color,
    glowColor: Color,
    enableGlow: Boolean,
    enableWordRise: Boolean = true,
    modifier: Modifier = Modifier,
) {
    var layout by remember(model) { mutableStateOf<TextLayoutResult?>(null) }
    val brushCache = remember { SweepBrushCache() }
    val latestPositionProvider by rememberUpdatedState(positionMsProvider)

    val riseModifier = remember(model, enableWordRise) {
        if (!enableWordRise) {
            Modifier
        } else {
            Modifier.drawWithContent {
                val measured = layout
                val currentPositionMs = latestPositionProvider()
                if (measured == null || !model.isAnyWordLifted(currentPositionMs)) {
                    drawContent()
                } else {
                    drawRisenWords(measured, model, currentPositionMs, WordRisePeak.toPx())
                }
            }
        }
    }
    val sweepModifier = remember(model, brushCache) {
        Modifier.drawWithContent {
            val measured = layout ?: return@drawWithContent
            val revealed = model.revealedChars(latestPositionProvider())
            drawFeatheredSweep(measured, revealed, model.wordSpans, WavefrontFeather.toPx(), brushCache)
        }
    }

    Box(modifier = modifier.padding(top = WordRisePeak)) {
        Text(
            text = model.displayText,
            style = style,
            color = unsungColor,
            onTextLayout = { layout = it },
            modifier = Modifier
                .fillMaxWidth()
                .then(riseModifier),
        )
        if (enableGlow) {
            Text(
                text = model.displayText,
                style = style,
                color = glowColor.copy(alpha = GLOW_ALPHA),
                modifier = Modifier
                    .fillMaxWidth()
                    .blur(GlowBlurRadius)
                    .then(riseModifier)
                    .then(OffscreenLayerModifier)
                    .then(sweepModifier),
            )
        }
        Text(
            text = model.displayText,
            style = style,
            color = sungColor,
            modifier = Modifier
                .fillMaxWidth()
                .then(riseModifier)
                .then(OffscreenLayerModifier)
                .then(sweepModifier),
        )
    }
}

private fun ContentDrawScope.drawRisenWords(
    layout: TextLayoutResult,
    model: DesktopSweptLineModel,
    positionMs: Long,
    peakPx: Float,
) {
    val textLen = layout.layoutInput.text.length
    if (textLen == 0 || layout.lineCount == 0) {
        drawContent()
        return
    }
    val firstOffset = layout.getLineStart(0).coerceIn(0, textLen - 1)
    if (layout.getParagraphDirection(firstOffset) == ResolvedTextDirection.Rtl) {
        drawContent()
        return
    }
    for (visualLine in 0 until layout.lineCount) {
        val lineStart = layout.getLineStart(visualLine)
        val lineEnd = layout.getLineEnd(visualLine, visibleEnd = true)
        val top = layout.getLineTop(visualLine)
        val bottom = layout.getLineBottom(visualLine)
        val lineRight = layout.getLineRight(visualLine)
        var cursorOffset = lineStart
        var leftEdge = layout.getLineLeft(visualLine)
        for (idx in model.words.indices) {
            val span = model.wordSpans[idx]
            val start = maxOf(span.first, lineStart)
            val end = minOf(span.last + 1, lineEnd)
            if (start >= end) continue
            val lift = model.wordLift(idx, positionMs)
            if (lift <= 0.01f) continue
            val from = layout.horizontalOnLine(start, visualLine)
            val to = layout.horizontalOnLine(end, visualLine)
            if (to <= from) continue
            if (start > cursorOffset && from > leftEdge) {
                clipRect(leftEdge, top, from, bottom) { this@drawRisenWords.drawContent() }
            }
            clipRect(from, top - peakPx, to, bottom) {
                translate(top = -lift * peakPx) { this@drawRisenWords.drawContent() }
            }
            cursorOffset = end
            leftEdge = to
        }
        if (cursorOffset < lineEnd && lineRight > leftEdge) {
            clipRect(leftEdge, top, lineRight, bottom) { this@drawRisenWords.drawContent() }
        }
    }
}

private fun ContentDrawScope.drawFeatheredSweep(
    layout: TextLayoutResult,
    revealedChars: Float,
    spans: List<IntRange>,
    featherPxMax: Float,
    brushCache: SweepBrushCache,
) {
    val textLen = layout.layoutInput.text.length
    if (textLen == 0 || revealedChars <= 0f) return
    if (revealedChars >= textLen.toFloat()) {
        drawContent()
        return
    }
    val rtl = layout.getParagraphDirection(layout.getLineStart(0).coerceIn(0, textLen - 1)) == ResolvedTextDirection.Rtl
    val safeMaxFeather = featherPxMax.coerceAtLeast(0.5f)
    for (visualLine in 0 until layout.lineCount) {
        val lineStart = layout.getLineStart(visualLine)
        val lineEndAll = layout.getLineEnd(visualLine, visibleEnd = false)
        if (revealedChars <= lineStart.toFloat()) return

        val lineLeft = layout.getLineLeft(visualLine)
        val lineRight = layout.getLineRight(visualLine)
        val isBoundaryLine = revealedChars < lineEndAll.toFloat()
        val charX = if (isBoundaryLine) {
            horizontalPositionAt(layout, revealedChars, visualLine, spans, rtl)
        } else {
            if (rtl) lineLeft else lineRight
        }.coerceIn(lineLeft, lineRight)

        val featherPx = if (isBoundaryLine) {
            minOf(safeMaxFeather, if (rtl) lineRight - charX else charX - lineLeft)
        } else {
            0f
        }
        val leadX = if (rtl) (charX - featherPx).coerceAtLeast(lineLeft) else (charX + featherPx).coerceAtMost(lineRight)
        val clipLeft = if (rtl) leadX else lineLeft
        val clipRight = if (rtl) lineRight else leadX
        if (clipLeft >= clipRight) continue

        val top = layout.getLineTop(visualLine)
        val bottom = layout.getLineBottom(visualLine)
        clipRect(clipLeft, top, clipRight, bottom) { this@drawFeatheredSweep.drawContent() }
        if (featherPx >= 0.5f) {
            val lineHeight = (bottom - top).coerceAtLeast(0f)
            if (lineHeight > 0f) {
                val sweepBrush = brushCache.obtain(safeMaxFeather, rtl)
                val featherScale = (featherPx / safeMaxFeather).coerceIn(0.01f, 1f)
                clipRect(top = top, bottom = bottom) {
                    translate(left = charX) {
                        scale(scaleX = featherScale, scaleY = 1f, pivot = Offset.Zero) {
                            drawRect(
                                brush = sweepBrush,
                                topLeft = Offset(-charX / featherScale, top),
                                size = Size(size.width / featherScale, lineHeight),
                                blendMode = BlendMode.DstIn,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun TextLayoutResult.horizontalOnLine(offset: Int, visualLine: Int): Float {
    val lineStart = getLineStart(visualLine)
    val lineEndVisible = getLineEnd(visualLine, visibleEnd = true)
    val lineLeft = getLineLeft(visualLine)
    val lineRight = getLineRight(visualLine)
    val safeStart = lineStart.coerceIn(0, (layoutInput.text.length - 1).coerceAtLeast(0))
    val rtl = getParagraphDirection(safeStart) == ResolvedTextDirection.Rtl
    return when {
        offset <= lineStart -> if (rtl) lineRight else lineLeft
        offset >= lineEndVisible -> if (rtl) lineLeft else lineRight
        else -> getHorizontalPosition(offset, usePrimaryDirection = true).coerceIn(lineLeft, lineRight)
    }
}

private fun horizontalPositionAt(
    layout: TextLayoutResult,
    chars: Float,
    visualLine: Int,
    spans: List<IntRange>,
    rtl: Boolean,
): Float {
    val lineStart = layout.getLineStart(visualLine)
    val lineEndVisible = layout.getLineEnd(visualLine, visibleEnd = true)
    val lineEndAll = layout.getLineEnd(visualLine, visibleEnd = false)
    val word = spans.firstOrNull { chars >= it.first && chars < it.last + 1 }
    if (word != null && word.first >= lineStart && word.last + 1 <= lineEndVisible) {
        val from = layout.horizontalOnLine(word.first, visualLine)
        val to = layout.horizontalOnLine(word.last + 1, visualLine)
        val spanLen = (word.last + 1 - word.first).coerceAtLeast(1)
        return from + (to - from) * ((chars - word.first) / spanLen)
    }
    val index = chars.toInt().coerceIn(lineStart, lineEndAll)
    val here = layout.horizontalOnLine(index, visualLine)
    val textLen = layout.layoutInput.text.length
    val nextOffset = (index + 1).coerceAtMost(textLen)
    val spills = nextOffset >= textLen || layout.getLineForOffset(nextOffset) != visualLine
    val nextX = if (spills) {
        if (rtl) layout.getLineLeft(visualLine) else layout.getLineRight(visualLine)
    } else {
        layout.horizontalOnLine(nextOffset, visualLine)
    }
    return here + (nextX - here) * (chars - index)
}
