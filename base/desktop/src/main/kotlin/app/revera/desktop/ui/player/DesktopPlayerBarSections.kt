/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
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
import app.revera.desktop.ui.DesktopClickableArtistsRow
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraAnimatedArtwork
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraStandardEasing
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable

private val PlayerCoverShape = RoundedCornerShape(10.dp)
private val PlayerExpandBadgeShape = RoundedCornerShape(6.dp)
private val PlayerLinkFocusShape = RoundedCornerShape(6.dp)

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
    coverSize: Dp,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onToggleLike: () -> Unit,
    modifier: Modifier = Modifier,
    isBuffering: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val leftHoverSource = remember { MutableInteractionSource() }
    val leftHovered by leftHoverSource.collectIsHoveredAsState()
    val coverInteraction = remember { MutableInteractionSource() }
    val coverHovered by coverInteraction.collectIsHoveredAsState()
    var coverFocused by remember { mutableStateOf(false) }
    val showCoverFocus = isKeyboardFocusVisible(coverFocused)
    val expandDescription = if (immersiveOpen) {
        s.t("player.fullscreen_exit")
    } else {
        s.t("player.fullscreen_enter")
    }
    val fadeMs = if (palette.liteGpuMode) 0 else 150

    Row(
        modifier = modifier.hoverable(leftHoverSource),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (isCompact) 10.dp else 12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(coverSize)
                .onFocusChanged { coverFocused = it.isFocused }
                .semantics {
                    contentDescription = expandDescription
                    role = Role.Button
                }
                .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode) {
                    navigator.toggleImmersiveFullscreen()
                }
                .clip(PlayerCoverShape)
                .then(if (showCoverFocus) Modifier.border(2.dp, palette.accent, PlayerCoverShape) else Modifier)
                .hoverable(coverInteraction)
                .pointerHoverIcon(PointerIcon.Hand),
        ) {
            ReveraAnimatedArtwork(
                bitmap = coverBitmap,
                artworkKey = coverKey,
                isPlaying = isPlaying,
                contentDescription = null,
                shape = PlayerCoverShape,
                modifier = Modifier.fillMaxSize(),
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
            androidx.compose.animation.AnimatedVisibility(
                visible = track != null && (coverHovered || showCoverFocus),
                enter = fadeIn(tween(fadeMs, easing = ReveraEaseOut)),
                exit = fadeOut(tween(if (palette.liteGpuMode) 0 else 110, easing = ReveraStandardEasing)),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(22.dp)
                        .clip(PlayerExpandBadgeShape)
                        .background(Color.Black.copy(alpha = 0.70f)),
                ) {
                    Icon(
                        imageVector = if (immersiveOpen) DesktopReveraIcons.FullscreenExit else DesktopReveraIcons.FullscreenEnter,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }

        Column(
            modifier = Modifier.weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val titleInteraction = remember { MutableInteractionSource() }
            val titleHovered by titleInteraction.collectIsHoveredAsState()
            var titleFocused by remember { mutableStateOf(false) }
            val showTitleFocus = isKeyboardFocusVisible(titleFocused)
            val titleModifier = if (track != null) {
                Modifier
                    .clip(PlayerLinkFocusShape)
                    .then(if (showTitleFocus) Modifier.border(2.dp, palette.accent, PlayerLinkFocusShape) else Modifier)
                    .hoverable(titleInteraction)
                    .onFocusChanged { titleFocused = it.isFocused }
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
                Modifier
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val idleTitle = when {
                    track != null -> track.title
                    isBuffering -> if (s.isRussian) "\u0417\u0430\u0433\u0440\u0443\u0437\u043A\u0430..." else "Loading..."
                    else -> s.t("player.nothing_playing")
                }
                Text(
                    text = idleTitle,
                    color = if (track != null || isBuffering) palette.textPrimary else palette.textSecondary,
                    fontSize = if (isCompact) 13.sp else 14.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textDecoration = if (track != null && titleHovered) TextDecoration.Underline else TextDecoration.None,
                    modifier = titleModifier.weight(1f, fill = false),
                )
                if (track != null && track.isLive && !isCompact) {
                    DesktopQualityBadge(
                        label = track.qualityBadge(),
                        active = activePanel == DesktopRightPanel.STATS,
                        isLive = true,
                        onClick = { navigator.toggleRightPanel(DesktopRightPanel.STATS) },
                    )
                }
            }

            if (track != null) {
                DesktopClickableArtistsRow(
                    track = track,
                    services = services,
                    navigator = navigator,
                    color = palette.textSecondary,
                    hoverColor = palette.textPrimary,
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    fallbackText = track.album.ifBlank { s.t("player.choose_track") },
                )
            } else {
                val idleSub = if (isBuffering) {
                    if (s.isRussian) "\u041F\u043E\u0434\u0433\u043E\u0442\u043E\u0432\u043A\u0430 \u0432\u043E\u0441\u043F\u0440\u043E\u0438\u0437\u0432\u0435\u0434\u0435\u043D\u0438\u044F..." else "Starting playback..."
                } else {
                    s.t("player.choose_track")
                }
                Text(
                    text = idleSub,
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            DesktopSwapIconButton(
                targetState = isLiked,
                iconFor = { liked -> if (liked) DesktopReveraIcons.FavoriteFilled else DesktopReveraIcons.Favorite },
                contentDescriptionFor = { liked -> if (liked) s.t("player.unlike") else s.t("player.like") },
                onClick = onToggleLike,
                active = isLiked,
                activeTint = palette.accent,
                activeFill = false,
                enabled = track != null,
                size = if (isCompact) 34.dp else 36.dp,
                iconSize = 18.dp,
            )
            if (!isCompact) {
                val addVisible = track != null && leftHovered
                val addAlpha by animateFloatAsState(
                    targetValue = if (addVisible) 1f else 0f,
                    animationSpec = if (palette.liteGpuMode) {
                        snap()
                    } else if (addVisible) {
                        tween(150, easing = ReveraEaseOut)
                    } else {
                        tween(110, easing = ReveraStandardEasing)
                    },
                    label = "playerAddPlaylistAlpha",
                )
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .graphicsLayer { alpha = addAlpha },
                    contentAlignment = Alignment.Center,
                ) {
                    if (addAlpha > 0.02f) {
                        DesktopIconButton(
                            icon = DesktopReveraIcons.AddToPlaylist,
                            contentDescription = s.t("player.add_to_playlist"),
                            onClick = {
                                val active = track ?: return@DesktopIconButton
                                navigator.openAddToPlaylist(active)
                            },
                            enabled = addVisible,
                            size = 34.dp,
                            iconSize = 18.dp,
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

    BoxWithConstraints(
        modifier = modifier,
        contentAlignment = Alignment.CenterEnd,
    ) {
        val availableWidth = maxWidth
        val hasSleep = sleepTimerRemainingMs != null || sleepTimerEndOfTrack
        val showSleepPill = isWide && hasSleep && availableWidth >= 372.dp
        val showAbPill = isWide && abLoopActive && availableWidth >= 432.dp
        val buttonSize = if (availableWidth >= 460.dp) 36.dp else 34.dp
        val iconGap = if (availableWidth >= 445.dp) 2.dp else 1.dp
        val sliderWidth = when {
            isCompact || availableWidth < 290.dp -> 56.dp
            availableWidth < 360.dp -> 60.dp
            availableWidth < 440.dp -> 70.dp
            else -> 84.dp
        }
        val showNowPlaying = !isCompact && settings.showPlayerNowPlayingButton && availableWidth >= 324.dp
        val showDevices = !isCompact && settings.showPlayerDevicesButton && availableWidth >= 292.dp

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            if (showSleepPill) {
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
                Spacer(Modifier.width(3.dp))
            }
            if (showAbPill) {
                DesktopCompactStatusPill(
                    icon = DesktopReveraIcons.AbLoop,
                    label = "A-B",
                    active = activePanel == DesktopRightPanel.DSP,
                    onClick = { navigator.openRightPanel(DesktopRightPanel.DSP) },
                )
                Spacer(Modifier.width(3.dp))
            }

            if (showNowPlaying) {
                DesktopIconButton(
                    icon = DesktopReveraIcons.NowPlaying,
                    contentDescription = s.t("player.now_playing_view"),
                    onClick = { navigator.toggleRightPanel(DesktopRightPanel.NOW_PLAYING) },
                    active = activePanel == DesktopRightPanel.NOW_PLAYING,
                    showActiveDot = true,
                    activeFill = true,
                    size = buttonSize,
                    iconSize = 18.dp,
                )
                Spacer(Modifier.width(iconGap))
            }

            if (!isCompact && settings.showPlayerLyricsButton) {
                DesktopIconButton(
                    icon = DesktopReveraIcons.Lyrics,
                    contentDescription = s.t("player.lyrics"),
                    onClick = { navigator.toggleRightPanel(DesktopRightPanel.LYRICS) },
                    active = activePanel == DesktopRightPanel.LYRICS,
                    showActiveDot = true,
                    activeFill = true,
                    size = buttonSize,
                    iconSize = 18.dp,
                )
                Spacer(Modifier.width(iconGap))
            }

            if (!isCompact && settings.showPlayerQueueButton) {
                DesktopIconButton(
                    icon = DesktopReveraIcons.Queue,
                    contentDescription = s.t("player.queue"),
                    onClick = { navigator.toggleRightPanel(DesktopRightPanel.QUEUE) },
                    active = activePanel == DesktopRightPanel.QUEUE,
                    showActiveDot = true,
                    activeFill = true,
                    size = buttonSize,
                    iconSize = 18.dp,
                )
                Spacer(Modifier.width(iconGap))
            }

            if (settings.showPlayerDspButton) {
                DesktopIconButton(
                    icon = DesktopReveraIcons.Dsp,
                    contentDescription = s.t("player.dsp"),
                    onClick = { navigator.toggleRightPanel(DesktopRightPanel.DSP) },
                    active = activePanel == DesktopRightPanel.DSP,
                    showActiveDot = true,
                    activeFill = true,
                    tint = if (dspProcessing) palette.textPrimary.copy(alpha = 0.88f) else null,
                    size = buttonSize,
                    iconSize = 18.dp,
                )
                Spacer(Modifier.width(iconGap))
            }

            if (showDevices) {
                DesktopIconButton(
                    icon = DesktopReveraIcons.Devices,
                    contentDescription = s.t("player.devices"),
                    onClick = { navigator.toggleRightPanel(DesktopRightPanel.DEVICES) },
                    active = activePanel == DesktopRightPanel.DEVICES,
                    showActiveDot = true,
                    activeFill = true,
                    forceActiveDot = jamActive,
                    size = buttonSize,
                    iconSize = 18.dp,
                )
            }
            Spacer(Modifier.width(if (isCompact) 2.dp else 3.dp))
            DesktopVolumeControl(
                volume = volume,
                muted = muted,
                onToggleMute = onToggleMute,
                onVolumeChange = onVolumeChange,
                sliderWidth = sliderWidth,
                buttonSize = buttonSize,
            )
            Spacer(Modifier.width(iconGap))
            DesktopIconButton(
                icon = if (immersiveOpen) DesktopReveraIcons.FullscreenExit else DesktopReveraIcons.FullscreenEnter,
                contentDescription = if (immersiveOpen) s.t("player.fullscreen_exit") else s.t("player.fullscreen_enter"),
                onClick = { navigator.toggleImmersiveFullscreen() },
                active = immersiveOpen,
                showActiveDot = true,
                activeFill = true,
                size = buttonSize,
                iconSize = 17.dp,
            )
        }
    }
}
