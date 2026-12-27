/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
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
import androidx.compose.ui.draw.clip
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
import app.revera.desktop.runtime.buildDesktopShareUrl
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopMeshGradient
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val ImmersiveArtShape = RoundedCornerShape(14.dp)
private val ImmersiveStageShape = RoundedCornerShape(16.dp)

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
                                        onClick = {
                                            val active = track ?: return@ImmersiveGhostIconButton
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
                                            if (copyPlayerTextToClipboard(target)) {
                                                navigator.showStatus(s.t("hero.link_copied"))
                                            } else {
                                                navigator.showStatus(target)
                                            }
                                        },
                                    )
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
                                    onClick = { rightView = ImmersiveRightView.DSP },
                                )
                                if (sleepTimerRemainingMs != null) {
                                    Text(
                                        text = formatDurationMs(sleepTimerRemainingMs ?: 0L),
                                        color = palette.accent,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(end = 6.dp),
                                    )
                                }
                                Spacer(Modifier.width(6.dp))
                                DesktopVolumeControl(
                                    volume = state.volume,
                                    muted = state.muted,
                                    onToggleMute = { scope.launch { services.playback.setMuted(!state.muted) } },
                                    onVolumeChange = { level -> scope.launch { services.playback.setVolume(level) } },
                                    sliderWidth = 156.dp,
                                    activeColor = Color.White,
                                    inactiveColor = Color.White.copy(alpha = 0.22f),
                                    iconTint = Color.White.copy(alpha = 0.85f),
                                )
                                Spacer(Modifier.width(6.dp))
                                ImmersiveGhostIconButton(
                                    icon = if (abLoop.active) DesktopReveraIcons.Repeat else DesktopReveraIcons.AbLoop,
                                    tooltip = "A-B loop",
                                    active = abLoop.active,
                                    enabled = true,
                                    liteGpu = liteGpu,
                                    iconSize = 18.dp,
                                    onClick = { rightView = ImmersiveRightView.DSP },
                                )
                            }
                        }
                    }

                    // Borderless open lyrics directly over the live mesh; frosted glass sheet for utility tabs.
                    val isLyricsView = rightView == ImmersiveRightView.LYRICS
                    val stageMod = Modifier
                        .weight(if (isUltrawide) 0.58f else 0.56f)
                        .fillMaxHeight()
                        .let { base ->
                            if (isLyricsView) {
                                base
                            } else {
                                base
                                    .clip(ImmersiveStageShape)
                                    .background(Color(0x780B0B10), ImmersiveStageShape)
                                    .border(1.dp, Color.White.copy(alpha = 0.08f), ImmersiveStageShape)
                            }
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
            }
        }
    }
}
