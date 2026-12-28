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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopTrackCredits
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork

internal val NowPlayingCardShape = RoundedCornerShape(12.dp)
private val QueueRowShape = RoundedCornerShape(6.dp)
private val QueueThumbShape = RoundedCornerShape(6.dp)
private const val CREDITS_PREVIEW_MAX_ROWS = 3

internal fun nowPlayingIsLightSurface(palette: DesktopUiPalette): Boolean =
    !palette.isImmersive && !palette.isAmoled && palette.surface.luminance() > 0.5f

internal fun nowPlayingFocusRing(onDarkSurface: Boolean): Color =
    if (onDarkSurface) Color.White.copy(alpha = 0.80f) else Color.Black.copy(alpha = 0.78f)

internal fun nowPlayingCardFill(palette: DesktopUiPalette): Color = when {
    palette.isImmersive -> Color.White.copy(alpha = 0.05f)
    else -> palette.surface
}

internal fun nowPlayingCardHairline(palette: DesktopUiPalette): Color = when {
    palette.isImmersive -> Color.White.copy(alpha = 0.09f)
    nowPlayingIsLightSurface(palette) -> Color.Black.copy(alpha = 0.08f)
    else -> Color.White.copy(alpha = 0.06f)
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
        border = if (palette.isAmoled || palette.isImmersive) BorderStroke(0.5.dp, nowPlayingCardHairline(palette)) else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = s.t("now_playing.credits"),
                    color = palette.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                HoverLinkText(
                    text = s.t("now_playing.show_credits"),
                    color = palette.textSecondary,
                    hoverColor = palette.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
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
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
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
    val isLight = nowPlayingIsLightSurface(palette)
    val rowInteraction = remember { MutableInteractionSource() }
    val rowHovered by rowInteraction.collectIsHoveredAsState()
    var rowFocused by remember { mutableStateOf(false) }
    val showRowFocus = isKeyboardFocusVisible(rowFocused)
    val nextCover = rememberDesktopArtwork(nextTrack.coverUrl, nextTrack.localPath, services, maxDimensionPx = 128)
    val rowHoverBg = if (isLight) Color.Black.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.07f)

    Surface(
        color = nowPlayingCardFill(palette),
        shape = NowPlayingCardShape,
        border = if (palette.isAmoled || palette.isImmersive) BorderStroke(0.5.dp, nowPlayingCardHairline(palette)) else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = s.t("now_playing.next_in_queue"),
                    color = palette.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                HoverLinkText(
                    text = s.t("now_playing.open_queue"),
                    color = palette.textSecondary,
                    hoverColor = palette.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    onClick = onOpenQueue,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(QueueRowShape)
                    .background(if (rowHovered) rowHoverBg else Color.Transparent)
                    .then(if (showRowFocus) Modifier.border(2.dp, palette.accent, QueueRowShape) else Modifier)
                    .onFocusChanged { rowFocused = it.isFocused }
                    .hoverable(rowInteraction)
                    .reveraPressable(pressedScale = 0.985f, liteGpuMode = palette.liteGpuMode, onClick = onSkipToNext)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .semantics { role = Role.Button }
                    .padding(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(QueueThumbShape)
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
                    if (rowHovered || showRowFocus) {
                        Box(
                            modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.54f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(DesktopReveraIcons.Play, s.t("player.play"), tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                    }
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = nextTrack.title,
                        color = palette.textPrimary,
                        fontSize = 13.5.sp,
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
