/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.unit.dp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.rememberDesktopArtwork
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

    // Outer floating glass capsule is provided once by DesktopAppShell in Immersive mode.
    val barModifier = if (palette.isImmersive) {
        modifier
            .fillMaxWidth()
            .height(76.dp)
    } else {
        modifier
            .fillMaxWidth()
            .height(82.dp)
            .background(palette.playerBar)
    }

    Column(modifier = barModifier) {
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
                PlayerBarTrackInfoSection(
                    track = track,
                    coverBitmap = coverBitmap,
                    coverKey = coverKey,
                    isPlaying = state.isPlaying,
                    isLiked = isLiked,
                    immersiveOpen = immersiveOpen,
                    activePanel = activePanel,
                    isCompact = isCompact,
                    isWide = isWide,
                    coverSize = coverSize,
                    services = services,
                    navigator = navigator,
                    onToggleLike = {
                        val active = track ?: return@PlayerBarTrackInfoSection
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
                    modifier = Modifier.weight(leftWeight),
                )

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
                PlayerBarUtilityControlsSection(
                    settings = settings,
                    activePanel = activePanel,
                    immersiveOpen = immersiveOpen,
                    sleepTimerRemainingMs = sleepTimerRemainingMs,
                    sleepTimerEndOfTrack = sleepTimerEndOfTrack,
                    abLoopActive = abLoop.active,
                    dspProcessing = !state.dspBypassActive,
                    jamActive = jam.active,
                    volume = state.volume,
                    muted = state.muted,
                    isWide = isWide,
                    isCompact = isCompact,
                    navigator = navigator,
                    onToggleMute = { scope.launch { services.playback.setMuted(!state.muted) } },
                    onVolumeChange = { level -> scope.launch { services.playback.setVolume(level) } },
                    modifier = Modifier.weight(rightWeight),
                )
            }
        }
    }
}
