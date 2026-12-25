/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeMute
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.Repeat
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopPlaybackController
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.DesktopThinSlider
import app.revera.desktop.ui.look.LocalDesktopWindowVisible
import app.revera.desktop.ui.look.ReveraGlyphSwap
import app.revera.desktop.ui.look.reveraHoverLift
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.abs

private val PlayButtonDarkInk = Color(0xFF0A0A0D)
private val LiveTimestampRed = Color(0xFFFF4557)
private val SeekTimestampStyle = TextStyle(fontSize = 11.sp, fontFeatureSettings = "tnum")
private val SeekLiveTimestampStyle = SeekTimestampStyle.copy(fontWeight = FontWeight.Bold)

@Immutable
internal data class PlayerUiPlaybackSlice(
    val currentTrack: DesktopAudioTrack?,
    val isPlaying: Boolean,
    val isBuffering: Boolean,
    val durationMs: Long,
    val volume: Float,
    val muted: Boolean,
    val shuffle: Boolean,
    val repeat: Repeat,
    val dspBypassActive: Boolean,
    val speedFactor: Float,
) {
    companion object {
        fun from(state: DesktopPlaybackState): PlayerUiPlaybackSlice = PlayerUiPlaybackSlice(
            currentTrack = state.currentTrack,
            isPlaying = state.isPlaying,
            isBuffering = state.isBuffering,
            durationMs = state.durationMs,
            volume = state.volume,
            muted = state.muted,
            shuffle = state.shuffle,
            repeat = state.repeat,
            dspBypassActive = state.stats.dspBypassActive,
            speedFactor = state.stats.speedFactor,
        )
    }
}

@Composable
internal fun rememberPlayerUiPlaybackSlice(
    playbackController: DesktopPlaybackController,
): State<PlayerUiPlaybackSlice> = remember(playbackController) {
    playbackController.playback
        .map(PlayerUiPlaybackSlice::from)
        .distinctUntilChanged()
}.collectAsState(initial = PlayerUiPlaybackSlice.from(playbackController.playback.value))

internal fun nextRepeatMode(current: Repeat): Repeat = when (current) {
    Repeat.OFF -> Repeat.CONTEXT
    Repeat.CONTEXT -> Repeat.TRACK
    Repeat.TRACK -> Repeat.OFF
}

@Composable
internal fun DesktopPlaybackTransport(
    isPlaying: Boolean,
    isBuffering: Boolean,
    shuffle: Boolean,
    repeat: Repeat,
    hasTrack: Boolean,
    onToggleShuffle: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onCycleRepeat: () -> Unit,
    modifier: Modifier = Modifier,
    primarySize: Dp = 38.dp,
    spacing: Dp = 10.dp,
    secondaryTint: Color? = null,
    activeTint: Color? = null,
) {
    val palette = LocalReveraPalette.current
    val playInteraction = remember { MutableInteractionSource() }
    val playHovered by playInteraction.collectIsHoveredAsState()

    val skipButtonSize = if (primarySize >= 50.dp) 42.dp else 34.dp
    val skipIconSize = if (primarySize >= 50.dp) 26.dp else 20.dp
    val auxButtonSize = if (primarySize >= 50.dp) 38.dp else 32.dp
    val auxIconSize = if (primarySize >= 50.dp) 20.dp else 17.dp
    val buttonElevation = if (primarySize >= 50.dp) 10.dp else 4.dp

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing),
    ) {
        DesktopIconButton(
            icon = DesktopReveraIcons.Shuffle,
            contentDescription = if (shuffle) "Disable shuffle" else "Enable shuffle",
            onClick = onToggleShuffle,
            active = shuffle,
            showActiveDot = true,
            enabled = hasTrack,
            size = auxButtonSize,
            iconSize = auxIconSize,
            tint = secondaryTint,
            activeTint = activeTint,
        )
        DesktopIconButton(
            icon = DesktopReveraIcons.Previous,
            contentDescription = "Previous track",
            onClick = onPrevious,
            enabled = hasTrack,
            size = skipButtonSize,
            iconSize = skipIconSize,
            tint = secondaryTint ?: palette.textPrimary,
        )
        Box(
            modifier = Modifier
                .size(primarySize)
                .reveraHoverLift(hovered = playHovered && hasTrack, hoverScale = 1.05f, liteGpuMode = palette.liteGpuMode)
                .reveraPressable(pressedScale = 0.93f, enabled = hasTrack, liteGpuMode = palette.liteGpuMode, onClick = onTogglePlayPause)
                .shadow(
                    elevation = if (hasTrack) buttonElevation else 0.dp,
                    shape = CircleShape,
                    clip = false,
                )
                .clip(CircleShape)
                .background(
                    when {
                        !hasTrack -> palette.surfaceHover
                        playHovered -> Color.White.copy(alpha = 0.94f)
                        else -> Color.White
                    },
                )
                .hoverable(interactionSource = playInteraction, enabled = hasTrack)
                .let { if (hasTrack) it.pointerHoverIcon(PointerIcon.Hand) else it },
            contentAlignment = Alignment.Center,
        ) {
            if (isBuffering) {
                CircularProgressIndicator(
                    modifier = Modifier.size(primarySize - 4.dp),
                    color = palette.accent,
                    strokeWidth = 2.5.dp,
                    trackColor = PlayButtonDarkInk.copy(alpha = 0.16f),
                    gapSize = 0.dp,
                )
            }
            ReveraGlyphSwap(targetState = isPlaying, liteGpuMode = palette.liteGpuMode) { playing ->
                Icon(
                    imageVector = if (playing) DesktopReveraIcons.Pause else DesktopReveraIcons.Play,
                    contentDescription = if (playing) "Pause" else "Play",
                    tint = if (hasTrack) PlayButtonDarkInk else palette.textMuted,
                    modifier = Modifier.size((primarySize * 0.54f).coerceIn(19.dp, 32.dp)),
                )
            }
        }
        DesktopIconButton(
            icon = DesktopReveraIcons.Next,
            contentDescription = "Next track",
            onClick = onNext,
            enabled = hasTrack,
            size = skipButtonSize,
            iconSize = skipIconSize,
            tint = secondaryTint ?: palette.textPrimary,
        )
        DesktopIconButton(
            icon = if (repeat == Repeat.TRACK) Icons.Rounded.RepeatOne else DesktopReveraIcons.Repeat,
            contentDescription = when (repeat) {
                Repeat.OFF -> "Enable repeat all"
                Repeat.CONTEXT -> "Enable repeat track"
                Repeat.TRACK -> "Disable repeat"
            },
            onClick = onCycleRepeat,
            active = repeat != Repeat.OFF,
            showActiveDot = true,
            enabled = hasTrack,
            size = auxButtonSize,
            iconSize = auxIconSize,
            tint = secondaryTint,
            activeTint = activeTint,
        )
    }
}

@Composable
internal fun DesktopLiveSeekBar(
    playbackController: DesktopPlaybackController,
    trackKey: String?,
    durationMs: Long,
    enabled: Boolean,
    isLive: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    isPlaying: Boolean = false,
    isBuffering: Boolean = false,
    speedFactor: Float = 1.0f,
    idleHeight: Dp = 4.dp,
    activeHeight: Dp = 8.dp,
    activeColor: Color? = null,
    inactiveColor: Color? = null,
    showThumbOnHover: Boolean? = null,
    stackedTimestamps: Boolean = false,
) {
    val positionMs by remember(playbackController) {
        playbackController.playback
            .map { it.positionMs }
            .distinctUntilChanged()
    }.collectAsState(initial = playbackController.playback.value.positionMs)

    DesktopSeekBar(
        trackKey = trackKey,
        positionMs = positionMs,
        durationMs = durationMs,
        enabled = enabled,
        isLive = isLive,
        onSeek = onSeek,
        modifier = modifier,
        isPlaying = isPlaying,
        isBuffering = isBuffering,
        speedFactor = speedFactor,
        idleHeight = idleHeight,
        activeHeight = activeHeight,
        activeColor = activeColor,
        inactiveColor = inactiveColor,
        showThumbOnHover = showThumbOnHover,
        stackedTimestamps = stackedTimestamps,
    )
}

@Composable
internal fun DesktopSeekBar(
    trackKey: String?,
    positionMs: Long,
    durationMs: Long,
    enabled: Boolean,
    isLive: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    isPlaying: Boolean = false,
    isBuffering: Boolean = false,
    speedFactor: Float = 1.0f,
    idleHeight: Dp = 4.dp,
    activeHeight: Dp = 8.dp,
    activeColor: Color? = null,
    inactiveColor: Color? = null,
    showThumbOnHover: Boolean? = null,
    stackedTimestamps: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val safeDuration = durationMs.coerceAtLeast(0L)
    var isDragging by remember(trackKey) { mutableStateOf(false) }
    var dragMs by remember(trackKey) { mutableLongStateOf(positionMs) }
    var pendingSeekMs by remember(trackKey) { mutableStateOf<Long?>(null) }
    var displayPosMs by remember(trackKey) { mutableLongStateOf(positionMs) }

    // Hold the released seek target briefly until playback state catches up.
    LaunchedEffect(positionMs) {
        val pending = pendingSeekMs
        if (pending != null && abs(positionMs - pending) < 1_500L) {
            pendingSeekMs = null
        }
    }
    LaunchedEffect(pendingSeekMs) {
        if (pendingSeekMs != null) {
            delay(1_200L)
            pendingSeekMs = null
        }
    }

    // Smoothly interpolate playback position between controller ticks so the bar and timer stay fluid.
    val windowVisible = LocalDesktopWindowVisible.current
    val safeSpeed = speedFactor.takeIf { it.isFinite() && it > 0.05f } ?: 1.0f
    val tickStepMs = if (palette.liteGpuMode) 100L else 50L
    LaunchedEffect(
        trackKey,
        positionMs,
        safeDuration,
        isPlaying,
        isBuffering,
        isLive,
        isDragging,
        pendingSeekMs,
        safeSpeed,
        tickStepMs,
        windowVisible,
    ) {
        displayPosMs = positionMs
        if (!windowVisible || !isPlaying || isBuffering || isLive || isDragging || pendingSeekMs != null || safeDuration <= 0L) {
            return@LaunchedEffect
        }
        val anchorWallMs = System.nanoTime() / 1_000_000L
        val anchorPosMs = positionMs
        while (true) {
            delay(tickStepMs)
            val elapsedMs = ((System.nanoTime() / 1_000_000L) - anchorWallMs).coerceAtLeast(0L)
            val estimated = anchorPosMs + (elapsedMs * safeSpeed).toLong()
            displayPosMs = estimated.coerceIn(0L, safeDuration)
            if (estimated >= safeDuration) break
        }
    }

    val activePendingSeek = pendingSeekMs
    val rawPos = when {
        isDragging -> dragMs
        activePendingSeek != null -> activePendingSeek
        else -> displayPosMs
    }.coerceAtLeast(0L)
    val effectivePos = if (safeDuration > 0L) rawPos.coerceAtMost(safeDuration) else rawPos

    val canSeek = enabled && !isLive && safeDuration > 0L
    val displayFraction = if (safeDuration > 0L) {
        (effectivePos.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    val resolvedActiveColor = activeColor ?: if (palette.isImmersive) Color.White else palette.accent
    val resolvedInactiveColor = inactiveColor ?: Color.White.copy(alpha = 0.20f)
    val resolvedShowThumb = showThumbOnHover ?: !palette.isImmersive
    val endTimeStyle = if (isLive) SeekLiveTimestampStyle else SeekTimestampStyle

    val sliderContent: @Composable (Modifier) -> Unit = { sliderModifier ->
        DesktopThinSlider(
            value = displayFraction,
            onValueChange = { fraction ->
                if (!canSeek) return@DesktopThinSlider
                isDragging = true
                dragMs = (fraction.coerceIn(0f, 1f) * safeDuration.toFloat()).toLong()
            },
            onValueChangeFinished = {
                if (!canSeek) return@DesktopThinSlider
                val target = dragMs.coerceIn(0L, safeDuration)
                pendingSeekMs = target
                isDragging = false
                onSeek(target)
            },
            enabled = canSeek,
            loading = isBuffering,
            idleHeight = idleHeight,
            activeHeight = activeHeight,
            activeColor = resolvedActiveColor,
            inactiveColor = resolvedInactiveColor,
            showThumbOnHover = resolvedShowThumb,
            modifier = sliderModifier,
        )
    }

    if (stackedTimestamps) {
        Column(modifier = modifier.fillMaxWidth()) {
            sliderContent(Modifier.fillMaxWidth())
            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = formatDurationMs(effectivePos),
                    color = palette.textSecondary,
                    style = SeekTimestampStyle,
                    maxLines = 1,
                )
                Text(
                    text = if (isLive) "LIVE" else formatDurationMs(safeDuration),
                    color = if (isLive) LiveTimestampRed else palette.textSecondary,
                    style = endTimeStyle,
                    maxLines = 1,
                )
            }
        }
    } else {
        Row(
            modifier = modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = formatDurationMs(effectivePos),
                color = palette.textSecondary,
                style = SeekTimestampStyle,
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.widthIn(min = 38.dp),
            )
            sliderContent(Modifier.weight(1f))
            Text(
                text = if (isLive) "LIVE" else formatDurationMs(safeDuration),
                color = if (isLive) LiveTimestampRed else palette.textSecondary,
                style = endTimeStyle,
                maxLines = 1,
                modifier = Modifier.widthIn(min = 38.dp),
            )
        }
    }
}

@Composable
internal fun DesktopVolumeControl(
    volume: Float,
    muted: Boolean,
    onToggleMute: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    sliderWidth: Dp = 88.dp,
    activeColor: Color? = null,
    inactiveColor: Color? = null,
    iconTint: Color? = null,
) {
    val palette = LocalReveraPalette.current
    var dragging by remember { mutableStateOf(false) }
    var localVolume by remember { mutableFloatStateOf(volume.coerceIn(0f, 1f)) }
    var pendingVolume by remember { mutableStateOf<Float?>(null) }

    LaunchedEffect(volume, muted) {
        if (!dragging) {
            val target = volume.coerceIn(0f, 1f)
            localVolume = target
            val pending = pendingVolume
            if (pending != null && (muted || abs(target - pending) <= 0.015f)) {
                pendingVolume = null
            }
        }
    }
    LaunchedEffect(pendingVolume) {
        if (pendingVolume != null) {
            delay(300L)
            pendingVolume = null
        }
    }

    val effectiveVolume = when {
        dragging -> localVolume
        pendingVolume != null -> pendingVolume ?: 0f
        muted -> 0f
        else -> volume.coerceIn(0f, 1f)
    }

    val volumeIcon = when {
        muted || effectiveVolume <= 0.001f -> Icons.AutoMirrored.Rounded.VolumeOff
        effectiveVolume < 0.08f -> Icons.AutoMirrored.Rounded.VolumeMute
        effectiveVolume < 0.50f -> Icons.AutoMirrored.Rounded.VolumeDown
        else -> Icons.AutoMirrored.Rounded.VolumeUp
    }

    val resolvedActive = when {
        muted -> palette.textMuted
        activeColor != null -> activeColor
        palette.isImmersive -> Color.White
        else -> palette.accent
    }
    val resolvedInactive = inactiveColor ?: Color.White.copy(alpha = 0.20f)

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        DesktopIconButton(
            icon = volumeIcon,
            contentDescription = if (muted) "Unmute" else "Mute",
            onClick = onToggleMute,
            active = muted,
            activeTint = palette.warning,
            tint = iconTint,
            size = 30.dp,
            iconSize = 18.dp,
        )
        DesktopThinSlider(
            value = effectiveVolume,
            onValueChange = { v ->
                val clamped = v.coerceIn(0f, 1f)
                dragging = true
                localVolume = clamped
                pendingVolume = clamped
                onVolumeChange(clamped)
            },
            onValueChangeFinished = {
                dragging = false
            },
            idleHeight = 4.dp,
            activeHeight = 7.dp,
            activeColor = resolvedActive,
            inactiveColor = resolvedInactive,
            showThumbOnHover = true,
            modifier = Modifier.width(sliderWidth),
        )
    }
}
