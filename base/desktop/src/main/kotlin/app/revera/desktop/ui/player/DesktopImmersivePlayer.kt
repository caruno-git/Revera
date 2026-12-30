/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.LocalDesktopBackdrop
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.rememberDesktopLayerBackdrop
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val ImmersiveArtShape = RoundedCornerShape(18.dp)
private val NeutralArtworkShadowColor = Color.Black.copy(alpha = 0.55f)

@Composable
fun DesktopImmersivePlayer(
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
    val track = state.currentTrack

    val coverBitmap = rememberDesktopArtwork(track?.coverUrl, track?.localPath, services)
    val artworkKey = track?.localPath ?: track?.coverUrl ?: track?.id
    val meshColors = remember(artworkKey, coverBitmap) {
        DesktopArtworkLoader.extractMeshColors(artworkKey, coverBitmap)
    }
    val coverSeed = meshColors.firstOrNull()

    val liteGpu = palette.liteGpuMode || settings.liteGpuMode
    val canvasEnabled = settings.showCanvasVideos && !settings.dataSaverEnabled
    val trackCanvas = rememberTrackCanvas(
        trackUri = track?.uri,
        nextTrackUri = null,
        services = services,
        enabled = canvasEnabled,
    )
    var showCanvasVideo by remember(track?.uri, canvasEnabled) { mutableStateOf(true) }
    var rightView by remember { mutableStateOf<ImmersiveRightView?>(ImmersiveRightView.LYRICS) }
    var lastNonNullView by remember { mutableStateOf(ImmersiveRightView.LYRICS) }
    rightView?.let { lastNonNullView = it }

    val toggleRightView: (ImmersiveRightView) -> Unit = { view ->
        rightView = if (rightView == view) null else view
    }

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

    val fullscreenBackdrop = rememberDesktopLayerBackdrop()
    val focusRequester = remember { FocusRequester() }
    val keyboardSeekAccumulator = remember { DesktopKeyboardSeekAccumulator() }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }

    Box(
        modifier = modifier
            .fillMaxSize()
            .focusRequester(focusRequester)
            .focusable()
            .immersiveKeyboardShortcuts(
                services = services,
                navigator = navigator,
                scope = scope,
                onToggleView = toggleRightView,
                seekAccumulator = keyboardSeekAccumulator,
            ),
    ) {
        ImmersiveBackdropAtmosphere(
            backdrop = fullscreenBackdrop,
            meshColors = meshColors,
            coverBitmap = coverBitmap,
            trackKey = track?.id,
            liteGpu = liteGpu,
        )

        CompositionLocalProvider(LocalDesktopBackdrop provides fullscreenBackdrop) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val isUltrawide = maxWidth >= 1560.dp
                val isCompact = maxWidth < 960.dp
                val hPad = if (isCompact) 20.dp else if (isUltrawide) 64.dp else 44.dp
                val splitGap = if (isCompact) 24.dp else 44.dp
                val stageHeight = (maxHeight - 96.dp).coerceAtLeast(360.dp)
                val splitFraction by animateFloatAsState(
                    targetValue = if (rightView != null) 1f else 0f,
                    animationSpec = if (liteGpu) snap() else tween(220, easing = ReveraEaseOut),
                    label = "immersiveSplitFraction",
                )

                val contentWidth = minOf((maxWidth - hPad * 2).coerceAtLeast(320.dp), 1520.dp)
                val targetLeftSplitWidth = ((contentWidth - splitGap) * (if (isUltrawide) 0.42f else 0.44f)).coerceAtLeast(280.dp)
                val targetRightWidth = ((contentWidth - splitGap) * (if (isUltrawide) 0.58f else 0.56f)).coerceAtLeast(260.dp)
                val centeredLeftWidth = minOf(contentWidth, if (isUltrawide) 468.dp else 444.dp)
                val activeLeftSlotWidth = lerp(centeredLeftWidth, targetLeftSplitWidth, splitFraction)
                val leftInnerMaxWidth = minOf(activeLeftSlotWidth, if (isUltrawide) 456.dp else 436.dp)
                val widthBoundArt = minOf(leftInnerMaxWidth, if (isCompact) 264.dp else 340.dp)
                val heightBoundArt = (stageHeight * 0.42f).coerceIn(220.dp, 340.dp)
                val artSize = minOf(widthBoundArt, heightBoundArt)
                val animatedGap = splitGap * splitFraction
                val animatedRightWidth = targetRightWidth * splitFraction

                Column(modifier = Modifier.fillMaxSize()) {
                    ImmersiveTopBar(
                        isLive = track?.isLive == true,
                        activeView = rightView,
                        liteGpu = liteGpu,
                        compact = isCompact,
                        onToggleView = toggleRightView,
                        onClose = { navigator.setImmersiveFullscreen(false) },
                    )

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(start = hPad, end = hPad, top = 8.dp, bottom = 28.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            modifier = Modifier
                                .widthIn(max = 1520.dp)
                                .fillMaxHeight(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Column(
                                modifier = Modifier
                                    .width(activeLeftSlotWidth)
                                    .fillMaxHeight()
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .widthIn(max = leftInnerMaxWidth)
                                        .fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(if (isCompact) 12.dp else 14.dp),
                                ) {
                                    ImmersiveArtworkOrCanvas(
                                        canvas = trackCanvas,
                                        showCanvas = showCanvasVideo,
                                        coverBitmap = coverBitmap,
                                        artworkKey = artworkKey,
                                        isPlaying = state.isPlaying || track == null,
                                        contentDescription = track?.title ?: s.t("media.cover_artwork"),
                                        artSize = artSize,
                                        shape = ImmersiveArtShape,
                                        coverGlowColor = NeutralArtworkShadowColor,
                                        liteGpu = liteGpu,
                                        onToggleCanvas = { showCanvasVideo = !showCanvasVideo },
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .clip(ImmersiveArtShape)
                                                .background(Color.White.copy(alpha = 0.06f))
                                                .border(0.5.dp, Color.White.copy(alpha = 0.10f), ImmersiveArtShape),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = DesktopReveraIcons.ReveraLogo,
                                                contentDescription = null,
                                                tint = Color.White.copy(alpha = 0.55f),
                                                modifier = Modifier.size(84.dp),
                                            )
                                        }
                                    }

                                    ImmersiveTrackMetaRow(
                                        track = track,
                                        isLiked = isLiked,
                                        activeRightView = rightView,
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
                                                    services.logger.warn("ImmersivePlayer", "Could not toggle liked status: ${e.message}")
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
                                        onToggleCredits = { toggleRightView(ImmersiveRightView.CREDITS) },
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
                                        activeColor = Color.White,
                                        inactiveColor = Color.White.copy(alpha = 0.24f),
                                        showThumbOnHover = true,
                                        stackedTimestamps = true,
                                        onSeek = { targetMs -> scope.launch { services.playback.seekTo(targetMs) } },
                                    )

                                    DesktopPlaybackTransport(
                                        isPlaying = state.isPlaying,
                                        isBuffering = state.isBuffering,
                                        shuffle = state.shuffle,
                                        repeat = state.repeat,
                                        hasTrack = track != null,
                                        primarySize = 52.dp,
                                        spacing = 14.dp,
                                        secondaryTint = Color.White.copy(alpha = 0.86f),
                                        activeTint = Color.White,
                                        onToggleShuffle = { scope.launch { services.playback.setShuffle(!state.shuffle) } },
                                        onPrevious = { scope.launch { services.playback.previous() } },
                                        onTogglePlayPause = { scope.launch { services.playback.togglePlayPause() } },
                                        onNext = { scope.launch { services.playback.next() } },
                                        onCycleRepeat = { scope.launch { services.playback.setRepeat(nextRepeatMode(state.repeat)) } },
                                    )

                                    ImmersiveUtilityControlsRow(
                                        activeRightView = rightView,
                                        jamActive = jam.active,
                                        sleepTimerRemainingMs = sleepTimerRemainingMs,
                                        sleepTimerEndOfTrack = sleepTimerEndOfTrack,
                                        volume = state.volume,
                                        muted = state.muted,
                                        abLoopActive = abLoop.active,
                                        liteGpu = liteGpu,
                                        compact = isCompact,
                                        onToggleDsp = { toggleRightView(ImmersiveRightView.DSP) },
                                        onToggleDevices = { toggleRightView(ImmersiveRightView.DEVICES) },
                                        onToggleMute = {
                                            scope.launch {
                                                val cur = services.playback.playback.value
                                                val effectivelyMuted = cur.muted || cur.volume <= 0.001f
                                                services.playback.setMuted(!effectivelyMuted)
                                            }
                                        },
                                        onVolumeChange = { level -> scope.launch { services.playback.setVolume(level) } },
                                    )
                                }
                            }

                            if (splitFraction > 0.005f || rightView != null) {
                                Spacer(Modifier.width(animatedGap))
                                Box(
                                    modifier = Modifier
                                        .width(animatedRightWidth)
                                        .fillMaxHeight()
                                        .clipToBounds(),
                                ) {
                                    ImmersiveRightStage(
                                        rightView = rightView ?: lastNonNullView,
                                        track = track,
                                        coverSeed = coverSeed,
                                        liteGpu = liteGpu,
                                        services = services,
                                        navigator = navigator,
                                        modifier = Modifier
                                            .wrapContentWidth(align = Alignment.Start, unbounded = true)
                                            .width(targetRightWidth)
                                            .fillMaxHeight()
                                            .graphicsLayer { alpha = splitFraction },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
