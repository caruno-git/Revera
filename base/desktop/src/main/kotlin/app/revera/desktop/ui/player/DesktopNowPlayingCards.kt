/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyricsState
import app.revera.desktop.contracts.DesktopTrackCredits
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.LocalDesktopWindowVisible
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal val NowPlayingCardShape = RoundedCornerShape(14.dp)
private val QueueRowShape = RoundedCornerShape(10.dp)
private const val LYRICS_PREVIEW_POLL_MS = 350L
private const val LYRICS_PREVIEW_MAX_LINES = 4
private const val CREDITS_PREVIEW_MAX_ROWS = 3

internal fun nowPlayingCardFill(palette: DesktopUiPalette): Color = when {
    palette.isImmersive -> Color(0xA616161D)
    palette.isAmoled -> Color(0xFF101014)
    else -> Color(0xFF1C1C20)
}

internal fun nowPlayingCardHairline(palette: DesktopUiPalette): Color = when {
    palette.isImmersive -> Color.White.copy(alpha = 0.08f)
    palette.isAmoled -> Color.White.copy(alpha = 0.07f)
    else -> Color.White.copy(alpha = 0.045f)
}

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
    val lyricsState by services.playback.lyrics.collectAsState()
    val lyrics = (lyricsState as? DesktopLyricsState.Loaded)?.lyrics ?: return
    val nonBlankLines = remember(lyrics) {
        lyrics.lines.filter { it.text.isNotBlank() }
    }
    if (nonBlankLines.isEmpty()) return

    var activeIdx by remember(lyrics.trackKey) { mutableIntStateOf(0) }
    LaunchedEffect(lyrics.trackKey, lyrics.synced, isPlaying, windowVisible) {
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
            delay(LYRICS_PREVIEW_POLL_MS)
            val next = computeIdx()
            if (next != activeIdx) activeIdx = next
        }
    }

    val previewLines = remember(nonBlankLines, activeIdx) {
        val start = activeIdx.coerceIn(0, (nonBlankLines.size - 1).coerceAtLeast(0))
        nonBlankLines.subList(start, minOf(nonBlankLines.size, start + LYRICS_PREVIEW_MAX_LINES))
    }
    val cardInteraction = remember { MutableInteractionSource() }
    val cardHovered by cardInteraction.collectIsHoveredAsState()
    // Darkened cover tint guarantees WCAG AA (>= 4.5:1) contrast for crisp white lyric lines.
    val baseFill = remember(coverAccent, palette.accent, palette.isAmoled) {
        val seed = coverAccent ?: palette.accent
        val darkTarget = if (palette.isAmoled) Color(0xFF101014) else Color(0xFF16161C)
        lerp(seed, darkTarget, 0.72f)
    }
    val topHighlight = remember(baseFill) { lerp(baseFill, Color.White, 0.08f) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(NowPlayingCardShape)
            .background(Brush.verticalGradient(0f to topHighlight, 1f to baseFill))
            .border(1.dp, Color.White.copy(alpha = if (cardHovered) 0.14f else 0.06f), NowPlayingCardShape)
            .hoverable(cardInteraction)
            .reveraPressable(pressedScale = 0.99f, liteGpuMode = palette.liteGpuMode, onClick = onOpenLyrics)
            .pointerHoverIcon(PointerIcon.Hand)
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
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = if (cardHovered) 0.44f else 0.28f))
                        .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                        .padding(horizontal = 11.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = s.t("now_playing.show_lyrics"),
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }

            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                previewLines.forEachIndexed { idx, line ->
                    val isCurrent = idx == 0 && lyrics.synced
                    Text(
                        text = line.text,
                        color = when {
                            isCurrent -> Color.White
                            idx == 0 -> Color.White.copy(alpha = 0.94f)
                            idx == 1 -> Color.White.copy(alpha = 0.76f)
                            idx == 2 -> Color.White.copy(alpha = 0.58f)
                            else -> Color.White.copy(alpha = 0.46f)
                        },
                        fontSize = if (isCurrent) 16.sp else 15.sp,
                        lineHeight = 22.sp,
                        fontWeight = if (idx <= 1) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun NowPlayingCreditsCard(
    credits: DesktopTrackCredits?,
    onOpenCredits: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val previewEntries = remember(credits) {
        credits?.roles.orEmpty()
            .flatMap { (role, names) -> names.map { name -> name to role } }
            .distinctBy { it.first.lowercase() }
            .take(CREDITS_PREVIEW_MAX_ROWS)
    }

    Surface(
        color = nowPlayingCardFill(palette),
        shape = NowPlayingCardShape,
        border = BorderStroke(1.dp, nowPlayingCardHairline(palette)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(s.t("now_playing.credits"), color = palette.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                HoverLinkText(
                    text = s.t("now_playing.show_credits"),
                    color = palette.textSecondary,
                    hoverColor = palette.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    onClick = onOpenCredits,
                )
            }
            if (previewEntries.isNotEmpty()) {
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    previewEntries.forEach { (person, role) ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = person,
                                color = palette.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = role,
                                color = palette.textSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun NowPlayingNextInQueueCard(
    nextTrack: DesktopAudioTrack,
    services: DesktopAppServices,
    onOpenQueue: () -> Unit,
    onSkipToNext: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val rowInteraction = remember { MutableInteractionSource() }
    val rowHovered by rowInteraction.collectIsHoveredAsState()
    val nextCover = rememberDesktopArtwork(nextTrack.coverUrl, nextTrack.localPath, services, maxDimensionPx = 128)

    Surface(
        color = nowPlayingCardFill(palette),
        shape = NowPlayingCardShape,
        border = BorderStroke(1.dp, nowPlayingCardHairline(palette)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(s.t("now_playing.next_in_queue"), color = palette.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                HoverLinkText(
                    text = s.t("now_playing.open_queue"),
                    color = palette.textSecondary,
                    hoverColor = palette.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    onClick = onOpenQueue,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(QueueRowShape)
                    .background(if (rowHovered) Color.White.copy(alpha = 0.08f) else Color.Transparent)
                    .hoverable(rowInteraction)
                    .reveraPressable(pressedScale = 0.98f, liteGpuMode = palette.liteGpuMode, onClick = onSkipToNext)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .padding(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(palette.surfaceRaised),
                    contentAlignment = Alignment.Center,
                ) {
                    if (nextCover != null) {
                        Image(
                            bitmap = nextCover,
                            contentDescription = nextTrack.title,
                            contentScale = ContentScale.Crop,
                            filterQuality = FilterQuality.Medium,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(DesktopReveraIcons.ReveraLogo, nextTrack.title, tint = palette.textMuted, modifier = Modifier.size(20.dp))
                    }
                    if (rowHovered) {
                        Box(
                            modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.52f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(DesktopReveraIcons.Play, s.t("player.play"), tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                    }
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = nextTrack.title,
                        color = if (rowHovered) palette.accent else palette.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = nextTrack.artist.ifBlank { nextTrack.album },
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

internal fun resolveActivePreviewLineIndex(lines: List<DesktopLyricLine>, positionMs: Long): Int {
    if (lines.isEmpty()) return 0
    var active = 0
    for (i in lines.indices) {
        if (lines[i].startMs <= positionMs + 120L) {
            active = i
        } else {
            break
        }
    }
    return active
}
