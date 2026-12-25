/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.Repeat
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.formatDurationMs
import kotlinx.coroutines.delay
import kotlin.math.abs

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
) {
    val palette = LocalReveraPalette.current
    val playInteraction = remember { MutableInteractionSource() }
    val playHovered by playInteraction.collectIsHoveredAsState()

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DesktopIconButton(
            icon = Icons.Rounded.Shuffle,
            contentDescription = if (shuffle) "Disable shuffle" else "Enable shuffle",
            onClick = onToggleShuffle,
            active = shuffle,
            showActiveDot = true,
            enabled = hasTrack,
            size = 32.dp,
            iconSize = 18.dp,
        )
        DesktopIconButton(
            icon = Icons.Rounded.SkipPrevious,
            contentDescription = "Previous track",
            onClick = onPrevious,
            enabled = hasTrack,
            size = 34.dp,
            iconSize = 22.dp,
            tint = palette.textPrimary,
        )
        Box(
            modifier = Modifier
                .size(primarySize)
                .clip(CircleShape)
                .background(
                    when {
                        !hasTrack -> palette.surfaceHover
                        playHovered -> palette.textPrimary.copy(alpha = 0.90f)
                        else -> palette.textPrimary
                    },
                )
                .hoverable(interactionSource = playInteraction, enabled = hasTrack)
                .let { if (hasTrack) it.pointerHoverIcon(PointerIcon.Hand) else it }
                .clickable(
                    interactionSource = playInteraction,
                    indication = null,
                    enabled = hasTrack,
                    role = Role.Button,
                    onClick = onTogglePlayPause,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (isBuffering) {
                CircularProgressIndicator(
                    modifier = Modifier.size(primarySize - 4.dp),
                    color = palette.accent,
                    strokeWidth = 2.5.dp,
                    trackColor = palette.border.copy(alpha = 0.4f),
                    gapSize = 0.dp,
                )
            }
            Icon(
                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (isPlaying) "Pause" else "Play",
                tint = if (hasTrack) palette.page else palette.textMuted,
                modifier = Modifier.size((primarySize * 0.56f).coerceIn(20.dp, 30.dp)),
            )
        }
        DesktopIconButton(
            icon = Icons.Rounded.SkipNext,
            contentDescription = "Next track",
            onClick = onNext,
            enabled = hasTrack,
            size = 34.dp,
            iconSize = 22.dp,
            tint = palette.textPrimary,
        )
        DesktopIconButton(
            icon = if (repeat == Repeat.TRACK) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
            contentDescription = when (repeat) {
                Repeat.OFF -> "Enable repeat all"
                Repeat.CONTEXT -> "Enable repeat track"
                Repeat.TRACK -> "Disable repeat"
            },
            onClick = onCycleRepeat,
            active = repeat != Repeat.OFF,
            showActiveDot = true,
            enabled = hasTrack,
            size = 32.dp,
            iconSize = 18.dp,
        )
    }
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
) {
    val palette = LocalReveraPalette.current
    val safeDuration = durationMs.coerceAtLeast(0L)
    var isDragging by remember(trackKey) { mutableStateOf(false) }
    var dragMs by remember(trackKey) { mutableLongStateOf(positionMs) }
    var pendingSeekMs by remember(trackKey) { mutableStateOf<Long?>(null) }

    // Hold the released seek target briefly until playback state catches up.
    LaunchedEffect(positionMs) {
        val pending = pendingSeekMs
        if (pending != null && abs(positionMs - pending) < 1_200L) {
            pendingSeekMs = null
        }
    }
    LaunchedEffect(pendingSeekMs) {
        if (pendingSeekMs != null) {
            delay(450L)
            pendingSeekMs = null
        }
    }

    val activePendingSeek = pendingSeekMs
    val rawPos = when {
        isDragging -> dragMs
        activePendingSeek != null -> activePendingSeek
        else -> positionMs
    }.coerceAtLeast(0L)
    val effectivePos = if (safeDuration > 0L) rawPos.coerceAtMost(safeDuration) else rawPos

    val canSeek = enabled && !isLive && safeDuration > 0L
    val sliderFraction = if (safeDuration > 0L) {
        (effectivePos.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = formatDurationMs(effectivePos),
            color = palette.textSecondary,
            fontSize = 11.sp,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.widthIn(min = 38.dp),
        )
        Slider(
            value = sliderFraction,
            onValueChange = { fraction ->
                if (!canSeek) return@Slider
                isDragging = true
                dragMs = (fraction.coerceIn(0f, 1f) * safeDuration.toFloat()).toLong()
            },
            onValueChangeFinished = {
                if (!canSeek) return@Slider
                val target = dragMs.coerceIn(0L, safeDuration)
                pendingSeekMs = target
                isDragging = false
                onSeek(target)
            },
            enabled = canSeek,
            colors = SliderDefaults.colors(
                thumbColor = palette.textPrimary,
                activeTrackColor = palette.accent,
                inactiveTrackColor = palette.border,
                disabledThumbColor = palette.textMuted.copy(alpha = 0.4f),
                disabledActiveTrackColor = palette.textMuted.copy(alpha = 0.4f),
                disabledInactiveTrackColor = palette.border.copy(alpha = 0.5f),
            ),
            modifier = Modifier
                .weight(1f)
                .height(22.dp)
                .let { if (canSeek) it.pointerHoverIcon(PointerIcon.Hand) else it },
        )
        Text(
            text = if (isLive) "LIVE" else formatDurationMs(safeDuration),
            color = if (isLive) palette.accent else palette.textSecondary,
            fontSize = 11.sp,
            fontWeight = if (isLive) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            modifier = Modifier.widthIn(min = 38.dp),
        )
    }
}

@Composable
internal fun DesktopVolumeControl(
    volume: Float,
    muted: Boolean,
    onToggleMute: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    sliderWidth: Dp = 92.dp,
) {
    val palette = LocalReveraPalette.current
    var dragging by remember { mutableStateOf(false) }
    var localVolume by remember { mutableFloatStateOf(volume.coerceIn(0f, 1f)) }
    val shownVolume = if (dragging) localVolume else if (muted) 0f else volume.coerceIn(0f, 1f)

    val volumeIcon = when {
        muted || shownVolume <= 0.001f -> Icons.AutoMirrored.Rounded.VolumeOff
        shownVolume < 0.08f -> Icons.AutoMirrored.Rounded.VolumeMute
        shownVolume < 0.50f -> Icons.AutoMirrored.Rounded.VolumeDown
        else -> Icons.AutoMirrored.Rounded.VolumeUp
    }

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
            size = 32.dp,
            iconSize = 19.dp,
        )
        Slider(
            value = shownVolume,
            onValueChange = { v ->
                val clamped = v.coerceIn(0f, 1f)
                dragging = true
                localVolume = clamped
                onVolumeChange(clamped)
            },
            onValueChangeFinished = {
                dragging = false
            },
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(
                thumbColor = palette.textPrimary,
                activeTrackColor = if (muted) palette.textMuted else palette.accent,
                inactiveTrackColor = palette.border,
            ),
            modifier = Modifier
                .width(sliderWidth)
                .height(22.dp)
                .pointerHoverIcon(PointerIcon.Hand),
        )
    }
}
