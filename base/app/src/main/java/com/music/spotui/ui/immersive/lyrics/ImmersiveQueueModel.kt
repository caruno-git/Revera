/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerQueue.kt at edc1e6f.
 * Modified for Myspoti / Revera.
 */
package com.music.spotui.ui.immersive.lyrics

import com.music.spotui.di.SongPlayer

/** One queue row: [index] in the flat list (queued rows, then the context's), [key] stable across moves. */
internal data class QRow(val key: String, val item: SongPlayer.QueueItem, val queued: Boolean, val index: Int)

internal const val SLOW_REPORT_MS = 3_000L

/** How far into a row (of its height, from either edge) the finger goes before the held row takes its place. */
internal const val SETTLE_INSET = 0.12f

/** The longest frame the edge scroll counts, in seconds. */
internal const val MAX_FRAME_S = 1f / 30f

internal const val HEADING_NEXT = "heading-next"
private const val AUTOPLAY = "autoplay"

/**
 * Auto-scroll at the list's edges, held back until the finger goes toward one: from where the drag
 * started, at least [slop] down in the lower half of the list (it then scrolls down) or up in the
 * upper half. [y] is the finger in the list, [height] the list's.
 */
internal class EdgeScrollGate {
    var y = 0f
    var height = 0f
    var slop = 0f
    private var startY = 0f

    fun begin() {
        startY = y
    }

    fun allows(): Boolean {
        val moved = y - startY
        return if (y > height / 2) moved > slop else moved < -slop
    }
}

/** Autoplay's songs (Spotify adds them after the context's) and the context's: blocks no Spotify song leaves. */
internal fun blockOf(rows: Map<String, QRow>): (String) -> Int = { k ->
    if (rows[k]?.item?.provider == AUTOPLAY) 1 else 0
}

/** Where autoplay's songs start in [order]'s "next from" part, or -1. */
internal fun autoplayStart(order: List<String>, rows: Map<String, QRow>): Int {
    val h = order.indexOf(HEADING_NEXT)
    if (h < 0) return -1
    return (h + 1 until order.size).firstOrNull { rows[order[it]]?.item?.provider == AUTOPLAY } ?: -1
}

/** The panel's flat order of keys: the queued rows, the context's heading (when it has rows), its rows. */
internal fun flatOrder(rows: List<QRow>): List<String> {
    val next = rows.filter { !it.queued }.map { it.key }
    return rows.filter { it.queued }.map { it.key } + (if (next.isEmpty()) emptyList() else listOf(HEADING_NEXT)) + next
}

/**
 * The rows to draw: the order just dropped while the engine has not reported it (its reports in
 * between show the queue as it was, or a song out of one part and not yet in the other), else the
 * queue as reported. Keyed by song and occurrence, not by the row id Spotify gives: that changes
 * with a move, and a changed key makes the row vanish and reappear.
 */
internal fun shownRows(
    queue: SongPlayer.EngineQueue,
    pending: QueueDragMath.Pending<QRow>?,
    removed: List<String>,
): List<QRow> {
    // The same keys whichever list is drawn, so swapping the pending order for the engine's moves nothing.
    val all = if (pending != null) {
        (pending.queued + pending.next).map { it.item to it.queued }
    } else {
        queue.queued.map { it to true } + queue.nextUp.map { it to false }
    }
    val seen = HashMap<String, Int>()
    return all.map { (item, queued) ->
        val count = (seen[item.uri] ?: 0) + 1
        seen[item.uri] = count
        Triple(if (count == 1) item.uri else "${item.uri}~$count", item, queued)
    }.filter { it.first !in removed }.mapIndexed { i, (k, item, queued) -> QRow(k, item, queued, i) }
}
