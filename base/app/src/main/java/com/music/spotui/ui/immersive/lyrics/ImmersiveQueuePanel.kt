/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerQueue.kt at edc1e6f.
 * Modified for Myspoti, 2026-10.
 *
 * Changes: the sections (now playing, next in queue, next from the context), placement-only
 * item motion and the fading edges, over Myspoti's SongPlayer.engineQueue. A row is removed
 * by swiping it away, and shuffle and repeat sit in the header as in the queue sheet.
 * A handle on each upcoming row drags it within its section or between them (sh.calvin.reorderable,
 * then SongPlayer.reorder / moveIntoQueue); history and
 * the autoplay heading are left out for now.
 */
package com.music.spotui.ui.immersive.lyrics

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.myspoti.engine.R
import app.myspoti.host.android.AppLog
import com.music.spotui.di.Graph
import com.music.spotui.di.Haptics
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmRuntime
import com.music.spotui.ui.components.QueueDiscovery
import com.music.spotui.ui.components.QueueMood
import com.music.spotui.ui.components.QueueMoodChipStrip
import com.music.spotui.ui.components.RecProviderChipRow
import com.music.spotui.ui.components.RecProviderPrefs
import com.music.spotui.ui.components.SaveQueueDialog
import com.music.spotui.ui.components.YtmQueueFilters
import com.music.spotui.ui.components.YtmRadioQueueStatus
import com.music.spotui.ui.components.queueSaveKey
import com.music.spotui.ui.components.saveQueuePlaylist
import com.music.spotui.ui.immersive.Immersive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/**
 * The queue of the player, inside the player: what is playing, then "Next in queue" and
 * "Next from <context>". Tap a row to play it, swipe it away to remove it; shuffle and repeat
 * are in the header.
 *
 * The list brings its own side gutter; [contentPadding] is the extra room it keeps clear of
 * whatever the player draws over it.
 */
@Composable
fun ImmersiveQueuePanel(modifier: Modifier = Modifier, contentPadding: PaddingValues = PaddingValues()) {
    val queue by SongPlayer.engineQueue
    val song = Graph.currentSongState
    val shuffle = song.shuffle.value
    val repeatMode = SongPlayer.repeatMode.value
    val contextName = SongPlayer.nowPlaying.value.contextName

    // Rows swiped away, hidden at once: the queue takes a moment to report the removal.
    val removed = remember { mutableStateListOf<String>() }
    LaunchedEffect(queue) { removed.clear() }
    // Rows just dragged, shown in their new order until the queue reports that order (or times out).
    var pending by remember { mutableStateOf<QueueDragMath.Pending<QRow>?>(null) }
    var settling by remember { mutableStateOf(false) }
    fun endPending(p: QueueDragMath.Pending<QRow>, why: String) {
        if (pending !== p) return
        pending = null
        settling = false
        AppLog.d("queue order: dropped ($why)")
    }
    LaunchedEffect(queue, pending) {
        val p = pending ?: return@LaunchedEffect
        val now = SystemClock.elapsedRealtime()
        when (val v = p.report(queue.queued.map { it.uri }, queue.nextUp.map { it.uri }, queue.current?.url, now)) {
            QueueDragMath.Verdict.Keep -> Unit
            QueueDragMath.Verdict.Matched -> {
                settling = true
                AppLog.d("queue order: matched by the engine's report")
            }
            is QueueDragMath.Verdict.Drop -> endPending(p, v.why)
        }
    }
    // Limits by time alone: the engine may stay silent past either.
    LaunchedEffect(pending) {
        val p = pending ?: return@LaunchedEffect
        delay(SLOW_REPORT_MS)
        if (pending === p && !settling) AppLog.d("queue order: no report yet after ${SLOW_REPORT_MS}ms, kept")
        while (pending === p) {
            delay(250)
            p.expired(SystemClock.elapsedRealtime())?.let { endPending(p, it) }
        }
    }
    // Rebuilt only when the queue, a pending drop or a swiped-away row changes.
    val rows = remember(queue, pending, removed.toList()) { shownRows(queue, pending, removed) }

    var dragOrder by remember { mutableStateOf<List<String>?>(null) }
    var dragStart by remember { mutableStateOf<List<String>>(emptyList()) }
    var dragRows by remember { mutableStateOf<Map<String, QRow>>(emptyMap()) }
    val order = remember(rows, dragOrder) { dragOrder ?: flatOrder(rows) }
    val byKey = remember(rows, dragOrder, dragRows) { if (dragOrder != null) dragRows else rows.associateBy { it.key } }
    val queuedKeys = remember(order) { QueueDragMath.queuedPart(order, HEADING_NEXT) }

    val listState = rememberLazyListState()
    val keepScroll = remember(listState) { keepScrollInList(listState) }
    val direction = LocalLayoutDirection.current
    val current = queue.current
    val hasCurrent = song.title.value.isNotBlank() || current != null
    val topPad = contentPadding.calculateTopPadding() + 8.dp
    val bottomPad = contentPadding.calculateBottomPadding() + 24.dp
    val density = LocalDensity.current
    val maxSpeed = with(density) { 360.dp.toPx() }
    val edgeZoneMax = with(density) { 72.dp.toPx() }
    val topPadPx = with(density) { (contentPadding.calculateTopPadding() + 8.dp).toPx() }
    val bottomPadPx = with(density) { (contentPadding.calculateBottomPadding() + 24.dp).toPx() }
    val gate = remember { EdgeScrollGate() }
    gate.slop = with(density) { 20.dp.toPx() }
    var draggingKey by remember { mutableStateOf<String?>(null) }
    val reorder = rememberReorderableLazyListState(
        listState,
        scrollThresholdPadding = PaddingValues(top = topPad, bottom = bottomPad),
        // Own frame-paced edge scrolling runs below; keep library auto-scroll off.
        scrollThreshold = 0.dp,
    ) { _, _ -> }
    var anchor: Pair<Int, Int>? = null
    fun settle(held: String): Boolean {
        val o = dragOrder ?: return false
        val info = listState.layoutInfo
        val y = gate.y - info.beforeContentPadding
        val places = info.visibleItemsInfo.filter { (it.key as? String)?.let(o::contains) == true }
        val under = info.visibleItemsInfo.firstOrNull { y >= it.offset + it.size * SETTLE_INSET && y < it.offset + it.size * (1f - SETTLE_INSET) }
            ?.takeIf { (it.key as? String)?.let(o::contains) == true }
            ?: places.firstOrNull()?.takeIf { y < it.offset }
            ?: places.lastOrNull()?.takeIf { y >= it.offset + it.size }
            ?: return false
        val t = under.key as? String ?: return false
        if (t == held || t !in o) return false
        val row = dragRows[held] ?: return false
        val next = QueueDragMath.swap(o, held, t, HEADING_NEXT, canLeaveQueue = row.item.provider == SongPlayer.LOCAL, block = blockOf(dragRows)) ?: return false
        val first = listState.firstVisibleItemIndex
        val heldIndex = info.visibleItemsInfo.firstOrNull { it.key == held }?.index
        if (heldIndex == first || under.index == first) listState.requestScrollToItem(first, listState.firstVisibleItemScrollOffset)
        if (under.index == first) anchor = first to listState.firstVisibleItemScrollOffset
        dragOrder = next
        return true
    }
    LaunchedEffect(draggingKey) {
        val held = draggingKey ?: return@LaunchedEffect
        var last = 0L
        while (draggingKey == held) {
            val now = withFrameNanos { it }
            val dt = if (last == 0L) 0f else ((now - last) / 1_000_000_000f).coerceAtMost(MAX_FRAME_S)
            last = now
            anchor?.let { (index, offset) ->
                anchor = null
                if (listState.firstVisibleItemIndex != index) listState.scrollToItem(index, offset)
            }
            if (dt > 0f && gate.allows()) {
                val start = topPadPx
                val end = gate.height - bottomPadPx
                val zone = minOf(edgeZoneMax, (end - start) / 4f)
                val pace = QueueDragMath.edgePace(gate.y, start, end, zone, maxSpeed)
                if (pace > 0f) listState.scrollBy(if (gate.y > (start + end) / 2f) pace * dt else -pace * dt)
            }
            if (settle(held)) Haptics.tick()
        }
    }
    val onDragStarted: (String) -> Unit = { k ->
        dragStart = order
        dragRows = byKey
        dragOrder = order
        draggingKey = k
        gate.begin()
        Haptics.click()
    }
    val onDragStopped: (String) -> Unit = stop@{ k ->
        settle(k)
        draggingKey = null
        val after = dragOrder ?: return@stop
        val start = dragStart
        val known = dragRows
        dragOrder = null
        val row = known[k] ?: return@stop
        val move = QueueDragMath.moveFor(start, after, k, HEADING_NEXT, blockOf(known))
        val call: () -> Unit = when (move) {
            QueueDragMath.Move.None -> return@stop
            is QueueDragMath.Move.IntoQueue -> {
                val target = move.target?.let { known[it]?.item }
                if (target == null) ({ SongPlayer.moveToQueueFront(row.item) }) else ({ SongPlayer.moveIntoQueue(row.item, target, move.after) })
            }
            is QueueDragMath.Move.Beside -> {
                val target = known[move.target]?.item ?: return@stop
                ({ SongPlayer.reorder(row.item, target, move.after) })
            }
        }
        val queuedNew = QueueDragMath.queuedPart(after, HEADING_NEXT).mapNotNull { known[it]?.copy(queued = true) }
        val nextNew = QueueDragMath.nextPart(after, HEADING_NEXT).mapNotNull { known[it]?.copy(queued = false) }
        pending = QueueDragMath.Pending(
            queuedNew,
            nextNew,
            QueueDragMath.queuedPart(start, HEADING_NEXT).mapNotNull { known[it]?.item?.uri },
            QueueDragMath.nextPart(start, HEADING_NEXT).mapNotNull { known[it]?.item?.uri },
            queuedNew.map { it.item.uri },
            nextNew.map { it.item.uri },
            row.item.uri,
            queue.current?.url,
            SystemClock.elapsedRealtime(),
            pending?.detach(),
        )
        settling = false
        AppLog.d("queue order: set (${row.item.uri}: $move)")
        SongPlayer.showQueueOrder(queuedNew.map { it.item }, nextNew.map { it.item })
        call()
    }

    val context = LocalContext.current
    val saveableTrackIds = remember(queue.current, queue.queued, queue.nextUp) {
        (listOfNotNull(queue.current?.let { queueSaveKey(it) }) +
            queue.queued.map { queueSaveKey(it.song) } +
            queue.nextUp.map { queueSaveKey(it.song) })
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
    }
    var saveDialogOpen by remember { mutableStateOf(false) }
    var activeMood by remember { mutableStateOf<QueueMood?>(null) }
    var recProvider by remember { mutableStateOf(RecProviderPrefs.queue(context)) }
    var moodBusy by remember { mutableStateOf(false) }
    val discoveryScope = rememberCoroutineScope()

    if (saveDialogOpen) {
        val defaultName = contextName.ifBlank { stringResource(R.string.action_queue_label) }
        SaveQueueDialog(
            initialName = defaultName,
            currentId = queue.current?.let { queueSaveKey(it) },
            queuedIds = queue.queued.map { queueSaveKey(it.song) },
            nextUpIds = queue.nextUp.map { queueSaveKey(it.song) },
            onDismiss = { saveDialogOpen = false },
        ) { name, ids ->
            saveDialogOpen = false
            saveQueuePlaylist(context, name, ids)
        }
    }

    val startPad = Immersive.Gutter + contentPadding.calculateStartPadding(direction)
    LazyColumn(
        state = listState,
        modifier = modifier
            .onSizeChanged { gate.height = it.height.toFloat() }
            .pointerInput(gate) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull()?.let { gate.y = it.position.y }
                }
            }
            .nestedScroll(keepScroll)
            .fadingEdges(),
        contentPadding = PaddingValues(
            start = startPad,
            top = topPad,
            end = Immersive.Gutter + contentPadding.calculateEndPadding(direction),
            bottom = bottomPad,
        ),
    ) {
        item(key = "header") {
            QueueHeader(
                shuffle = shuffle,
                repeatMode = repeatMode,
                onShuffle = {
                    SongPlayer.setShuffle(!shuffle)
                    song.shuffle.value = !shuffle
                },
                onRepeat = { SongPlayer.cycleRepeat() },
                onSaveAsPlaylist = if (saveableTrackIds.isNotEmpty()) ({ saveDialogOpen = true }) else null,
                onSurpriseMe = {
                    if (!moodBusy) {
                        moodBusy = true
                        discoveryScope.launch {
                            try {
                                QueueDiscovery.surpriseMe(context, recProvider)
                            } finally {
                                moodBusy = false
                            }
                        }
                    }
                },
            )
        }
        item(key = "rec-provider") {
            RecProviderChipRow(
                selected = recProvider,
                onSelect = {
                    recProvider = it
                    RecProviderPrefs.setQueue(context, it)
                },
                modifier = Modifier.padding(top = 10.dp),
            )
        }
        item(key = "mood-chips") {
            if (YtmRuntime.chosen) {
                YtmQueueFilters(immersive = true, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
            } else {
                QueueMoodChipStrip(
                    activeMood = activeMood,
                    busy = moodBusy,
                    immersive = true,
                    onSelect = { mood ->
                        activeMood = mood
                        moodBusy = true
                        discoveryScope.launch {
                            try {
                                val added = QueueDiscovery.reshapeQueue(context, mood, recProvider)
                                val msg = if (added > 0) context.getString(R.string.queue_mood_added, added, context.getString(mood.labelRes))
                                else context.getString(R.string.queue_mood_empty)
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            } finally {
                                moodBusy = false
                            }
                        }
                    },
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                )
            }
        }
        if (hasCurrent) {
            item(key = "heading-now") {
                QueueHeading(
                    title = stringResource(R.string.immersive_queue_now_playing),
                    modifier = Modifier.padding(top = 12.dp, bottom = 6.dp).then(queueMotion()),
                )
            }
            item(key = "now-playing") {
                QueueRow(
                    title = song.title.value.ifBlank { current?.title.orEmpty() },
                    artist = song.singer.value.ifBlank { current?.singer.orEmpty() },
                    cover = song.coverUri.value.ifBlank { current?.coverUri.orEmpty() },
                    isCurrent = true,
                    explicit = current?.explicit == true,
                    onClick = {},
                    modifier = queueMotion(),
                )
            }
        }
        if (queuedKeys.isNotEmpty()) {
            item(key = "heading-queued") {
                QueueHeading(
                    title = stringResource(R.string.next_in_queue),
                    modifier = Modifier.padding(top = 16.dp, bottom = 6.dp).then(queueMotion()),
                ) {
                    Text(
                        text = stringResource(R.string.clear_queue),
                        style = Immersive.Subhead,
                        color = Immersive.TextSecondary,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { SongPlayer.clearQueue() }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
        val autoAt = autoplayStart(order, byKey)
        val rowItem: @Composable LazyItemScope.(String) -> Unit = rowItem@{ k ->
            if (k == HEADING_NEXT) {
                ReorderableItem(reorder, key = k, enabled = false, animateItemModifier = queueMotion()) {
                    QueueHeading(
                        title = queue.nextUpLabel.ifBlank {
                            if (contextName.isNotBlank()) stringResource(R.string.next_from, contextName)
                            else stringResource(R.string.next_up)
                        },
                        modifier = Modifier.padding(top = 16.dp, bottom = 6.dp),
                    )
                }
                return@rowItem
            }
            val row = byKey[k] ?: return@rowItem
            val pinnable = LocalPinnableContainer.current
            val heldHere = draggingKey == k
            DisposableEffect(pinnable, heldHere) {
                val pin = if (heldHere) pinnable?.pin() else null
                onDispose { pin?.release() }
            }
            ReorderableItem(reorder, key = k, enabled = false, animateItemModifier = queueMotion()) { dragging ->
                QueueEntry(
                    row = row,
                    removed = removed,
                    dragging = dragging,
                    dimmed = reorder.isAnyItemDragging && !dragging,
                    handle = Modifier.draggableHandle(
                        onDragStarted = { onDragStarted(k) },
                        onDragStopped = { onDragStopped(k) },
                    ),
                )
            }
        }
        items(if (autoAt < 0) order else order.subList(0, autoAt), key = { it }) { k -> rowItem(k) }
        if (autoAt >= 0) {
            item(key = "heading-autoplay") {
                QueueHeading(
                    title = stringResource(R.string.queue_autoplay_heading),
                    modifier = Modifier.padding(top = 16.dp, bottom = 6.dp).then(queueMotion()),
                )
            }
            items(order.subList(autoAt, order.size), key = { it }) { k -> rowItem(k) }
        }
        if (queue.loadingMore || queue.recommendationsFailed) item(key = "ytm-radio-status") {
            YtmRadioQueueStatus(queue.loadingMore, Modifier.padding(vertical = 12.dp))
        }
        if (!hasCurrent && order.isEmpty() && !queue.loadingMore && !queue.recommendationsFailed) {
            item(key = "empty") {
                Text(
                    text = stringResource(R.string.immersive_queue_empty),
                    style = Immersive.Body,
                    color = Immersive.TextSecondary,
                    modifier = Modifier.padding(top = 32.dp),
                )
            }
        }
    }
}
