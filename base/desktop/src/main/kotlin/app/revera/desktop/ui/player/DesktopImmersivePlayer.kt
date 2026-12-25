/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.rounded.BlurOff
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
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
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class ImmersiveRightView(val label: String) {
    LYRICS("Lyrics"),
    QUEUE("Queue"),
    DSP("DSP"),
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
    val track = state.currentTrack

    val coverBitmap = rememberDesktopArtwork(
        coverUrl = track?.coverUrl,
        localPath = track?.localPath,
        services = services,
    )
    val artworkKey = track?.localPath ?: track?.coverUrl
    val extractedAccent = remember(artworkKey, coverBitmap, palette.accent) {
        DesktopArtworkLoader.extractAccentColor(artworkKey, coverBitmap) ?: palette.accent
    }
    val liteGpu = palette.liteGpuMode || settings.liteGpuMode

    var rightView by remember { mutableStateOf(ImmersiveRightView.LYRICS) }
    var isLiked by remember(track?.uri) {
        mutableStateOf(track != null && likedTracks.any { it.uri == track.uri })
    }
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
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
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
        ImmersiveBackdrop(
            coverBitmap = coverBitmap,
            accentColor = extractedAccent,
            liteGpu = liteGpu,
        )

        Column(modifier = Modifier.fillMaxSize()) {
            ImmersiveTopBar(
                sourceLabel = track?.source?.badgeLabel ?: "Idle",
                liteGpu = liteGpu,
                activeView = rightView,
                onSelectView = { rightView = it },
                onToggleLiteGpu = {
                    scope.launch {
                        services.settings.update { cur -> cur.copy(liteGpuMode = !cur.liteGpuMode) }
                    }
                },
                onClose = { navigator.setImmersiveFullscreen(false) },
            )

            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 40.dp, vertical = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(36.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Left column: large 340dp artwork, track metadata, quality pill, full controls.
                Column(
                    modifier = Modifier
                        .weight(0.45f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Column(
                        modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        DesktopTrackArtwork(
                            coverUrl = track?.coverUrl,
                            localPath = track?.localPath,
                            services = services,
                            size = 340.dp,
                            cornerRadius = 18.dp,
                            contentDescription = track?.title ?: "Album artwork",
                        )

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = track?.title ?: "Nothing playing",
                                    color = palette.textPrimary,
                                    fontSize = 24.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                DesktopIconButton(
                                    icon = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                    contentDescription = if (isLiked) "Unlike track" else "Like track",
                                    onClick = {
                                        val active = track ?: return@DesktopIconButton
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
                                    size = 36.dp,
                                    iconSize = 22.dp,
                                )
                            }

                            val artistAlbum = listOfNotNull(
                                track?.artist?.takeIf { it.isNotBlank() },
                                track?.album?.takeIf { it.isNotBlank() },
                            ).joinToString(" | ")
                            Text(
                                text = artistAlbum.ifBlank { "Select a track from your library to play" },
                                color = palette.textSecondary,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )

                            if (track != null) {
                                Spacer(Modifier.height(4.dp))
                                DesktopQualityBadge(
                                    label = track.qualityBadge(),
                                    active = rightView == ImmersiveRightView.STATS,
                                    onClick = {
                                        rightView = if (rightView == ImmersiveRightView.STATS) {
                                            ImmersiveRightView.LYRICS
                                        } else {
                                            ImmersiveRightView.STATS
                                        }
                                    },
                                )
                            }
                        }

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

                        DesktopPlaybackTransport(
                            isPlaying = state.isPlaying,
                            isBuffering = state.isBuffering,
                            shuffle = state.shuffle,
                            repeat = state.repeat,
                            hasTrack = track != null,
                            primarySize = 52.dp,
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
                            sliderWidth = 156.dp,
                        )
                    }
                }

                // Right column: large-typography lyrics, queue, DSP, or stats.
                Surface(
                    color = Color(0xFF0E0E12).copy(alpha = if (liteGpu) 0.88f else 0.62f),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, palette.border.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .weight(0.55f)
                        .fillMaxHeight(),
                ) {
                    when (rightView) {
                        ImmersiveRightView.LYRICS -> DesktopLyricsContent(
                            services = services,
                            largeTypography = true,
                            modifier = Modifier.fillMaxSize(),
                        )

                        ImmersiveRightView.QUEUE -> DesktopQueuePanel(
                            services = services,
                            navigator = navigator,
                            showCloseButton = false,
                            modifier = Modifier.fillMaxSize(),
                        )

                        ImmersiveRightView.DSP -> DesktopDspPanel(
                            services = services,
                            navigator = navigator,
                            showCloseButton = false,
                            modifier = Modifier.fillMaxSize(),
                        )

                        ImmersiveRightView.STATS -> DesktopStatsPanel(
                            services = services,
                            navigator = navigator,
                            showCloseButton = false,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ImmersiveBackdrop(
    coverBitmap: ImageBitmap?,
    accentColor: Color,
    liteGpu: Boolean,
) {
    // Never attach Modifier.blur when liteGpu is enabled so low-power GPUs stay blur-free.
    if (!liteGpu && coverBitmap != null) {
        Box(modifier = Modifier.fillMaxSize()) {
            Image(
                bitmap = coverBitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(56.dp),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color(0xFF0A0A0D).copy(alpha = 0.66f),
                                Color(0xFF0A0A0D).copy(alpha = 0.78f),
                                Color(0xFF07070A).copy(alpha = 0.90f),
                            ),
                        ),
                    ),
            )
        }
    } else {
        val topTint = lerp(Color(0xFF0D0D11), accentColor, 0.22f)
        val midTint = lerp(Color(0xFF0A0A0D), accentColor, 0.08f)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(topTint, midTint, Color(0xFF070709)),
                    ),
                ),
        )
    }
}

@Composable
private fun ImmersiveTopBar(
    sourceLabel: String,
    liteGpu: Boolean,
    activeView: ImmersiveRightView,
    onSelectView: (ImmersiveRightView) -> Unit,
    onToggleLiteGpu: () -> Unit,
    onClose: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val primaryTabs = listOf(
        ImmersiveRightView.LYRICS,
        ImmersiveRightView.QUEUE,
        ImmersiveRightView.DSP,
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Now Playing",
                color = palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = sourceLabel,
                color = palette.textSecondary,
                fontSize = 12.sp,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            primaryTabs.forEach { tab ->
                ImmersiveViewChip(
                    label = tab.label,
                    selected = activeView == tab,
                    onClick = { onSelectView(tab) },
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val liteShape = RoundedCornerShape(7.dp)
            Surface(
                color = if (liteGpu) palette.accent.copy(alpha = 0.16f) else palette.surfaceRaised.copy(alpha = 0.78f),
                shape = liteShape,
                border = BorderStroke(
                    1.dp,
                    if (liteGpu) palette.accent.copy(alpha = 0.7f) else palette.border,
                ),
                modifier = Modifier
                    .clip(liteShape)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(role = Role.Switch, onClick = onToggleLiteGpu),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = if (liteGpu) Icons.Rounded.BlurOff else Icons.Rounded.BlurOn,
                        contentDescription = null,
                        tint = if (liteGpu) palette.accent else palette.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Lite GPU",
                        color = if (liteGpu) palette.accent else palette.textPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            DesktopIconButton(
                icon = Icons.Rounded.CloseFullscreen,
                contentDescription = "Exit fullscreen player (Esc / F11)",
                onClick = onClose,
                size = 34.dp,
                iconSize = 19.dp,
                tint = palette.textPrimary,
            )
        }
    }
}

@Composable
private fun ImmersiveViewChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(7.dp)

    Surface(
        color = when {
            selected -> palette.accent.copy(alpha = 0.20f)
            hovered -> palette.surfaceHover.copy(alpha = 0.85f)
            else -> palette.surfaceRaised.copy(alpha = 0.70f)
        },
        shape = shape,
        border = BorderStroke(
            1.dp,
            if (selected) palette.accent else palette.border.copy(alpha = 0.8f),
        ),
        modifier = Modifier
            .clip(shape)
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            ),
    ) {
        Text(
            text = label,
            color = if (selected) palette.accent else palette.textPrimary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}
