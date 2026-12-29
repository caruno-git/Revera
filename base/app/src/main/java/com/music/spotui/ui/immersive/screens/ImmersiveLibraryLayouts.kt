/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/screens/LibraryScreen.kt and
 * app/src/main/java/com/music/bitchord/ui/screens/LibraryPhoneParts.kt at edc1e6f.
 * Modified for Myspoti, 2026-10.
 */
package com.music.spotui.ui.immersive.screens

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.local.LibraryOrder
import com.music.spotui.ui.components.FastScrollbar
import com.music.spotui.ui.components.cappedPageWidth
import com.music.spotui.ui.components.pressHint
import com.music.spotui.ui.components.windowSize
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveCover
import com.music.spotui.ui.immersive.components.ImmersiveMessageState
import com.music.spotui.ui.immersive.components.ImmersiveMoreButton
import com.music.spotui.ui.immersive.components.SectionHeader
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.immersive.components.immersiveLibrarySkeleton
import com.music.spotui.ui.immersive.components.immersiveThumbnailBorder
import com.music.spotui.ui.immersive.shell.immersiveChromeScroll
import com.music.spotui.ui.immersive.shell.immersiveHazeSource
import com.music.spotui.ui.immersive.shell.immersiveTopContentPadding
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.screens.LibraryEntryCover

private val DragEdgeZone = 72.dp
private const val DRAG_AUTO_SCROLL_PX = 18f

private fun edgeAutoScrollSpeed(top: Float, bottom: Float, viewportStart: Int, viewportEnd: Int, edgePx: Float): Float = when {
    bottom > viewportEnd - edgePx -> DRAG_AUTO_SCROLL_PX
    top < viewportStart + edgePx -> -DRAG_AUTO_SCROLL_PX
    else -> 0f
}

private fun reorderLibraryRows(rows: List<LibraryEntry>, from: Int, to: Int): List<LibraryEntry> =
    rows.toMutableList().apply { add(to, removeAt(from)) }

private fun dragPlacementSpec(dragged: Boolean): FiniteAnimationSpec<IntOffset>? =
    if (dragged) null else spring(
        stiffness = Spring.StiffnessMediumLow,
        visibilityThreshold = IntOffset.VisibilityThreshold,
    )

/** The rows layout. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LibraryList(
    listState: LazyListState,
    header: @Composable () -> Unit,
    loading: Boolean,
    entries: List<LibraryEntry>,
    artists: List<ArtistsModel>,
    loadFailed: Boolean,
    onRetry: () -> Unit,
    navController: NavController,
    reorderLevel: String?,
    pinned: Int,
    onMenu: (LibraryEntry) -> Unit,
    emptyText: String? = null,
    errorText: String? = null,
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    // The rows as shown, moved live under the finger; saved when the finger lifts. One state
    // for the screen's life: the drag gestures hold on to it.
    var rows by remember { mutableStateOf(entries.distinctBy { LibraryOrder.key(it) }) }
    var dragKey by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val level by rememberUpdatedState(reorderLevel)
    val fixed by rememberUpdatedState(pinned)
    LaunchedEffect(entries) {
        if (dragKey == null) rows = entries.distinctBy { LibraryOrder.key(it) }
    }

    // Moves the dragged row to the row its centre is over (pinned rows excluded).
    fun follow() {
        val key = dragKey ?: return
        val info = listState.layoutInfo.visibleItemsInfo
        val dragged = info.firstOrNull { it.key == key } ?: return
        val centre = dragged.offset + dragOffset + dragged.size / 2f
        val target = info.firstOrNull {
            it.key != key && it.key is String && centre.toInt() in it.offset until it.offset + it.size
        } ?: return
        val from = rows.indexOfFirst { LibraryOrder.key(it) == key }
        val to = rows.indexOfFirst { LibraryOrder.key(it) == target.key }
        if (from < fixed || to < fixed || from < 0 || to < 0) return
        // Keeps the list still when the first visible row is involved.
        if (listState.firstVisibleItemIndex == from || listState.firstVisibleItemIndex == to) {
            listState.requestScrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        }
        rows = reorderLibraryRows(rows, from, to)
        dragOffset += dragged.offset - target.offset
    }

    fun finish() {
        val at = level
        if (dragKey != null && at != null) LibraryOrder.saveCustom(at, rows.drop(fixed).map { LibraryOrder.key(it) })
        dragKey = null
        dragOffset = 0f
    }

    // Near the top or bottom edge, the list scrolls by itself while a row is dragged.
    LaunchedEffect(dragKey) {
        if (dragKey == null) return@LaunchedEffect
        val edge = with(density) { DragEdgeZone.toPx() }
        while (dragKey != null) {
            val info = listState.layoutInfo
            val dragged = info.visibleItemsInfo.firstOrNull { it.key == dragKey }
            if (dragged != null) {
                val top = dragged.offset + dragOffset
                val speed = edgeAutoScrollSpeed(top, top + dragged.size, info.viewportStartOffset, info.viewportEndOffset, edge)
                if (speed != 0f) {
                    dragOffset += listState.scrollBy(speed)
                    follow()
                }
            }
            withFrameNanos { }
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = immersiveTopContentPadding(), bottom = Immersive.BottomChrome),
            // Rows capped at a readable width, centred, on wide windows (they ran 1800 dp long);
            // the grid layout keeps the whole width.
            modifier = Modifier.fillMaxSize().cappedPageWidth().immersiveHazeSource().immersiveChromeScroll(),
        ) {
            item(key = "library:header") { header() }
            if (loading) {
                immersiveLibrarySkeleton()
                return@LazyColumn
            }
            if (entries.isEmpty() && artists.isEmpty() && !loadFailed && emptyText == null) {
                item(key = "library:empty") { ImmersiveMessageState(stringResource(R.string.library_empty)) }
            }
            itemsIndexed(rows, key = { _, e -> LibraryOrder.key(e) }) { index, entry ->
                val key = LibraryOrder.key(entry)
                val dragged = dragKey == key
                val movable = reorderLevel != null && index >= pinned
                LibraryEntryRow(
                    entry = entry,
                    onMenu = { onMenu(entry) },
                    modifier = Modifier
                        // Same modifier chain while dragging: changing its shape would rebuild the
                        // gesture detector below and cancel the drag as soon as it starts.
                        .animateItem(fadeInSpec = null, fadeOutSpec = null, placementSpec = dragPlacementSpec(dragged))
                        .zIndex(if (dragged) 1f else 0f)
                        .graphicsLayer {
                            translationY = if (dragged) dragOffset else 0f
                            if (dragged) { scaleX = 1.03f; scaleY = 1.03f }
                        }
                        .background(if (dragged) Immersive.Raised else Color.Transparent, Immersive.CoverMedium)
                        .pressHint { prefetchLibraryEntry(entry) }
                        .immersiveClickable(onClick = { openLibraryEntry(entry, navController) }, pressedScale = 0.98f)
                        // Inside the clickable, so a long press that ends without moving opens nothing.
                        .then(
                            if (!movable) Modifier else Modifier.pointerInput(key) {
                                try {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            dragKey = key
                                            dragOffset = 0f
                                        },
                                        onDrag = { change, amount -> change.consume(); dragOffset += amount.y; follow() },
                                        onDragEnd = { finish() },
                                        onDragCancel = { finish() },
                                    )
                                } finally {
                                    if (dragKey == key) finish()
                                }
                            },
                        ),
                )
            }
            // Artists followed on the account.
            if (artists.isNotEmpty()) {
                item(key = "library:artists-header") { SectionHeader(stringResource(R.string.song_dna_search_chip_followed_artists)) }
                itemsIndexed(artists, key = { _, a -> "artist:${a.id.ifBlank { a.name }}" }) { _, artist ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .immersiveClickable(onClick = { navController.navigate(artistRoute(artist.name, artist.id)) }, pressedScale = 0.98f)
                            .padding(horizontal = Immersive.Gutter, vertical = 4.dp),
                    ) {
                        ImmersiveCover(artist.coverUri, Modifier.size(52.dp), CircleShape)
                        Column(Modifier.padding(start = 14.dp)) {
                            Text(
                                text = artist.name,
                                style = Immersive.Body.copy(fontWeight = FontWeight.Medium),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(text = stringResource(R.string.artist_subtitle), style = Immersive.Subhead)
                        }
                    }
                }
            }
            // A chip with nothing of its own (no show followed) says so under the rows it keeps.
            if (emptyText != null && !loadFailed) item(key = "library:chip-empty") { ImmersiveMessageState(emptyText) }
            if (loadFailed) {
                item(key = "library:error") {
                    ImmersiveMessageState(
                        message = errorText ?: stringResource(R.string.library_error),
                        actionLabel = stringResource(R.string.home_retry),
                        onAction = onRetry,
                    )
                }
            }
        }
        FastScrollbar(listState, Modifier.align(Alignment.CenterEnd))
    }
}

/** One row of the library: a cover, the name, the creator or kind, a pin mark and the menu. */
@Composable
private fun LibraryEntryRow(entry: LibraryEntry, onMenu: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Immersive.Gutter, vertical = 4.dp),
    ) {
        val shape = Immersive.CoverSmall
        LibraryEntryCover(
            entry,
            Modifier.size(52.dp).clip(shape).background(Immersive.Raised).immersiveThumbnailBorder(shape),
        )
        Column(modifier = Modifier.padding(start = 14.dp).weight(1f)) {
            Text(
                text = entry.name,
                style = Immersive.Body.copy(fontWeight = FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (entry.pinned) {
                    Icon(
                        Icons.Rounded.PushPin,
                        contentDescription = null,
                        tint = Immersive.Accent,
                        modifier = Modifier.padding(end = 4.dp).size(12.dp),
                    )
                }
                Text(text = entry.subtitle, style = Immersive.Subhead, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (entry.uri.isNotBlank()) ImmersiveMoreButton(onClick = onMenu)
    }
}

/** The grid layout: square covers with the name and creator underneath, artists as circles. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LibraryGrid(
    gridState: LazyGridState,
    header: @Composable () -> Unit,
    entries: List<LibraryEntry>,
    artists: List<ArtistsModel>,
    loadFailed: Boolean,
    onRetry: () -> Unit,
    navController: NavController,
    reorderLevel: String?,
    pinned: Int,
    emptyText: String? = null,
    errorText: String? = null,
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    // Same as the list view, in two dimensions: the tile follows the finger and takes the place
    // of the tile its centre is over.
    var rows by remember { mutableStateOf(entries.distinctBy { LibraryOrder.key(it) }) }
    var dragKey by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    val level by rememberUpdatedState(reorderLevel)
    val fixed by rememberUpdatedState(pinned)
    LaunchedEffect(entries) {
        if (dragKey == null) rows = entries.distinctBy { LibraryOrder.key(it) }
    }

    fun follow() {
        val key = dragKey ?: return
        val info = gridState.layoutInfo.visibleItemsInfo
        val dragged = info.firstOrNull { it.key == key } ?: return
        val cx = dragged.offset.x + dragOffset.x + dragged.size.width / 2f
        val cy = dragged.offset.y + dragOffset.y + dragged.size.height / 2f
        val target = info.firstOrNull {
            it.key != key && it.key is String &&
                cx >= it.offset.x && cx < it.offset.x + it.size.width && cy >= it.offset.y && cy < it.offset.y + it.size.height
        } ?: return
        val from = rows.indexOfFirst { LibraryOrder.key(it) == key }
        val to = rows.indexOfFirst { LibraryOrder.key(it) == target.key }
        if (from < fixed || to < fixed || from < 0 || to < 0) return
        if (gridState.firstVisibleItemIndex == from || gridState.firstVisibleItemIndex == to) {
            gridState.requestScrollToItem(gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset)
        }
        rows = reorderLibraryRows(rows, from, to)
        dragOffset += Offset((dragged.offset.x - target.offset.x).toFloat(), (dragged.offset.y - target.offset.y).toFloat())
    }

    fun finish() {
        val at = level
        if (dragKey != null && at != null) LibraryOrder.saveCustom(at, rows.drop(fixed).map { LibraryOrder.key(it) })
        dragKey = null
        dragOffset = Offset.Zero
    }

    LaunchedEffect(dragKey) {
        if (dragKey == null) return@LaunchedEffect
        val edge = with(density) { DragEdgeZone.toPx() }
        while (dragKey != null) {
            val info = gridState.layoutInfo
            val dragged = info.visibleItemsInfo.firstOrNull { it.key == dragKey }
            if (dragged != null) {
                val top = dragged.offset.y + dragOffset.y
                val speed = edgeAutoScrollSpeed(top, top + dragged.size.height, info.viewportStartOffset, info.viewportEndOffset, edge)
                if (speed != 0f) {
                    dragOffset += Offset(0f, gridState.scrollBy(speed))
                    follow()
                }
            }
            withFrameNanos { }
        }
    }

    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(windowSize().columns(3, 170.dp)),
        modifier = Modifier.fillMaxSize().immersiveHazeSource().immersiveChromeScroll(),
        contentPadding = PaddingValues(
            start = Immersive.Gutter,
            end = Immersive.Gutter,
            top = immersiveTopContentPadding(),
            bottom = Immersive.BottomChrome,
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item(key = "library:header", span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.immersiveBleed(Immersive.Gutter)) { header() }
        }
        if (entries.isEmpty() && artists.isEmpty() && !loadFailed && emptyText == null) {
            item(key = "library:empty", span = { GridItemSpan(maxLineSpan) }) {
                ImmersiveMessageState(stringResource(R.string.library_empty))
            }
        }
        itemsIndexed(rows, key = { _, e -> LibraryOrder.key(e) }) { index, entry ->
            val key = LibraryOrder.key(entry)
            val dragged = dragKey == key
            val movable = reorderLevel != null && index >= pinned
            val shape = Immersive.CoverMedium
            Column(
                modifier = Modifier
                    // Same modifier chain while dragging (see the list view).
                    .animateItem(fadeInSpec = null, fadeOutSpec = null, placementSpec = dragPlacementSpec(dragged))
                    .zIndex(if (dragged) 1f else 0f)
                    .graphicsLayer {
                        translationX = if (dragged) dragOffset.x else 0f
                        translationY = if (dragged) dragOffset.y else 0f
                        if (dragged) { scaleX = 1.06f; scaleY = 1.06f }
                    }
                    .pressHint { prefetchLibraryEntry(entry) }
                    .immersiveClickable(onClick = { openLibraryEntry(entry, navController) })
                    .then(
                        if (!movable) Modifier else Modifier.pointerInput(key) {
                            try {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        dragKey = key
                                        dragOffset = Offset.Zero
                                    },
                                    onDrag = { change, amount -> change.consume(); dragOffset += amount; follow() },
                                    onDragEnd = { finish() },
                                    onDragCancel = { finish() },
                                )
                            } finally {
                                if (dragKey == key) finish()
                            }
                        },
                    ),
            ) {
                LibraryEntryCover(
                    entry,
                    Modifier.fillMaxWidth().aspectRatio(1f).clip(shape).background(Immersive.Raised).immersiveThumbnailBorder(shape),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = entry.name,
                    style = Immersive.Subhead.copy(color = Immersive.Text, fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (entry.subtitle.isNotBlank()) {
                    Text(text = entry.subtitle, style = Immersive.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (artists.isNotEmpty()) {
            item(key = "library:artists-header", span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.immersiveBleed(Immersive.Gutter)) { SectionHeader(stringResource(R.string.song_dna_search_chip_followed_artists)) }
            }
            itemsIndexed(artists, key = { _, a -> "artist:${a.id.ifBlank { a.name }}" }) { _, artist ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.immersiveClickable(onClick = { navController.navigate(artistRoute(artist.name, artist.id)) }),
                ) {
                    ImmersiveCover(artist.coverUri, Modifier.fillMaxWidth().aspectRatio(1f), CircleShape)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = artist.name,
                        style = Immersive.Subhead.copy(color = Immersive.Text, fontWeight = FontWeight.Medium),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    Text(text = stringResource(R.string.artist_subtitle), style = Immersive.Caption, textAlign = TextAlign.Center)
                }
            }
        }
        if (emptyText != null && !loadFailed) {
            item(key = "library:chip-empty", span = { GridItemSpan(maxLineSpan) }) { ImmersiveMessageState(emptyText) }
        }
        if (loadFailed) {
            item(key = "library:error", span = { GridItemSpan(maxLineSpan) }) {
                ImmersiveMessageState(
                    message = errorText ?: stringResource(R.string.library_error),
                    actionLabel = stringResource(R.string.home_retry),
                    onAction = onRetry,
                )
            }
        }
    }
}
