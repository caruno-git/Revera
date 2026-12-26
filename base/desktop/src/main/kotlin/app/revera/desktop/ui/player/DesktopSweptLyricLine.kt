/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.ui.LocalReveraPalette
import kotlin.math.round

private val LineFalloffAlpha = floatArrayOf(1.0f, 0.78f, 0.56f, 0.40f, 0.28f)
private val LineFalloffBlur = arrayOf(0.dp, 1.0.dp, 1.3.dp, 1.7.dp, 2.0.dp)
private val LyricHandoverEasing = CubicBezierEasing(0.41f, 0f, 0.12f, 0.99f)
private val LyricRowShape = RoundedCornerShape(6.dp)
private val LyricRowHoverBackground = Color.White.copy(alpha = 0.08f)
private val UnsungLyricWordColor = Color.White.copy(alpha = 0.42f)
private const val LYRIC_SETTLE_MS = 400
private const val INACTIVE_LINE_SCALE = 0.95f
private const val WORD_RISE_SETTLE_MS = 280f
private const val WORD_RISE_MIN_MS = 90f
private val WordRisePeak = 1.5.dp
private val WavefrontFeather = 28.dp
private val GlowBlurRadius = 5.dp

internal data class SweptWordEntry(
    val startMs: Long,
    val endMs: Long,
    val charRange: IntRange,
)

internal class DesktopSweptLineModel(
    val displayText: String,
    val words: List<SweptWordEntry>,
    val lineStartMs: Long,
    val lineEndMs: Long,
) {
    val wordSpans: List<IntRange> = words.map { it.charRange }

    fun revealedChars(positionMs: Long): Float {
        if (displayText.isEmpty()) return 0f
        if (words.isEmpty()) {
            if (positionMs <= lineStartMs) return 0f
            if (positionMs >= lineEndMs) return displayText.length.toFloat()
            val span = (lineEndMs - lineStartMs).coerceAtLeast(1L)
            return ((positionMs - lineStartMs).toFloat() / span * displayText.length)
                .coerceIn(0f, displayText.length.toFloat())
        }
        if (positionMs <= words.first().startMs) return 0f
        if (positionMs >= words.last().endMs) return displayText.length.toFloat()

        var revealed = 0f
        for (word in words) {
            if (positionMs < word.startMs) return revealed
            val range = word.charRange
            val len = (range.last - range.first + 1).coerceAtLeast(0)
            if (positionMs >= word.endMs) {
                revealed = (range.last + 1).toFloat()
            } else {
                val span = (word.endMs - word.startMs).coerceAtLeast(1L)
                val progress = ((positionMs - word.startMs).toFloat() / span).coerceIn(0f, 1f)
                return range.first + progress * len
            }
        }
        return revealed.coerceIn(0f, displayText.length.toFloat())
    }

    fun isAnyWordLifted(positionMs: Long): Boolean {
        val first = words.firstOrNull() ?: return false
        return positionMs > first.startMs && positionMs < words.last().endMs + WORD_RISE_SETTLE_MS.toLong()
    }

    fun wordLift(index: Int, positionMs: Long): Float {
        val word = words.getOrNull(index) ?: return 0f
        val riseMs = (word.endMs - word.startMs).toFloat().coerceIn(WORD_RISE_MIN_MS, WORD_RISE_SETTLE_MS)
        val rising = ((positionMs - word.startMs) / riseMs).coerceIn(0f, 1f)
        val falling = (1f - (positionMs - word.endMs) / WORD_RISE_SETTLE_MS).coerceIn(0f, 1f)
        val raw = minOf(rising, falling)
        return raw * raw * (3f - 2f * raw)
    }

    companion object {
        fun from(line: DesktopLyricLine): DesktopSweptLineModel {
            val sourceWords = line.words
            if (sourceWords.isEmpty()) {
                val end = (line.endMs ?: (line.startMs + 3_000L)).coerceAtLeast(line.startMs + 100L)
                return DesktopSweptLineModel(line.text, emptyList(), line.startMs, end)
            }
            val candidateText = line.text
            var cursor = 0
            var allMatched = candidateText.isNotEmpty()
            val matchedRanges = ArrayList<IntRange>(sourceWords.size)
            if (allMatched) {
                for (w in sourceWords) {
                    val idx = candidateText.indexOf(w.text, cursor)
                    if (idx < 0) {
                        allMatched = false
                        break
                    }
                    matchedRanges.add(idx until (idx + w.text.length))
                    cursor = idx + w.text.length
                }
            }
            val (finalText, finalRanges) = if (allMatched) {
                candidateText to matchedRanges
            } else {
                val joined = StringBuilder()
                val rebuilt = ArrayList<IntRange>(sourceWords.size)
                for (w in sourceWords) {
                    val start = joined.length
                    joined.append(w.text)
                    rebuilt.add(start until joined.length)
                }
                joined.toString() to rebuilt
            }
            val entries = sourceWords.mapIndexed { idx, word ->
                val rawEnd = word.endMs ?: sourceWords.getOrNull(idx + 1)?.startMs ?: line.endMs ?: (word.startMs + 420L)
                SweptWordEntry(word.startMs, rawEnd.coerceAtLeast(word.startMs + 40L), finalRanges[idx])
            }
            val startMs = minOf(line.startMs, entries.first().startMs)
            val endMs = maxOf(line.endMs ?: 0L, entries.last().endMs).coerceAtLeast(startMs + 80L)
            return DesktopSweptLineModel(finalText, entries, startMs, endMs)
        }
    }
}

@Composable
internal fun DesktopSweptLyricRow(
    line: DesktopLyricLine,
    positionMs: Long,
    distance: Int,
    synced: Boolean,
    wordSynced: Boolean,
    isActive: Boolean,
    showTranslation: Boolean,
    showRomanization: Boolean,
    largeTypography: Boolean,
    liteGpuMode: Boolean,
    onClick: (() -> Unit)?,
    positionMsProvider: () -> Long = { positionMs },
    translatedLine: String? = null,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()

    val isSecondaryVoice = line.voice == 2
    val textAlign = if (isSecondaryVoice) TextAlign.End else TextAlign.Start
    val clampedDistance = distance.coerceIn(0, LineFalloffAlpha.lastIndex)

    val floatSpec = if (liteGpuMode) snap<Float>() else tween(LYRIC_SETTLE_MS, easing = LyricHandoverEasing)
    val dpSpec = if (liteGpuMode) snap<Dp>() else tween(LYRIC_SETTLE_MS, easing = LyricHandoverEasing)
    val animatedScale by animateFloatAsState(
        targetValue = when {
            !synced || isActive -> 1f
            hovered -> 0.985f
            else -> INACTIVE_LINE_SCALE
        },
        animationSpec = floatSpec,
        label = "lyricScale",
    )
    val animatedAlpha by animateFloatAsState(
        targetValue = when {
            !synced -> 0.94f
            isActive -> 1f
            hovered -> 0.92f
            else -> LineFalloffAlpha[clampedDistance]
        },
        animationSpec = floatSpec,
        label = "lyricAlpha",
    )
    val animatedBlur by animateDpAsState(
        targetValue = if (liteGpuMode || !synced || isActive || hovered) 0.dp else LineFalloffBlur[clampedDistance],
        animationSpec = dpSpec,
        label = "lyricBlur",
    )

    val mainStyle = TextStyle(
        fontSize = if (largeTypography) 28.sp else 17.sp,
        lineHeight = if (largeTypography) 38.sp else 25.sp,
        fontWeight = FontWeight.Bold,
        textAlign = textAlign,
    )
    val rowModifier = Modifier
        .fillMaxWidth()
        .clip(LyricRowShape)
        .background(if (hovered && onClick != null) LyricRowHoverBackground else Color.Transparent)
        .hoverable(interactionSource = interactionSource, enabled = onClick != null)
        .let { m ->
            if (onClick != null) {
                m.pointerHoverIcon(PointerIcon.Hand).clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                )
            } else {
                m
            }
        }
        .padding(horizontal = if (largeTypography) 12.dp else 10.dp, vertical = if (largeTypography) 9.dp else 6.dp)
        .graphicsLayer {
            scaleX = animatedScale
            scaleY = animatedScale
            alpha = animatedAlpha
            transformOrigin = TransformOrigin(if (isSecondaryVoice) 1f else 0f, 0.5f)
        }
        .let { m -> if (!liteGpuMode && animatedBlur > 0.1.dp) m.blur(animatedBlur) else m }

    val sweptModel = remember(line) { DesktopSweptLineModel.from(line) }
    val litColor = if (palette.isImmersive || largeTypography) Color.White else lerp(Color.White, palette.accent, 0.14f)

    Column(
        modifier = rowModifier,
        horizontalAlignment = if (isSecondaryVoice) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (isActive && wordSynced && sweptModel.words.isNotEmpty()) {
            DesktopSweptLyricText(
                model = sweptModel,
                positionMsProvider = positionMsProvider,
                style = mainStyle,
                sungColor = litColor,
                unsungColor = UnsungLyricWordColor,
                glowColor = lerp(Color.White, palette.accent, 0.35f),
                enableGlow = !liteGpuMode,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Text(
                text = sweptModel.displayText,
                style = mainStyle.copy(fontWeight = if (isActive || !synced) FontWeight.Bold else FontWeight.SemiBold),
                color = if (isActive) litColor else palette.textPrimary,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        val backing = line.background
        if (!backing.isNullOrBlank()) {
            Text(
                text = backing,
                color = palette.textSecondary.copy(alpha = if (isActive) 0.80f else 0.55f),
                fontSize = if (largeTypography) 16.sp else 12.sp,
                fontStyle = FontStyle.Italic,
                fontWeight = FontWeight.Normal,
                textAlign = textAlign,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        val romanization = line.romanization
        if (showRomanization && !romanization.isNullOrBlank()) {
            Text(
                text = romanization,
                color = palette.textSecondary.copy(alpha = if (isActive) 0.84f else 0.60f),
                fontSize = if (largeTypography) 15.sp else 12.sp,
                fontWeight = FontWeight.Normal,
                textAlign = textAlign,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        val translation = translatedLine?.takeIf { it.isNotBlank() } ?: line.translation
        val distinctTranslation = translation?.trim()?.takeIf {
            it.isNotEmpty() && !it.equals(sweptModel.displayText.trim(), ignoreCase = true)
        }
        if (showTranslation && distinctTranslation != null) {
            Text(
                text = distinctTranslation,
                color = palette.textSecondary.copy(alpha = if (isActive) 0.88f else 0.62f),
                fontSize = if (largeTypography) 16.sp else 12.sp,
                fontWeight = FontWeight.Normal,
                textAlign = textAlign,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private class SweepBrushCache {
    private var lastQuantizedFeather = Float.NaN
    private var lastRtl = false
    private var cachedBrush: Brush? = null

    fun obtain(featherPx: Float, rtl: Boolean): Brush {
        val quantized = (round(featherPx * 4f) / 4f).coerceAtLeast(0.5f)
        val existing = cachedBrush
        if (existing != null && lastQuantizedFeather == quantized && lastRtl == rtl) {
            return existing
        }
        val endOffset = if (rtl) -quantized else quantized
        val created = Brush.horizontalGradient(
            0f to Color.White,
            1f to Color.Transparent,
            startX = 0f,
            endX = endOffset,
        )
        lastQuantizedFeather = quantized
        lastRtl = rtl
        cachedBrush = created
        return created
    }
}

@Composable
private fun DesktopSweptLyricText(
    model: DesktopSweptLineModel,
    positionMsProvider: () -> Long,
    style: TextStyle,
    sungColor: Color,
    unsungColor: Color,
    glowColor: Color,
    enableGlow: Boolean,
    modifier: Modifier = Modifier,
) {
    var layout by remember(model) { mutableStateOf<TextLayoutResult?>(null) }
    val brushCache = remember { SweepBrushCache() }
    val latestPositionProvider by rememberUpdatedState(positionMsProvider)

    val riseModifier = remember(model) {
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
            modifier = Modifier.fillMaxWidth().then(riseModifier),
        )
        if (enableGlow) {
            Text(
                text = model.displayText,
                style = style,
                color = glowColor.copy(alpha = 0.28f),
                modifier = Modifier
                    .fillMaxWidth()
                    .blur(GlowBlurRadius)
                    .then(riseModifier)
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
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
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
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
            minOf(featherPxMax, if (rtl) lineRight - charX else charX - lineLeft)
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
                val sweepBrush = brushCache.obtain(featherPx, rtl)
                clipRect(top = top, bottom = bottom) {
                    translate(left = charX) {
                        drawRect(
                            brush = sweepBrush,
                            topLeft = Offset(-charX, top),
                            size = Size(size.width, lineHeight),
                            blendMode = BlendMode.DstIn,
                        )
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
