/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerLyrics.kt at edc1e6f.
 * Modified for Myspoti / Revera.
 */
package com.music.spotui.ui.immersive.lyrics

import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.ui.look.SweptLine
import com.music.spotui.ui.look.isRtlText
import com.music.spotui.ui.look.toSwept

internal class BlurEffectCache {
    private var lastRadius = Float.NaN
    private var lastEffect: BlurEffect? = null

    fun get(radius: Float): BlurEffect? {
        if (!radius.isFinite() || radius <= 0f) {
            lastRadius = 0f
            lastEffect = null
            return null
        }
        if (lastRadius == radius) return lastEffect
        return BlurEffect(radius, radius, TileMode.Decal).also {
            lastRadius = radius
            lastEffect = it
        }
    }
}

/**
 * One row of the panel: a line of the song, or the break counted out between two of them.
 * [swept] carries the word timings where the source has them.
 */
internal class PanelLine(
    val timeMs: Long,
    val text: String,
    val isGap: Boolean,
    /** Where a break ends; unused for a sung line. */
    val untilMs: Long,
    val swept: SweptLine,
    /** The line's place in the source's lines (the translation's), or -1 for a break of the panel's own. */
    val sourceIndex: Int = -1,
    /** Who sings it (1, 2...; 0 together), null when the source does not say. */
    val voice: Int? = null,
    /** The backing vocals sung over the line, and their word timings where the source has them. */
    val background: String? = null,
    val backgroundSwept: SweptLine? = null,
    val romanization: String? = null,
) {
    val isWordSynced: Boolean get() = !isGap && swept.isWordSynced

    /** When the line stops being sung, as far as the source says. */
    val endMs: Long get() = if (isGap) untilMs else swept.endMs
}

private fun isGapText(text: String): Boolean = text.isBlank() || text.trim() == "♪"

/** Breaks shorter than this before the first line are not worth counting out. */
private const val INTRO_GAP_MIN_MS = 3_000L

/** How long a break at the very end is counted over. */
private const val TRAILING_GAP_MS = 5_000L

/** How long the panel takes to settle on a new line, and how far ahead it starts. */
internal const val SCROLL_LEAD_MIN_MS = 350L
internal const val SCROLL_LEAD_MAX_MS = 500L

/**
 * How the rows fan out as the panel moves between lines: each row after the one being
 * scrolled to sets off slightly later than the row before it, up to a few rows back.
 */
internal const val STAGGER_STEPS = 3
internal const val STAGGER_FRACTION = 0.06f

/** One handover: how far the panel is going, and how long it is taking. */
internal class ScrollRun(val id: Int, val delta: Float, val durationMs: Int) {
    /** The last row to arrive does so this long after the panel sets off. */
    val spanMs: Float get() = durationMs * (1f + STAGGER_FRACTION * STAGGER_STEPS)
}

internal fun panelLines(lyrics: Lyrics, synced: Boolean): List<PanelLine> {
    val source = lyrics.lines
    val out = ArrayList<PanelLine>(source.size + 1)
    if (synced) {
        // An intro: the panel counts it out rather than sitting on nothing.
        val firstSung = source.firstOrNull { !isGapText(it.text) }
        if (firstSung != null && firstSung.timeMs >= INTRO_GAP_MIN_MS && source.first().timeMs > 0L) {
            out += PanelLine(0L, "", true, firstSung.timeMs, SweptLine(0L, ""))
        }
    }
    source.forEachIndexed { index, line ->
        val next = source.getOrNull(index + 1)?.timeMs
        if (synced && isGapText(line.text)) {
            out += PanelLine(line.timeMs, "", true, next ?: (line.timeMs + TRAILING_GAP_MS), SweptLine(line.timeMs, ""), index)
        } else {
            val background = line.background?.trim()?.takeIf { it.isNotEmpty() }
            val romanization = line.romanization?.trim()?.takeIf { it.isNotEmpty() && !it.equals(line.text.trim(), ignoreCase = true) }
            out += PanelLine(
                line.timeMs,
                line.text,
                false,
                0L,
                line.toSwept(next),
                index,
                voice = line.voice,
                background = background,
                backgroundSwept = if (synced && background != null) backgroundSwept(line, next) else null,
                romanization = romanization,
            )
        }
    }
    return out
}

/** The backing vocals of [line] as the sweep draws them, brackets off the words; null when they are not timed. */
private fun backgroundSwept(line: LyricLine, nextLineMs: Long?): SweptLine? {
    val words = line.backgroundWords.orEmpty()
        .map { it.copy(text = it.text.replace("(", "").replace(")", "")) }
        .filter { it.text.isNotBlank() }
    if (words.isEmpty()) return null
    val text = words.joinToString("") { it.text }.trim()
    return LyricLine(words.first().startMs, text, words).toSwept(nextLineMs).takeIf { it.isWordSynced }
}

/**
 * Which end of the row a line sits at in a duet: true the end (the second singer), false the
 * start (the first), null for lines sung together, and for every line when the song is no duet,
 * which then go by their text's direction.
 */
internal fun endLane(row: PanelLine, duet: Boolean): Boolean? =
    if (duet && (row.voice == 1 || row.voice == 2)) row.voice == 2 else null

/**
 * How long before a line lands the panel starts moving to it — and how long the move then
 * takes, which is the same number: the silence between the last word of the line being sung
 * and the first of the next, bounded either side.
 */
internal fun scrollLead(rows: List<PanelLine>, positionMs: Long): Long {
    val current = rows.indexOfLast { it.timeMs <= positionMs }
    if (current < 0) return SCROLL_LEAD_MIN_MS
    val next = rows.getOrNull(current + 1) ?: return SCROLL_LEAD_MIN_MS
    val gap = next.timeMs - rows[current].endMs
    return gap.coerceIn(SCROLL_LEAD_MIN_MS, SCROLL_LEAD_MAX_MS)
}

/** The row being sung at [positionMs], or -1 before the first one. */
internal fun activeRow(rows: List<PanelLine>, positionMs: Long): Int =
    rows.indexOfLast { it.timeMs <= positionMs }

/**
 * The style with an absolute alignment taken from the line's own text direction, or from its
 * duet [endLane] (true the right edge, false the left) when the song has two singers.
 */
internal fun voiceStyle(base: TextStyle, text: String, endLane: Boolean? = null): TextStyle {
    val rtl = isRtlText(text)
    return base.copy(
        textAlign = if (endLane ?: rtl) TextAlign.Right else TextAlign.Left,
        textDirection = if (rtl) TextDirection.Rtl else TextDirection.Ltr,
    )
}

/** [base] set at the end of the row for the second singer of a duet, at its start otherwise. */
internal fun secondaryStyle(base: TextStyle, lane: Boolean?): TextStyle =
    if (lane == true) base.copy(textAlign = TextAlign.Right) else base
