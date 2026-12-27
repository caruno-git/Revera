/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraAnimatedArtwork
import app.revera.desktop.ui.look.reveraPressable

private val PlayerCoverShape = RoundedCornerShape(6.dp)

@Composable
internal fun PlayerBarTrackInfoSection(
    track: DesktopAudioTrack?,
    coverBitmap: ImageBitmap?,
    coverKey: Any?,
    isPlaying: Boolean,
    isLiked: Boolean,
    immersiveOpen: Boolean,
    activePanel: DesktopRightPanel,
    isCompact: Boolean,
    isWide: Boolean,
    coverSize: Dp,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onToggleLike: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val leftHoverSource = remember { MutableInteractionSource() }
    val leftHovered by leftHoverSource.collectIsHoveredAsState()

    Row(
        modifier = modifier.hoverable(leftHoverSource),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (isCompact) 9.dp else 11.dp),
    ) {
        Box(
            modifier = Modifier
                .size(coverSize)
                .reveraPressable(pressedScale = 0.94f, liteGpuMode = palette.liteGpuMode) {
                    navigator.toggleImmersiveFullscreen()
                }
                .pointerHoverIcon(PointerIcon.Hand),
        ) {
            ReveraAnimatedArtwork(
                bitmap = coverBitmap,
                artworkKey = coverKey,
                isPlaying = isPlaying,
                contentDescription = if (immersiveOpen) {
                    s.t("player.fullscreen_exit")
                } else {
                    s.t("player.fullscreen_enter")
                },
                shape = PlayerCoverShape,
                modifier = Modifier
                    .fillMaxSize()
                    .border(
                        width = 1.dp,
                        color = if (palette.isImmersive) palette.glassEdge else palette.border.copy(alpha = 0.6f),
                        shape = PlayerCoverShape,
                    ),
                pauseShrink = false,
                liteGpuMode = palette.liteGpuMode,
            ) {
                Box(
                    modifier = Modifier.fillMaxSize().background(palette.surfaceRaised),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = DesktopReveraIcons.ReveraLogo,
                        contentDescription = null,
                        tint = palette.textMuted,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val titleInteraction = remember { MutableInteractionSource() }
                val titleHovered by titleInteraction.collectIsHoveredAsState()
                val titleModifier = if (track != null) {
                    Modifier
                        .weight(1f, fill = false)
                        .hoverable(titleInteraction)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(
                            interactionSource = titleInteraction,
                            indication = null,
                            role = Role.Button,
                        ) {
                            val albumUri = track.albumUri
                            if (!albumUri.isNullOrBlank()) {
                                navigator.navigate(
                                    DesktopRoute.ContextDetail(albumUri, MediaKind.ALBUM, track.album),
                                )
                            } else {
                                navigator.toggleRightPanel(DesktopRightPanel.NOW_PLAYING)
                            }
                        }
                } else {
                    Modifier.weight(1f, fill = false)
                }
                Text(
                    text = track?.title ?: s.t("player.nothing_playing"),
                    color = if (track != null) palette.textPrimary else palette.textMuted,
                    fontSize = if (isCompact) 13.sp else 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textDecoration = if (track != null && titleHovered) TextDecoration.Underline else TextDecoration.None,
                    modifier = titleModifier,
                )
                Spacer(Modifier.width(6.dp))
                DesktopSwapIconButton(
                    targetState = isLiked,
                    iconFor = { liked -> if (liked) DesktopReveraIcons.FavoriteFilled else DesktopReveraIcons.Favorite },
                    contentDescriptionFor = { liked -> if (liked) s.t("player.unlike") else s.t("player.like") },
                    onClick = onToggleLike,
                    active = isLiked,
                    enabled = track != null,
                    size = if (isCompact) 26.dp else 28.dp,
                    iconSize = 16.dp,
                )
                if (!isCompact) {
                    AnimatedVisibility(
                        visible = track != null && leftHovered,
                        enter = fadeIn(),
                        exit = fadeOut(),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Spacer(Modifier.width(2.dp))
                            DesktopIconButton(
                                icon = DesktopReveraIcons.AddToPlaylist,
                                contentDescription = s.t("player.add_to_playlist"),
                                onClick = {
                                    val active = track ?: return@DesktopIconButton
                                    navigator.openAddToPlaylist(active)
                                },
                                size = 28.dp,
                                iconSize = 17.dp,
                            )
                        }
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (track?.isLive == true) Arrangement.spacedBy(7.dp) else Arrangement.Start,
            ) {
                val artistInteraction = remember { MutableInteractionSource() }
                val artistHovered by artistInteraction.collectIsHoveredAsState()
                val canOpenArtist = track != null &&
                    (!track.primaryArtistUri.isNullOrBlank() || track.artist.isNotBlank())
                val artistModifier = if (canOpenArtist) {
                    val activeTrack = track
                    Modifier
                        .weight(1f, fill = false)
                        .hoverable(artistInteraction)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(
                            interactionSource = artistInteraction,
                            indication = null,
                            role = Role.Button,
                        ) {
                            val artistUri = activeTrack.primaryArtistUri
                            if (!artistUri.isNullOrBlank()) {
                                navigator.navigate(
                                    DesktopRoute.ContextDetail(artistUri, MediaKind.ARTIST, activeTrack.artist),
                                )
                            } else if (activeTrack.artist.isNotBlank()) {
                                navigator.navigate(DesktopRoute.Search(activeTrack.artist))
                            }
                        }
                } else {
                    Modifier.weight(1f, fill = false)
                }
                Text(
                    text = track?.artist?.ifBlank { track.album } ?: s.t("player.choose_track"),
                    color = if (canOpenArtist && artistHovered) palette.textPrimary else palette.textSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textDecoration = if (canOpenArtist && artistHovered) TextDecoration.Underline else TextDecoration.None,
                    modifier = artistModifier,
                )
                if (track != null && !isCompact) {
                    val statsActive = activePanel == DesktopRightPanel.STATS
                    if (track.isLive) {
                        DesktopQualityBadge(
                            label = track.qualityBadge(),
                            active = statsActive,
                            isLive = true,
                            onClick = { navigator.toggleRightPanel(DesktopRightPanel.STATS) },
                        )
                    } else {
                        DesktopTrackSourceSelector(
                            track = track,
                            services = services,
                            navigator = navigator,
                            statsActive = statsActive,
                            compactLabel = !isWide,
                            prefixDot = true,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlayerBarUtilityControlsSection(
    settings: DesktopSettings,
    activePanel: DesktopRightPanel,
    immersiveOpen: Boolean,
    sleepTimerRemainingMs: Long?,
    sleepTimerEndOfTrack: Boolean,
    abLoopActive: Boolean,
    dspProcessing: Boolean,
    jamActive: Boolean,
    volume: Float,
    muted: Boolean,
    isWide: Boolean,
    isCompact: Boolean,
    navigator: DesktopNavigator,
    onToggleMute: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
    ) {
        if (isWide) {
            if (sleepTimerRemainingMs != null || sleepTimerEndOfTrack) {
                val sleepLabel = when {
                    sleepTimerRemainingMs != null -> formatDurationMs(sleepTimerRemainingMs)
                    else -> s.t("player.end_of_track")
                }
                DesktopCompactStatusPill(
                    icon = DesktopReveraIcons.SleepTimer,
                    label = sleepLabel,
                    active = activePanel == DesktopRightPanel.DSP,
                    onClick = { navigator.openRightPanel(DesktopRightPanel.DSP) },
                )
                Spacer(Modifier.width(4.dp))
            }
            if (abLoopActive) {
                DesktopCompactStatusPill(
                    icon = DesktopReveraIcons.AbLoop,
                    label = "A-B",
                    active = activePanel == DesktopRightPanel.DSP,
                    onClick = { navigator.openRightPanel(DesktopRightPanel.DSP) },
                )
                Spacer(Modifier.width(4.dp))
            }
        }

        if (!isCompact && settings.showPlayerNowPlayingButton) {
            DesktopIconButton(
                icon = DesktopReveraIcons.NowPlaying,
                contentDescription = s.t("player.now_playing_view"),
                onClick = { navigator.toggleRightPanel(DesktopRightPanel.NOW_PLAYING) },
                active = activePanel == DesktopRightPanel.NOW_PLAYING,
                size = 28.dp,
                iconSize = 17.dp,
            )
            Spacer(Modifier.width(1.dp))
        }

        if (!isCompact && settings.showPlayerLyricsButton) {
            DesktopIconButton(
                icon = DesktopReveraIcons.Lyrics,
                contentDescription = s.t("player.lyrics"),
                onClick = { navigator.toggleRightPanel(DesktopRightPanel.LYRICS) },
                active = activePanel == DesktopRightPanel.LYRICS,
                size = 28.dp,
                iconSize = 17.dp,
            )
            Spacer(Modifier.width(1.dp))
        }

        if (!isCompact && settings.showPlayerQueueButton) {
            DesktopIconButton(
                icon = DesktopReveraIcons.Queue,
                contentDescription = s.t("player.queue"),
                onClick = { navigator.toggleRightPanel(DesktopRightPanel.QUEUE) },
                active = activePanel == DesktopRightPanel.QUEUE,
                size = 28.dp,
                iconSize = 17.dp,
            )
            Spacer(Modifier.width(1.dp))
        }

        if (settings.showPlayerDspButton) {
            DesktopIconButton(
                icon = DesktopReveraIcons.Dsp,
                contentDescription = s.t("player.dsp"),
                onClick = { navigator.toggleRightPanel(DesktopRightPanel.DSP) },
                active = activePanel == DesktopRightPanel.DSP,
                tint = if (dspProcessing) palette.accent.copy(alpha = 0.85f) else null,
                size = 28.dp,
                iconSize = 17.dp,
            )
            Spacer(Modifier.width(1.dp))
        }

        if (!isCompact && settings.showPlayerDevicesButton) {
            DesktopIconButton(
                icon = DesktopReveraIcons.Devices,
                contentDescription = s.t("player.devices"),
                onClick = { navigator.toggleRightPanel(DesktopRightPanel.DEVICES) },
                active = activePanel == DesktopRightPanel.DEVICES,
                showActiveDot = jamActive && activePanel != DesktopRightPanel.DEVICES,
                tint = if (jamActive) palette.accent else null,
                size = 28.dp,
                iconSize = 17.dp,
            )
        }
        Spacer(Modifier.width(if (isCompact) 2.dp else 4.dp))
        DesktopVolumeControl(
            volume = volume,
            muted = muted,
            onToggleMute = onToggleMute,
            onVolumeChange = onVolumeChange,
            sliderWidth = if (isCompact) 48.dp else if (isWide) 68.dp else 56.dp,
        )
        Spacer(Modifier.width(2.dp))
        DesktopIconButton(
            icon = if (immersiveOpen) DesktopReveraIcons.FullscreenExit else DesktopReveraIcons.FullscreenEnter,
            contentDescription = if (immersiveOpen) s.t("player.fullscreen_exit") else s.t("player.fullscreen_enter"),
            onClick = { navigator.toggleImmersiveFullscreen() },
            active = immersiveOpen,
            size = 28.dp,
            iconSize = 16.dp,
        )
    }
}
