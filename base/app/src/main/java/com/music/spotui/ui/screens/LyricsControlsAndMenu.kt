package com.music.spotui.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.rounded.Abc
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.preferences.LyricsTranslateButtonPref
import com.music.spotui.data.preferences.isLyricsExtraSources
import com.music.spotui.data.preferences.isLyricsWordSync
import com.music.spotui.data.preferences.setLyricsExtraSources
import com.music.spotui.data.preferences.setLyricsWordSync
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.PlayPauseIcon
import com.music.spotui.ui.components.pressable

@Composable
internal fun LyricsMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    canTranslate: Boolean,
    translating: Boolean,
    onTranslate: () -> Unit,
    onReload: () -> Unit,
    canShare: Boolean,
    onShare: () -> Unit,
    canRomanize: Boolean,
    romanizing: Boolean,
    onRomanize: () -> Unit,
    canPickSource: Boolean,
    onPickSource: () -> Unit,
) {
    val context = LocalContext.current
    var extra by remember { mutableStateOf(isLyricsExtraSources(context)) }
    var words by remember { mutableStateOf(isLyricsWordSync(context)) }
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = {
                Column {
                    Text(stringResource(R.string.lyrics_word_sync_title))
                    Text(stringResource(if (words) R.string.lyrics_word_sync_on else R.string.lyrics_word_sync_off), fontSize = 12.sp, color = Color.Gray)
                }
            },
            trailingIcon = { if (words) Icon(Icons.Default.Check, contentDescription = null) },
            onClick = {
                words = !words
                setLyricsWordSync(context, words)
                LyricsApi.wordSync = words
                LyricsApi.forgetAll()
                onDismiss()
                onReload()
            },
        )
        if (canTranslate) DropdownMenuItem(
            text = { Text(stringResource(if (translating) R.string.lyrics_hide_translation else R.string.lyrics_fullscreen_context_menu_main_page_translate_lyrics_action)) },
            onClick = { onDismiss(); onTranslate() },
        )
        if (canRomanize) DropdownMenuItem(
            text = { Text(stringResource(R.string.lyrics_romanization)) },
            trailingIcon = { if (romanizing) Icon(Icons.Default.Check, contentDescription = null) },
            onClick = { onDismiss(); onRomanize() },
        )
        if (canShare) DropdownMenuItem(
            text = { Text(stringResource(R.string.lyrics_share)) },
            onClick = { onDismiss(); onShare() },
        )
        DropdownMenuItem(
            text = {
                Column {
                    Text(stringResource(R.string.lyrics_extra_title))
                    Text(stringResource(R.string.lyrics_extra_summary), fontSize = 12.sp, color = Color.Gray)
                }
            },
            trailingIcon = { if (extra) Icon(Icons.Default.Check, contentDescription = null) },
            onClick = {
                extra = !extra
                setLyricsExtraSources(context, extra)
                LyricsApi.extraSources = extra
                LyricsApi.extraSourcesOff = !extra
                onDismiss()
                onReload()
            },
        )
        if (canPickSource) DropdownMenuItem(text = { Text(stringResource(R.string.lyrics_other_source)) }, onClick = { onDismiss(); onPickSource() })
        DropdownMenuItem(text = { Text(stringResource(R.string.lyrics_reload)) }, onClick = { onDismiss(); onReload() })
    }
}

@Composable
internal fun LyricsChip(
    label: String,
    icon: Painter?,
    active: Boolean,
    loading: Boolean,
    palette: LyricsPalette,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) palette.highlight else Color.Black.copy(alpha = 0.22f))
            .clickable(enabled = !loading, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        if (loading) CircularProgressIndicator(color = palette.highlight, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
        else if (icon != null) Icon(icon, contentDescription = null, tint = if (active) palette.background else palette.highlight, modifier = Modifier.size(16.dp))
        if (loading || icon != null) Spacer(Modifier.width(6.dp))
        Text(
            label,
            color = if (active) palette.background else palette.highlight,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** Where the controls are while lines are being picked: what to do, then Cancel and Share. */
@Composable
internal fun LyricsSelectionBar(palette: LyricsPalette, canShare: Boolean, onCancel: () -> Unit, onShare: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 8.dp, bottom = 16.dp)) {
        Text(stringResource(R.string.lyrics_select_hint), color = palette.highlight.copy(alpha = 0.8f), fontSize = 13.sp, modifier = Modifier.padding(bottom = 10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LyricsChip(stringResource(R.string.cancel), null, false, false, palette, onCancel)
            Box(Modifier.graphicsLayer { alpha = if (canShare) 1f else 0.4f }) {
                LyricsChip(stringResource(R.string.lyrics_fullscreen_chip_label_share), painterResource(R.drawable.ic_share), true, false, palette) {
                    if (canShare) onShare()
                }
            }
        }
    }
}

@Composable
internal fun LyricsControls(
    palette: LyricsPalette,
    position: () -> Long,
    showTranslate: Boolean,
    translationActive: Boolean,
    translating: Boolean,
    onTranslate: () -> Unit,
    showRomanize: Boolean,
    romanizationActive: Boolean,
    onRomanize: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val durationMs = SongPlayer.getDuration().coerceAtLeast(0L)
    val playing = Graph.currentSongState.playingState.value
    Column(modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 8.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(bottom = 10.dp),
        ) {
            LyricsChip(stringResource(R.string.lyrics_fullscreen_chip_label_share), painterResource(R.drawable.ic_share), false, false, palette, onShare)
            if (LyricsTranslateButtonPref.on && (showTranslate || translationActive)) {
                LyricsChip(
                    stringResource(if (translationActive) R.string.lyrics_hide_translation else R.string.lyrics_fullscreen_chip_label_translate),
                    painterResource(R.drawable.ic_translate_lyrics),
                    translationActive,
                    translating,
                    palette,
                    onTranslate,
                )
            }
            if (showRomanize) {
                LyricsChip(
                    stringResource(R.string.lyrics_romanize),
                    rememberVectorPainter(Icons.Rounded.Abc),
                    romanizationActive,
                    false,
                    palette,
                    onRomanize,
                )
            }
        }
        LyricsSeekBar(
            progress = { if (durationMs > 0) (position().toFloat() / durationMs).coerceIn(0f, 1f) else 0f },
            color = palette.highlight,
            onSeek = { SongPlayer.seekTo((durationMs * it).toLong()) },
        )
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            LyricsElapsedText(position = position, color = palette.highlight.copy(alpha = 0.75f))
            Text(formatLyricsTime(durationMs), color = palette.highlight.copy(alpha = 0.75f), fontSize = 12.sp)
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(top = 4.dp)
                .size(60.dp)
                .clip(CircleShape)
                .background(palette.highlight)
                .pressable(0.92f) { if (SongPlayer.isPlaying()) SongPlayer.pause() else SongPlayer.play() },
        ) {
            PlayPauseIcon(
                playing = playing,
                contentDescription = if (playing) stringResource(R.string.content_description_pause_button) else stringResource(R.string.content_description_play_button),
                tint = palette.background,
                modifier = Modifier.size(30.dp),
            )
        }
    }
}

@Composable
private fun LyricsElapsedText(position: () -> Long, color: Color) {
    val pos by remember(position) { derivedStateOf { position() / 1000L } }
    Text(formatLyricsTime(pos * 1000L), color = color, fontSize = 12.sp)
}

@Composable
private fun LyricsSeekBar(progress: () -> Float, color: Color, onSeek: (Float) -> Unit) {
    val widthPx = remember { floatArrayOf(1f) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val dragState = rememberDraggableState { delta -> dragValue = (dragValue + delta / widthPx[0]).coerceIn(0f, 1f) }
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(24.dp)
            .graphicsLayer()
            .onSizeChanged { widthPx[0] = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(Unit) {
                detectTapGestures { onSeek((it.x / widthPx[0]).coerceIn(0f, 1f)) }
            }
            .draggable(
                state = dragState,
                orientation = Orientation.Horizontal,
                onDragStarted = { dragging = true; dragValue = progress() },
                onDragStopped = { dragging = false; onSeek(dragValue) },
            ),
    ) {
        val value = if (dragging) dragValue else progress()
        val h = 3.dp.toPx()
        val y = size.height / 2f
        drawRoundRect(color.copy(alpha = 0.3f), Offset(0f, y - h / 2), Size(size.width, h), CornerRadius(h / 2))
        drawRoundRect(color, Offset(0f, y - h / 2), Size(size.width * value, h), CornerRadius(h / 2))
        drawCircle(color, radius = 6.dp.toPx(), center = Offset(size.width * value, y))
    }
}

private fun formatLyricsTime(timeMs: Long): String {
    val totalSeconds = timeMs.coerceAtLeast(0L) / 1000L
    return "%d:%02d".format(totalSeconds / 60L, totalSeconds % 60L)
}
