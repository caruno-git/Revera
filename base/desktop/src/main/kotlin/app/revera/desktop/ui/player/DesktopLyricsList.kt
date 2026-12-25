/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@Composable
internal fun LyricsSyncedList(
    lyrics: DesktopLyrics,
    positionMs: Long,
    wordSyncEnabled: Boolean,
    showTranslation: Boolean,
    showRomanization: Boolean,
    largeTypography: Boolean,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val activeLineIndex = remember(lyrics, positionMs) {
        if (lyrics.synced) findActiveLyricLineIndex(lyrics.lines, positionMs) else -1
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
        val targetOffset = if (viewport > 0) -(viewport / 3) else -120
        isProgrammaticScroll = true
        try {
            listState.animateScrollToItem(index = activeLineIndex, scrollOffset = targetOffset)
        } catch (e: CancellationException) {
            throw e
        } finally {
            isProgrammaticScroll = false
        }
    }

    Box(modifier = modifier) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                horizontal = if (largeTypography) 24.dp else 16.dp,
                vertical = if (largeTypography) 36.dp else 20.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(if (largeTypography) 18.dp else 12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(
                count = lyrics.lines.size,
                key = { idx -> "${lyrics.trackKey}:$idx:${lyrics.lines[idx].startMs}" },
            ) { idx ->
                val line = lyrics.lines[idx]
                val isActive = lyrics.synced && idx == activeLineIndex
                val isPast = lyrics.synced && activeLineIndex >= 0 && idx < activeLineIndex
                LyricLineRow(
                    line = line,
                    positionMs = positionMs,
                    synced = lyrics.synced,
                    wordSynced = lyrics.wordSynced && wordSyncEnabled,
                    isActive = isActive,
                    isPast = isPast,
                    showTranslation = showTranslation,
                    showRomanization = showRomanization,
                    largeTypography = largeTypography,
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
                Spacer(Modifier.height(if (largeTypography) 120.dp else 72.dp))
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
            val pillShape = RoundedCornerShape(20.dp)
            Surface(
                color = palette.surfaceRaised,
                shape = pillShape,
                border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.75f)),
                shadowElevation = 4.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp)
                    .clip(pillShape)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(role = Role.Button) {
                        userScrolledAway = false
                        scope.launch {
                            val viewport = listState.layoutInfo.viewportEndOffset -
                                listState.layoutInfo.viewportStartOffset
                            val targetOffset = if (viewport > 0) -(viewport / 3) else -120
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

@Composable
private fun LyricLineRow(
    line: DesktopLyricLine,
    positionMs: Long,
    synced: Boolean,
    wordSynced: Boolean,
    isActive: Boolean,
    isPast: Boolean,
    showTranslation: Boolean,
    showRomanization: Boolean,
    largeTypography: Boolean,
    onClick: (() -> Unit)?,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()

    val isSecondaryVoice = line.voice == 2
    val textAlign = if (isSecondaryVoice) TextAlign.End else TextAlign.Start
    val mainFontSize = when {
        largeTypography && isActive -> 28.sp
        largeTypography -> 23.sp
        isActive -> 18.sp
        else -> 15.sp
    }
    val mainLineHeight = when {
        largeTypography && isActive -> 36.sp
        largeTypography -> 31.sp
        isActive -> 25.sp
        else -> 22.sp
    }
    val baseTextColor = when {
        !synced -> palette.textPrimary
        isActive -> palette.textPrimary
        hovered -> palette.textPrimary.copy(alpha = 0.88f)
        isPast -> palette.textSecondary.copy(alpha = 0.56f)
        else -> palette.textSecondary.copy(alpha = 0.78f)
    }

    val shape = RoundedCornerShape(8.dp)
    val rowModifier = Modifier
        .fillMaxWidth()
        .clip(shape)
        .background(
            when {
                isActive -> palette.accent.copy(alpha = 0.08f)
                hovered && onClick != null -> palette.surfaceHover.copy(alpha = 0.45f)
                else -> Color.Transparent
            },
        )
        .hoverable(interactionSource = interactionSource, enabled = onClick != null)
        .let { m ->
            if (onClick != null) {
                m.pointerHoverIcon(PointerIcon.Hand).clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                )
            } else {
                m
            }
        }
        .padding(horizontal = 10.dp, vertical = if (largeTypography) 8.dp else 6.dp)

    Column(
        modifier = rowModifier,
        horizontalAlignment = if (isSecondaryVoice) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (isActive && wordSynced && line.words.isNotEmpty()) {
            val annotated = buildWordSyncedText(
                line = line,
                positionMs = positionMs,
                sungColor = palette.textPrimary,
                activeColor = lerp(palette.accent, palette.textPrimary, 0.25f),
                upcomingColor = palette.textPrimary.copy(alpha = 0.44f),
            )
            Text(
                text = annotated,
                fontSize = mainFontSize,
                lineHeight = mainLineHeight,
                textAlign = textAlign,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Text(
                text = line.text,
                color = baseTextColor,
                fontSize = mainFontSize,
                lineHeight = mainLineHeight,
                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                textAlign = textAlign,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        val backing = line.background
        if (!backing.isNullOrBlank()) {
            Text(
                text = backing,
                color = palette.textSecondary.copy(alpha = if (isActive) 0.82f else 0.52f),
                fontSize = if (largeTypography) 16.sp else 12.sp,
                fontStyle = FontStyle.Italic,
                textAlign = textAlign,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        val romanization = line.romanization
        if (showRomanization && !romanization.isNullOrBlank()) {
            Text(
                text = romanization,
                color = palette.textSecondary.copy(alpha = if (isActive) 0.86f else 0.56f),
                fontSize = if (largeTypography) 15.sp else 12.sp,
                textAlign = textAlign,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        val translation = line.translation
        if (showTranslation && !translation.isNullOrBlank()) {
            Text(
                text = translation,
                color = if (isActive) palette.textSecondary else palette.textMuted,
                fontSize = if (largeTypography) 16.sp else 12.sp,
                textAlign = textAlign,
                modifier = Modifier.fillMaxWidth(),
            )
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

internal fun buildWordSyncedText(
    line: DesktopLyricLine,
    positionMs: Long,
    sungColor: Color,
    activeColor: Color,
    upcomingColor: Color,
): AnnotatedString = buildAnnotatedString {
    val words = line.words
    for (i in words.indices) {
        val word = words[i]
        val nextStart = words.getOrNull(i + 1)?.startMs
        val rawEnd = word.endMs ?: nextStart ?: line.endMs ?: (word.startMs + 420L)
        val wordEnd = rawEnd.coerceAtLeast(word.startMs + 40L)

        when {
            positionMs < word.startMs -> {
                withStyle(SpanStyle(color = upcomingColor, fontWeight = FontWeight.SemiBold)) {
                    append(word.text)
                }
            }

            positionMs >= wordEnd -> {
                withStyle(SpanStyle(color = sungColor, fontWeight = FontWeight.Bold)) {
                    append(word.text)
                }
            }

            else -> {
                val progress = ((positionMs - word.startMs).toFloat() / (wordEnd - word.startMs).toFloat())
                    .coerceIn(0f, 1f)
                val sweepColor = lerp(upcomingColor, activeColor, 0.40f + 0.60f * progress)
                if (word.text.length >= 4) {
                    val splitIndex = (word.text.length * progress).toInt().coerceIn(0, word.text.length)
                    if (splitIndex > 0) {
                        withStyle(SpanStyle(color = sungColor, fontWeight = FontWeight.Bold)) {
                            append(word.text.substring(0, splitIndex))
                        }
                    }
                    if (splitIndex < word.text.length) {
                        withStyle(SpanStyle(color = sweepColor, fontWeight = FontWeight.Bold)) {
                            append(word.text.substring(splitIndex))
                        }
                    }
                } else {
                    withStyle(SpanStyle(color = sweepColor, fontWeight = FontWeight.Bold)) {
                        append(word.text)
                    }
                }
            }
        }
    }
}
