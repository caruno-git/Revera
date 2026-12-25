/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
internal fun LyricsSyncedList(
    lyrics: DesktopLyrics,
    positionMs: Long = 0L,
    wordSyncEnabled: Boolean,
    showTranslation: Boolean,
    showRomanization: Boolean,
    largeTypography: Boolean,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
    positionMsProvider: () -> Long = { positionMs },
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val activeLineIndex by remember(lyrics, positionMsProvider) {
        derivedStateOf {
            if (lyrics.synced) findActiveLyricLineIndex(lyrics.lines, positionMsProvider()) else -1
        }
    }

    var userScrolledAway by remember(lyrics.trackKey) { mutableStateOf(false) }
    var isProgrammaticScroll by remember(lyrics.trackKey) { mutableStateOf(false) }

    LaunchedEffect(listState, lyrics.trackKey) {
        snapshotFlow { listState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { inProgress ->
                if (inProgress && !isProgrammaticScroll) {
                    userScrolledAway = true
                }
            }
    }

    LaunchedEffect(activeLineIndex, userScrolledAway, lyrics.trackKey) {
        if (!lyrics.synced || activeLineIndex < 0 || userScrolledAway) return@LaunchedEffect
        val viewport = listState.layoutInfo.viewportEndOffset - listState.layoutInfo.viewportStartOffset
        val targetOffset = if (viewport > 0) -(viewport / 3) else -140
        isProgrammaticScroll = true
        try {
            listState.animateScrollToItem(index = activeLineIndex, scrollOffset = targetOffset)
        } catch (e: CancellationException) {
            throw e
        } finally {
            isProgrammaticScroll = false
        }
    }

    val applyEdgeFade = !palette.liteGpuMode && (largeTypography || palette.isImmersive)
    val listModifier = if (applyEdgeFade) {
        Modifier
            .fillMaxSize()
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.09f to Color.Black,
                        0.87f to Color.Black,
                        1.0f to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
    } else {
        Modifier.fillMaxSize()
    }

    Box(modifier = modifier) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                horizontal = if (largeTypography) 28.dp else 14.dp,
                vertical = if (largeTypography) 48.dp else 22.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(if (largeTypography) 16.dp else 10.dp),
            modifier = listModifier,
        ) {
            items(
                count = lyrics.lines.size,
                key = { idx -> "${lyrics.trackKey}:$idx:${lyrics.lines[idx].startMs}" },
                contentType = { "lyric-line" },
            ) { idx ->
                val line = lyrics.lines[idx]
                val isActive = lyrics.synced && idx == activeLineIndex
                val distance = if (lyrics.synced && activeLineIndex >= 0) abs(idx - activeLineIndex) else 0
                DesktopSweptLyricRow(
                    line = line,
                    positionMs = 0L,
                    positionMsProvider = positionMsProvider,
                    distance = distance,
                    synced = lyrics.synced,
                    wordSynced = lyrics.wordSynced && wordSyncEnabled,
                    isActive = isActive,
                    showTranslation = showTranslation,
                    showRomanization = showRomanization,
                    largeTypography = largeTypography,
                    liteGpuMode = palette.liteGpuMode,
                    onClick = if (lyrics.synced) {
                        {
                            userScrolledAway = false
                            onSeekTo(line.startMs)
                        }
                    } else {
                        null
                    },
                )
            }
            item(key = "lyrics-bottom-spacer") {
                Spacer(Modifier.height(if (largeTypography) 140.dp else 80.dp))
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

        if (userScrolledAway && lyrics.synced && activeLineIndex >= 0) {
            val pillShape = RoundedCornerShape(999.dp)
            Surface(
                color = if (largeTypography || palette.isImmersive) {
                    Color(0xD816161C)
                } else {
                    palette.surfaceRaised
                },
                shape = pillShape,
                border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.72f)),
                shadowElevation = 6.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp)
                    .clip(pillShape)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(role = Role.Button) {
                        userScrolledAway = false
                        scope.launch {
                            val viewport = listState.layoutInfo.viewportEndOffset -
                                listState.layoutInfo.viewportStartOffset
                            val targetOffset = if (viewport > 0) -(viewport / 3) else -140
                            isProgrammaticScroll = true
                            try {
                                listState.animateScrollToItem(activeLineIndex, targetOffset)
                            } catch (e: CancellationException) {
                                throw e
                            } finally {
                                isProgrammaticScroll = false
                            }
                        }
                    },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MyLocation,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = "Sync to Current Line",
                        color = palette.textPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

internal fun findActiveLyricLineIndex(lines: List<DesktopLyricLine>, positionMs: Long): Int {
    if (lines.isEmpty()) return -1
    var active = -1
    for (i in lines.indices) {
        if (lines[i].startMs <= positionMs) {
            active = i
        } else {
            break
        }
    }
    return active
}
