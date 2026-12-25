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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Loop
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraAnimatedArtwork
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val PlayerCoverShape = RoundedCornerShape(10.dp)

@Composable
fun DesktopPlayerBar(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val state by rememberPlayerUiPlaybackSlice(services.playback)
    val settings by services.settings.settings.collectAsState()
    val likedTracks by services.library.likedTracks.collectAsState()
    val sleepTimerRemainingMs by services.playback.sleepTimerRemainingMs.collectAsState()
    val sleepTimerEndOfTrack by services.playback.sleepTimerEndOfTrack.collectAsState()
    val abLoop by services.playback.abLoop.collectAsState()
    val jam by services.playback.jam.collectAsState()
    val activePanel by navigator.rightPanel.collectAsState()
    val immersiveOpen by navigator.immersiveFullscreen.collectAsState()
    val track = state.currentTrack
    val coverBitmap = rememberDesktopArtwork(coverUrl = track?.coverUrl, localPath = track?.localPath, services = services)
    val coverKey = track?.id ?: track?.localPath ?: track?.coverUrl

    var isLiked by remember(track?.uri) {
        mutableStateOf(track != null && likedTracks.any { it.uri == track.uri })
    }
    LaunchedEffect(track?.uri, likedTracks) {
        if (track == null) {
            isLiked = false
            return@LaunchedEffect
        }
        val inSnapshot = likedTracks.any { it.uri == track.uri }
        isLiked = inSnapshot
        try {
            isLiked = services.library.isLiked(track.uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.warn("PlayerBar", "Could not query liked status: ${e.message}")
        }
    }

    val leftHoverSource = remember { MutableInteractionSource() }
    val leftHovered by leftHoverSource.collectIsHoveredAsState()

    // Outer floating glass capsule is provided once by DesktopAppShell in Immersive mode.
    val barModifier = if (palette.isImmersive) {
        modifier
            .fillMaxWidth()
            .height(76.dp)
    } else {
        modifier
            .fillMaxWidth()
            .height(84.dp)
            .background(palette.playerBar)
    }

    Column(modifier = barModifier) {
        if (!palette.isImmersive) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(palette.separator),
            )
        }
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isWide = maxWidth >= 1080.dp
            val isCompact = maxWidth < 820.dp
            val leftWeight = if (isCompact) 0.34f else if (isWide) 0.29f else 0.31f
            val centerWeight = if (isCompact) 0.38f else 0.35f
            val rightWeight = if (isCompact) 0.28f else if (isWide) 0.36f else 0.34f
            val coverSize = if (isCompact) 46.dp else 54.dp

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = if (isCompact) 12.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (isCompact) 8.dp else 12.dp),
            ) {
                // Left section: animated artwork, track title with inline heart, artist with inline quality metadata or LIVE badge.
                Row(
                    modifier = Modifier
                        .weight(leftWeight)
                        .hoverable(leftHoverSource),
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
                            isPlaying = state.isPlaying,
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
                                onClick = {
                                    val active = track ?: return@DesktopSwapIconButton
                                    scope.launch {
                                        try {
                                            isLiked = services.library.toggleLike(active)
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            navigator.showStatus(
                                                "Could not update liked status: ${e.message ?: "unknown error"}",
                                            )
                                        }
                                    }
                                },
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
                                            icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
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
                                val qualityLabel = track.qualityBadge()
                                val statsActive = activePanel == DesktopRightPanel.STATS
                                if (track.isLive) {
                                    DesktopQualityBadge(
                                        label = qualityLabel,
                                        active = statsActive,
                                        isLive = true,
                                        onClick = { navigator.toggleRightPanel(DesktopRightPanel.STATS) },
                                    )
                                } else if (qualityLabel.isNotBlank()) {
                                    val qualityHoverSource = remember { MutableInteractionSource() }
                                    val qualityHovered by qualityHoverSource.collectIsHoveredAsState()
                                    val qualityColor = when {
                                        statsActive -> palette.accent
                                        qualityHovered -> palette.textSecondary
                                        else -> palette.textMuted
                                    }
                                    Text(
                                        text = " · $qualityLabel",
                                        color = qualityColor,
                                        fontSize = 12.sp,
                                        fontWeight = if (statsActive) FontWeight.Medium else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .hoverable(qualityHoverSource)
                                            .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode) {
                                                navigator.toggleRightPanel(DesktopRightPanel.STATS)
                                            }
                                            .pointerHoverIcon(PointerIcon.Hand)
                                            .semantics {
                                                contentDescription = "${s.t("player.stats")}: $qualityLabel"
                                                selected = statsActive
                                            },
                                    )
                                }
                            }
                        }
                    }
                }

                // Center section: transport controls and thin scrubber.
                Column(
                    modifier = Modifier.weight(centerWeight),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    DesktopPlaybackTransport(
                        isPlaying = state.isPlaying,
                        isBuffering = state.isBuffering,
                        shuffle = state.shuffle,
                        repeat = state.repeat,
                        hasTrack = track != null,
                        primarySize = if (isCompact) 34.dp else 38.dp,
                        onToggleShuffle = {
                            scope.launch { services.playback.setShuffle(!state.shuffle) }
                        },
                        onPrevious = {
                            scope.launch { services.playback.previous() }
                        },
                        onTogglePlayPause = {
                            scope.launch { services.playback.togglePlayPause() }
                        },
                        onNext = {
                            scope.launch { services.playback.next() }
                        },
                        onCycleRepeat = {
                            scope.launch { services.playback.setRepeat(nextRepeatMode(state.repeat)) }
                        },
                    )
                    DesktopLiveSeekBar(
                        playbackController = services.playback,
                        trackKey = track?.id,
                        durationMs = state.durationMs.takeIf { it > 0L } ?: (track?.durationMs ?: 0L),
                        enabled = track != null,
                        isLive = track?.isLive == true,
                        isPlaying = state.isPlaying,
                        isBuffering = state.isBuffering,
                        speedFactor = state.speedFactor,
                        idleHeight = 4.dp,
                        activeHeight = 8.dp,
                        activeColor = if (palette.isImmersive) Color.White else palette.accent,
                        inactiveColor = Color.White.copy(alpha = 0.20f),
                        showThumbOnHover = !palette.isImmersive,
                        onSeek = { targetMs ->
                            scope.launch { services.playback.seekTo(targetMs) }
                        },
                    )
                }

                // Right section: responsive cluster that keeps volume and fullscreen reachable at every width.
                Row(
                    modifier = Modifier.weight(rightWeight),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                ) {
                    if (isWide) {
                        val sleepRemaining = sleepTimerRemainingMs
                        if (sleepRemaining != null || sleepTimerEndOfTrack) {
                            val sleepLabel = when {
                                sleepRemaining != null -> formatDurationMs(sleepRemaining)
                                else -> s.t("player.end_of_track")
                            }
                            DesktopCompactStatusPill(
                                icon = Icons.Rounded.Bedtime,
                                label = sleepLabel,
                                active = activePanel == DesktopRightPanel.DSP,
                                onClick = { navigator.openRightPanel(DesktopRightPanel.DSP) },
                            )
                            Spacer(Modifier.width(4.dp))
                        }
                        if (abLoop.active) {
                            DesktopCompactStatusPill(
                                icon = Icons.Rounded.Loop,
                                label = "A-B",
                                active = activePanel == DesktopRightPanel.DSP,
                                onClick = { navigator.openRightPanel(DesktopRightPanel.DSP) },
                            )
                            Spacer(Modifier.width(4.dp))
                        }
                    }

                    if (!isCompact && settings.showPlayerNowPlayingButton) {
                        DesktopIconButton(
                            icon = Icons.Rounded.SmartDisplay,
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
                            icon = Icons.Rounded.Lyrics,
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
                            icon = Icons.AutoMirrored.Rounded.QueueMusic,
                            contentDescription = s.t("player.queue"),
                            onClick = { navigator.toggleRightPanel(DesktopRightPanel.QUEUE) },
                            active = activePanel == DesktopRightPanel.QUEUE,
                            size = 28.dp,
                            iconSize = 17.dp,
                        )
                        Spacer(Modifier.width(1.dp))
                    }

                    if (settings.showPlayerDspButton) {
                        val dspProcessing = !state.dspBypassActive
                        DesktopIconButton(
                            icon = Icons.Rounded.Equalizer,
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
                            showActiveDot = jam.active && activePanel != DesktopRightPanel.DEVICES,
                            tint = if (jam.active) palette.accent else null,
                            size = 28.dp,
                            iconSize = 17.dp,
                        )
                    }
                    Spacer(Modifier.width(if (isCompact) 2.dp else 4.dp))
                    DesktopVolumeControl(
                        volume = state.volume,
                        muted = state.muted,
                        onToggleMute = {
                            scope.launch { services.playback.setMuted(!state.muted) }
                        },
                        onVolumeChange = { level ->
                            scope.launch {
                                services.playback.setVolume(level)
                            }
                        },
                        sliderWidth = if (isCompact) 48.dp else if (isWide) 68.dp else 56.dp,
                    )
                    Spacer(Modifier.width(2.dp))
                    DesktopIconButton(
                        icon = if (immersiveOpen) Icons.Rounded.CloseFullscreen else Icons.Rounded.OpenInFull,
                        contentDescription = if (immersiveOpen) s.t("player.fullscreen_exit") else s.t("player.fullscreen_enter"),
                        onClick = { navigator.toggleImmersiveFullscreen() },
                        active = immersiveOpen,
                        size = 28.dp,
                        iconSize = 16.dp,
                    )
                }
            }
        }
    }
}
