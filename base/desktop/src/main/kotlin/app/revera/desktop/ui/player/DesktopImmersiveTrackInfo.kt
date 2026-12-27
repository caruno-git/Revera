/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.runtime.buildDesktopShareUrl
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.copyToDesktopClipboard
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopReveraIcons

private val ImmersiveStageShape = RoundedCornerShape(16.dp)

@Composable
internal fun ImmersiveTrackMetaRow(
    track: DesktopAudioTrack?,
    isLiked: Boolean,
    liteGpu: Boolean,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onToggleLike: () -> Unit,
) {
    val s = LocalReveraStrings.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = track?.title ?: s.t("player.nothing_playing"),
                color = Color.White,
                fontSize = 25.sp,
                lineHeight = 31.sp,
                letterSpacing = (-0.4).sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val artistName = track?.artist?.takeIf { it.isNotBlank() }
            val distinctAlbumName = track?.album
                ?.takeIf { it.isNotBlank() && !it.equals(track.title, ignoreCase = true) }
            if (track == null || (artistName == null && distinctAlbumName == null)) {
                Text(
                    text = s.t("player.choose_track"),
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (artistName != null) {
                        val artistInteraction = remember { MutableInteractionSource() }
                        val artistHovered by artistInteraction.collectIsHoveredAsState()
                        val artistMod = (if (distinctAlbumName != null) Modifier.widthIn(max = 220.dp) else Modifier.weight(1f, fill = false))
                            .hoverable(artistInteraction)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable(
                                interactionSource = artistInteraction,
                                indication = null,
                                role = Role.Button,
                            ) {
                                navigator.setImmersiveFullscreen(false)
                                val artistUri = track.primaryArtistUri
                                if (!artistUri.isNullOrBlank()) {
                                    navigator.navigate(DesktopRoute.ContextDetail(artistUri, MediaKind.ARTIST, artistName))
                                } else {
                                    navigator.navigate(DesktopRoute.Search(artistName))
                                }
                            }
                        Text(
                            text = artistName,
                            color = if (artistHovered) Color.White else Color.White.copy(alpha = 0.78f),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textDecoration = if (artistHovered) TextDecoration.Underline else TextDecoration.None,
                            modifier = artistMod,
                        )
                    }
                    if (distinctAlbumName != null) {
                        if (artistName != null) {
                            Text(
                                text = " · ",
                                color = Color.White.copy(alpha = 0.50f),
                                fontSize = 15.sp,
                                maxLines = 1,
                            )
                        }
                        val albumUri = track.albumUri?.takeIf { it.isNotBlank() }
                        val albumInteraction = remember { MutableInteractionSource() }
                        val albumHovered by albumInteraction.collectIsHoveredAsState()
                        val albumMod = if (albumUri != null) {
                            Modifier
                                .weight(1f, fill = false)
                                .hoverable(albumInteraction)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(
                                    interactionSource = albumInteraction,
                                    indication = null,
                                    role = Role.Button,
                                ) {
                                    navigator.setImmersiveFullscreen(false)
                                    navigator.navigate(DesktopRoute.ContextDetail(albumUri, MediaKind.ALBUM, distinctAlbumName))
                                }
                        } else {
                            Modifier.weight(1f, fill = false)
                        }
                        Text(
                            text = distinctAlbumName,
                            color = if (albumUri != null && albumHovered) Color.White else Color.White.copy(alpha = 0.66f),
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textDecoration = if (albumUri != null && albumHovered) TextDecoration.Underline else TextDecoration.None,
                            modifier = albumMod,
                        )
                    }
                }
            }
            if (track != null) {
                Spacer(Modifier.height(4.dp))
                if (track.isLive) {
                    DesktopQualityBadge(
                        label = track.qualityBadge(),
                        active = false,
                        isLive = true,
                        onClick = {
                            navigator.setImmersiveFullscreen(false)
                            navigator.openRightPanel(DesktopRightPanel.STATS)
                        },
                    )
                } else {
                    DesktopTrackSourceSelector(
                        track = track,
                        services = services,
                        navigator = navigator,
                        pillStyle = true,
                        onDarkSurface = true,
                        onOpenStats = {
                            navigator.setImmersiveFullscreen(false)
                            navigator.openRightPanel(DesktopRightPanel.STATS)
                        },
                    )
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ImmersiveGhostIconButton(
                icon = if (isLiked) DesktopReveraIcons.FavoriteFilled else DesktopReveraIcons.Favorite,
                tooltip = if (isLiked) s.t("player.unlike") else s.t("player.like"),
                active = isLiked,
                enabled = track != null,
                liteGpu = liteGpu,
                onClick = onToggleLike,
            )
            ImmersiveGhostIconButton(
                icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                tooltip = s.t("player.add_to_playlist"),
                active = false,
                enabled = track != null,
                liteGpu = liteGpu,
                onClick = { track?.let(navigator::openAddToPlaylist) },
            )
            ImmersiveGhostIconButton(
                icon = DesktopReveraIcons.Share,
                tooltip = s.t("hero.share"),
                active = false,
                enabled = track != null,
                liteGpu = liteGpu,
                iconSize = 18.dp,
                onClick = {
                    val active = track ?: return@ImmersiveGhostIconButton
                    val target = buildDesktopShareUrl(active.uri)
                        ?: listOf(active.title, active.artist).filter { it.isNotBlank() }.joinToString(" - ").ifBlank { active.uri }
                    if (copyToDesktopClipboard(target)) {
                        navigator.showStatus(s.t("hero.link_copied"))
                    } else {
                        navigator.showStatus(target)
                    }
                },
            )
        }
    }
}

@Composable
internal fun ImmersiveUtilityControlsRow(
    sleepTimerRemainingMs: Long?,
    sleepTimerEndOfTrack: Boolean,
    volume: Float,
    muted: Boolean,
    abLoopActive: Boolean,
    liteGpu: Boolean,
    onOpenDsp: () -> Unit,
    onToggleMute: () -> Unit,
    onVolumeChange: (Float) -> Unit,
) {
    val palette = LocalReveraPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        val sleepActive = sleepTimerRemainingMs != null || sleepTimerEndOfTrack
        ImmersiveGhostIconButton(
            icon = DesktopReveraIcons.SleepTimer,
            tooltip = "Sleep timer",
            active = sleepActive,
            enabled = true,
            liteGpu = liteGpu,
            iconSize = 18.dp,
            onClick = onOpenDsp,
        )
        if (sleepTimerRemainingMs != null) {
            Text(
                text = formatDurationMs(sleepTimerRemainingMs),
                color = palette.accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(end = 6.dp),
            )
        }
        Spacer(Modifier.width(6.dp))
        DesktopVolumeControl(
            volume = volume,
            muted = muted,
            onToggleMute = onToggleMute,
            onVolumeChange = onVolumeChange,
            sliderWidth = 156.dp,
            activeColor = Color.White,
            inactiveColor = Color.White.copy(alpha = 0.22f),
            iconTint = Color.White.copy(alpha = 0.85f),
        )
        Spacer(Modifier.width(6.dp))
        ImmersiveGhostIconButton(
            icon = if (abLoopActive) DesktopReveraIcons.Repeat else DesktopReveraIcons.AbLoop,
            tooltip = "A-B loop",
            active = abLoopActive,
            enabled = true,
            liteGpu = liteGpu,
            iconSize = 18.dp,
            onClick = onOpenDsp,
        )
    }
}

@Composable
internal fun ImmersiveRightStage(
    rightView: ImmersiveRightView,
    track: DesktopAudioTrack?,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    // Borderless open lyrics directly over the live mesh; frosted glass sheet for utility tabs.
    val isLyricsView = rightView == ImmersiveRightView.LYRICS
    val stageMod = if (isLyricsView) {
        modifier
    } else {
        modifier
            .clip(ImmersiveStageShape)
            .background(Color(0x780B0B10), ImmersiveStageShape)
            .border(1.dp, Color.White.copy(alpha = 0.08f), ImmersiveStageShape)
    }

    Box(modifier = stageMod) {
        val fill = Modifier.fillMaxSize()
        when (rightView) {
            ImmersiveRightView.LYRICS -> DesktopLyricsContent(
                services = services,
                largeTypography = true,
                modifier = fill,
                navigator = navigator,
                transparentHeader = true,
                minimalFullscreenChrome = true,
            )
            ImmersiveRightView.QUEUE -> DesktopQueuePanel(services, navigator, modifier = fill, showCloseButton = false)
            ImmersiveRightView.DSP -> DesktopDspPanel(services, navigator, modifier = fill, showCloseButton = false)
            ImmersiveRightView.CREDITS -> DesktopTrackCreditsContent(track, services, modifier = fill)
        }
    }
}
