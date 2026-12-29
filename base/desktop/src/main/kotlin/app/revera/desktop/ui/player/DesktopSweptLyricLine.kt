/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraStandardEasing
import app.revera.desktop.ui.look.isKeyboardFocusVisible

internal const val INSTRUMENTAL_GAP_MIN_MS = 4_500L

private val LineFalloffAlpha = floatArrayOf(1.0f, 0.64f, 0.61f, 0.58f, 0.56f)
private val LyricHandoverEasing = CubicBezierEasing(0.41f, 0f, 0.12f, 0.99f)
private val LyricRowShape = RoundedCornerShape(10.dp)
private val LyricRowHoverBackground = Color.White.copy(alpha = 0.06f)
private val UnsungLyricWordColor = Color.White.copy(alpha = 0.56f)
private const val LYRIC_SETTLE_MS = 380
private const val INACTIVE_LINE_SCALE = 0.965f
private const val WORD_RISE_SETTLE_MS = 280f
private const val WORD_RISE_MIN_MS = 90f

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
    nextLineStartMs: Long? = null,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    val isSecondaryVoice = line.voice == 2
    val textAlign = if (isSecondaryVoice) TextAlign.End else TextAlign.Start
    val clampedDistance = distance.coerceIn(0, LineFalloffAlpha.lastIndex)
    val highlighted = (hovered || showFocus) && onClick != null

    val floatSpec = if (liteGpuMode) snap<Float>() else tween(LYRIC_SETTLE_MS, easing = LyricHandoverEasing)
    val animatedScale by animateFloatAsState(
        targetValue = when {
            !synced || isActive -> 1f
            highlighted -> 0.985f
            else -> INACTIVE_LINE_SCALE
        },
        animationSpec = floatSpec,
        label = "lyricScale",
    )
    // Apply falloff alpha directly to text colors so sub-line translations do not double-attenuate.
    val animatedMainAlpha by animateFloatAsState(
        targetValue = when {
            !synced -> 0.90f
            isActive -> 1f
            highlighted -> 0.86f
            else -> LineFalloffAlpha[clampedDistance]
        },
        animationSpec = floatSpec,
        label = "lyricMainAlpha",
    )
    val animatedSubAlpha by animateFloatAsState(
        targetValue = when {
            !synced -> 0.72f
            isActive || highlighted -> 0.78f
            else -> 0.56f
        },
        animationSpec = floatSpec,
        label = "lyricSubAlpha",
    )

    val mainStyle = TextStyle(
        fontSize = if (largeTypography) 28.sp else 21.sp,
        lineHeight = if (largeTypography) 38.sp else 29.sp,
        letterSpacing = if (largeTypography) (-0.3).sp else (-0.2).sp,
        fontWeight = FontWeight.Bold,
        textAlign = textAlign,
    )
    val rowModifier = Modifier
        .fillMaxWidth()
        .clip(LyricRowShape)
        .background(if (highlighted) LyricRowHoverBackground else Color.Transparent)
        .let { m -> if (showFocus && onClick != null) m.border(2.dp, palette.accent, LyricRowShape) else m }
        .onFocusChanged { focused = it.isFocused }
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
            transformOrigin = TransformOrigin(if (isSecondaryVoice) 1f else 0f, 0.5f)
        }

    val sweptModel = remember(line) { DesktopSweptLineModel.from(line) }
    val breakStartMs = sweptModel.lineEndMs
    val breakEndMs = if (
        synced && nextLineStartMs != null && nextLineStartMs - breakStartMs >= INSTRUMENTAL_GAP_MIN_MS
    ) {
        nextLineStartMs
    } else {
        null
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isSecondaryVoice) Alignment.End else Alignment.Start,
    ) {
        Column(
            modifier = rowModifier,
            horizontalAlignment = if (isSecondaryVoice) Alignment.End else Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(if (largeTypography) 5.dp else 3.dp),
        ) {
            if (isActive && wordSynced && sweptModel.words.isNotEmpty()) {
                DesktopSweptLyricText(
                    model = sweptModel,
                    positionMsProvider = positionMsProvider,
                    style = mainStyle,
                    sungColor = Color.White,
                    unsungColor = UnsungLyricWordColor,
                    glowColor = Color.White,
                    enableGlow = !liteGpuMode,
                    enableWordRise = !liteGpuMode,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Text(
                    text = sweptModel.displayText,
                    style = mainStyle,
                    color = Color.White.copy(alpha = animatedMainAlpha),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = WordRisePeak),
                )
            }

            val backing = line.background
            if (!backing.isNullOrBlank()) {
                Text(
                    text = backing,
                    color = Color.White.copy(alpha = animatedSubAlpha * 0.92f),
                    fontSize = if (largeTypography) 15.sp else 12.sp,
                    lineHeight = if (largeTypography) 21.sp else 17.sp,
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
                    color = Color.White.copy(alpha = animatedSubAlpha),
                    fontSize = if (largeTypography) 15.sp else 12.sp,
                    lineHeight = if (largeTypography) 21.sp else 17.sp,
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
                    color = Color.White.copy(alpha = animatedSubAlpha),
                    fontSize = if (largeTypography) 16.sp else 12.5.sp,
                    lineHeight = if (largeTypography) 23.sp else 18.sp,
                    fontWeight = FontWeight.Normal,
                    textAlign = textAlign,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        if (breakEndMs != null) {
            DesktopInstrumentalGapIndicator(
                startMs = breakStartMs,
                endMs = breakEndMs,
                active = isActive,
                positionMsProvider = positionMsProvider,
                largeTypography = largeTypography,
                liteGpuMode = liteGpuMode,
                alignEnd = isSecondaryVoice,
                modifier = Modifier.padding(horizontal = if (largeTypography) 12.dp else 10.dp),
            )
        }
    }
}

@Composable
internal fun DesktopInstrumentalGapIndicator(
    startMs: Long,
    endMs: Long,
    active: Boolean,
    positionMsProvider: () -> Long,
    largeTypography: Boolean,
    liteGpuMode: Boolean,
    alignEnd: Boolean,
    modifier: Modifier = Modifier,
) {
    val visible by remember(startMs, endMs, active, positionMsProvider) {
        derivedStateOf {
            if (!active) {
                false
            } else {
                val pos = positionMsProvider()
                pos >= startMs && pos < endMs
            }
        }
    }
    val enterSpec = if (liteGpuMode) {
        EnterTransition.None
    } else {
        fadeIn(tween(220, easing = ReveraEaseOut)) + expandVertically(tween(220, easing = ReveraEaseOut))
    }
    val exitSpec = if (liteGpuMode) {
        ExitTransition.None
    } else {
        fadeOut(tween(140, easing = ReveraStandardEasing)) + shrinkVertically(tween(150, easing = ReveraStandardEasing))
    }

    AnimatedVisibility(
        visible = visible,
        enter = enterSpec,
        exit = exitSpec,
        modifier = modifier.fillMaxWidth(),
    ) {
        val dotRadiusDp = if (largeTypography) 4.dp else 3.dp
        val dotGapDp = if (largeTypography) 10.dp else 7.dp
        val canvasWidth = dotRadiusDp * 6 + dotGapDp * 2 + 4.dp
        val canvasHeight = if (largeTypography) 26.dp else 18.dp
        val durationMs = (endMs - startMs).coerceAtLeast(1L).toFloat()

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = if (largeTypography) 4.dp else 2.dp),
            contentAlignment = if (alignEnd) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Canvas(
                modifier = Modifier
                    .width(canvasWidth)
                    .height(canvasHeight),
            ) {
                val pos = positionMsProvider()
                val elapsed = (pos - startMs).coerceAtLeast(0L).toFloat()
                val remaining = (endMs - pos).coerceAtLeast(0L).toFloat()
                val progress = (elapsed / durationMs).coerceIn(0f, 1f)
                val edgeAlpha = if (liteGpuMode) {
                    1f
                } else {
                    minOf((elapsed / 380f).coerceIn(0f, 1f), (remaining / 300f).coerceIn(0f, 1f))
                }
                val baseRadius = dotRadiusDp.toPx()
                val gapPx = dotGapDp.toPx()
                val centerY = size.height / 2f

                for (i in 0 until 3) {
                    val dotFill = ((progress * 3f) - i).coerceIn(0f, 1f)
                    val dotAlpha = (0.22f + dotFill * 0.68f) * edgeAlpha
                    val radiusScale = if (liteGpuMode) 1f else 0.86f + dotFill * 0.14f
                    val centerX = baseRadius + 2f + i * (baseRadius * 2f + gapPx)
                    drawCircle(
                        color = Color.White.copy(alpha = dotAlpha.coerceIn(0f, 1f)),
                        radius = baseRadius * radiusScale,
                        center = Offset(centerX, centerY),
                    )
                }
            }
        }
    }
}
