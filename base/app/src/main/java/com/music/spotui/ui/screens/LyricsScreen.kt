package com.music.spotui.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.myspoti.engine.R
import com.music.spotui.data.api.GeniusMeaning
import com.music.spotui.data.preferences.LyricsRomanizationPref
import com.music.spotui.data.preferences.getLyricTranslateLang
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.AboutSheet
import com.music.spotui.ui.components.LyricsSourceSheet
import com.music.spotui.ui.components.NoteSheet
import com.music.spotui.ui.components.SkeletonLyrics
import com.music.spotui.ui.components.notesByLine
import com.music.spotui.ui.components.readerLanguage
import com.music.spotui.ui.components.rememberLyricsAppearance
import com.music.spotui.ui.components.shareLyricLines
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.viewmodel.LyricsViewModel
import java.util.Locale

/** Full-screen lyrics (Spotify's "Lyrics" view). [reveal] drives the staggered entrance, null = all shown. */
@Composable
fun LyricsScreen(
    title: String,
    artist: String,
    album: String,
    accentColor: Color,
    onClose: () -> Unit,
    reveal: (() -> Float)? = null,
) {
    val context = LocalContext.current
    val vm: LyricsViewModel = viewModel()
    val state = rememberLyricsState(vm, title, artist)
    val lyrics = (state as? LyricsViewModel.State.Loaded)?.lyrics
    val palette = remember(lyrics, accentColor) { paletteFor(lyrics, accentColor) }
    val bgState = animateColorAsState(palette.background, tween(300), label = "lyricsBg")
    val playing = Graph.currentSongState.playingState.value
    val position = rememberPosition(playing)
    KeepScreenOnForLyrics(playing && lyrics != null)
    val targetLanguage = getLyricTranslateLang(context).ifBlank { Locale.getDefault().language.ifBlank { "en" } }
    var menu by remember { mutableStateOf(false) }
    var sourcesOpen by remember { mutableStateOf(false) }
    val selecting by vm.selecting.collectAsState()
    val picked by vm.picked.collectAsState()
    BackHandler(enabled = selecting) { vm.stopSelecting() }
    DisposableEffect(Unit) { onDispose { vm.stopSelecting() } }
    val lang = readerLanguage()
    val trackId = SongPlayer.nowPlaying.value.uri.substringAfterLast(':')
    val meaning = GeniusMeaning.currentFor(trackId)
    var meaningOpen by remember { mutableStateOf(false) }
    var noteOpen by remember { mutableStateOf<Int?>(null) }
    val haptics = LocalHapticFeedback.current
    val hintPrefs = remember { context.getSharedPreferences("lyrics", Context.MODE_PRIVATE) }
    var hintSeen by remember { mutableStateOf(hintPrefs.getBoolean("genius_hold_hint_seen", false)) }
    LaunchedEffect(trackId, title, artist) {
        if (meaning == null) GeniusMeaning.prefetch(trackId, title, artist, lang)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind { drawRect(bgState.value, alpha = if (reveal == null) 1f else (reveal() / 0.08f).coerceIn(0f, 1f)) }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp).revealIn(reveal, 0.3f, 8f),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(48.dp).clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClose,
                ),
            ) {
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = stringResource(R.string.lyrics_fullscreen_close_button_readout_value), tint = palette.highlight, modifier = Modifier.size(32.dp))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                Text(title, color = palette.highlight, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(artist, color = palette.highlight.copy(alpha = 0.75f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            meaning?.takeIf { !it.about.isNullOrBlank() }?.let { m ->
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(48.dp).clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { meaningOpen = true },
                ) {
                    Icon(Icons.Outlined.Lightbulb, contentDescription = stringResource(R.string.lyrics_meaning_title), tint = palette.highlight)
                }
                if (meaningOpen) AboutSheet(m, palette.background) { meaningOpen = false }
            }
            Box {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(48.dp).clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { menu = true },
                ) {
                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.content_description_context_menu), tint = palette.highlight)
                }
                LyricsMenu(
                    expanded = menu,
                    onDismiss = { menu = false },
                    canTranslate = state is LyricsViewModel.State.Loaded,
                    translating = (state as? LyricsViewModel.State.Loaded)?.showTranslation == true,
                    onTranslate = { vm.toggleTranslation(targetLanguage) },
                    onReload = { SongPlayer.currentLyricsTrack()?.let { vm.load(it, force = true) } },
                    canShare = state is LyricsViewModel.State.Loaded,
                    onShare = { vm.startSelecting() },
                    canRomanize = lyrics?.hasRomanization == true,
                    romanizing = LyricsRomanizationPref.on,
                    onRomanize = { LyricsRomanizationPref.set(context, !LyricsRomanizationPref.on) },
                    canPickSource = state !is LyricsViewModel.State.Loading,
                    onPickSource = { sourcesOpen = true },
                )
            }
        }

        if (sourcesOpen) LyricsSourceSheet(onDismiss = { sourcesOpen = false }, vm = vm)

        when (state) {
            is LyricsViewModel.State.Loading ->
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    SkeletonLyrics(palette.highlight)
                }
            is LyricsViewModel.State.NotFound ->
                Box(Modifier.weight(1f).fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.lyrics_fullscreen_no_lyrics_error_version_two), color = palette.highlight, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            is LyricsViewModel.State.Loaded -> {
                val loadedLyrics = state.lyrics
                noteOpen?.let { n -> if (meaning != null) NoteSheet(meaning, n, palette.background) { noteOpen = null } }
                Crossfade(
                    targetState = loadedLyrics,
                    animationSpec = tween(450),
                    label = "lyricsSwap",
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) { currentLyrics ->
                    val active by remember(currentLyrics) { derivedStateOf { activeIndexFor(currentLyrics, position()) } }
                    val notes = remember(currentLyrics, meaning) { meaning?.let { info -> notesByLine(info, currentLyrics.lines.map { it.text }) }.orEmpty() }
                    val listState = rememberLazyListState()
                    val duet = currentLyrics.hasDuet
                    val romanizing = LyricsRomanizationPref.on && currentLyrics.hasRomanization
                    val lineFontSize = 24.sp * rememberLyricsAppearance().scale
                    val staggerBase = remember(currentLyrics) { (active - 4).coerceAtLeast(0) }
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val offsetPx = with(LocalDensity.current) { (maxHeight * 0.28f).roundToPx() }
                        AutoFollow(listState, active, offsetPx, enabled = currentLyrics.synced && !selecting)
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(24.dp, 8.dp, 24.dp, 48.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            if (notes.isNotEmpty() && !hintSeen) item(key = "genius-hint", contentType = "note") {
                                Text(
                                    stringResource(R.string.lyrics_meaning_hint),
                                    color = palette.highlight.copy(alpha = 0.8f),
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(bottom = 8.dp).revealIn(reveal, 0.35f, 22f),
                                )
                            }
                            if (!currentLyrics.synced) item(key = "unsynced-note", contentType = "note") {
                                Text(
                                    stringResource(R.string.lyrics_fullscreen_unsynced),
                                    color = palette.highlight.copy(alpha = 0.8f),
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(bottom = 8.dp).revealIn(reveal, 0.35f, 22f),
                                )
                            }
                            itemsIndexed(currentLyrics.lines, key = { i, _ -> i }, contentType = { _, _ -> "lyric_line" }) { i, line ->
                                LyricLineText(
                                    line = line,
                                    state = lineState(currentLyrics, i, active),
                                    palette = palette,
                                    fontSize = lineFontSize,
                                    position = position,
                                    translation = if (state.showTranslation) state.translations?.getOrNull(i) else null,
                                    romanization = if (romanizing) line.romanization?.trim()?.takeIf { it.isNotEmpty() && !it.equals(line.text.trim(), ignoreCase = true) } else null,
                                    duet = duet,
                                    onTap = if (selecting) ({ _ ->
                                        if (!vm.pick(i)) Toast.makeText(context, context.getString(R.string.lyrics_select_max, LyricsViewModel.MAX_SHARED_LINES), Toast.LENGTH_SHORT).show()
                                    }) else if (currentLyrics.synced) ({ jumpTo(it) }) else null,
                                    annotated = i in notes,
                                    onHold = if (selecting) null else notes[i]?.let { n ->
                                        {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            noteOpen = n
                                            if (!hintSeen) { hintSeen = true; hintPrefs.edit().putBoolean("genius_hold_hint_seen", true).apply() }
                                        }
                                    } ?: {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        vm.startSelecting(i)
                                    },
                                    selected = picked?.let { i in it } == true,
                                    modifier = Modifier.revealIn(reveal, 0.35f + 0.045f * (i - staggerBase).coerceIn(0, 8), 22f),
                                )
                            }
                            currentLyrics.provider?.let { p ->
                                item(key = "provider", contentType = "provider") {
                                    Text(
                                        stringResource(R.string.lyrics_credential_note, p),
                                        color = palette.highlight.copy(alpha = 0.8f),
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(top = 24.dp).revealIn(reveal, 0.71f, 22f),
                                    )
                                }
                            }
                        }
                    }
                }
                if (selecting) LyricsSelectionBar(
                    palette = palette,
                    canShare = picked != null,
                    onCancel = { vm.stopSelecting() },
                    onShare = { picked?.let { shareLyricLines(context, loadedLyrics, it, title, artist); vm.stopSelecting() } },
                ) else LyricsControls(
                    palette = palette,
                    position = position,
                    showTranslate = true,
                    translationActive = state.showTranslation,
                    translating = state.translating && state.translationRequested,
                    onTranslate = { vm.toggleTranslation(targetLanguage) },
                    showRomanize = loadedLyrics.hasRomanization,
                    romanizationActive = LyricsRomanizationPref.on,
                    onRomanize = { LyricsRomanizationPref.set(context, !LyricsRomanizationPref.on) },
                    onShare = { shareLyrics(context, title, artist, loadedLyrics.lines.getOrNull(activeIndexFor(loadedLyrics, position()))?.text) },
                    modifier = Modifier.revealIn(reveal, 0.5f, 16f, span = 0.5f),
                )
            }
        }
    }
}

/** Height of the lines window in the Now Playing card. */
private val CARD_LINES_HEIGHT = 296.dp

/**
 * The lyrics card in the Now Playing scroll. Hidden while loading and when the
 * track has no lyrics, as in the official app.
 */
@Composable
fun InlineLyrics(
    title: String,
    artist: String,
    album: String,
    accentColor: Color,
    onExpand: () -> Unit,
) {
    val context = LocalContext.current
    val vm: LyricsViewModel = viewModel()
    val state = vm.state.collectAsState().value
    val s = state as? LyricsViewModel.State.Loaded ?: return
    val l = s.lyrics
    val palette = remember(l, accentColor) { paletteFor(l, accentColor) }
    val position = rememberPosition(Graph.currentSongState.playingState.value)
    val active by remember(l) { derivedStateOf { activeIndexFor(l, position()) } }
    val listState = rememberLazyListState()
    val inlineFontSize = 22.sp * rememberLyricsAppearance().scale
    LaunchedEffect(active, l) {
        if (l.synced && active >= 0) listState.animateScrollToItem((active - 1).coerceAtLeast(0))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 8.dp, 16.dp, 40.dp)
            .onGloballyPositioned { LyricsCardAnchor.coords = it }
            .clip(RoundedCornerShape(12.dp))
            .background(palette.background)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onExpand() }
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                stringResource(if (l.uncapped) R.string.lyrics_card_title else R.string.lyrics_card_title_preview),
                color = palette.highlight,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            CardIconButton(
                description = stringResource(R.string.lyrics_share),
                icon = { Icon(painterResource(R.drawable.ic_share), null, tint = palette.highlight, modifier = Modifier.size(16.dp)) },
            ) {
                shareLyrics(context, title, artist, l.lines.getOrNull(active)?.text)
            }
            Spacer(Modifier.width(8.dp))
            CardIconButton(
                description = stringResource(R.string.lyrics_fullscreen),
                icon = { Icon(Icons.Default.OpenInFull, null, tint = palette.highlight, modifier = Modifier.size(16.dp)) },
                onClick = onExpand,
            )
        }
        Spacer(Modifier.height(12.dp))
        LazyColumn(
            state = listState,
            userScrollEnabled = false,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth().height(CARD_LINES_HEIGHT),
        ) {
            itemsIndexed(l.lines, key = { i, _ -> i }, contentType = { _, _ -> "lyric_line" }) { i, line ->
                LyricLineText(
                    line = line,
                    state = lineState(l, i, active),
                    palette = palette,
                    fontSize = inlineFontSize,
                    position = position,
                    translation = null,
                    onTap = null,
                    duet = l.hasDuet,
                )
            }
        }
        if (!l.uncapped) {
            Spacer(Modifier.height(16.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(palette.highlight)
                    .clickable { onExpand() }
                    .padding(16.dp, 8.dp),
            ) {
                Text(stringResource(R.string.lyrics_card_show_lyrics_button), color = palette.background, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun CardIconButton(description: String, icon: @Composable () -> Unit, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.25f))
            .semantics { contentDescription = description }
            .clickable(onClick = onClick),
    ) { icon() }
}

/** The inline card's layout node, so the full screen can grow out of it and fold back into it. */
private object LyricsCardAnchor { var coords: LayoutCoordinates? = null }

/** The visible part of the container: a rounded rectangle that moves from the card to the screen. */
private class LyricsWindow(private val rect: Rect, private val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(rect, CornerRadius(radius)))
}

private val CARD_CORNER = 12.dp

/**
 * Hosts [LyricsScreen] as a container transform: the screen is laid out once at full size and
 * revealed through a window that grows from the inline card's bounds (position, size, corner
 * radius, same colour) to the whole page, while its lines rise in staggered; closing plays
 * it backwards into the card. Only graphicsLayer / draw state moves per frame, no recomposition.
 * Without a visible card (scrolled away) it slides up as it always did.
 */
@Composable
fun LyricsOverlay(
    visible: Boolean,
    title: String,
    artist: String,
    album: String,
    accentColor: Color,
    onClose: () -> Unit,
) {
    val progress = remember { Animatable(0f) }
    var mounted by remember { mutableStateOf(false) }
    var from by remember { mutableStateOf<Rect?>(null) }
    val host = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val reduce = rememberReduceMotion()

    fun cardRect(): Rect? {
        val h = host[0]?.takeIf { it.isAttached } ?: return null
        val card = LyricsCardAnchor.coords?.takeIf { it.isAttached } ?: return null
        val r = h.localBoundingBoxOf(card, clipBounds = false)
        val screen = Rect(0f, 0f, h.size.width.toFloat(), h.size.height.toFloat())
        val seen = r.intersect(screen)
        return if (r.height > 0f && seen.height >= r.height * 0.4f && seen.width > 0f) r else null
    }

    LaunchedEffect(visible) {
        if (visible) {
            from = cardRect()
            mounted = true
            val spec = if (from != null) tween<Float>(560, easing = FastOutSlowInEasing) else tween(250, easing = EaseOut)
            if (reduce) progress.snapTo(1f) else progress.animateTo(1f, spec)
        } else if (mounted) {
            if (from != null) cardRect()?.let { from = it }
            val spec = if (from != null) tween<Float>(470, easing = FastOutSlowInEasing) else tween(200, easing = EaseOut)
            if (reduce) progress.snapTo(0f) else progress.animateTo(0f, spec)
            mounted = false
        }
    }

    Box(Modifier.fillMaxSize().onGloballyPositioned { host[0] = it }) {
        if (!mounted) return@Box
        val window = from
        val cornerPx = with(LocalDensity.current) { CARD_CORNER.toPx() }
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val p = progress.value
                if (window == null) {
                    translationY = (1f - p) * size.height
                } else if (p < 1f) {
                    shape = LyricsWindow(
                        Rect(
                            window.left * (1f - p),
                            window.top * (1f - p),
                            window.right + (size.width - window.right) * p,
                            window.bottom + (size.height - window.bottom) * p,
                        ),
                        cornerPx * (1f - p),
                    )
                    clip = true
                } else {
                    clip = false
                }
            },
        ) {
            LyricsScreen(
                title = title,
                artist = artist,
                album = album,
                accentColor = accentColor,
                onClose = onClose,
                reveal = if (window == null) null else ({ progress.value }),
            )
        }
    }
}
