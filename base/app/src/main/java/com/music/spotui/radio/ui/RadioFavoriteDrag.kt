package com.music.spotui.radio.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.music.spotui.radio.RadioFavoritesStore
import com.music.spotui.ui.look.rememberReduceMotion

/**
 * Moving the Live Radio favorites by hand, for both looks: [com.music.spotui.ui.screens.PlaylistDrag]'s
 * way (the rows move live under the finger, the list scrolls by itself near its edges, a drag starts on
 * a row's handle) on the favorites' station ids. A drop saves the new order ([RadioFavoritesStore.reorder]).
 * [keyOf] is the rows' key in the list: a station's id with the look's own prefix.
 */
@Stable
class RadioFavoriteDrag(
    private val listState: LazyListState,
    private val haptic: HapticFeedback,
    private val keyOf: (String) -> String,
) {
    /** The ids as shown while one moves; null when nothing was moved (the store's own order shows). */
    var order by mutableStateOf<List<String>?>(null)
        private set
    /** The station under the finger, by its id. */
    var dragged by mutableStateOf<String?>(null)
        private set
    var offset by mutableFloatStateOf(0f)
        private set
    private var start: List<String> = emptyList()
    private var keyToIndex: Map<String, Int> = emptyMap()

    /** Set at every composition by the screen: the favorites' ids as the store has them now. */
    var ids: List<String> = emptyList()

    private fun indexKeys(list: List<String>) {
        keyToIndex = HashMap<String, Int>(list.size * 2).apply {
            for (i in list.indices) put(keyOf(list[i]), i)
        }
    }

    private fun begin(id: String) {
        order = ids
        start = ids
        indexKeys(ids)
        dragged = id
        offset = 0f
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    /** Moves the dragged row to the favorite its centre is over. */
    private fun follow() {
        val id = dragged ?: return
        val key = keyOf(id)
        val info = listState.layoutInfo.visibleItemsInfo
        val item = info.firstOrNull { it.key == key } ?: return
        val centre = (item.offset + offset + item.size / 2f).toInt()
        val current = order ?: return
        val from = keyToIndex[key] ?: return
        var target: LazyListItemInfo? = null
        var to = -1
        for (i in info.indices) {
            val candidate = info[i]
            val candidateKey = candidate.key as? String ?: continue
            if (candidateKey == key) continue
            val idx = keyToIndex[candidateKey] ?: continue
            if (centre in candidate.offset until (candidate.offset + candidate.size)) {
                target = candidate
                to = idx
                break
            }
        }
        if (target == null || to < 0) return
        if (listState.firstVisibleItemIndex == item.index || listState.firstVisibleItemIndex == target.index)
            listState.requestScrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        val updated = current.toMutableList().apply { add(to, removeAt(from)) }
        order = updated
        indexKeys(updated)
        offset += item.offset - target.offset
    }

    private fun end() {
        dragged = null
        offset = 0f
        keyToIndex = emptyMap()
        haptic.performHapticFeedback(HapticFeedbackType.GestureEnd)
        val moved = order
        // Back where it was, or the favorites changed under the drag: the store's order shows again.
        if (moved == null || moved == start || !RadioFavoritesStore.reorder(moved)) order = null
    }

    private fun cancel() {
        dragged = null
        offset = 0f
        order = null
        keyToIndex = emptyMap()
    }

    /** The store has the new order (or another one): it shows, unless a row is still held. */
    fun settle() {
        if (dragged == null) {
            order = null
            keyToIndex = emptyMap()
        }
    }

    /** The handle of the favorite [id]: a drag on it moves the row. */
    fun handle(id: String): Modifier = Modifier.pointerInput(this, id) {
        try {
            detectDragGestures(
                onDragStart = { begin(id) },
                onDragEnd = { end() },
                onDragCancel = { cancel() },
            ) { change, amount -> change.consume(); offset += amount.y; follow() }
        } finally { if (dragged == id) cancel() }
    }

    internal suspend fun autoScroll(edge: Float) {
        while (dragged != null) {
            val info = listState.layoutInfo
            val key = dragged?.let(keyOf)
            val item = info.visibleItemsInfo.firstOrNull { it.key == key }
            if (item != null) {
                val top = item.offset + offset
                val bottom = top + item.size
                val speed = when {
                    bottom > info.viewportEndOffset - edge -> 18f
                    top < info.viewportStartOffset + edge -> -18f
                    else -> 0f
                }
                if (speed != 0f) {
                    offset += listState.scrollBy(speed)
                    follow()
                }
            }
            withFrameNanos { }
        }
    }
}

@Composable
fun rememberRadioFavoriteDrag(listState: LazyListState, keyOf: (String) -> String): RadioFavoriteDrag {
    val haptic = LocalHapticFeedback.current
    val drag = remember(listState) { RadioFavoriteDrag(listState, haptic, keyOf) }
    val edge = with(LocalDensity.current) { 72.dp.toPx() }
    LaunchedEffect(drag, drag.dragged) { if (drag.dragged != null) drag.autoScroll(edge) }
    return drag
}

private val reorderPlacementSpec = spring(
    stiffness = Spring.StiffnessMediumLow,
    visibilityThreshold = IntOffset.VisibilityThreshold,
)

/**
 * The item of favorite [id] while they move: the others slide aside, the held one rides over them on
 * [lifted]. Same modifier chain held or not, so the handle's gesture is never rebuilt mid-drag.
 */
@Composable
fun LazyItemScope.movableFavorite(drag: RadioFavoriteDrag, id: String, lifted: Color): Modifier {
    val held = drag.dragged == id
    val still = rememberReduceMotion()
    return Modifier
        .animateItem(fadeInSpec = null, fadeOutSpec = null,
            placementSpec = if (held || still) null else reorderPlacementSpec)
        .zIndex(if (held) 1f else 0f)
        .graphicsLayer { translationY = if (held) drag.offset else 0f }
        .background(if (held) lifted else Color.Transparent)
}
