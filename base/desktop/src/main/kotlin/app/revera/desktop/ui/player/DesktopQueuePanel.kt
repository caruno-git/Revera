/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private data class QueuePlaybackSlice(
    val currentTrack: DesktopAudioTrack?,
    val queue: List<DesktopAudioTrack>,
    val queueIndex: Int,
    val isPlaying: Boolean,
)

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
            .map { QueuePlaybackSlice(it.currentTrack, it.queue, it.queueIndex, it.isPlaying) }
            .distinctUntilChanged()
    }.collectAsState(
        initial = services.playback.playback.value.let {
            QueuePlaybackSlice(it.currentTrack, it.queue, it.queueIndex, it.isPlaying)
        },
    )
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val slotStridePx = with(density) { (QUEUE_ROW_HEIGHT + QUEUE_ROW_SPACING).toPx() }

    val queue = state.queue
    val currentIndex = state.queueIndex
    val currentTrack = state.currentTrack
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
        SidePanelHeader(
            title = s.t("panel.queue_title"),
            subtitle = subtitle,
            showCloseButton = showCloseButton,
            onClose = { navigator.closeRightPanel() },
            actions = {
                SidePanelGhostTextButton(
                    label = s.t("panel.queue_clear"),
                    enabled = queue.isNotEmpty(),
                    onClick = { scope.launch { services.playback.clearQueue() } },
                )
            },
        )

        if (queue.isEmpty() && currentTrack == null) {
            SidePanelEmptyState(
                title = s.t("panel.queue_empty"),
                body = if (s.isRussian) {
                    "\u0412\u043A\u043B\u044E\u0447\u0438\u0442\u0435 \u0442\u0440\u0435\u043A, \u0430\u043B\u044C\u0431\u043E\u043C \u0438\u043B\u0438 \u043F\u043B\u0435\u0439\u043B\u0438\u0441\u0442, \u0447\u0442\u043E\u0431\u044B \u043D\u0430\u043F\u043E\u043B\u043D\u0438\u0442\u044C \u043E\u0447\u0435\u0440\u0435\u0434\u044C \u0432\u043E\u0441\u043F\u0440\u043E\u0438\u0437\u0432\u0435\u0434\u0435\u043D\u0438\u044F."
                } else {
                    "Play a track, album, or playlist to build your upcoming queue."
                },
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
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
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(QUEUE_ROW_SPACING),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (currentTrack != null) {
                        item(key = "header-now-playing") {
                            SidePanelSectionHeader(
                                label = s.t("panel.queue_now_playing"),
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                            )
                        }
                        item(key = "now-playing-${currentTrack.id}") {
                            NowPlayingQueueCard(
                                track = currentTrack,
                                services = services,
                                isPlaying = state.isPlaying,
                            )
                        }
                    }

                    item(key = "header-up-next") {
                        if (currentTrack != null) {
                            Spacer(Modifier.height(10.dp))
                            SidePanelHairline(modifier = Modifier.padding(horizontal = 4.dp))
                            Spacer(Modifier.height(8.dp))
                        }
                        SidePanelSectionHeader(
                            label = s.t("panel.queue_next_up"),
                            trailing = if (upNext.isEmpty()) null else "${upNext.size}",
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                    }

                    if (upNext.isEmpty()) {
                        item(key = "up-next-empty") {
                            Text(
                                text = if (s.isRussian) {
                                    "\u041F\u043E\u0441\u043B\u0435 \u0442\u0435\u043A\u0443\u0449\u0435\u0433\u043E \u0442\u0440\u0435\u043A\u0430 \u043E\u0447\u0435\u0440\u0435\u0434\u044C \u043F\u0443\u0441\u0442\u0430. \u0412\u043A\u043B\u044E\u0447\u0438\u0442\u0435 \u0430\u043B\u044C\u0431\u043E\u043C, \u043F\u043B\u0435\u0439\u043B\u0438\u0441\u0442 \u0438\u043B\u0438 \u0434\u043E\u0431\u0430\u0432\u044C\u0442\u0435 \u0442\u0440\u0435\u043A\u0438 \u0432 \u043E\u0447\u0435\u0440\u0435\u0434\u044C."
                                } else {
                                    "Nothing queued after the current track. Play an album, playlist, or add songs to the queue."
                                },
                                color = palette.textMuted,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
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
                                animationSpec = if (palette.liteGpuMode) snap() else tween(durationMillis = 140),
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
                            SidePanelHairline(modifier = Modifier.padding(horizontal = 4.dp))
                            Spacer(Modifier.height(6.dp))
                            QueuePreviousHeader(
                                count = previousTracks.size,
                                expanded = showPrevious,
                                onToggle = { showPrevious = !showPrevious },
                            )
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
private fun QueuePreviousHeader(
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SidePanelRowShape)
            .background(if (hovered || focused) sidePanelHoverFill() else Color.Transparent)
            .sidePanelFocusRing(focused, SidePanelRowShape, palette.accent)
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onToggle,
            )
            .padding(horizontal = 6.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = if (s.isRussian) "\u0420\u0430\u043D\u0435\u0435 \u0432 \u043E\u0447\u0435\u0440\u0435\u0434\u0438" else "Earlier in Queue",
            color = palette.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = count.toString(),
                color = palette.textMuted,
                style = TextStyle(
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = DesktopTabularNumsFeature,
                ),
            )
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) {
                    if (s.isRussian) "\u0421\u043A\u0440\u044B\u0442\u044C \u043F\u0440\u043E\u0441\u043B\u0443\u0448\u0430\u043D\u043D\u044B\u0435 \u0442\u0440\u0435\u043A\u0438" else "Hide earlier tracks"
                } else if (s.isRussian) {
                    "\u041F\u043E\u043A\u0430\u0437\u0430\u0442\u044C \u043F\u0440\u043E\u0441\u043B\u0443\u0448\u0430\u043D\u043D\u044B\u0435 \u0442\u0440\u0435\u043A\u0438"
                } else {
                    "Show earlier tracks"
                },
                tint = palette.textMuted,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
