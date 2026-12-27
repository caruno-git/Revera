/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopMeshGradient
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val ImmersiveArtShape = RoundedCornerShape(14.dp)

@Composable
fun DesktopImmersivePlayer(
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
    val track = state.currentTrack

    val coverBitmap = rememberDesktopArtwork(track?.coverUrl, track?.localPath, services)
    val artworkKey = track?.localPath ?: track?.coverUrl ?: track?.id
    val meshColors = remember(artworkKey, coverBitmap) {
        DesktopArtworkLoader.extractMeshColors(artworkKey, coverBitmap)
    }
    val liteGpu = palette.liteGpuMode || settings.liteGpuMode
    val canvasEnabled = settings.showCanvasVideos && !settings.dataSaverEnabled
    val trackCanvas = rememberTrackCanvas(
        trackUri = track?.uri,
        nextTrackUri = null,
        services = services,
        enabled = canvasEnabled,
    )
    var showCanvasVideo by remember(track?.uri, canvasEnabled) { mutableStateOf(true) }
    var rightView by remember { mutableStateOf(ImmersiveRightView.LYRICS) }
    var isLiked by remember(track?.uri) { mutableStateOf(track != null && likedTracks.any { it.uri == track.uri }) }
    LaunchedEffect(track?.uri, likedTracks) {
        if (track == null) {
            isLiked = false
            return@LaunchedEffect
        }
        isLiked = likedTracks.any { it.uri == track.uri }
        try {
            isLiked = services.library.isLiked(track.uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.warn("ImmersivePlayer", "Failed to check liked state: ${e.message}")
        }
    }

    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }

    Box(
        modifier = modifier
            .fillMaxSize()
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && (event.key == Key.Escape || event.key == Key.F11)) {
                    navigator.setImmersiveFullscreen(false)
                    true
                } else {
                    false
                }
            },
    ) {
        DesktopMeshGradient(
            colors = meshColors,
            artwork = coverBitmap,
            modifier = Modifier.fillMaxSize(),
            trackKey = track?.id,
            liteGpuMode = liteGpu,
            continuous = false,
            blurRadius = 74.dp,
            scrimAlpha = 0.44f,
        )

        Column(modifier = Modifier.fillMaxSize()) {
            ImmersiveTopBar(
                activeView = rightView,
                liteGpu = liteGpu,
                onSelectView = { rightView = it },
                onClose = { navigator.setImmersiveFullscreen(false) },
            )

            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                val isUltrawide = maxWidth >= 1560.dp
                val isCompact = maxWidth < 960.dp
                val artSize = when {
                    isUltrawide -> 396.dp
                    isCompact -> 252.dp
                    maxHeight < 680.dp -> 268.dp
                    else -> 352.dp
                }
                val hPad = if (isCompact) 24.dp else if (isUltrawide) 64.dp else 44.dp
                val splitGap = if (isCompact) 24.dp else 44.dp
                val coverGlowColor = remember(meshColors, palette.accent) {
                    meshColors.firstOrNull()?.copy(alpha = 0.55f) ?: palette.accent.copy(alpha = 0.45f)
                }

                Row(
                    modifier = Modifier
                        .widthIn(max = 1520.dp)
                        .fillMaxSize()
                        .padding(start = hPad, end = hPad, top = 4.dp, bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(splitGap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(if (isUltrawide) 0.42f else 0.44f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Column(
                            modifier = Modifier
                                .widthIn(max = if (isUltrawide) 452.dp else 412.dp)
                                .fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(if (isCompact) 12.dp else 16.dp),
                        ) {
                            ImmersiveArtworkOrCanvas(
                                canvas = trackCanvas,
                                showCanvas = showCanvasVideo,
                                coverBitmap = coverBitmap,
                                artworkKey = artworkKey,
                                isPlaying = state.isPlaying || track == null,
                                contentDescription = track?.title ?: "Album artwork",
                                artSize = artSize,
                                shape = ImmersiveArtShape,
                                coverGlowColor = coverGlowColor,
                                liteGpu = liteGpu,
                                onToggleCanvas = { showCanvasVideo = !showCanvasVideo },
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(ImmersiveArtShape)
                                        .background(Color.White.copy(alpha = 0.08f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = DesktopReveraIcons.ReveraLogo,
                                        contentDescription = null,
                                        tint = Color.White.copy(alpha = 0.55f),
                                        modifier = Modifier.size(88.dp),
                                    )
                                }
                            }

                            ImmersiveTrackMetaRow(
                                track = track,
                                isLiked = isLiked,
                                liteGpu = liteGpu,
                                services = services,
                                navigator = navigator,
                                onToggleLike = {
                                    val active = track ?: return@ImmersiveTrackMetaRow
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
                                idleHeight = 5.dp,
                                activeHeight = 10.dp,
                                activeColor = Color.White,
                                inactiveColor = Color.White.copy(alpha = 0.24f),
                                showThumbOnHover = false,
                                stackedTimestamps = true,
                                onSeek = { targetMs -> scope.launch { services.playback.seekTo(targetMs) } },
                            )

                            DesktopPlaybackTransport(
                                isPlaying = state.isPlaying,
                                isBuffering = state.isBuffering,
                                shuffle = state.shuffle,
                                repeat = state.repeat,
                                hasTrack = track != null,
                                primarySize = 58.dp,
                                spacing = 14.dp,
                                secondaryTint = Color.White.copy(alpha = 0.88f),
                                activeTint = palette.accent,
                                onToggleShuffle = { scope.launch { services.playback.setShuffle(!state.shuffle) } },
                                onPrevious = { scope.launch { services.playback.previous() } },
                                onTogglePlayPause = { scope.launch { services.playback.togglePlayPause() } },
                                onNext = { scope.launch { services.playback.next() } },
                                onCycleRepeat = { scope.launch { services.playback.setRepeat(nextRepeatMode(state.repeat)) } },
                            )

                            ImmersiveUtilityControlsRow(
                                sleepTimerRemainingMs = sleepTimerRemainingMs,
                                sleepTimerEndOfTrack = sleepTimerEndOfTrack,
                                volume = state.volume,
                                muted = state.muted,
                                abLoopActive = abLoop.active,
                                liteGpu = liteGpu,
                                onOpenDsp = { rightView = ImmersiveRightView.DSP },
                                onToggleMute = { scope.launch { services.playback.setMuted(!state.muted) } },
                                onVolumeChange = { level -> scope.launch { services.playback.setVolume(level) } },
                            )
                        }
                    }

                    ImmersiveRightStage(
                        rightView = rightView,
                        track = track,
                        services = services,
                        navigator = navigator,
                        modifier = Modifier
                            .weight(if (isUltrawide) 0.58f else 0.56f)
                            .fillMaxHeight(),
                    )
                }
            }
        }
    }
}
