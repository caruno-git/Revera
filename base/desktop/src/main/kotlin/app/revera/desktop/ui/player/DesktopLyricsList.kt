/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Refresh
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.look.DesktopShimmerBox
import app.revera.desktop.ui.look.LocalDesktopWindowVisible
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraStandardEasing
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs

private val SyncResumeShape = RoundedCornerShape(10.dp)
private val ActionButtonShape = RoundedCornerShape(8.dp)
private val ScrollbarThumbShape = RoundedCornerShape(2.dp)
private val LoadingBarFractions = floatArrayOf(0.68f, 0.46f, 0.78f, 0.40f, 0.62f, 0.34f)
private val LoadingSubFractions = floatArrayOf(0.42f, 0f, 0.50f, 0f, 0.38f, 0f)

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
    val introGapEndMs = remember(lyrics, hasRealSync) {
        val firstStart = lyrics.lines.firstOrNull()?.startMs
        if (hasRealSync && firstStart != null && firstStart >= INSTRUMENTAL_GAP_MIN_MS) firstStart else null
    }
    val scrollIndexOffset = if (introGapEndMs != null) 1 else 0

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

    val windowVisible = LocalDesktopWindowVisible.current
    LaunchedEffect(activeLineIndex, userScrolledAway, lyrics.trackKey, hasRealSync, windowVisible, palette.liteGpuMode) {
        if (!windowVisible || !hasRealSync || activeLineIndex < 0 || userScrolledAway) return@LaunchedEffect
        val viewport = listState.layoutInfo.viewportEndOffset - listState.layoutInfo.viewportStartOffset
        val targetOffset = if (viewport > 0) -(viewport / 3) else -140
        isProgrammaticScroll = true
        try {
            if (palette.liteGpuMode) {
                listState.scrollToItem(index = activeLineIndex + scrollIndexOffset, scrollOffset = targetOffset)
            } else {
                listState.animateScrollToItem(index = activeLineIndex + scrollIndexOffset, scrollOffset = targetOffset)
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            isProgrammaticScroll = false
        }
    }

    // Cache top/bottom edge fade brush per viewport size; skip offscreen layer in Lite GPU mode.
    val applyEdgeFade = !palette.liteGpuMode
    val listInteraction = remember { MutableInteractionSource() }
    val listHovered by listInteraction.collectIsHoveredAsState()
    val scrollbarVisible = !largeTypography || listHovered || listState.isScrollInProgress
    val scrollbarAlpha by animateFloatAsState(
        targetValue = if (scrollbarVisible) 0.68f else 0f,
        animationSpec = if (palette.liteGpuMode) {
            snap()
        } else if (scrollbarVisible) {
            tween(180, easing = ReveraEaseOut)
        } else {
            tween(140, easing = ReveraStandardEasing)
        },
        label = "lyricsScrollbarAlpha",
    )
    val listModifier = if (applyEdgeFade) {
        val topFadeDp = if (largeTypography) 44.dp else 32.dp
        val bottomFadeDp = if (largeTypography) 60.dp else 44.dp
        Modifier
            .fillMaxSize()
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithCache {
                val h = size.height
                val fadeBrush = if (h > 1f) {
                    val topStop = (topFadeDp.toPx() / h).coerceIn(0.01f, 0.25f)
                    val bottomStop = (1f - bottomFadeDp.toPx() / h).coerceIn(0.70f, 0.99f)
                    Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        topStop to Color.Black,
                        bottomStop to Color.Black,
                        1.0f to Color.Transparent,
                        startY = 0f,
                        endY = h,
                    )
                } else {
                    null
                }
                onDrawWithContent {
                    drawContent()
                    if (fadeBrush != null) {
                        drawRect(brush = fadeBrush, blendMode = BlendMode.DstIn)
                    }
                }
            }
    } else {
        Modifier.fillMaxSize()
    }

    Box(modifier = modifier.hoverable(listInteraction)) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                horizontal = if (largeTypography) 24.dp else 12.dp,
                vertical = if (largeTypography) 56.dp else 20.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(if (largeTypography) 18.dp else 8.dp),
            modifier = listModifier,
        ) {
            if (introGapEndMs != null) {
                item(key = "${lyrics.trackKey}:intro-gap", contentType = "lyric-gap") {
                    DesktopInstrumentalGapIndicator(
                        startMs = 0L,
                        endMs = introGapEndMs,
                        active = activeLineIndex < 0,
                        positionMsProvider = positionMsProvider,
                        largeTypography = largeTypography,
                        liteGpuMode = palette.liteGpuMode,
                        alignEnd = false,
                        modifier = Modifier.padding(horizontal = if (largeTypography) 12.dp else 10.dp),
                    )
                }
            }
            items(
                count = lyrics.lines.size,
                key = { idx -> "${lyrics.trackKey}:$idx:${lyrics.lines[idx].startMs}" },
                contentType = { "lyric-line" },
            ) { idx ->
                val line = lyrics.lines[idx]
                val nextLineStartMs = lyrics.lines.getOrNull(idx + 1)?.startMs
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
                    nextLineStartMs = nextLineStartMs,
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
                    shape = ScrollbarThumbShape,
                    hoverDurationMillis = 180,
                    unhoverColor = Color.White.copy(alpha = 0.20f),
                    hoverColor = Color.White.copy(alpha = 0.46f),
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
            LyricsSyncResumeButton(
                label = s.t("panel.lyrics_sync_current"),
                largeTypography = largeTypography,
                onClick = {
                    userScrolledAway = false
                    scope.launch {
                        val viewport = listState.layoutInfo.viewportEndOffset -
                            listState.layoutInfo.viewportStartOffset
                        val targetOffset = if (viewport > 0) -(viewport / 3) else -140
                        isProgrammaticScroll = true
                        try {
                            listState.animateScrollToItem(activeLineIndex + scrollIndexOffset, targetOffset)
                        } catch (e: CancellationException) {
                            throw e
                        } finally {
                            isProgrammaticScroll = false
                        }
                    }
                },
                modifier = Modifier
                    .align(if (largeTypography) Alignment.BottomStart else Alignment.BottomCenter)
                    .padding(
                        start = if (largeTypography) 24.dp else 0.dp,
                        bottom = if (largeTypography) 12.dp else 14.dp,
                    ),
            )
        }
    }
}

@Composable
private fun LyricsSyncResumeButton(
    label: String,
    largeTypography: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    val surfaceColor = when {
        largeTypography || palette.isImmersive -> palette.glassFill.copy(alpha = 0.88f)
        hovered -> palette.surfaceHover
        else -> palette.surfaceRaised
    }
    val borderStroke = when {
        showFocus -> BorderStroke(2.dp, palette.accent)
        hovered -> BorderStroke(0.5.dp, Color.White.copy(alpha = 0.24f))
        else -> BorderStroke(0.5.dp, palette.glassEdge)
    }

    Surface(
        color = surfaceColor,
        shape = SyncResumeShape,
        border = borderStroke,
        shadowElevation = if (palette.liteGpuMode) 0.dp else 4.dp,
        modifier = modifier
            .clip(SyncResumeShape)
            .semantics { this.contentDescription = label }
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Icons.Rounded.MyLocation, contentDescription = null, tint = Color.White.copy(alpha = if (hovered) 1f else 0.84f), modifier = Modifier.size(14.dp))
            Text(text = label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
    }
}

internal fun findActiveLyricLineIndex(lines: List<DesktopLyricLine>, positionMs: Long): Int {
    if (lines.isEmpty()) return -1
    var active = -1
    for (i in lines.indices) {
        if (lines[i].startMs <= positionMs) active = i else break
    }
    return active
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
    largeTypography: Boolean = false,
    isError: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current

    if (loading) {
        LyricsLoadingStateView(message = message, largeTypography = largeTypography, modifier = modifier)
        return
    }

    Column(
        modifier = modifier.padding(horizontal = if (largeTypography) 36.dp else 24.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = if (isError) Icons.Rounded.ErrorOutline else Icons.Rounded.Lyrics,
            contentDescription = null,
            tint = if (isError) palette.textSecondary else palette.textMuted,
            modifier = Modifier.size(if (largeTypography) 34.dp else 28.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(text = title, color = palette.textPrimary, fontSize = if (largeTypography) 18.sp else 14.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(text = message, color = palette.textSecondary, fontSize = if (largeTypography) 14.sp else 12.sp, textAlign = TextAlign.Center, lineHeight = if (largeTypography) 20.sp else 18.sp)
        if (onRetry != null || (secondaryActionLabel != null && onSecondaryAction != null)) {
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onRetry != null) {
                    LyricsPlaceholderActionButton(label = s.t("common.retry"), icon = Icons.Rounded.Refresh, primary = true, onClick = onRetry)
                }
                if (secondaryActionLabel != null && onSecondaryAction != null) {
                    LyricsPlaceholderActionButton(label = secondaryActionLabel, icon = null, primary = false, onClick = onSecondaryAction)
                }
            }
        }
    }
}

@Composable
private fun LyricsLoadingStateView(
    message: String,
    largeTypography: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val barHeight = if (largeTypography) 24.dp else 16.dp
    val subHeight = if (largeTypography) 12.dp else 9.dp
    val barShape = RoundedCornerShape(if (largeTypography) 8.dp else 6.dp)

    Column(
        modifier = modifier.padding(horizontal = if (largeTypography) 36.dp else 22.dp, vertical = if (largeTypography) 56.dp else 24.dp),
        verticalArrangement = Arrangement.spacedBy(if (largeTypography) 22.dp else 14.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = message,
            color = palette.textSecondary,
            fontSize = if (largeTypography) 13.sp else 12.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(if (largeTypography) 6.dp else 2.dp))
        for (i in LoadingBarFractions.indices) {
            Column(verticalArrangement = Arrangement.spacedBy(if (largeTypography) 8.dp else 5.dp)) {
                DesktopShimmerBox(
                    modifier = Modifier.fillMaxWidth(LoadingBarFractions[i]).height(barHeight),
                    shape = barShape,
                )
                val subFraction = LoadingSubFractions[i]
                if (subFraction > 0f) {
                    DesktopShimmerBox(
                        modifier = Modifier.fillMaxWidth(subFraction).height(subHeight),
                        shape = barShape,
                    )
                }
            }
        }
    }
}

@Composable
private fun LyricsPlaceholderActionButton(
    label: String,
    icon: ImageVector?,
    primary: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    val bgColor = when {
        primary && hovered -> Color.White.copy(alpha = 0.18f)
        primary -> if (palette.isImmersive) Color.White.copy(alpha = 0.12f) else palette.surfaceRaised
        hovered -> Color.White.copy(alpha = 0.10f)
        else -> Color.White.copy(alpha = 0.05f)
    }
    val borderColor = when {
        showFocus -> palette.accent
        primary -> palette.glassEdge
        else -> palette.border
    }

    Row(
        modifier = Modifier
            .clip(ActionButtonShape)
            .background(bgColor)
            .border(if (showFocus) 2.dp else 0.5.dp, borderColor, ActionButtonShape)
            .semantics { this.contentDescription = label }
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, tint = palette.textPrimary, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text = label, color = if (primary || hovered) palette.textPrimary else palette.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}
