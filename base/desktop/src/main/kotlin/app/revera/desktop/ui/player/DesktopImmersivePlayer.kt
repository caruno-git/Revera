/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.BlurOff
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Loop
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopMeshGradient
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val PAUSED_ART_SCALE = 0.94f

private enum class ImmersiveRightView(val label: String) {
    LYRICS("Lyrics"),
    QUEUE("Queue"),
    DSP("DSP"),
    CREDITS("Credits"),
    STATS("Stats"),
}

@Composable
fun DesktopImmersivePlayer(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val state by services.playback.playback.collectAsState()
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

    val artScale by animateFloatAsState(
        targetValue = if (state.isPlaying || track == null) 1f else PAUSED_ART_SCALE,
        animationSpec = if (liteGpu) snap() else spring(Spring.DampingRatioLowBouncy, Spring.StiffnessLow),
        label = "immersivePauseShrink",
    )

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
            modifier = Modifier.fillMaxSize(),
            trackKey = track?.id,
            liteGpuMode = liteGpu,
            continuous = false,
            blurRadius = 72.dp,
            scrimAlpha = 0.26f,
        )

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
                onToggleLiteGpu = {
                    scope.launch { services.settings.update { cur -> cur.copy(liteGpuMode = !cur.liteGpuMode) } }
                },
                onClose = { navigator.setImmersiveFullscreen(false) },
            )

            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(start = 42.dp, end = 36.dp, top = 8.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(36.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(0.44f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Column(
                        modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Box(modifier = Modifier.graphicsLayer { scaleX = artScale; scaleY = artScale }) {
                            DesktopTrackArtwork(
                                coverUrl = track?.coverUrl,
                                localPath = track?.localPath,
                                services = services,
                                size = 336.dp,
                                cornerRadius = 16.dp,
                                shadowElevation = 24.dp,
                                borderColor = Color.White.copy(alpha = 0.16f),
                                contentDescription = track?.title ?: "Album artwork",
                            )
                        }

                        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = track?.title ?: "Nothing playing",
                                color = Color.White,
                                fontSize = 26.sp,
                                lineHeight = 32.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val artistAlbum = listOfNotNull(
                                track?.artist?.takeIf { it.isNotBlank() },
                                track?.album?.takeIf { it.isNotBlank() },
                            ).joinToString(" · ")
                            Text(
                                text = artistAlbum.ifBlank { "Select a track from your library to play" },
                                color = Color.White.copy(alpha = 0.76f),
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ImmersiveGlassAction(
                                icon = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                description = if (isLiked) "Remove from liked songs" else "Save to liked songs",
                                active = isLiked,
                                enabled = track != null,
                                onClick = {
                                    val active = track ?: return@ImmersiveGlassAction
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
                            ImmersiveGlassAction(
                                icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                description = "Add to playlist",
                                enabled = track != null,
                                onClick = { track?.let(navigator::openAddToPlaylist) },
                            )
                            ImmersiveGlassAction(
                                icon = Icons.Rounded.Info,
                                description = "View track credits",
                                active = rightView == ImmersiveRightView.CREDITS,
                                enabled = track != null,
                                onClick = { rightView = ImmersiveRightView.CREDITS },
                            )
                            ImmersiveGlassAction(
                                icon = Icons.Rounded.Bedtime,
                                description = "Sleep timer settings",
                                active = sleepTimerRemainingMs != null || sleepTimerEndOfTrack,
                                onClick = { rightView = ImmersiveRightView.DSP },
                            )
                            ImmersiveGlassAction(
                                icon = Icons.Rounded.Loop,
                                description = "A-B loop settings",
                                active = abLoop.active,
                                onClick = { rightView = ImmersiveRightView.DSP },
                            )
                            val remaining = sleepTimerRemainingMs
                            if (remaining != null) {
                                Text(formatDurationMs(remaining), color = palette.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }

                        DesktopSeekBar(
                            trackKey = track?.id,
                            positionMs = state.positionMs,
                            durationMs = state.durationMs.takeIf { it > 0L } ?: (track?.durationMs ?: 0L),
                            enabled = track != null,
                            isLive = track?.isLive == true,
                            isBuffering = state.isBuffering,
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
                                    if (state.muted && level > 0f) services.playback.setMuted(false)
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

                Surface(
                    color = Color(0xFF0A0A10).copy(alpha = if (liteGpu) 0.82f else 0.44f),
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                    modifier = Modifier.weight(0.56f).fillMaxHeight(),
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

@Composable
private fun ImmersiveGlassAction(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    active: Boolean = false,
    enabled: Boolean = true,
) {
    DesktopIconButton(
        icon = icon,
        contentDescription = description,
        onClick = onClick,
        active = active,
        enabled = enabled,
        size = 36.dp,
        iconSize = 19.dp,
        tint = Color.White.copy(alpha = 0.88f),
        glassSurface = true,
    )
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
    onToggleLiteGpu: () -> Unit,
    onClose: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val tabs = listOf(ImmersiveRightView.LYRICS, ImmersiveRightView.QUEUE, ImmersiveRightView.DSP, ImmersiveRightView.CREDITS)

    Row(
        modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 28.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        DesktopQualityBadge(label = qualityLabel, active = statsActive, isLive = isLive, onClick = onToggleStats)

        Surface(
            color = Color.White.copy(alpha = 0.08f),
            shape = RoundedCornerShape(999.dp),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
        ) {
            Row(modifier = Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                tabs.forEach { tab ->
                    ImmersiveSegmentChip(label = tab.label, selected = activeView == tab, onClick = { onSelectView(tab) })
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val liteShape = RoundedCornerShape(999.dp)
            Surface(
                color = if (liteGpu) palette.accent.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.09f),
                shape = liteShape,
                border = BorderStroke(1.dp, if (liteGpu) palette.accent.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.14f)),
                modifier = Modifier.clip(liteShape).pointerHoverIcon(PointerIcon.Hand).clickable(role = Role.Switch, onClick = onToggleLiteGpu),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = if (liteGpu) Icons.Rounded.BlurOff else Icons.Rounded.BlurOn,
                        contentDescription = null,
                        tint = if (liteGpu) palette.accent else Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(15.dp),
                    )
                    Text("Lite GPU", color = if (liteGpu) palette.accent else Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
            DesktopIconButton(
                icon = Icons.Rounded.CloseFullscreen,
                contentDescription = "Exit fullscreen player (Esc / F11)",
                onClick = onClose,
                size = 34.dp,
                iconSize = 18.dp,
                tint = Color.White,
                glassSurface = true,
            )
        }
    }
}

@Composable
private fun ImmersiveSegmentChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (selected) Color.White.copy(alpha = 0.22f) else if (hovered) Color.White.copy(alpha = 0.10f) else Color.Transparent)
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource, indication = null, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else Color.White.copy(alpha = 0.74f),
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}
