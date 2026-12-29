package com.music.spotui.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.ui.components.rememberLyricsAppearance
import com.music.spotui.ui.components.secondaryClick
import com.music.spotui.ui.look.lastPress
import com.music.spotui.ui.look.tapTime
import com.music.spotui.ui.look.toSwept

/**
 * One lyric line. Word-synced lines fill word by word; others switch colour as a
 * whole when they become current.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LyricLineText(
    line: LyricLine,
    state: Int, // -1 sung, 0 current, 1 upcoming, 2 unsynced
    palette: LyricsPalette,
    fontSize: TextUnit,
    position: () -> Long,
    translation: String?,
    /** Gets the time to play from: the start of the word tapped on a word-synced line. */
    onTap: ((Long) -> Unit)?,
    modifier: Modifier = Modifier,
    /** The line in Latin letters, shown under it (and under its backing vocals); null when it is off or there is none. */
    romanization: String? = null,
    /** The song has two singers: the second one's lines sit at the end of the row. */
    duet: Boolean = false,
    annotated: Boolean = false,
    onHold: (() -> Unit)? = null,
    /** Picked to be shared: the line sits on a soft pill. */
    selected: Boolean = false,
) {
    val appearance = rememberLyricsAppearance()
    val shownPalette = palette.copy(text = appearance.color(palette.text), highlight = appearance.color(palette.highlight))
    val target = when (state) {
        1 -> shownPalette.text
        else -> shownPalette.highlight
    }
    val color by animateColorAsState(target, tween(220), label = "lyricColor")
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val pressAt = remember { arrayOf(Offset.Zero) }
    val swept = remember(line) { line.toSwept() }
    val picked = animateFloatAsState(if (selected) 1f else 0f, tween(180), label = "lyricPicked")
    val align = if (duet && line.voice == 2) TextAlign.End else TextAlign.Start
    val lineModifier = modifier
        .fillMaxWidth()
        .drawBehind {
            val p = picked.value
            if (p > 0f) drawRoundRect(
                palette.highlight.copy(alpha = 0.2f * p),
                Offset(-10.dp.toPx(), -5.dp.toPx()),
                Size(size.width + 20.dp.toPx(), size.height + 10.dp.toPx()),
                CornerRadius(12.dp.toPx()),
            )
        }
        .then(
            if (onTap != null || onHold != null) Modifier.secondaryClick(onHold)
                .lastPress { at, _ -> pressAt[0] = at }
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onLongClick = onHold,
                    onClick = { onTap?.invoke(layout?.let { tapTime(swept, it, pressAt[0]) } ?: line.timeMs) },
                ) else Modifier,
        )
    val underline = if (!annotated) Modifier else Modifier.drawWithCache {
        val dot = 2.dp.toPx()
        val effect = PathEffect.dashPathEffect(floatArrayOf(0.01f, dot * 2.5f))
        val yOffset = 5.dp.toPx()
        onDrawBehind {
            val t = layout ?: return@onDrawBehind
            val underlineColor = color.copy(alpha = color.alpha * 0.55f)
            for (r in 0 until t.lineCount) {
                val y = t.getLineBaseline(r) + yOffset
                drawLine(
                    underlineColor,
                    Offset(t.getLineLeft(r), y),
                    Offset(t.getLineRight(r), y),
                    strokeWidth = dot,
                    cap = StrokeCap.Round,
                    pathEffect = effect,
                )
            }
        }
    }
    Column(lineModifier) {
        val words = line.words
        if (state == 0 && words != null && swept.isWordSynced) {
            val shown = remember(line) { words.joinToString("") { it.text }.trimEnd() }
            val starts = remember(line) { var c = 0; words.map { w -> c.also { c += w.text.length } } }
            var fill by remember { mutableStateOf<TextLayoutResult?>(null) }
            val karaokeClipPath = remember { Path() }
            Box {
                Text(
                    text = shown,
                    color = shownPalette.text,
                    fontSize = fontSize,
                    lineHeight = fontSize * 1.25f,
                    fontWeight = FontWeight.Bold,
                    textAlign = align,
                    onTextLayout = { layout = it },
                    modifier = Modifier.fillMaxWidth().then(underline),
                )
                Text(
                    text = shown,
                    color = shownPalette.highlight,
                    fontSize = fontSize,
                    lineHeight = fontSize * 1.25f,
                    fontWeight = FontWeight.Bold,
                    textAlign = align,
                    onTextLayout = { fill = it },
                    modifier = Modifier.fillMaxWidth().drawWithContent {
                        val l = fill ?: return@drawWithContent
                        val off = sungChars(words, starts, position() + LINE_LEAD_MS).coerceAtMost(shown.length.toFloat())
                        if (off <= 0f) return@drawWithContent
                        if (off >= shown.length) { drawContent(); return@drawWithContent }
                        val whole = off.toInt()
                        val row = l.getLineForOffset(whole)
                        val x0 = l.getHorizontalPosition(whole, true)
                        val x1 = if (l.getLineForOffset(whole + 1) == row) l.getHorizontalPosition(whole + 1, true) else l.getLineRight(row)
                        val x = x0 + (x1 - x0) * (off - whole)
                        karaokeClipPath.rewind()
                        for (r in 0 until row) karaokeClipPath.addRect(Rect(0f, l.getLineTop(r), size.width, l.getLineBottom(r)))
                        karaokeClipPath.addRect(Rect(0f, l.getLineTop(row), x, l.getLineBottom(row)))
                        clipPath(karaokeClipPath) { this@drawWithContent.drawContent() }
                    },
                )
            }
        } else {
            Text(
                text = line.text,
                color = color,
                fontSize = fontSize,
                lineHeight = fontSize * 1.25f,
                fontWeight = FontWeight.Bold,
                textAlign = align,
                onTextLayout = { layout = it },
                modifier = Modifier.fillMaxWidth().then(underline),
            )
        }
        AnimatedVisibility(
            visible = !line.background.isNullOrBlank(),
            enter = expandVertically(tween(260)) + fadeIn(tween(260)),
            exit = shrinkVertically(tween(260)) + fadeOut(tween(260)),
        ) {
            Text(
                text = line.background.orEmpty(),
                color = color.copy(alpha = color.alpha * 0.6f),
                fontSize = (fontSize.value * 0.7f).sp,
                fontWeight = FontWeight.Medium,
                textAlign = align,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            )
        }
        AnimatedVisibility(
            visible = !romanization.isNullOrBlank(),
            enter = expandVertically(tween(260)) + fadeIn(tween(260)),
            exit = shrinkVertically(tween(260)) + fadeOut(tween(260)),
        ) {
            Text(
                text = romanization.orEmpty(),
                color = color.copy(alpha = color.alpha * 0.7f),
                fontSize = 15.sp * appearance.scale,
                fontWeight = FontWeight.Normal,
                fontStyle = FontStyle.Italic,
                textAlign = align,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            )
        }
        AnimatedVisibility(
            visible = !translation.isNullOrBlank(),
            enter = expandVertically(tween(260)) + fadeIn(tween(260)),
            exit = shrinkVertically(tween(260)) + fadeOut(tween(260)),
        ) {
            Text(
                text = translation.orEmpty(),
                color = color.copy(alpha = color.alpha * 0.7f),
                fontSize = 15.sp * appearance.scale,
                fontWeight = FontWeight.Normal,
                textAlign = align,
                modifier = Modifier.fillMaxWidth().padding(top = if (romanization.isNullOrBlank()) 2.dp else 8.dp),
            )
        }
    }
}
