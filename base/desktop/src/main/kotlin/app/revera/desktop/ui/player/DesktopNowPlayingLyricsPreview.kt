/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopLyricsState
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.LocalDesktopWindowFocused
import app.revera.desktop.ui.look.LocalDesktopWindowVisible
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private const val LYRICS_PREVIEW_POLL_MS = 500L
private const val LYRICS_PREVIEW_UNFOCUSED_POLL_MS = 1_000L
private const val LYRICS_PREVIEW_MAX_LINES = 4
private const val MAX_LYRICS_TOP_LUMINANCE = 0.085f
private val ShowLyricsButtonShape = RoundedCornerShape(6.dp)

@Composable
internal fun NowPlayingLyricsPreviewCard(
    services: DesktopAppServices,
    coverAccent: Color?,
    isPlaying: Boolean,
    onOpenLyrics: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val windowVisible = LocalDesktopWindowVisible.current
    val windowFocused = LocalDesktopWindowFocused.current
    val lyricsState by services.playback.lyrics.collectAsState()
    val lyrics = (lyricsState as? DesktopLyricsState.Loaded)?.lyrics ?: return
    val nonBlankLines = remember(lyrics) {
        lyrics.lines.filter { it.text.isNotBlank() }
    }
    if (nonBlankLines.isEmpty()) return

    var activeIdx by remember(lyrics.trackKey) { mutableIntStateOf(0) }
    val pollMs = if (windowFocused) LYRICS_PREVIEW_POLL_MS else LYRICS_PREVIEW_UNFOCUSED_POLL_MS
    LaunchedEffect(lyrics.trackKey, lyrics.synced, isPlaying, windowVisible, pollMs) {
        if (!lyrics.synced) {
            activeIdx = 0
            return@LaunchedEffect
        }
        fun computeIdx(): Int {
            val posMs = services.playback.playback.value.positionMs
            return resolveActivePreviewLineIndex(nonBlankLines, posMs)
        }
        activeIdx = computeIdx()
        if (!isPlaying || !windowVisible) return@LaunchedEffect
        while (isActive) {
            delay(pollMs)
            val next = computeIdx()
            if (next != activeIdx) activeIdx = next
        }
    }

    val clampedActive = activeIdx.coerceIn(0, (nonBlankLines.size - 1).coerceAtLeast(0))
    val windowStart = if (lyrics.synced && clampedActive > 0) clampedActive - 1 else clampedActive
    val previewLines = remember(nonBlankLines, windowStart) {
        nonBlankLines.subList(windowStart, minOf(nonBlankLines.size, windowStart + LYRICS_PREVIEW_MAX_LINES))
    }
    val activeOffset = if (lyrics.synced) (clampedActive - windowStart) else 0

    val cardInteraction = remember { MutableInteractionSource() }
    val cardHovered by cardInteraction.collectIsHoveredAsState()
    val buttonInteraction = remember { MutableInteractionSource() }
    val buttonHovered by buttonInteraction.collectIsHoveredAsState()
    var cardFocused by remember { mutableStateOf(false) }
    val showCardFocus = isKeyboardFocusVisible(cardFocused)

    val (topColor, midColor, bottomColor) = remember(coverAccent, palette.isAmoled) {
        computeLyricsPreviewGradient(coverAccent = coverAccent, isAmoled = palette.isAmoled)
    }
    val topHairlineBrush = remember(cardHovered) {
        Brush.verticalGradient(
            0.00f to Color.White.copy(alpha = if (cardHovered) 0.16f else 0.10f),
            0.32f to Color.White.copy(alpha = 0.02f),
            1.00f to Color.Transparent,
        )
    }
    val buttonBg = when {
        buttonHovered -> Color.White.copy(alpha = 0.20f)
        cardHovered -> Color.White.copy(alpha = 0.16f)
        else -> Color.White.copy(alpha = 0.12f)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(NowPlayingCardShape)
            .background(
                Brush.verticalGradient(
                    0.00f to topColor,
                    0.52f to midColor,
                    1.00f to bottomColor,
                ),
            )
            .then(
                if (showCardFocus) {
                    Modifier.border(2.dp, palette.accent, NowPlayingCardShape)
                } else {
                    Modifier.border(0.5.dp, topHairlineBrush, NowPlayingCardShape)
                },
            )
            .onFocusChanged { cardFocused = it.isFocused }
            .hoverable(cardInteraction)
            .reveraPressable(pressedScale = 0.992f, liteGpuMode = palette.liteGpuMode, onClick = onOpenLyrics)
            .pointerHoverIcon(PointerIcon.Hand)
            .semantics {
                role = Role.Button
                contentDescription = s.t("now_playing.show_lyrics")
            }
            .padding(16.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = s.t("now_playing.lyrics_preview"),
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(
                    modifier = Modifier
                        .clip(ShowLyricsButtonShape)
                        .background(buttonBg)
                        .hoverable(buttonInteraction)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = s.t("now_playing.show_lyrics"),
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }

            val linesModifier = if (palette.liteGpuMode) {
                Modifier.fillMaxWidth()
            } else {
                Modifier
                    .fillMaxWidth()
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            brush = Brush.verticalGradient(
                                0.00f to Color.Black,
                                0.70f to Color.Black,
                                0.92f to Color.Black.copy(alpha = 0.28f),
                                1.00f to Color.Transparent,
                            ),
                            blendMode = BlendMode.DstIn,
                        )
                    }
            }

            Column(modifier = linesModifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                previewLines.forEachIndexed { idx, line ->
                    val isCurrent = idx == activeOffset
                    val isNext = idx == activeOffset + 1
                    Text(
                        text = line.text,
                        color = when {
                            isCurrent -> Color.White
                            isNext -> Color.White.copy(alpha = 0.78f)
                            else -> Color.White.copy(alpha = 0.62f)
                        },
                        fontSize = if (isCurrent) 16.sp else 15.sp,
                        lineHeight = 22.sp,
                        fontWeight = when {
                            isCurrent -> FontWeight.Bold
                            isNext -> FontWeight.SemiBold
                            else -> FontWeight.Medium
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun computeLyricsPreviewGradient(
    coverAccent: Color?,
    isAmoled: Boolean,
): Triple<Color, Color, Color> {
    // Clamp top luminance <= 0.085 so pure white lines stay above WCAG AAA (>= 7.5:1).
    val charcoalBottom = if (isAmoled) Color(0xFF0C0C10) else Color(0xFF131318)
    val charcoalBase = if (isAmoled) Color(0xFF121218) else Color(0xFF1A1A22)
    val seed = coverAccent ?: Color(0xFF2B2D3A)
    var top = lerp(seed, charcoalBase, 0.68f)
    var steps = 0
    while (top.luminance() > MAX_LYRICS_TOP_LUMINANCE && steps < 8) {
        top = lerp(top, charcoalBase, 0.30f)
        steps++
    }
    val mid = lerp(top, charcoalBottom, 0.56f)
    return Triple(top, mid, charcoalBottom)
}
