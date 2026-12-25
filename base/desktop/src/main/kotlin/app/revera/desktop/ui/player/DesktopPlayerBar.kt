/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun DesktopPlayerBar(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val state by services.playback.playback.collectAsState()
    val likedTracks by services.library.likedTracks.collectAsState()
    val activePanel by navigator.rightPanel.collectAsState()
    val immersiveOpen by navigator.immersiveFullscreen.collectAsState()
    val track = state.currentTrack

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

    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(88.dp)
            .background(palette.playerBar),
    ) {
        HorizontalDivider(color = palette.border, thickness = 1.dp)
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Left section (~30%): artwork, metadata, quality pill, like toggle.
            Row(
                modifier = Modifier.weight(0.30f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DesktopTrackArtwork(
                    coverUrl = track?.coverUrl,
                    localPath = track?.localPath,
                    services = services,
                    size = 56.dp,
                    cornerRadius = 8.dp,
                    contentDescription = if (track != null) {
                        "Open fullscreen player for ${track.title}"
                    } else {
                        "Open fullscreen player"
                    },
                    onClick = { navigator.toggleImmersiveFullscreen() },
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = track?.title ?: "Nothing playing",
                        color = if (track != null) palette.textPrimary else palette.textMuted,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = track?.artist?.ifBlank { track.album } ?: "Choose a track to start listening",
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (track != null) {
                            DesktopQualityBadge(
                                label = track.qualityBadge(),
                                active = activePanel == DesktopRightPanel.STATS,
                                onClick = { navigator.toggleRightPanel(DesktopRightPanel.STATS) },
                            )
                        }
                    }
                }
                DesktopIconButton(
                    icon = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = if (isLiked) "Remove from liked songs" else "Save to liked songs",
                    onClick = {
                        val active = track ?: return@DesktopIconButton
                        scope.launch {
                            try {
                                isLiked = services.library.toggleLike(active)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                navigator.showStatus("Could not update liked status: ${e.message ?: "unknown error"}")
                            }
                        }
                    },
                    active = isLiked,
                    enabled = track != null,
                    size = 34.dp,
                    iconSize = 19.dp,
                )
            }

            // Center section (~40%): transport controls and seekbar.
            Column(
                modifier = Modifier.weight(0.40f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                DesktopPlaybackTransport(
                    isPlaying = state.isPlaying,
                    isBuffering = state.isBuffering,
                    shuffle = state.shuffle,
                    repeat = state.repeat,
                    hasTrack = track != null,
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
                DesktopSeekBar(
                    trackKey = track?.id,
                    positionMs = state.positionMs,
                    durationMs = state.durationMs.takeIf { it > 0L } ?: (track?.durationMs ?: 0L),
                    enabled = track != null,
                    isLive = track?.isLive == true,
                    onSeek = { targetMs ->
                        scope.launch { services.playback.seekTo(targetMs) }
                    },
                )
            }

            // Right section (~30%): drawer toggles, volume control, immersive fullscreen.
            Row(
                modifier = Modifier.weight(0.30f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                DesktopIconButton(
                    icon = Icons.Rounded.Lyrics,
                    contentDescription = "Toggle lyrics panel",
                    onClick = { navigator.toggleRightPanel(DesktopRightPanel.LYRICS) },
                    active = activePanel == DesktopRightPanel.LYRICS,
                    size = 32.dp,
                    iconSize = 18.dp,
                )
                Spacer(Modifier.width(2.dp))
                DesktopIconButton(
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    contentDescription = "Toggle queue panel",
                    onClick = { navigator.toggleRightPanel(DesktopRightPanel.QUEUE) },
                    active = activePanel == DesktopRightPanel.QUEUE,
                    size = 32.dp,
                    iconSize = 19.dp,
                )
                Spacer(Modifier.width(2.dp))
                val dspProcessing = !state.stats.dspBypassActive
                DesktopIconButton(
                    icon = Icons.Rounded.Equalizer,
                    contentDescription = "Toggle audio and DSP panel",
                    onClick = { navigator.toggleRightPanel(DesktopRightPanel.DSP) },
                    active = activePanel == DesktopRightPanel.DSP,
                    tint = if (dspProcessing) palette.accent.copy(alpha = 0.85f) else null,
                    size = 32.dp,
                    iconSize = 19.dp,
                )
                Spacer(Modifier.width(2.dp))
                DesktopIconButton(
                    icon = Icons.Rounded.Devices,
                    contentDescription = "Toggle devices and audio source panel",
                    onClick = { navigator.toggleRightPanel(DesktopRightPanel.DEVICES) },
                    active = activePanel == DesktopRightPanel.DEVICES,
                    size = 32.dp,
                    iconSize = 18.dp,
                )
                Spacer(Modifier.width(6.dp))
                DesktopVolumeControl(
                    volume = state.volume,
                    muted = state.muted,
                    onToggleMute = {
                        scope.launch { services.playback.setMuted(!state.muted) }
                    },
                    onVolumeChange = { level ->
                        scope.launch {
                            if (state.muted && level > 0f) {
                                services.playback.setMuted(false)
                            }
                            services.playback.setVolume(level)
                        }
                    },
                    sliderWidth = 88.dp,
                )
                Spacer(Modifier.width(4.dp))
                DesktopIconButton(
                    icon = if (immersiveOpen) Icons.Rounded.CloseFullscreen else Icons.Rounded.OpenInFull,
                    contentDescription = if (immersiveOpen) "Exit fullscreen player" else "Expand fullscreen player",
                    onClick = { navigator.toggleImmersiveFullscreen() },
                    active = immersiveOpen,
                    size = 32.dp,
                    iconSize = 18.dp,
                )
            }
        }
    }
}
