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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.ui.LocalReveraPalette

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
