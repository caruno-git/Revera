/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopGlassTabRow
import app.revera.desktop.ui.look.DesktopMeshGradient
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.LocalDesktopBackdrop
import app.revera.desktop.ui.look.ReveraAnimatedArtwork
import app.revera.desktop.ui.look.desktopBackdropSource
import app.revera.desktop.ui.look.rememberDesktopLayerBackdrop
import app.revera.desktop.ui.look.reveraLiquidGlass
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val ImmersiveArtShape = RoundedCornerShape(16.dp)
private val ImmersiveStageShape = RoundedCornerShape(22.dp)

private enum class ImmersiveRightView {
    LYRICS,
    QUEUE,
    DSP,
    CREDITS,
    STATS,
}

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
    val track = state.currentTrack

    val coverBitmap = rememberDesktopArtwork(track?.coverUrl, track?.localPath, services)
    val artworkKey = track?.localPath ?: track?.coverUrl ?: track?.id
    val meshColors = remember(artworkKey, coverBitmap) {
        DesktopArtworkLoader.extractMeshColors(artworkKey, coverBitmap)
    }
    val liteGpu = palette.liteGpuMode || settings.liteGpuMode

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

    val qualityPillLabel = remember(track) {
        if (track == null) {
            "Idle"
        } else {
            val badge = track.qualityBadge()
            val src = track.source.badgeLabel
            if (badge.equals(src, ignoreCase = true)) src else "$src · $badge"
        }
    }

    val meshBackdrop = rememberDesktopLayerBackdrop()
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
        // Layered cinematic Fullscreen backdrop (blurred artwork + normalized mesh + vignette + grain).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .desktopBackdropSource(backdrop = meshBackdrop, clearColor = Color.Black),
        ) {
            DesktopMeshGradient(
                colors = meshColors,
                artwork = coverBitmap,
                modifier = Modifier.fillMaxSize(),
                trackKey = track?.id,
                liteGpuMode = liteGpu,
                continuous = false,
                blurRadius = 74.dp,
                scrimAlpha = 0.42f,
            )
        }

        CompositionLocalProvider(LocalDesktopBackdrop provides meshBackdrop) {
            Column(modifier = Modifier.fillMaxSize()) {
            ImmersiveTopBar(
                qualityLabel = qualityPillLabel,
                isLive = track?.isLive == true,
                statsActive = rightView == ImmersiveRightView.STATS,
                liteGpu = liteGpu,
                activeView = rightView,
                onToggleStats = {
                    rightView = if (rightView == ImmersiveRightView.STATS) ImmersiveRightView.LYRICS else ImmersiveRightView.STATS
                },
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
                    isUltrawide -> 376.dp
                    isCompact -> 244.dp
                    maxHeight < 680.dp -> 260.dp
                    else -> 336.dp
                }
                val hPad = if (isCompact) 22.dp else if (isUltrawide) 56.dp else 40.dp
                val splitGap = if (isCompact) 22.dp else 38.dp
                val coverGlowColor = remember(meshColors, palette.accent) {
                    meshColors.firstOrNull()?.copy(alpha = 0.55f) ?: palette.accent.copy(alpha = 0.45f)
                }

                Row(
                    modifier = Modifier
                        .widthIn(max = 1520.dp)
                        .fillMaxSize()
                        .padding(start = hPad, end = hPad, top = 8.dp, bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(splitGap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                Column(
                    modifier = Modifier.weight(if (isUltrawide) 0.42f else 0.44f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Column(
                        modifier = Modifier.widthIn(max = if (isUltrawide) 450.dp else 410.dp).fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(if (isCompact) 12.dp else 16.dp),
                    ) {
                        ReveraAnimatedArtwork(
                            bitmap = coverBitmap,
                            artworkKey = artworkKey,
                            isPlaying = state.isPlaying || track == null,
                            contentDescription = track?.title ?: "Album artwork",
                            shape = ImmersiveArtShape,
                            modifier = Modifier
                                .size(artSize)
                                .shadow(
                                    elevation = if (liteGpu) 0.dp else 28.dp,
                                    shape = ImmersiveArtShape,
                                    clip = false,
                                    ambientColor = coverGlowColor,
                                    spotColor = Color.Black.copy(alpha = 0.85f),
                                ),
                            pauseShrink = true,
                            liteGpuMode = liteGpu,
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

                        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = track?.title ?: s.t("player.nothing_playing"),
                                color = Color.White,
                                fontSize = 26.sp,
                                lineHeight = 32.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val artistName = track?.artist?.takeIf { it.isNotBlank() }
                            val albumName = track?.album?.takeIf { it.isNotBlank() }
                            if (track == null || (artistName == null && albumName == null)) {
                                Text(
                                    text = s.t("player.choose_track"),
                                    color = Color.White.copy(alpha = 0.76f),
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
                                        val artistMod = (if (albumName != null) Modifier.widthIn(max = 240.dp) else Modifier.weight(1f, fill = false))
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
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            textDecoration = if (artistHovered) TextDecoration.Underline else TextDecoration.None,
                                            modifier = artistMod,
                                        )
                                    }
                                    if (albumName != null) {
                                        if (artistName != null) {
                                            Text(
                                                text = " · ",
                                                color = Color.White.copy(alpha = 0.56f),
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
                                                    navigator.navigate(DesktopRoute.ContextDetail(albumUri, MediaKind.ALBUM, albumName))
                                                }
                                        } else {
                                            Modifier.weight(1f, fill = false)
                                        }
                                        Text(
                                            text = albumName,
                                            color = if (albumUri != null && albumHovered) Color.White else Color.White.copy(alpha = 0.74f),
                                            fontSize = 15.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            textDecoration = if (albumUri != null && albumHovered) TextDecoration.Underline else TextDecoration.None,
                                            modifier = albumMod,
                                        )
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            DesktopSwapIconButton(
                                targetState = isLiked,
                                iconFor = { liked -> if (liked) DesktopReveraIcons.FavoriteFilled else DesktopReveraIcons.Favorite },
                                contentDescriptionFor = { liked -> if (liked) s.t("player.unlike") else s.t("player.like") },
                                active = isLiked,
                                enabled = track != null,
                                size = 36.dp,
                                iconSize = 19.dp,
                                tint = Color.White.copy(alpha = 0.88f),
                                glassSurface = true,
                                liteGpuMode = liteGpu,
                                onClick = {
                                    val active = track ?: return@DesktopSwapIconButton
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
                            DesktopSwapIconButton(
                                targetState = track?.uri,
                                iconFor = { DesktopReveraIcons.Playlists },
                                contentDescriptionFor = { s.t("player.add_to_playlist") },
                                enabled = track != null,
                                size = 36.dp,
                                iconSize = 19.dp,
                                tint = Color.White.copy(alpha = 0.88f),
                                glassSurface = true,
                                liteGpuMode = liteGpu,
                                onClick = { track?.let(navigator::openAddToPlaylist) },
                            )
                            val creditsOpen = rightView == ImmersiveRightView.CREDITS
                            DesktopSwapIconButton(
                                targetState = creditsOpen,
                                iconFor = { DesktopReveraIcons.Info },
                                contentDescriptionFor = { s.t("now_playing.show_credits") },
                                active = creditsOpen,
                                enabled = track != null,
                                size = 36.dp,
                                iconSize = 19.dp,
                                tint = Color.White.copy(alpha = 0.88f),
                                glassSurface = true,
                                liteGpuMode = liteGpu,
                                onClick = { rightView = ImmersiveRightView.CREDITS },
                            )
                            val sleepActive = sleepTimerRemainingMs != null || sleepTimerEndOfTrack
                            DesktopSwapIconButton(
                                targetState = sleepActive,
                                iconFor = { DesktopReveraIcons.SleepTimer },
                                contentDescriptionFor = { "Sleep timer settings" },
                                active = sleepActive,
                                size = 36.dp,
                                iconSize = 19.dp,
                                tint = Color.White.copy(alpha = 0.88f),
                                glassSurface = true,
                                liteGpuMode = liteGpu,
                                onClick = { rightView = ImmersiveRightView.DSP },
                            )
                            DesktopSwapIconButton(
                                targetState = abLoop.active,
                                iconFor = { active -> if (active) DesktopReveraIcons.Repeat else DesktopReveraIcons.AbLoop },
                                contentDescriptionFor = { "A-B loop settings" },
                                active = abLoop.active,
                                size = 36.dp,
                                iconSize = 19.dp,
                                tint = Color.White.copy(alpha = 0.88f),
                                glassSurface = true,
                                liteGpuMode = liteGpu,
                                onClick = { rightView = ImmersiveRightView.DSP },
                            )
                            val remaining = sleepTimerRemainingMs
                            if (remaining != null) {
                                Text(formatDurationMs(remaining), color = palette.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }

                        DesktopLiveSeekBar(
                            playbackController = services.playback,
                            trackKey = track?.id,
                            durationMs = state.durationMs.takeIf { it > 0L } ?: (track?.durationMs ?: 0L),
                            enabled = track != null,
                            isLive = track?.isLive == true,
                            isPlaying = state.isPlaying,
                            isBuffering = state.isBuffering,
                            speedFactor = state.speedFactor,
                            idleHeight = 6.dp,
                            activeHeight = 11.dp,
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

                        DesktopVolumeControl(
                            volume = state.volume,
                            muted = state.muted,
                            onToggleMute = { scope.launch { services.playback.setMuted(!state.muted) } },
                            onVolumeChange = { level ->
                                scope.launch {
                                    services.playback.setVolume(level)
                                }
                            },
                            sliderWidth = 176.dp,
                            activeColor = Color.White,
                            inactiveColor = Color.White.copy(alpha = 0.22f),
                            iconTint = Color.White.copy(alpha = 0.88f),
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(if (isUltrawide) 0.58f else 0.56f)
                        .fillMaxHeight()
                        .reveraLiquidGlass(
                            shape = ImmersiveStageShape,
                            tint = Color(0xA60B0B10),
                            elevated = true,
                            refraction = true,
                            rim = true,
                            liteGpuMode = liteGpu,
                        ),
                ) {
                    val fill = Modifier.fillMaxSize()
                    when (rightView) {
                        ImmersiveRightView.LYRICS -> DesktopLyricsContent(services, largeTypography = true, modifier = fill, navigator = navigator, transparentHeader = true)
                        ImmersiveRightView.QUEUE -> DesktopQueuePanel(services, navigator, modifier = fill, showCloseButton = false)
                        ImmersiveRightView.DSP -> DesktopDspPanel(services, navigator, modifier = fill, showCloseButton = false)
                        ImmersiveRightView.CREDITS -> DesktopTrackCreditsContent(track, services, modifier = fill)
                        ImmersiveRightView.STATS -> DesktopStatsPanel(services, navigator, modifier = fill, showCloseButton = false)
                    }
                }
                }
            }
        }
        }
    }
}

@Composable
private fun ImmersiveTopBar(
    qualityLabel: String,
    isLive: Boolean,
    statsActive: Boolean,
    liteGpu: Boolean,
    activeView: ImmersiveRightView,
    onToggleStats: () -> Unit,
    onSelectView: (ImmersiveRightView) -> Unit,
    onClose: () -> Unit,
) {
    val s = LocalReveraStrings.current
    val tabs = remember {
        listOf(
            ImmersiveRightView.LYRICS,
            ImmersiveRightView.QUEUE,
            ImmersiveRightView.DSP,
            ImmersiveRightView.CREDITS,
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 28.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        DesktopQualityBadge(label = qualityLabel, active = statsActive, isLive = isLive, onClick = onToggleStats)

        DesktopGlassTabRow(
            items = tabs,
            selected = activeView,
            labelOf = { view ->
                when (view) {
                    ImmersiveRightView.LYRICS -> s.t("player.lyrics")
                    ImmersiveRightView.QUEUE -> s.t("player.queue")
                    ImmersiveRightView.DSP -> s.t("player.dsp")
                    ImmersiveRightView.CREDITS -> s.t("now_playing.credits")
                    ImmersiveRightView.STATS -> s.t("player.stats")
                }
            },
            onSelect = onSelectView,
            liteGpuMode = liteGpu,
        )

        DesktopIconButton(
            icon = DesktopReveraIcons.FullscreenExit,
            contentDescription = s.t("player.fullscreen_exit"),
            onClick = onClose,
            size = 34.dp,
            iconSize = 18.dp,
            tint = Color.White,
            glassSurface = true,
        )
    }
}
