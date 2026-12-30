/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import app.revera.desktop.ui.LocalReveraStrings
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

    // Outer floating glass dock is provided by DesktopAppShell in Immersive mode.
    val classicDockFill = if (palette.hasWallpaper) palette.playerBar.copy(alpha = 0.92f) else palette.playerBar
    val barModifier = if (palette.isImmersive) {
        modifier
            .fillMaxWidth()
            .height(78.dp)
    } else {
        modifier
            .fillMaxWidth()
            .height(84.dp)
            .background(classicDockFill)
    }

    Column(modifier = barModifier) {
        if (!palette.isImmersive) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(if (palette.isAmoled) palette.border else palette.separator),
            )
        }
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            val isWide = maxWidth >= 1080.dp
            val isCompact = maxWidth < 820.dp
            val leftWeight = if (isCompact) 0.30f else if (isWide) 0.26f else 0.27f
            val centerWeight = if (isCompact) 0.36f else if (isWide) 0.35f else 0.35f
            val rightWeight = if (isCompact) 0.34f else if (isWide) 0.39f else 0.38f
            val coverSize = when {
                isCompact -> 46.dp
                palette.isImmersive -> 50.dp
                else -> 54.dp
            }

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = if (isCompact) 12.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (isCompact) 8.dp else 12.dp),
            ) {
                PlayerBarTrackInfoSection(
                    track = track,
                    coverBitmap = coverBitmap,
                    coverKey = coverKey,
                    isPlaying = state.isPlaying,
                    isBuffering = state.isBuffering,
                    isLiked = isLiked,
                    immersiveOpen = immersiveOpen,
                    activePanel = activePanel,
                    isCompact = isCompact,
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
                                services.logger.warn("PlayerBar", "Could not toggle liked status: ${e.message}")
                                navigator.showStatus(
                                    if (s.isRussian) {
                                        "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043E\u0431\u043D\u043E\u0432\u0438\u0442\u044C «\u041B\u044E\u0431\u0438\u043C\u044B\u0435 \u0442\u0440\u0435\u043A\u0438»"
                                    } else {
                                        "Could not update liked songs"
                                    },
                                )
                            }
                        }
                    },
                    modifier = Modifier.weight(leftWeight),
                )

                Column(
                    modifier = Modifier.weight(centerWeight),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    DesktopPlaybackTransport(
                        isPlaying = state.isPlaying,
                        isBuffering = state.isBuffering,
                        shuffle = state.shuffle,
                        repeat = state.repeat,
                        hasTrack = track != null,
                        primarySize = if (isCompact) 38.dp else 42.dp,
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
                        activeHeight = 6.dp,
                        inactiveColor = Color.White.copy(alpha = 0.18f),
                        showThumbOnHover = true,
                        onSeek = { targetMs ->
                            scope.launch { services.playback.seekTo(targetMs) }
                        },
                    )
                }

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
                    onToggleMute = {
                        scope.launch {
                            val cur = services.playback.playback.value
                            val effectivelyMuted = cur.muted || cur.volume <= 0.001f
                            services.playback.setMuted(!effectivelyMuted)
                        }
                    },
                    onVolumeChange = { level -> scope.launch { services.playback.setVolume(level) } },
                    modifier = Modifier.weight(rightWeight),
                )
            }
        }
    }
}
