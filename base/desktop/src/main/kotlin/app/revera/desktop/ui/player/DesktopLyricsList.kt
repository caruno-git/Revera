/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollbarStyle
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.look.reveraPressable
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
    translatedLines: List<String>? = null,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val hasRealSync = remember(lyrics) {
        lyrics.synced && (lyrics.lines.size <= 1 || lyrics.lines.any { it.startMs > 0L })
    }
    val activeLineIndex by remember(lyrics, hasRealSync, positionMsProvider) {
        derivedStateOf {
            if (hasRealSync) findActiveLyricLineIndex(lyrics.lines, positionMsProvider()) else -1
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

    LaunchedEffect(activeLineIndex, userScrolledAway, lyrics.trackKey, hasRealSync) {
        if (!hasRealSync || activeLineIndex < 0 || userScrolledAway) return@LaunchedEffect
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
    val listInteraction = remember { MutableInteractionSource() }
    val listHovered by listInteraction.collectIsHoveredAsState()
    val scrollbarAlpha by animateFloatAsState(
        targetValue = if (!largeTypography || listHovered || listState.isScrollInProgress) 0.72f else 0f,
        animationSpec = tween(durationMillis = if (palette.liteGpuMode) 0 else 200),
        label = "lyricsScrollbarAlpha",
    )
    val listModifier = if (applyEdgeFade) {
        Modifier
            .fillMaxSize()
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.11f to Color.Black,
                        0.85f to Color.Black,
                        1.0f to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
    } else {
        Modifier.fillMaxSize()
    }

    Box(modifier = modifier.hoverable(listInteraction)) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                horizontal = if (largeTypography) 24.dp else 14.dp,
                vertical = if (largeTypography) 64.dp else 22.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(if (largeTypography) 20.dp else 10.dp),
            modifier = listModifier,
        ) {
            items(
                count = lyrics.lines.size,
                key = { idx -> "${lyrics.trackKey}:$idx:${lyrics.lines[idx].startMs}" },
                contentType = { "lyric-line" },
            ) { idx ->
                val line = lyrics.lines[idx]
                val isActive = hasRealSync && idx == activeLineIndex
                val distance = if (hasRealSync && activeLineIndex >= 0) abs(idx - activeLineIndex) else 0
                DesktopSweptLyricRow(
                    line = line,
                    translatedLine = translatedLines?.getOrNull(idx),
                    positionMs = 0L,
                    positionMsProvider = positionMsProvider,
                    distance = distance,
                    synced = hasRealSync,
                    wordSynced = hasRealSync && lyrics.wordSynced && wordSyncEnabled,
                    isActive = isActive,
                    showTranslation = showTranslation,
                    showRomanization = showRomanization,
                    largeTypography = largeTypography,
                    liteGpuMode = palette.liteGpuMode,
                    onClick = if (hasRealSync) {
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
            style = if (largeTypography) {
                ScrollbarStyle(
                    minimalHeight = 28.dp,
                    thickness = 4.dp,
                    shape = CircleShape,
                    hoverDurationMillis = 180,
                    unhoverColor = Color.White.copy(alpha = 0.22f),
                    hoverColor = Color.White.copy(alpha = 0.50f),
                )
            } else {
                desktopScrollbarStyle(palette)
            },
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .padding(vertical = if (largeTypography) 24.dp else 8.dp, horizontal = 2.dp)
                .graphicsLayer { alpha = scrollbarAlpha },
        )

        if (userScrolledAway && hasRealSync && activeLineIndex >= 0) {
            val pillShape = RoundedCornerShape(8.dp)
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
                        text = s.t("panel.lyrics_sync_current"),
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

internal fun lyricsProviderLabel(id: String): String = when (id.lowercase()) {
    "spotify" -> "Spotify"
    "amll" -> "AMLL"
    "betterlyrics" -> "BetterLyrics"
    "lyricsplus" -> "LyricsPlus"
    "lrcred" -> "lrc.red"
    "kugou" -> "Kugou"
    "lrclib" -> "LRCLIB"
    "netease" -> "NetEase"
    "genius" -> "Genius"
    else -> id
}

@Composable
internal fun LyricsStatusPlaceholder(
    title: String,
    message: String,
    loading: Boolean,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    Column(
        modifier = modifier.padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(28.dp),
                color = palette.accent,
                strokeWidth = 2.5.dp,
                trackColor = palette.border,
                gapSize = 0.dp,
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.Lyrics,
                contentDescription = null,
                tint = palette.textMuted,
                modifier = Modifier.size(34.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = title,
            color = palette.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = message,
            color = palette.textMuted,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
            lineHeight = 18.sp,
        )
        if (onRetry != null || (secondaryActionLabel != null && onSecondaryAction != null)) {
            Spacer(Modifier.height(12.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onRetry != null) {
                    Row(
                        modifier = Modifier
                            .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode, onClick = onRetry)
                            .clip(RoundedCornerShape(8.dp))
                            .background(palette.accent.copy(alpha = 0.14f))
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = palette.accent,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = s.t("common.retry"),
                            color = palette.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                if (secondaryActionLabel != null && onSecondaryAction != null) {
                    Row(
                        modifier = Modifier
                            .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode, onClick = onSecondaryAction)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = secondaryActionLabel,
                            color = palette.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}
