/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerLyrics.kt at edc1e6f.
 * Modified for Myspoti, 2026-10.
 *
 * Changes: LyricsPanel's list, PanelVoice, the gap dots, the loading skeleton and the
 * scroll lead / stagger, fed by Myspoti's LyricsViewModel. Myspoti's lyrics are mostly
 * line-synced, so a line lights whole (BitChord's line-level path) and the word sweep runs
 * only where a line has words. Particles and the player-controls hand-off are left out for now.
 * A line's backing vocals, romanization and translation (the Classic look's, from the same
 * LyricsViewModel) are smaller, dimmer lines under it; the second singer of a duet sits at the end of the row.
 */
package com.music.spotui.ui.immersive.lyrics

import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Abc
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.myspoti.engine.R
import com.music.spotui.data.api.GeniusMeaning
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.preferences.LyricsBlurPref
import com.music.spotui.data.preferences.LyricsRomanizationPref
import com.music.spotui.data.preferences.LyricsTranslateButtonPref
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.LyricsSourceSheet
import com.music.spotui.ui.components.notesByLine
import com.music.spotui.ui.components.readerLanguage
import com.music.spotui.ui.components.rememberSongBlend
import com.music.spotui.ui.components.shareLyricLines
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.sheets.ImmersiveMeaningSheet
import com.music.spotui.ui.look.GLOW_ROOM
import com.music.spotui.ui.look.LYRIC_EASING
import com.music.spotui.ui.look.LYRIC_SETTLE_MS
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.screens.KeepScreenOnForLyrics
import com.music.spotui.ui.screens.rememberLyricsState
import com.music.spotui.ui.viewmodel.LyricsViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** How long other lyrics for the same song take to fade in over the ones shown. */
private const val LYRICS_SWAP_MS = 350

/** The part of the window left under the last line of synced lyrics (see the list's padding). */
private const val LAST_LINE_ROOM = 0.35f

/**
 * The lyrics of the playing track, inside the player: big tight type, the playing line crisp
 * and everything else falling out of focus the further it is from it. Blur needs API 31+, so
 * alpha carries the same hierarchy on older devices.
 *
 * Scrolling by hand clears the blur and suspends the auto-follow, so you can read ahead; a
 * moment after you stop it snaps back to the song. Tapping a line seeks to it; holding one that Genius explains opens the note,
 * holding any other (or "Share lyrics" in the song options) picks lines to share as text: taps then
 * select instead of seeking, and the follow waits.
 *
 * The list brings its own side gutter and top margin; [contentPadding] is the extra room the
 * list keeps clear of whatever the player draws over it.
 */
@Composable
fun ImmersiveLyricsPanel(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    onExpand: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val vm: LyricsViewModel = viewModel()
    val song = Graph.currentSongState
    // An AutoMix mix or a crossfade: the words of the song going out until half way, at its own
    // position, as the title and the cover (SongBlend).
    val blend = rememberSongBlend()
    val hold = blend?.outgoingWords == true
    val title = song.title.value
    val artist = song.singer.value
    // currentTrackId is plain data, not Compose state: the playing item's uri is state.
    val playingUri = SongPlayer.nowPlaying.value.uri
    val state = rememberLyricsState(vm, title, artist, hold)
    KeepScreenOnForLyrics(Graph.currentSongState.playingState.value && state is LyricsViewModel.State.Loaded)
    val liveKey = "$playingUri|${SongPlayer.currentTrackId}|$title|$artist"
    val heldKey = remember { arrayOf(liveKey) }
    if (!hold) heldKey[0] = liveKey
    val trackKey = if (hold) heldKey[0] else liveKey
    DisposableEffect(hold, blend) {
        lyricsPosition = if (hold) ({ blend.positionMs().coerceAtLeast(0L) }) else ({ SongPlayer.getCurrentPosition().coerceAtLeast(0L) })
        onDispose { lyricsPosition = { SongPlayer.getCurrentPosition().coerceAtLeast(0L) } }
    }
    val selecting by vm.selecting.collectAsState()
    val picked by vm.picked.collectAsState()
    var sourcesOpen by remember { mutableStateOf(false) }
    BackHandler(enabled = selecting) { vm.stopSelecting() }
    DisposableEffect(vm) { onDispose { vm.stopSelecting() } }
    if (sourcesOpen) LyricsSourceSheet(onDismiss = { sourcesOpen = false }, vm = vm)

    when (val current = state) {
        is LyricsViewModel.State.Loading -> LyricsSkeleton(
            modifier.padding(contentPadding).padding(horizontal = Immersive.Gutter),
        )
        is LyricsViewModel.State.NotFound -> Box(modifier) {
            Box(
                Modifier.fillMaxSize().padding(contentPadding).padding(horizontal = Immersive.Gutter),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.immersive_lyrics_none),
                    style = Immersive.Headline,
                    color = Immersive.TextSecondary,
                )
            }
            LyricsControlsColumn(contentPadding) {
                if (onExpand != null) LyricsToggle(
                    icon = Icons.Rounded.OpenInFull,
                    description = stringResource(R.string.lyrics_fullscreen),
                    on = false,
                    onClick = onExpand,
                )
                LyricsToggle(
                    icon = Icons.Rounded.SwapHoriz,
                    description = stringResource(R.string.lyrics_other_source),
                    on = sourcesOpen,
                    onClick = { sourcesOpen = true },
                )
            }
        }
        is LyricsViewModel.State.Loaded -> {
            // A new track starts the list over: its scroll position and handover state belong to
            // the lines they were made for.
            key(trackKey) {
                Box(modifier) {
                    val target = readerLanguage()
                    val canRomanize = current.lyrics.hasRomanization
                    val showTranslateButton = LyricsTranslateButtonPref.on
                    val controlsVisible = !selecting
                    Crossfade(
                        targetState = current.lyrics,
                        animationSpec = tween(LYRICS_SWAP_MS),
                        label = "lyricsSwap",
                        modifier = Modifier.fillMaxSize(),
                    ) { shown ->
                        val live = shown === current.lyrics
                        LyricsList(
                            lyrics = shown,
                            trackKey = trackKey,
                            modifier = Modifier.fillMaxSize().padding(end = if (controlsVisible) 48.dp else 0.dp),
                            contentPadding = contentPadding,
                            vm = vm,
                            translations = current.translations.takeIf { live && current.showTranslation },
                            romanizing = LyricsRomanizationPref.on && shown.hasRomanization,
                        )
                    }
                    if (controlsVisible) {
                        LyricsControlsColumn(contentPadding) {
                            if (onExpand != null) LyricsToggle(
                                icon = Icons.Rounded.OpenInFull,
                                description = stringResource(R.string.lyrics_fullscreen),
                                on = false,
                                onClick = onExpand,
                            )
                            if (canRomanize) LyricsToggle(
                                icon = Icons.Rounded.Abc,
                                description = stringResource(R.string.lyrics_romanize),
                                on = LyricsRomanizationPref.on,
                                onClick = { LyricsRomanizationPref.set(context, !LyricsRomanizationPref.on) },
                            )
                            if (showTranslateButton) LyricsToggle(
                                icon = Icons.Rounded.Translate,
                                description = stringResource(
                                    if (current.showTranslation) R.string.lyrics_hide_translation
                                    else R.string.lyrics_fullscreen_chip_label_translate,
                                ),
                                on = current.showTranslation,
                                loading = current.translating && current.translationRequested,
                                onClick = { vm.toggleTranslation(target) },
                            )
                            LyricsToggle(
                                icon = Icons.Rounded.SwapHoriz,
                                description = stringResource(R.string.lyrics_other_source),
                                on = sourcesOpen,
                                onClick = { sourcesOpen = true },
                            )
                        }
                    }
                    if (selecting) ShareBar(
                        canShare = picked != null,
                        onCancel = { vm.stopSelecting() },
                        onShare = { picked?.let { shareLyricLines(context, current.lyrics, it, title, artist); vm.stopSelecting() } },
                        modifier = Modifier.align(Alignment.BottomCenter).padding(contentPadding).padding(horizontal = Immersive.Gutter),
                    )
                }
            }
        }
    }
}

@Composable
private fun BoxScope.LyricsControlsColumn(
    contentPadding: PaddingValues,
    content: @Composable ColumnScope.() -> Unit,
) {
    val layoutDirection = LocalLayoutDirection.current
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(
                top = contentPadding.calculateTopPadding(),
                end = Immersive.Gutter + contentPadding.calculateEndPadding(layoutDirection),
            ),
        content = content,
    )
}

@Composable
private fun LyricsList(
    lyrics: Lyrics,
    trackKey: String,
    modifier: Modifier,
    contentPadding: PaddingValues,
    vm: LyricsViewModel,
    translations: List<String>? = null,
    romanizing: Boolean = false,
) {
    val selecting by vm.selecting.collectAsState()
    val picked by vm.picked.collectAsState()
    val context = LocalContext.current
    val isSynced = remember(lyrics) { lyrics.synced && lyrics.lines.any { it.timeMs > 0L } }
    val rows = remember(lyrics, isSynced) { panelLines(lyrics, isSynced) }
    val duet = remember(lyrics) { lyrics.hasDuet }
    val playing = Graph.currentSongState.playingState.value
    val wordSynced = remember(lyrics) { lyrics.lines.any { !it.words.isNullOrEmpty() } }
    val head = rememberLyricsPlayhead(trackKey, playing && isSynced, if (wordSynced) LYRICS_WORD_FPS else LYRICS_LINE_FPS)
    val clock = head.clock

    val trackId = SongPlayer.nowPlaying.value.uri.substringAfterLast(':')
    val genTitle = Graph.currentSongState.title.value
    val genArtist = Graph.currentSongState.singer.value
    val genLang = readerLanguage()
    val meaning = GeniusMeaning.currentFor(trackId)
    LaunchedEffect(trackId, genTitle, genArtist) {
        if (meaning == null) GeniusMeaning.prefetch(trackId, genTitle, genArtist, genLang)
    }
    val notes = remember(rows, meaning) {
        meaning?.let { notesByLine(it, rows.map { r -> r.text }) }.orEmpty()
    }
    var noteOpen by remember(trackKey) { mutableStateOf<Int?>(null) }
    val haptics = LocalHapticFeedback.current
    noteOpen?.let { n ->
        ImmersiveMeaningSheet(
            trackId,
            genTitle,
            genArtist,
            n,
            coverUrl = Graph.currentSongState.coverUri.value,
        ) { noteOpen = null }
    }
    val noteMeasurer = rememberTextMeasurer(cacheSize = 16)

    val activeRow by remember(rows, isSynced) {
        derivedStateOf { if (!isSynced) -1 else activeRow(rows, clock.longValue) }
    }
    val leadLine by remember(rows, isSynced) {
        derivedStateOf {
            if (!isSynced) {
                -1
            } else {
                val now = clock.longValue
                activeRow(rows, now + scrollLead(rows, now))
            }
        }
    }
    val focusLine = if (leadLine >= 0) leadLine else activeRow

    val listState = rememberLazyListState(initialFirstVisibleItemIndex = focusLine.coerceIn(0, (rows.size - 1).coerceAtLeast(0)))
    // LayoutInfo changes on every scroll frame. Observe only height here so the entire lyrics
    // list is not recomposed for every scrolling pixel.
    val viewportHeight by remember(listState) {
        derivedStateOf { listState.layoutInfo.viewportSize.height }
    }
    val keepScroll = remember(listState) { keepScrollInList(listState) }
    var browsing by remember { mutableStateOf(false) }

    val reduceMotion = rememberReduceMotion()
    val blurOk = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !reduceMotion

    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) browsing = true
        }
    }

    val currentLine by rememberUpdatedState(focusLine)
    val activeOnScreen by remember(listState) {
        derivedStateOf { listState.layoutInfo.visibleItemsInfo.any { it.index == currentLine } }
    }
    LaunchedEffect(browsing, activeOnScreen, listState.isScrollInProgress, playing) {
        if (playing && browsing && activeOnScreen && !listState.isScrollInProgress) {
            delay(600)
            browsing = false
        }
    }
    LaunchedEffect(browsing, listState.isScrollInProgress, playing) {
        if (playing && browsing && !listState.isScrollInProgress) {
            delay(5_000)
            browsing = false
        }
    }

    var run by remember { mutableStateOf(ScrollRun(0, 0f, LYRIC_SETTLE_MS)) }
    val since = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(run.id) {
        if (run.id == 0) return@LaunchedEffect
        animate(
            initialValue = 0f,
            targetValue = run.spanMs,
            animationSpec = tween(run.spanMs.toInt(), easing = LinearEasing),
        ) { value, _ -> since.floatValue = value }
    }
    var placed by remember { mutableStateOf(isSynced && focusLine >= 0) }
    LaunchedEffect(focusLine, browsing, selecting) {
        if (isSynced && !browsing && !selecting && focusLine >= 0 && focusLine in rows.indices) {
            snapshotFlow { listState.layoutInfo.viewportSize.height }.first { it > 0 }
            val visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusLine }
            when {
                !placed -> {
                    listState.scrollToItem(focusLine, scrollOffset = 0)
                    placed = true
                }
                visible != null -> {
                    val span = scrollLead(rows, clock.longValue).toInt()
                    run = ScrollRun(run.id + 1, visible.offset.toFloat(), span)
                    listState.animateScrollBy(
                        value = visible.offset.toFloat(),
                        animationSpec = tween(durationMillis = span, easing = LYRIC_EASING),
                    )
                }
                else -> listState.animateScrollToItem(focusLine, scrollOffset = 0)
            }
        }
    }

    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current
    LazyColumn(
        state = listState,
        modifier = modifier
            .nestedScroll(keepScroll)
            .fadingEdges(),
        // Each row carries GLOW_ROOM of its own inset for the halo, so the list hands that much back.
        contentPadding = PaddingValues(
            start = (Immersive.Gutter + contentPadding.calculateStartPadding(layoutDirection) - GLOW_ROOM)
                .coerceAtLeast(0.dp),
            top = contentPadding.calculateTopPadding() + 40.dp - GLOW_ROOM,
            end = (Immersive.Gutter + contentPadding.calculateEndPadding(layoutDirection) - GLOW_ROOM)
                .coerceAtLeast(0.dp),
            bottom = contentPadding.calculateBottomPadding() +
                if (isSynced) with(density) { viewportHeight.toDp() } * LAST_LINE_ROOM else 40.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        itemsIndexed(rows) { index, row ->
            PanelRow(
                index = index,
                row = row,
                synced = isSynced,
                activeRow = activeRow,
                focusLine = focusLine,
                run = run,
                since = since,
                browsing = browsing || selecting,
                blurOk = blurOk && LyricsBlurPref.on,
                glowing = blurOk,
                clock = clock,
                noteMeasurer = noteMeasurer,
                translation = translations?.getOrNull(row.sourceIndex)?.trim()?.takeIf { it.isNotEmpty() && !it.equals(row.text.trim(), ignoreCase = true) },
                romanizing = romanizing,
                duet = duet,
                onNote = notes[index]?.let { n -> { noteOpen = n } },
                onHold = if (selecting) null else notes[index]?.let { n ->
                    {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        noteOpen = n
                    }
                } ?: row.sourceIndex.takeIf { it >= 0 && !row.isGap }?.let { line ->
                    {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        vm.startSelecting(line)
                    }
                },
                selected = picked?.let { row.sourceIndex in it } == true,
                onPick = if (selecting && !row.isGap && row.sourceIndex >= 0) ({
                    if (!vm.pick(row.sourceIndex)) {
                        Toast.makeText(
                            context,
                            context.getString(R.string.lyrics_select_max, LyricsViewModel.MAX_SHARED_LINES),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }) else null,
                onSeek = { timeMs ->
                    if (selecting) return@PanelRow
                    SongPlayer.logLyricJump(timeMs)
                    head.announceJump()
                    SongPlayer.seekTo(timeMs)
                    SongPlayer.play()
                },
            )
        }
    }
}
