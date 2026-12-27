package com.music.spotui.ui.screens

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.api.LibraryEdits
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.local.LibraryOrder
import com.music.spotui.ui.components.FastScrollbar
import com.music.spotui.ui.components.MinTouch
import com.music.spotui.ui.components.Snackbar
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.cappedPageWidth
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.components.windowSize
import com.music.spotui.ui.navigation.TabReselect
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.PageFill
import com.music.spotui.ui.theme.tone

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun SumUpLibraryScreen(
    padding: PaddingValues,
    entries: List<LibraryEntry>,
    followedArtists: List<ArtistsModel>,
    navController: NavController,
    /** The library level whose order a long press then a drag changes; null: no moving. */
    reorderLevel: String? = null,
    /** Entries at the top that never move (Liked Songs, Local Files, Downloaded). */
    pinned: Int = 0,
    /** A pin, move or delete changed the library: load it again. */
    onChanged: () -> Unit = {},
    /** Said under the rows, in place of "Your Library is empty" (a chip with nothing of its own). */
    note: String? = null,
    /** With [note]: it tells a failure, and offers to try again. */
    onRetry: (() -> Unit)? = null,
) {
    var itemMenu by remember { mutableStateOf<LibraryEntry?>(null) }
    itemMenu?.let { LibraryItemSheet(it, onDismiss = { itemMenu = null }, onChanged = onChanged) }
    if (entries.isEmpty() && followedArtists.isEmpty() && note == null) {
        Box(modifier = Modifier.padding(20.dp, 40.dp)) { Snackbar(showMessage = stringResource(R.string.library_empty)) }
        return
    }
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) {
        TabReselect.library.collect {
            if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                listState.animateScrollToItem(0)
            }
        }
    }
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    var rows by remember { mutableStateOf(entries.distinctBy { LibraryOrder.key(it) }) }
    var dragKey by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val level by rememberUpdatedState(reorderLevel)
    val fixed by rememberUpdatedState(pinned)
    LaunchedEffect(entries) {
        if (dragKey == null) rows = entries.distinctBy { LibraryOrder.key(it) }
    }

    fun follow() {
        val key = dragKey ?: return
        val info = listState.layoutInfo.visibleItemsInfo
        val dragged = info.firstOrNull { it.key == key } ?: return
        val centre = dragged.offset + dragOffset + dragged.size / 2f
        val target = info.firstOrNull { it.key != key && it.key is String && centre.toInt() in it.offset until it.offset + it.size } ?: return
        val from = rows.indexOfFirst { LibraryOrder.key(it) == key }
        val to = rows.indexOfFirst { LibraryOrder.key(it) == target.key }
        if (from < fixed || to < fixed || from < 0 || to < 0) return
        if (listState.firstVisibleItemIndex == from || listState.firstVisibleItemIndex == to) {
            listState.requestScrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        }
        rows = rows.toMutableList().apply { add(to, removeAt(from)) }
        dragOffset += dragged.offset - target.offset
    }

    fun finish() {
        val at = level
        if (dragKey != null && at != null) LibraryOrder.saveCustom(at, rows.drop(fixed).map { LibraryOrder.key(it) })
        dragKey = null
        dragOffset = 0f
    }

    LaunchedEffect(dragKey) {
        if (dragKey == null) return@LaunchedEffect
        val edge = with(density) { 72.dp.toPx() }
        while (dragKey != null) {
            val info = listState.layoutInfo
            val dragged = info.visibleItemsInfo.firstOrNull { it.key == dragKey }
            if (dragged != null) {
                val top = dragged.offset + dragOffset
                val bottom = top + dragged.size
                val speed = when {
                    bottom > info.viewportEndOffset - edge -> 18f
                    top < info.viewportStartOffset + edge -> -18f
                    else -> 0f
                }
                if (speed != 0f) {
                    val moved = listState.scrollBy(speed)
                    dragOffset += moved
                    follow()
                }
            }
            withFrameNanos { }
        }
    }

    val uniqueFollowed = remember(followedArtists) { followedArtists.distinctBy { it.id.ifBlank { it.name } } }

    Box(Modifier.fillMaxSize().padding(padding)) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = 10.dp, bottom = bottomBarsSpace()),
            modifier = Modifier
                .fillMaxSize()
                .cappedPageWidth()
                .background(PageFill),
        ) {
            itemsIndexed(rows, key = { _, e -> LibraryOrder.key(e) }, contentType = { _, _ -> "library_entry" }) { index, entry ->
                val key = LibraryOrder.key(entry)
                val dragged = dragKey == key
                val movable = reorderLevel != null && index >= pinned
                val hasMenu = entry.uri.isNotBlank() && !LibraryEdits.isPending(entry.spotifyId)
                Row(
                    horizontalArrangement = Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .animateItem(
                            fadeInSpec = null,
                            fadeOutSpec = null,
                            placementSpec = if (dragged) null else spring(
                                stiffness = Spring.StiffnessMediumLow,
                                visibilityThreshold = IntOffset.VisibilityThreshold,
                            ),
                        )
                        .zIndex(if (dragged) 1f else 0f)
                        .graphicsLayer {
                            translationY = if (dragged) dragOffset else 0f
                            if (dragged) { scaleX = 1.03f; scaleY = 1.03f }
                        }
                        .background(if (dragged) tone(0xFF2A2A2A) else Color.Transparent, RoundedCornerShape(8.dp))
                        .pressable(0.96f, onPressHint = { prefetchLibraryEntry(entry) }) { openLibraryEntry(entry, navController) }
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
                        )
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = if (hasMenu) 14.dp else 20.dp, top = 6.dp, bottom = 6.dp),
                ) {
                    LibraryEntryCover(
                        entry,
                        Modifier
                            .size(55.dp)
                            .clip(RoundedCornerShape(if (entry.isPlaylist) 6.dp else 4.dp)),
                    )
                    Column(modifier = Modifier.padding(start = 12.dp).weight(1f)) {
                        Text(text = entry.name, color = AppText, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (entry.pinned) Icon(
                                Icons.Default.PushPin,
                                null,
                                tint = AppAccent,
                                modifier = Modifier.padding(end = 4.dp).size(12.dp),
                            )
                            Text(text = entry.subtitle, color = AppMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (hasMenu) Icon(
                        Icons.Default.MoreVert,
                        stringResource(R.string.content_description_context_menu),
                        tint = AppMuted,
                        modifier = Modifier.size(MinTouch).clip(CircleShape).clickable { itemMenu = entry }.padding(12.dp),
                    )
                }
            }
            if (uniqueFollowed.isNotEmpty()) {
                item(key = "library:followed_header", contentType = "header") {
                    Text(
                        text = stringResource(R.string.song_dna_search_chip_followed_artists),
                        color = AppText,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(20.dp, 16.dp, 20.dp, 4.dp),
                    )
                }
                items(
                    items = uniqueFollowed,
                    key = { artist -> "followed:${artist.id.ifBlank { artist.name }}" },
                    contentType = { "followed_artist" },
                ) { artist ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.pressable(0.96f) { navController.navigate(artistRoute(artist.name, artist.id)) }
                            .fillMaxWidth()
                            .padding(20.dp, 6.dp),
                    ) {
                        GlideImage(
                            modifier = Modifier
                                .size(55.dp)
                                .clip(CircleShape),
                            model = artist.coverUri,
                            contentScale = ContentScale.Crop,
                            contentDescription = "",
                        )
                        Column(modifier = Modifier.padding(start = 12.dp)) {
                            Text(text = artist.name, color = AppText, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(text = stringResource(R.string.artist_subtitle), color = AppMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
            if (note != null) item(key = "library:note") { LibraryNote(note, onRetry) }
        }
        FastScrollbar(listState, Modifier.align(Alignment.CenterEnd))
    }
}

/**
 * Grid layout of the same library content: 3 columns of square covers with the
 * title/subtitle underneath, like Spotify's "Grid" library view. Followed
 * artists render as circles under their own full-width header.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun LibraryGridScreen(
    padding: PaddingValues,
    entries: List<LibraryEntry>,
    followedArtists: List<ArtistsModel>,
    navController: NavController,
    /** The library level whose order a long press then a drag changes; null: no moving. */
    reorderLevel: String? = null,
    /** Entries at the top that never move (Liked Songs, Local Files, Downloaded). */
    pinned: Int = 0,
    /** As in [SumUpLibraryScreen]. */
    note: String? = null,
    onRetry: (() -> Unit)? = null,
) {
    if (entries.isEmpty() && followedArtists.isEmpty() && note == null) {
        Box(modifier = Modifier.padding(20.dp, 40.dp)) { Snackbar(showMessage = stringResource(R.string.library_empty)) }
        return
    }
    val gridState = rememberLazyGridState()
    LaunchedEffect(Unit) {
        TabReselect.library.collect {
            if (gridState.firstVisibleItemIndex != 0 || gridState.firstVisibleItemScrollOffset != 0) {
                gridState.animateScrollToItem(0)
            }
        }
    }
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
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
        rows = rows.toMutableList().apply { add(to, removeAt(from)) }
        dragOffset += Offset(
            (dragged.offset.x - target.offset.x).toFloat(),
            (dragged.offset.y - target.offset.y).toFloat(),
        )
    }

    fun finish() {
        val at = level
        if (dragKey != null && at != null) LibraryOrder.saveCustom(at, rows.drop(fixed).map { LibraryOrder.key(it) })
        dragKey = null
        dragOffset = Offset.Zero
    }

    LaunchedEffect(dragKey) {
        if (dragKey == null) return@LaunchedEffect
        val edge = with(density) { 72.dp.toPx() }
        while (dragKey != null) {
            val info = gridState.layoutInfo
            val dragged = info.visibleItemsInfo.firstOrNull { it.key == dragKey }
            if (dragged != null) {
                val top = dragged.offset.y + dragOffset.y
                val bottom = top + dragged.size.height
                val speed = when {
                    bottom > info.viewportEndOffset - edge -> 18f
                    top < info.viewportStartOffset + edge -> -18f
                    else -> 0f
                }
                if (speed != 0f) {
                    val moved = gridState.scrollBy(speed)
                    dragOffset += Offset(0f, moved)
                    follow()
                }
            }
            withFrameNanos { }
        }
    }

    val uniqueFollowed = remember(followedArtists) { followedArtists.distinctBy { it.id.ifBlank { it.name } } }

    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(windowSize().columns(3, 170.dp)),
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .background(PageFill),
        contentPadding = PaddingValues(16.dp, 10.dp, 16.dp, bottomBarsSpace()),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        itemsIndexed(rows, key = { _, e -> LibraryOrder.key(e) }, contentType = { _, _ -> "library_entry" }) { index, entry ->
            val key = LibraryOrder.key(entry)
            val dragged = dragKey == key
            val movable = reorderLevel != null && index >= pinned
            Column(
                modifier = Modifier
                    .animateItem(
                        fadeInSpec = null,
                        fadeOutSpec = null,
                        placementSpec = if (dragged) null else spring(
                            stiffness = Spring.StiffnessMediumLow,
                            visibilityThreshold = IntOffset.VisibilityThreshold,
                        ),
                    )
                    .zIndex(if (dragged) 1f else 0f)
                    .graphicsLayer {
                        translationX = if (dragged) dragOffset.x else 0f
                        translationY = if (dragged) dragOffset.y else 0f
                        if (dragged) { scaleX = 1.06f; scaleY = 1.06f }
                    }
                    .pressable(0.96f, onPressHint = { prefetchLibraryEntry(entry) }) { openLibraryEntry(entry, navController) }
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
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(if (entry.isPlaylist) 6.dp else 4.dp)),
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(text = entry.name, color = AppText, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(text = entry.subtitle, color = AppMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (uniqueFollowed.isNotEmpty()) {
            item(key = "library:followed_header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
                Text(
                    text = stringResource(R.string.song_dna_search_chip_followed_artists),
                    color = AppText,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            items(
                items = uniqueFollowed,
                key = { artist -> "followed:${artist.id.ifBlank { artist.name }}" },
                contentType = { "followed_artist" },
            ) { artist ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.pressable(0.96f) { navController.navigate(artistRoute(artist.name, artist.id)) },
                ) {
                    GlideImage(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(CircleShape),
                        model = artist.coverUri,
                        contentScale = ContentScale.Crop,
                        contentDescription = "",
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(text = artist.name, color = AppText, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    Text(text = stringResource(R.string.artist_subtitle), color = AppMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
                }
            }
        }
        if (note != null) item(key = "library:note", span = { GridItemSpan(maxLineSpan) }) { LibraryNote(note, onRetry) }
    }
}
