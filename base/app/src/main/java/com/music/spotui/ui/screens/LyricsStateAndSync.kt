package com.music.spotui.ui.screens

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.SystemClock
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.myspoti.engine.R
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.entity.LyricWord
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.preferences.LyricsKeepAwakePref
import com.music.spotui.di.Graph
import com.music.spotui.di.Haptics
import com.music.spotui.di.OutputLag
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.UserTouch
import com.music.spotui.ui.components.rememberFrameClock
import com.music.spotui.ui.viewmodel.LyricsViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** The three colours of a lyrics view: background, upcoming text, sung / current text. */
internal data class LyricsPalette(val background: Color, val text: Color, val highlight: Color)

internal fun paletteFor(lyrics: Lyrics?, accent: Color): LyricsPalette {
    lyrics?.colors?.let { c ->
        val hi = Color(c.highlight)
        var bg = Color(c.background)
        var step = 0
        while (contrast(hi, bg) < MIN_CONTRAST && step < 8) {
            bg = lerp(bg, if (hi.luminance() > 0.5f) Color.Black else Color.White, 0.12f)
            step++
        }
        val text = Color(c.text).let { t -> if (contrast(t.copy(alpha = 1f), bg) < 1.8f) hi.copy(alpha = 0.55f) else t }
        return LyricsPalette(bg, text, hi)
    }
    val bg = lerp(accent, Color.Black, 0.15f)
    val text = if (bg.luminance() > 0.35f) Color.Black.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.72f)
    return LyricsPalette(bg, text, Color.White)
}

/** WCAG contrast ratio of two colours (1 = the same, 21 = black on white). */
private fun contrast(a: Color, b: Color): Float {
    val la = a.luminance()
    val lb = b.luminance()
    return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
}

/** What the sung (and karaoke) words need against the background to read at a glance. */
private const val MIN_CONTRAST = 3.2f

/** Playback position, re-read on every frame while playing (smooth word highlight). */
@Composable
internal fun rememberPosition(running: Boolean): () -> Long {
    val frame = rememberFrameClock(running, fps = 30)
    return remember(frame) {
        { frame.value; (SongPlayer.getCurrentPosition() - OutputLag.ms()).coerceAtLeast(0L) }
    }
}

/**
 * How early a line turns current and a word lights, the same for both: words lit only when sung,
 * after their line had turned current early, looked late next to line-timed lyrics (reported).
 */
internal const val LINE_LEAD_MS = 150L

internal fun activeIndexFor(lyrics: Lyrics, positionMs: Long): Int {
    if (!lyrics.synced) return -1
    var lo = 0
    var hi = lyrics.lines.size - 1
    var found = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (lyrics.lines[mid].timeMs <= positionMs + LINE_LEAD_MS) { found = mid; lo = mid + 1 } else hi = mid - 1
    }
    return found
}

/**
 * How many characters of a word-timed line are lit at [p] (ms): each word lights up whole the
 * moment it is sung (asked for instead of a fill sliding through the words).
 */
internal fun sungChars(words: List<LyricWord>, starts: List<Int>, p: Long): Float {
    var out = 0f
    for (i in words.indices) {
        if (p < words[i].startMs) break
        out = (starts[i] + words[i].text.length).toFloat()
    }
    return out
}

internal fun lineState(lyrics: Lyrics, index: Int, active: Int): Int = when {
    !lyrics.synced -> 2
    index < active -> -1
    index == active -> 0
    else -> 1
}

/** Seek to a tapped synced line and make sure we're playing. */
internal fun jumpTo(timeMs: Long) {
    Haptics.click()
    SongPlayer.logLyricJump(timeMs)
    SongPlayer.seekTo(timeMs)
    if (!SongPlayer.isPlaying()) SongPlayer.play()
}

internal fun shareLyrics(context: Context, title: String, artist: String, line: String?) {
    val id = SongPlayer.currentTrackId
    val text = buildString {
        if (!line.isNullOrBlank() && line != "♪") append("« ").append(line).append(" »\n")
        append(title).append(" · ").append(artist)
        if (id.isNotBlank()) append("\nhttps://open.spotify.com/track/").append(id)
    }
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, context.getString(R.string.lyrics_share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@Composable
internal fun rememberLyricsState(vm: LyricsViewModel, title: String, artist: String, hold: Boolean = false): LyricsViewModel.State {
    val playingUri = SongPlayer.nowPlaying.value.uri
    val sources by LyricsApi.sourcesTick.collectAsState()
    var seen by remember { mutableStateOf(sources) }
    LaunchedEffect(title, artist, playingUri, SongPlayer.currentTrackId, sources, hold) {
        if (hold) return@LaunchedEffect
        val again = seen != sources
        seen = sources
        SongPlayer.currentLyricsTrack()?.let { vm.load(it, force = again) }
    }
    return vm.state.collectAsState().value
}

/**
 * The screen stays on while [active] (the lyrics shown and the song playing), unless turned off in
 * the settings ([LyricsKeepAwakePref]). Both looks. For [LYRICS_AWAKE_MS] after the last touch,
 * or with no limit while the phone charges.
 */
@Composable
internal fun KeepScreenOnForLyrics(active: Boolean) {
    val view = LocalView.current
    val on = active && LyricsKeepAwakePref.on
    LaunchedEffect(view, on) {
        if (!on) return@LaunchedEffect
        val battery = view.context.getSystemService(BatteryManager::class.java)
        try {
            while (true) {
                val charging = runCatching { battery?.isCharging == true }.getOrDefault(false)
                val touchedAt = UserTouch.lastAt.value
                val left = LYRICS_AWAKE_MS - (SystemClock.uptimeMillis() - touchedAt)
                view.keepScreenOn = charging || left > 0
                withTimeoutOrNull(if (!charging && left > 0) left else LYRICS_AWAKE_RECHECK_MS) {
                    UserTouch.lastAt.first { it != touchedAt }
                }
            }
        } finally {
            view.keepScreenOn = false
        }
    }
}

/** The lyrics keep the screen on this long after the last touch (see [KeepScreenOnForLyrics]). */
private const val LYRICS_AWAKE_MS = 10 * 60_000L

/** How often a kept screen looks whether the phone was put on or off its charger. */
private const val LYRICS_AWAKE_RECHECK_MS = 60_000L

/**
 * Keeps the active line about a third down the view, like Spotify. A manual scroll
 * pauses the follow for 3 s.
 */
@Composable
internal fun AutoFollow(listState: LazyListState, activeIndex: Int, offsetPx: Int, enabled: Boolean) {
    var userScrollAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start || it is DragInteraction.Stop) userScrollAt = System.currentTimeMillis()
        }
    }
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(activeIndex, enabled) {
        if (!enabled || activeIndex < 0) return@LaunchedEffect
        if (!placed) { placed = true; listState.scrollToItem(activeIndex, -offsetPx); return@LaunchedEffect }
        val wait = 3000 - (System.currentTimeMillis() - userScrollAt)
        if (wait > 0) delay(wait)
        listState.animateScrollToItem(activeIndex, -offsetPx)
    }
}

/**
 * Fade + small rise of one part of the screen while the container settles. [reveal] is the
 * open progress (0..1), read in the draw phase only: nothing recomposes per frame.
 */
internal fun Modifier.revealIn(reveal: (() -> Float)?, start: Float, riseDp: Float, span: Float = 0.3f): Modifier =
    if (reveal == null) this else graphicsLayer {
        val a = ((reveal() - start) / span).coerceIn(0f, 1f)
        alpha = a
        translationY = (1f - a) * riseDp.dp.toPx()
    }

/**
 * The line being sung and the one after it, for the picture-in-picture window ([SongPip]): both
 * null while the song has no synced lyrics (or none were found).
 */
@Composable
internal fun rememberPipLyricLines(title: String, artist: String): Pair<String?, String?> {
    val state = rememberLyricsState(viewModel(), title, artist)
    val l = (state as? LyricsViewModel.State.Loaded)?.lyrics?.takeIf { it.synced } ?: return null to null
    val position = rememberPosition(Graph.currentSongState.playingState.value)
    val active by remember(l) { derivedStateOf { activeIndexFor(l, position()) } }
    val now = l.lines.getOrNull(active)?.text?.takeIf { it.isNotBlank() }
    val next = ((active + 1).coerceAtLeast(0) until l.lines.size).firstNotNullOfOrNull { i -> l.lines[i].text.takeIf { it.isNotBlank() } }
    return now to next
}
