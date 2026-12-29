package com.music.spotui.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.myspoti.engine.R
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.immersive.lyrics.QueueDragMath
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private val QueueHeaderHeight = 48.dp

/** Strip at each end of the list where a held row starts scrolling it. */
private val QueueEdgeZone = 48.dp

/** Scroll speed at the very edge, a second: about six rows. See [QueueDragMath.edgeSpeed] for the curve. */
private val QueueEdgeSpeed = 360.dp

private sealed class QEntry {
    data class Header(val queuedSection: Boolean) : QEntry()
    data class Row(val item: SongPlayer.QueueItem, val queued: Boolean) : QEntry()
}

private fun dropLineY(
    from: Int,
    fromQueued: Boolean,
    centerY: Float,
    queuedCount: Int,
    nextCount: Int,
    nextHeaderIndex: Int,
    headerPx: Float,
    rowPx: Float,
    tops: FloatArray,
): Float? {
    val last = tops.lastIndex
    val nextHeaderMid = if (nextHeaderIndex >= 0) tops[nextHeaderIndex.coerceIn(0, last)] + headerPx / 2 else Float.MAX_VALUE
    val toQueue = centerY < nextHeaderMid
    val firstRow = if (toQueue) 1 else nextHeaderIndex + 1
    val count = if (toQueue) queuedCount else nextCount
    if (count == 0) return if (toQueue && !fromQueued) 0f else null
    val startY = if (toQueue) headerPx else tops[nextHeaderIndex.coerceIn(0, last)] + headerPx
    val slot = ((centerY - startY) / rowPx).toInt()
    val gap = queueDropGap(firstRow, count, from, slot) ?: return null
    return tops[gap.coerceIn(0, last)]
}

/** Entry index under a y position in list coordinates, binary-searched in prefix sums [tops]. */
private fun entryAtTop(entryCount: Int, tops: FloatArray, y: Float): Int {
    if (entryCount <= 0) return -1
    var low = 0
    var high = entryCount - 1
    while (low < high) {
        val mid = (low + high + 1) / 2
        if (tops[mid] <= y) low = mid else high = mid - 1
    }
    return low
}

/**
 * The upcoming tracks as ONE draggable list: queued tracks then "Next from ...".
 * Dragging a track above the "Next from" header moves it into the queue (official behaviour).
 * Drag handle on every row; swipe left removes.
 */
@Composable
internal fun PlayerQueueList(
    q: SongPlayer.EngineQueue,
    contextName: String,
    editing: Boolean,
    listState: LazyListState,
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val rowPx = with(density) { QueueRowHeight.toPx() }
    val headerPx = with(density) { QueueHeaderHeight.toPx() }
    val edgePx = with(density) { QueueEdgeZone.toPx() }
    val edgeSpeedPx = with(density) { QueueEdgeSpeed.toPx() }

    var queued by remember(q.queued) { mutableStateOf(q.queued) }
    var nextUp by remember(q.nextUp) { mutableStateOf(q.nextUp) }
    var dragging by remember { mutableStateOf<SongPlayer.QueueItem?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var lastSlot by remember { mutableIntStateOf(-1) }
    var autoScrollJob by remember { mutableStateOf<Job?>(null) }

    // Kept while the drag moves: dragOffset recomposes this on every pointer move.
    val entries = remember(queued, nextUp) {
        buildList {
            if (queued.isNotEmpty()) add(QEntry.Header(true))
            queued.forEach { add(QEntry.Row(it, true)) }
            if (nextUp.isNotEmpty()) add(QEntry.Header(false))
            nextUp.forEach { add(QEntry.Row(it, false)) }
        }
    }
    // Prefix sums: the drag indicator asks for a row's top on every draw frame, and taking and
    // summing the rows before it each time allocated and walked the list.
    val tops = remember(entries, rowPx, headerPx) {
        FloatArray(entries.size + 1).also { arr ->
            var acc = 0f
            entries.forEachIndexed { index, e ->
                arr[index] = acc
                acc += if (e is QEntry.Header) headerPx else rowPx
            }
            arr[entries.size] = acc
        }
    }
    fun topOf(index: Int) = tops[index.coerceIn(0, entries.size)]

    /**
     * Top of the queue block in viewport coordinates (negative once scrolled past the
     * top). Computing it from the scroll state instead of measuring the composable
     * guarantees it matches the scroll the drag itself is doing.
     */
    fun queueBlockTop(): Float {
        val total = listState.layoutInfo.totalItemsCount
        return queueTopInViewport(
            totalItems = total,
            firstVisibleIndex = listState.firstVisibleItemIndex,
            firstVisibleScrollOffset = listState.firstVisibleItemScrollOffset,
            queueContentTop = if (total > 1) rowPx else 0f,
        )
    }

    /** Pixels a second to scroll for the held row's top at [rowTop]: negative near the top edge, positive near the bottom. */
    fun edgeScrollSpeed(rowTop: Float): Float {
        val info = listState.layoutInfo
        return QueueDragMath.edgeSpeed(
            rowTop,
            rowTop + rowPx,
            info.viewportStartOffset.toFloat(),
            info.viewportEndOffset.toFloat(),
            edgePx,
            edgeSpeedPx,
        )
    }

    /** Recomputes the hovered entry after the list moved; ticks only when it changes. */
    fun syncHoveredSlot(itemIndex: Int) {
        val slot = entryAtTop(entries.size, tops, topOf(itemIndex) + dragOffset + rowPx / 2)
        if (slot != lastSlot) {
            lastSlot = slot
            haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
        }
    }

    /** Scrolls the list, paced by the clock rather than by frames, while the dragged row stays in an edge zone. */
    fun startAutoScroll(itemIndex: Int) {
        autoScrollJob?.cancel()
        autoScrollJob = scope.launch {
            var previous = withFrameNanos { it }
            while (isActive) {
                val now = withFrameNanos { it }
                // A dropped frame paid back in full lands as a lurch, so it is not.
                val seconds = ((now - previous) / 1_000_000_000f).coerceAtMost(1f / 30f)
                previous = now
                val rowTop = queueBlockTop() + topOf(itemIndex) + dragOffset
                val step = edgeScrollSpeed(rowTop) * seconds
                if (step != 0f) {
                    val moved = listState.scrollBy(step)
                    if (moved != 0f) {
                        // The rows live in list CONTENT space: the content slid under a
                        // still finger, so the drag has to slide by the same amount or
                        // the row escapes the finger and the hovered slot stops matching.
                        dragOffset += moved
                        syncHoveredSlot(itemIndex)
                    }
                }
            }
        }
    }

    fun stopAutoScroll() {
        autoScrollJob?.cancel()
        autoScrollJob = null
    }

    fun drop(item: SongPlayer.QueueItem, fromQueued: Boolean, centerY: Float) {
        val nextHeaderIndex = entries.indexOfFirst { it is QEntry.Header && !it.queuedSection }
        val nextHeaderMid = if (nextHeaderIndex >= 0) topOf(nextHeaderIndex) + headerPx / 2 else Float.MAX_VALUE
        // Either way across the line: a song moved up into the queue can be taken back down.
        val toQueue = centerY < nextHeaderMid
        // A queued Spotify song cannot go back into "next from" (Spotify has no such move).
        if (!toQueue && fromQueued && item.provider != SongPlayer.LOCAL) return
        if (toQueue) {
            val others = queued - item
            if (others.isEmpty()) {
                if (!fromQueued) {
                    // Empty queue: becomes the first queued track.
                    nextUp = nextUp - item
                    queued = listOf(item)
                    SongPlayer.showQueueOrder(queued, nextUp)
                    SongPlayer.moveToQueueFront(item)
                }
                return
            }
            // Position among the queued rows (rows start after the queue header).
            val slot = ((centerY - headerPx) / rowPx).toInt().coerceIn(0, others.size)
            val newQueued = others.toMutableList().apply { add(slot, item) }
            if (newQueued == queued) return
            if (!fromQueued) nextUp = nextUp - item
            queued = newQueued
            SongPlayer.showQueueOrder(queued, nextUp)
            val (target, after) = if (slot < others.size) others[slot] to false else others[slot - 1] to true
            if (fromQueued) SongPlayer.reorder(item, target, after) else SongPlayer.moveIntoQueue(item, target, after)
        } else {
            val others = nextUp - item
            if (others.isEmpty()) return
            val startY = topOf(nextHeaderIndex) + headerPx
            val slot = ((centerY - startY) / rowPx).toInt().coerceIn(0, others.size)
            val newNext = others.toMutableList().apply { add(slot, item) }
            if (newNext == nextUp) return
            if (fromQueued) queued = queued - item
            nextUp = newNext
            SongPlayer.showQueueOrder(queued, nextUp)
            if (slot < others.size) SongPlayer.reorder(item, others[slot], after = false)
            else SongPlayer.reorder(item, others[slot - 1], after = true)
        }
    }

    // Where the dragged song would land if let go: a thin accent bar between two rows, worked
    // out exactly as [drop] places it.
    val nextHeader = remember(entries) { entries.indexOfFirst { it is QEntry.Header && !it.queuedSection } }
    val rowIndices = remember(entries) {
        buildMap {
            entries.forEachIndexed { index, entry ->
                if (entry is QEntry.Row && !containsKey(entry.item)) put(entry.item, index)
            }
        }
    }
    val accent = AppAccent
    val dropBarColor = remember(accent) { lerp(accent, Color.Black, 0.35f).copy(alpha = 0.8f) }
    val dropBar = Modifier.drawWithContent {
        drawContent()
        val item = dragging ?: return@drawWithContent
        val from = rowIndices[item] ?: return@drawWithContent
        if (from < 0) return@drawWithContent
        val y = dropLineY(
            from,
            (entries[from] as QEntry.Row).queued,
            topOf(from) + dragOffset + rowPx / 2,
            queued.size,
            nextUp.size,
            nextHeader,
            headerPx,
            rowPx,
            tops,
        ) ?: return@drawWithContent
        val inset = 20.dp.toPx()
        val h = 1.5.dp.toPx()
        drawRoundRect(
            dropBarColor,
            topLeft = Offset(inset, y - h / 2),
            size = Size(size.width - inset * 2, h),
            cornerRadius = CornerRadius(h / 2),
        )
    }
    val rowKeys = remember(entries) {
        val counts = mutableMapOf<String, Int>()
        entries.map { e ->
            val base = when (e) {
                is QEntry.Header -> "header:${e.queuedSection}"
                is QEntry.Row -> "row:${e.queued}:${e.item.uri}:${e.item.uid}"
            }
            val occurrence = counts.getOrDefault(base, 0)
            counts[base] = occurrence + 1
            "$base:$occurrence"
        }
    }
    Column(dropBar) {
        entries.forEachIndexed { index, e ->
            // UID identifies duplicate occurrences of the same song. Unknown UIDs use a local slot.
            key(rowKeys[index]) {
                when (e) {
                    is QEntry.Header -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().height(QueueHeaderHeight),
                    ) {
                        Box(Modifier.weight(1f)) {
                            QueueSheetHeader(
                                if (e.queuedSection) stringResource(R.string.next_in_queue)
                                else if (contextName.isNotBlank()) stringResource(R.string.next_from, contextName)
                                else stringResource(R.string.next_up),
                            )
                        }
                        if (e.queuedSection) {
                            Text(
                                stringResource(R.string.clear_queue),
                                color = AppText,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .padding(end = 20.dp)
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                                        queued = emptyList()
                                        SongPlayer.clearQueue()
                                    },
                            )
                        }
                    }
                    is QEntry.Row -> {
                        val item = e.item
                        val isDragged = dragging == item
                        // The gesture below outlives this composition (keyed by the song only): it calls the
                        // latest of these, so it works on the rows as they are now, not as at its first frame.
                        val onDragStartNow by rememberUpdatedState {
                            dragging = item
                            dragOffset = 0f
                            lastSlot = index
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            startAutoScroll(index)
                        }
                        val onDragEndNow by rememberUpdatedState {
                            stopAutoScroll()
                            val center = topOf(index) + dragOffset + rowPx / 2
                            drop(item, e.queued, center)
                            haptic.performHapticFeedback(HapticFeedbackType.GestureEnd)
                            dragging = null
                            dragOffset = 0f
                        }
                        val onDragNow by rememberUpdatedState { dy: Float ->
                            dragOffset += dy
                            syncHoveredSlot(index)
                        }
                        Box(
                            modifier = Modifier
                                .graphicsLayer { translationY = if (isDragged) dragOffset else 0f }
                                .zIndex(if (isDragged) 1f else 0f)
                                .background(if (isDragged) tone(0xFF3A3A3A) else QueueRowGround),
                        ) {
                            SwipeLeftToRemove(
                                enabled = !editing && dragging == null,
                                onRemove = {
                                    if (e.queued) queued = queued - item else nextUp = nextUp - item
                                    SongPlayer.removeFromQueue(item)
                                },
                            ) {
                                QueueSheetRow(
                                    song = item.song,
                                    current = false,
                                    leading = {
                                        if (editing) {
                                            Icon(
                                                Icons.Default.RemoveCircleOutline,
                                                contentDescription = stringResource(R.string.aligned_curation_first_save_default_row_remove_action_description),
                                                tint = AppText.copy(alpha = 0.8f),
                                                modifier = Modifier
                                                    .padding(end = 12.dp)
                                                    .size(24.dp)
                                                    .clickable {
                                                        if (e.queued) queued = queued - item else nextUp = nextUp - item
                                                        SongPlayer.removeFromQueue(item)
                                                    },
                                            )
                                        }
                                    },
                                    trailing = {
                                        Icon(
                                            Icons.Default.DragHandle,
                                            contentDescription = stringResource(R.string.edit_playlist_items_move_chip),
                                            tint = AppText.copy(alpha = 0.8f),
                                            modifier = Modifier
                                                .size(28.dp)
                                                .pointerInput(item.uid + item.uri) {
                                                    detectDragGestures(
                                                        onDragStart = { onDragStartNow() },
                                                        onDragEnd = { onDragEndNow() },
                                                        onDragCancel = {
                                                            stopAutoScroll()
                                                            dragging = null
                                                            dragOffset = 0f
                                                        },
                                                    ) { change, amount ->
                                                        change.consume()
                                                        onDragNow(amount.y)
                                                    }
                                                },
                                        )
                                    },
                                    onClick = { if (!editing) SongPlayer.skipTo(item) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
