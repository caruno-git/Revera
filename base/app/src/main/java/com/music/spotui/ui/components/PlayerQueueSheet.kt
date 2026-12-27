package com.music.spotui.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.navigation.isImmersive
import com.music.spotui.ui.screens.ExplicitBadge
import com.music.spotui.ui.screens.SmartShuffle
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.launch

internal val QueueRowHeight = 64.dp
private val QueueActionShape = RoundedCornerShape(8.dp)

/**
 * The ground of a queue row at rest: the sheet's own colour, nothing on the Immersive glass
 * sheet (an opaque row there is a dark stripe across the glass).
 */
internal val QueueRowGround: Color
    @Composable get() = if (isImmersive()) Color.Transparent else ClassicSheetBackground

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QueueSheetContent(contextName: String, onDismiss: () -> Unit) {
    val q by SongPlayer.engineQueue
    val state = Graph.currentSongState
    val playing = state.playingState.value
    val shuffle = state.shuffle.value
    var showTimer by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    if (showTimer) SleepTimerSheet { showTimer = false }

    // The queue rows are all ONE LazyColumn item, so a drag can only scroll the sheet
    // through this state.
    val listState = rememberLazyListState()

    LookSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = ClassicSheetBackground,
    ) {
        Column(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.92f).navigationBarsPadding()) {
            Row(verticalAlignment = Alignment.Top, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.action_queue_label),
                        color = AppText,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (contextName.isNotBlank()) {
                        Row(modifier = Modifier.padding(top = 4.dp)) {
                            Text(stringResource(R.string.playing_on), color = AppText.copy(alpha = 0.7f), fontSize = 14.sp)
                            Text(contextName, color = AppText, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp)) {
                        Icon(activeDeviceIcon(), contentDescription = null, tint = AppAccent, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(activeDeviceLabel(), color = AppAccent, fontSize = 13.sp)
                    }
                }
                QueuePillButton(if (editing) "OK" else stringResource(R.string.curation_actions_edit_button_title)) {
                    editing = !editing
                }
            }
            LazyColumn(state = listState, modifier = Modifier.weight(1f)) {
                q.current?.let { cur ->
                    item(key = "current") {
                        QueueSheetRow(
                            song = cur,
                            current = true,
                            trailing = {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(AppText)
                                        .clickable { if (playing) SongPlayer.pause() else SongPlayer.play() },
                                ) {
                                    Icon(
                                        if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = if (playing) stringResource(R.string.content_description_pause_button)
                                        else stringResource(R.string.content_description_play_button),
                                        tint = AppBackground,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            },
                            onClick = {},
                        )
                    }
                }
                item(key = "queue") { PlayerQueueList(q, contextName, editing, listState) }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                QueueAction(Icons.Default.Shuffle, stringResource(R.string.play_mode_item_shuffle_title), shuffle, Modifier.weight(1f)) {
                    SongPlayer.setShuffle(!shuffle)
                    state.shuffle.value = !shuffle
                }
                val mode = SongPlayer.repeatMode.value
                QueueAction(
                    when (mode) {
                        2 -> Icons.Default.RepeatOne
                        3 -> RepeatIcons.once
                        else -> Icons.Default.Repeat
                    },
                    stringResource(R.string.np_content_desc_repeat),
                    mode != 0,
                    Modifier.weight(1f),
                ) { SongPlayer.cycleRepeat() }
                QueueAction(
                    Icons.Outlined.Timer,
                    stringResource(R.string.np_content_desc_sleep_timer),
                    SongPlayer.sleepEndsAt.value != null,
                    Modifier.weight(1f),
                ) { showTimer = true }
            }
        }
    }
}

@Composable
private fun QueuePillButton(label: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(ClassicPillShape)
            .background(tone(0xFF3E3E3E))
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 8.dp),
    ) { Text(label, color = AppText, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
}

/** Swipe a queue row from right to left to remove it (red strip, haptic tick at the threshold). */
@Composable
internal fun SwipeLeftToRemove(enabled: Boolean, onRemove: () -> Unit, content: @Composable () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    // 40 % of the row (at least 110 dp): a slanted scroll of the sheet took songs out of the queue.
    var rowWidth by remember { mutableFloatStateOf(0f) }
    val minimum = with(LocalDensity.current) { 110.dp.toPx() }
    val threshold = maxOf(minimum, rowWidth * 0.4f)
    val offset = remember { Animatable(0f) }
    var armed by remember { mutableStateOf(false) }
    // The offset moves every drag and spring frame: read it through derived state so only the
    // strip appearing and the row coming to rest, not the whole row, recompose.
    val revealed by remember(offset) { derivedStateOf { offset.value < 0f } }
    val atRest by remember(offset) { derivedStateOf { offset.value == 0f } }
    Box(modifier = Modifier.fillMaxWidth().onSizeChanged { rowWidth = it.width.toFloat() }) {
        if (revealed) {
            Box(
                contentAlignment = Alignment.CenterEnd,
                modifier = Modifier.matchParentSize().background(if (armed) Color(0xFFE22134) else Color(0xFF7A1F1F)),
            ) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = stringResource(R.string.aligned_curation_first_save_default_row_remove_action_description),
                    tint = AppText,
                    modifier = Modifier.padding(end = 24.dp).size(24.dp),
                )
            }
        }
        Box(
            modifier = Modifier
                .graphicsLayer { translationX = offset.value }
                // Opaque once it slides, to cover the red strip it uncovers.
                .background(if (atRest) QueueRowGround else ClassicSheetBackground)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            if (armed) {
                                scope.launch {
                                    offset.animateTo(-size.width.toFloat())
                                    onRemove()
                                    offset.snapTo(0f)
                                }
                            } else {
                                scope.launch { offset.animateTo(0f) }
                            }
                            armed = false
                        },
                        onDragCancel = {
                            armed = false
                            scope.launch { offset.animateTo(0f) }
                        },
                    ) { change, dx ->
                        change.consume()
                        val next = (offset.value + dx).coerceIn(-size.width.toFloat(), 0f)
                        scope.launch { offset.snapTo(next) }
                        val nowArmed = -next >= threshold
                        if (nowArmed && !armed) haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                        armed = nowArmed
                    }
                },
        ) { content() }
    }
}

@Composable
internal fun QueueSheetHeader(text: String) {
    Text(
        text,
        color = AppText,
        fontSize = 15.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(horizontal = 20.dp),
    )
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun QueueSheetRow(
    song: SongsModel,
    current: Boolean,
    leading: @Composable () -> Unit = {},
    trailing: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val rec = SmartShuffle.isRecommendation(song.spotifyTrackId)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(QueueRowHeight)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp),
    ) {
        leading()
        GlideImage(
            model = song.coverUri,
            contentDescription = "",
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(48.dp).clip(ClassicCoverShape4),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (current) {
                    Icon(Icons.Default.Equalizer, contentDescription = null, tint = AppAccent, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    song.title,
                    color = if (current) AppAccent else AppText,
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                // Mixed in by smart shuffle: marked, as in the official app, not taken for one of the playlist's songs.
                if (rec) {
                    Icon(
                        Icons.Outlined.AutoAwesome,
                        contentDescription = stringResource(R.string.smart_shuffle_recommended),
                        tint = AppAccent,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                }
                if (song.explicit) {
                    ExplicitBadge()
                    Spacer(Modifier.width(6.dp))
                }
                Text(song.singer, color = AppText.copy(alpha = 0.7f), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (rec) {
            Icon(
                Icons.Outlined.AddCircleOutline,
                contentDescription = stringResource(R.string.smart_shuffle_add),
                tint = AppText,
                modifier = Modifier
                    .padding(end = 12.dp)
                    .size(26.dp)
                    .clip(CircleShape)
                    .clickable { SmartShuffle.keep(context, song) },
            )
        }
        trailing()
    }
}

@Composable
private fun QueueAction(
    icon: ImageVector,
    label: String,
    active: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(QueueActionShape)
            .background(tone(0xFF3E3E3E))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
    ) {
        Icon(icon, contentDescription = null, tint = if (active) AppAccent else AppText, modifier = Modifier.size(26.dp))
        Spacer(Modifier.height(4.dp))
        Text(
            label,
            color = if (active) AppAccent else AppText,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
