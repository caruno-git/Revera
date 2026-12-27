/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun DesktopQueuePanel(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
    showCloseButton: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val state by remember(services.playback) {
        services.playback.playback
            .map { Triple(it.currentTrack, it.queue, it.queueIndex) }
            .distinctUntilChanged()
    }.collectAsState(initial = services.playback.playback.value.let { Triple(it.currentTrack, it.queue, it.queueIndex) })
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val slotStridePx = with(density) { (QUEUE_ROW_HEIGHT + QUEUE_ROW_SPACING).toPx() }

    val queue = state.second
    val currentIndex = state.third
    val currentTrack = state.first
    val upNextStart = if (currentIndex in queue.indices) currentIndex + 1 else 0
    val upNext = if (upNextStart in queue.indices) queue.subList(upNextStart, queue.size) else emptyList()
    val previousTracks = if (currentIndex > 0 && currentIndex in queue.indices) {
        queue.subList(0, currentIndex)
    } else {
        emptyList()
    }

    var draggingLocalIdx by remember { mutableStateOf<Int?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var showPrevious by remember { mutableStateOf(false) }

    val currentUpNextSize by rememberUpdatedState(upNext.size)
    val currentUpNextStart by rememberUpdatedState(upNextStart)

    LaunchedEffect(upNext.size, upNextStart) {
        val active = draggingLocalIdx
        if (active != null && active !in upNext.indices) {
            draggingLocalIdx = null
            dragOffsetY = 0f
        }
    }

    val activeDragIdx = draggingLocalIdx
    val targetLocalIdx = if (activeDragIdx != null && upNext.isNotEmpty() && slotStridePx > 0f) {
        (activeDragIdx + (dragOffsetY / slotStridePx).roundToInt()).coerceIn(0, upNext.lastIndex)
    } else {
        null
    }

    val subtitle = when (queue.size) {
        0 -> s.t("panel.queue_empty")
        1 -> s.t("hero.track_one")
        else -> s.tf("hero.track_many", queue.size)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent),
    ) {
        DesktopDrawerHeader(
            title = s.t("panel.queue_title"),
            subtitle = subtitle,
            showCloseButton = false,
            actions = {
                TextButton(
                    onClick = { scope.launch { services.playback.clearQueue() } },
                    enabled = queue.isNotEmpty(),
                    modifier = if (queue.isNotEmpty()) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier,
                ) {
                    Text(
                        text = s.t("panel.queue_clear"),
                        color = if (queue.isNotEmpty()) palette.textSecondary else palette.textMuted.copy(alpha = 0.5f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (showCloseButton) {
                    DesktopIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = s.t("panel.close"),
                        onClick = { navigator.closeRightPanel() },
                        size = 30.dp,
                        iconSize = 18.dp,
                    )
                }
            },
        )

        if (queue.isEmpty() && currentTrack == null) {
            QueueEmptyState(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )
        } else {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(QUEUE_ROW_SPACING),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (currentTrack != null) {
                        item(key = "header-now-playing") {
                            QueueSectionLabel(label = s.t("panel.queue_now_playing"))
                        }
                        item(key = "now-playing-${currentTrack.id}") {
                            NowPlayingQueueCard(track = currentTrack, services = services)
                        }
                    }

                    item(key = "header-up-next") {
                        Spacer(Modifier.height(10.dp))
                        val nextLabel = s.t("panel.queue_next_up")
                        QueueSectionLabel(
                            label = if (upNext.isEmpty()) nextLabel else "$nextLabel (${upNext.size})",
                        )
                    }

                    if (upNext.isEmpty()) {
                        item(key = "up-next-empty") {
                            Text(
                                text = "Nothing queued after the current track. Play an album, playlist, or enqueue tracks from search.",
                                color = palette.textMuted,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp),
                            )
                        }
                    } else {
                        items(
                            count = upNext.size,
                            key = { localIdx -> "upnext:${upNextStart + localIdx}:${upNext[localIdx].id}" },
                        ) { localIdx ->
                            val track = upNext[localIdx]
                            val actualQueueIndex = upNextStart + localIdx
                            val isDragging = activeDragIdx == localIdx
                            val targetShiftPx = when {
                                activeDragIdx == null || targetLocalIdx == null || isDragging -> 0f
                                activeDragIdx < targetLocalIdx && localIdx in (activeDragIdx + 1)..targetLocalIdx -> -slotStridePx
                                activeDragIdx > targetLocalIdx && localIdx in targetLocalIdx until activeDragIdx -> slotStridePx
                                else -> 0f
                            }
                            val animatedShiftPx by animateFloatAsState(
                                targetValue = targetShiftPx,
                                label = "queueShift",
                            )

                            UpNextQueueRow(
                                track = track,
                                services = services,
                                isDragging = isDragging,
                                translationY = if (isDragging) dragOffsetY else animatedShiftPx,
                                canMoveUp = localIdx > 0,
                                canMoveDown = localIdx < upNext.lastIndex,
                                onPlay = {
                                    scope.launch { services.playback.skipToQueueIndex(actualQueueIndex) }
                                },
                                onMoveUp = {
                                    scope.launch {
                                        services.playback.moveQueueItem(actualQueueIndex, actualQueueIndex - 1)
                                    }
                                },
                                onMoveDown = {
                                    scope.launch {
                                        services.playback.moveQueueItem(actualQueueIndex, actualQueueIndex + 1)
                                    }
                                },
                                onRemove = {
                                    scope.launch { services.playback.removeQueueItem(actualQueueIndex) }
                                },
                                onDragStart = {
                                    draggingLocalIdx = localIdx
                                    dragOffsetY = 0f
                                },
                                onDragDelta = { offsetY -> dragOffsetY = offsetY },
                                onDragEnd = {
                                    val fromLocal = draggingLocalIdx
                                    val count = currentUpNextSize
                                    val startOffset = currentUpNextStart
                                    if (fromLocal != null && count > 0 && slotStridePx > 0f) {
                                        val toLocal = (fromLocal + (dragOffsetY / slotStridePx).roundToInt())
                                            .coerceIn(0, count - 1)
                                        if (toLocal != fromLocal) {
                                            scope.launch {
                                                services.playback.moveQueueItem(
                                                    fromIndex = startOffset + fromLocal,
                                                    toIndex = startOffset + toLocal,
                                                )
                                            }
                                        }
                                    }
                                    draggingLocalIdx = null
                                    dragOffsetY = 0f
                                },
                                onDragCancel = {
                                    draggingLocalIdx = null
                                    dragOffsetY = 0f
                                },
                            )
                        }
                    }

                    if (previousTracks.isNotEmpty()) {
                        item(key = "header-previous") {
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(4.dp))
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable(role = Role.Button) { showPrevious = !showPrevious }
                                    .padding(horizontal = 4.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                QueueSectionLabel(label = "Earlier in Queue (${previousTracks.size})")
                                Icon(
                                    imageVector = if (showPrevious) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = if (showPrevious) "Hide earlier tracks" else "Show earlier tracks",
                                    tint = palette.textMuted,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        if (showPrevious) {
                            items(
                                count = previousTracks.size,
                                key = { prevIdx -> "prev:$prevIdx:${previousTracks[prevIdx].id}" },
                            ) { prevIdx ->
                                PreviousQueueRow(
                                    track = previousTracks[prevIdx],
                                    services = services,
                                    onPlay = {
                                        scope.launch { services.playback.skipToQueueIndex(prevIdx) }
                                    },
                                )
                            }
                        }
                    }
                }
                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(listState),
                    style = desktopScrollbarStyle(palette),
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .padding(vertical = 8.dp, horizontal = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun QueueSectionLabel(label: String) {
    val palette = LocalReveraPalette.current
    Text(
        text = label,
        color = palette.textSecondary,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(horizontal = 2.dp, vertical = 4.dp),
    )
}

@Composable
private fun QueueEmptyState(modifier: Modifier = Modifier) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    Column(
        modifier = modifier.padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
            contentDescription = null,
            tint = palette.textMuted,
            modifier = Modifier.size(36.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = s.t("panel.queue_empty"),
            color = palette.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Start playing a track, album, or playlist to build your upcoming queue.",
            color = palette.textMuted,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
            lineHeight = 18.sp,
        )
    }
}
