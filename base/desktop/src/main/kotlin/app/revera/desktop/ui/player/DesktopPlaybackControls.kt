/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.Repeat
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopThinSlider
import kotlinx.coroutines.delay
import kotlin.math.abs

private val PlayButtonDarkInk = Color(0xFF0A0A0D)
private val LiveTimestampRed = Color(0xFFFF4557)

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
    val playPressed by playInteraction.collectIsPressedAsState()
    val targetScale = when {
        !hasTrack || palette.liteGpuMode -> 1f
        playPressed -> 0.94f
        playHovered -> 1.05f
        else -> 1f
    }
    val playScale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "playButtonScale",
    )

    val skipButtonSize = if (primarySize >= 50.dp) 42.dp else 34.dp
    val skipIconSize = if (primarySize >= 50.dp) 28.dp else 22.dp
    val auxButtonSize = if (primarySize >= 50.dp) 38.dp else 32.dp
    val auxIconSize = if (primarySize >= 50.dp) 21.dp else 18.dp
    val buttonElevation = if (primarySize >= 50.dp) 10.dp else 4.dp

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing),
    ) {
        DesktopIconButton(
            icon = Icons.Rounded.Shuffle,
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
            icon = Icons.Rounded.SkipPrevious,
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
                .graphicsLayer {
                    scaleX = playScale
                    scaleY = playScale
                }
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
                    trackColor = PlayButtonDarkInk.copy(alpha = 0.16f),
                    gapSize = 0.dp,
                )
            }
            Icon(
                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (isPlaying) "Pause" else "Play",
                tint = if (hasTrack) PlayButtonDarkInk else palette.textMuted,
                modifier = Modifier.size((primarySize * 0.56f).coerceIn(20.dp, 34.dp)),
            )
        }
        DesktopIconButton(
            icon = Icons.Rounded.SkipNext,
            contentDescription = "Next track",
            onClick = onNext,
            enabled = hasTrack,
            size = skipButtonSize,
            iconSize = skipIconSize,
            tint = secondaryTint ?: palette.textPrimary,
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
            size = auxButtonSize,
            iconSize = auxIconSize,
            tint = secondaryTint,
            activeTint = activeTint,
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
    isBuffering: Boolean = false,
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
    val displayFraction = if (safeDuration > 0L) {
        (effectivePos.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    val resolvedActiveColor = activeColor ?: if (palette.isImmersive) Color.White else palette.accent
    val resolvedInactiveColor = inactiveColor ?: Color.White.copy(alpha = 0.20f)
    val resolvedShowThumb = showThumbOnHover ?: !palette.isImmersive
    val timeStyle = TextStyle(
        fontSize = 11.sp,
        fontFeatureSettings = "tnum",
    )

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
                    style = timeStyle,
                    maxLines = 1,
                )
                Text(
                    text = if (isLive) "LIVE" else formatDurationMs(safeDuration),
                    color = if (isLive) LiveTimestampRed else palette.textSecondary,
                    style = timeStyle.copy(
                        fontWeight = if (isLive) FontWeight.Bold else FontWeight.Normal,
                    ),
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
                style = timeStyle,
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.widthIn(min = 38.dp),
            )
            sliderContent(Modifier.weight(1f))
            Text(
                text = if (isLive) "LIVE" else formatDurationMs(safeDuration),
                color = if (isLive) LiveTimestampRed else palette.textSecondary,
                style = timeStyle.copy(
                    fontWeight = if (isLive) FontWeight.Bold else FontWeight.Normal,
                ),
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
    val effectiveVolume = if (dragging) localVolume else if (muted) 0f else volume.coerceIn(0f, 1f)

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
