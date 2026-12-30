/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.myspoti.api.Repeat
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopPlaybackController
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.DesktopThinSlider
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraGlyphSwap
import app.revera.desktop.ui.look.ReveraLoadingSpinner
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.abs

private val PlayButtonFallbackInk = Color(0xFF0A0A0E)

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
    primarySize: Dp = 42.dp,
    spacing: Dp = 10.dp,
    secondaryTint: Color? = null,
    activeTint: Color? = null,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val playInteraction = remember { MutableInteractionSource() }
    val playHovered by playInteraction.collectIsHoveredAsState()
    val playPressed by playInteraction.collectIsPressedAsState()
    var playFocused by remember { mutableStateOf(false) }
    val showPlayFocus = isKeyboardFocusVisible(playFocused)
    val playScale by animateFloatAsState(
        targetValue = when {
            !hasTrack -> 1f
            playPressed -> 0.95f
            playHovered -> 1.04f
            else -> 1f
        },
        animationSpec = if (palette.liteGpuMode) snap() else spring(dampingRatio = 0.90f, stiffness = 480f),
        label = "playFabScale",
    )

    val skipButtonSize = if (primarySize >= 50.dp) 40.dp else 36.dp
    val skipIconSize = if (primarySize >= 50.dp) 24.dp else 20.dp
    val auxButtonSize = if (primarySize >= 50.dp) 40.dp else 34.dp
    val auxIconSize = if (primarySize >= 50.dp) 20.dp else 18.dp
    val buttonElevation = if (palette.liteGpuMode) 0.dp else if (primarySize >= 50.dp) 8.dp else 2.dp
    val playLabel = if (isPlaying) s.t("player.pause") else s.t("player.play")
    val playInk = if (palette.page.alpha < 0.9f) PlayButtonFallbackInk else palette.page
    val repeatDescription = when (repeat) {
        Repeat.OFF -> s.t("player.repeat")
        Repeat.CONTEXT -> if (s.isRussian) "\u041F\u043E\u0432\u0442\u043E\u0440 \u043E\u0434\u043D\u043E\u0433\u043E \u0442\u0440\u0435\u043A\u0430" else "Repeat current track"
        Repeat.TRACK -> if (s.isRussian) "\u0412\u044B\u043A\u043B\u044E\u0447\u0438\u0442\u044C \u043F\u043E\u0432\u0442\u043E\u0440" else "Disable repeat"
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing),
    ) {
        DesktopIconButton(
            icon = DesktopReveraIcons.Shuffle,
            contentDescription = s.t("player.shuffle"),
            onClick = onToggleShuffle,
            active = shuffle,
            showActiveDot = true,
            activeFill = false,
            enabled = hasTrack,
            size = auxButtonSize,
            iconSize = auxIconSize,
            tint = secondaryTint,
            activeTint = activeTint,
        )
        DesktopIconButton(
            icon = DesktopReveraIcons.Previous,
            contentDescription = s.t("player.previous"),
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
                .drawBehind {
                    if (showPlayFocus && hasTrack) {
                        drawCircle(
                            color = palette.accent,
                            radius = size.minDimension / 2f + 3.dp.toPx(),
                            style = Stroke(width = 2.dp.toPx()),
                        )
                    }
                }
                .onFocusChanged { playFocused = it.isFocused }
                .semantics {
                    contentDescription = playLabel
                    role = Role.Button
                }
                .then(
                    if (hasTrack && buttonElevation > 0.dp) {
                        Modifier.shadow(elevation = buttonElevation, shape = CircleShape, clip = false)
                    } else {
                        Modifier
                    },
                )
                .clip(CircleShape)
                .background(
                    when {
                        !hasTrack -> palette.surfaceHover
                        playHovered -> palette.textPrimary.copy(alpha = 0.92f)
                        else -> palette.textPrimary
                    },
                )
                .hoverable(interactionSource = playInteraction, enabled = hasTrack)
                .clickable(
                    interactionSource = playInteraction,
                    indication = null,
                    enabled = hasTrack,
                    role = Role.Button,
                    onClick = onTogglePlayPause,
                )
                .let { if (hasTrack) it.pointerHoverIcon(PointerIcon.Hand) else it },
            contentAlignment = Alignment.Center,
        ) {
            if (isBuffering) {
                ReveraLoadingSpinner(
                    color = palette.accent,
                    size = primarySize - 4.dp,
                    strokeWidth = 2.5.dp,
                )
            }
            ReveraGlyphSwap(targetState = isPlaying, liteGpuMode = palette.liteGpuMode) { playing ->
                Icon(
                    imageVector = if (playing) DesktopReveraIcons.Pause else DesktopReveraIcons.Play,
                    contentDescription = null,
                    tint = if (hasTrack) playInk else palette.textMuted,
                    modifier = Modifier.size((primarySize * 0.52f).coerceIn(20.dp, 30.dp)),
                )
            }
        }
        DesktopIconButton(
            icon = DesktopReveraIcons.Next,
            contentDescription = s.t("player.next"),
            onClick = onNext,
            enabled = hasTrack,
            size = skipButtonSize,
            iconSize = skipIconSize,
            tint = secondaryTint ?: palette.textPrimary,
        )
        DesktopIconButton(
            icon = if (repeat == Repeat.TRACK) DesktopReveraIcons.RepeatOne else DesktopReveraIcons.Repeat,
            contentDescription = repeatDescription,
            onClick = onCycleRepeat,
            active = repeat != Repeat.OFF,
            showActiveDot = true,
            activeFill = false,
            enabled = hasTrack,
            size = auxButtonSize,
            iconSize = auxIconSize,
            tint = secondaryTint,
            activeTint = activeTint,
        )
    }
}

private const val PENDING_VOLUME_TIMEOUT_MS = 1_500L
private const val VOLUME_SETTLE_EPSILON = 0.015f

internal fun sanitizeVolumeFraction(raw: Float, fallback: Float = 0f): Float =
    if (raw.isFinite()) raw.coerceIn(0f, 1f) else fallback.coerceIn(0f, 1f)

private data class PendingVolumeState(
    val target: Float,
    val token: Long,
)

@Composable
internal fun DesktopVolumeControl(
    volume: Float,
    muted: Boolean,
    onToggleMute: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    sliderWidth: Dp = 88.dp,
    buttonSize: Dp = 36.dp,
    activeColor: Color? = null,
    inactiveColor: Color? = null,
    iconTint: Color? = null,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val safeVolume = sanitizeVolumeFraction(volume)
    var dragging by remember { mutableStateOf(false) }
    var localVolume by remember { mutableFloatStateOf(safeVolume) }
    var pendingVolume by remember { mutableStateOf<PendingVolumeState?>(null) }
    var pendingVolumeToken by remember { mutableLongStateOf(0L) }
    var lastObservedMuted by remember { mutableStateOf(muted) }

    SideEffect {
        val muteFlipped = muted != lastObservedMuted
        lastObservedMuted = muted
        if (!dragging) {
            localVolume = safeVolume
            val pending = pendingVolume
            if (pending != null) {
                val settledUnmuted = pending.target <= 0.001f || !muted
                if ((muteFlipped && muted) || (settledUnmuted && abs(safeVolume - pending.target) <= VOLUME_SETTLE_EPSILON)) {
                    pendingVolume = null
                }
            }
        }
    }
    LaunchedEffect(pendingVolume?.token) {
        val activeToken = pendingVolume?.token ?: return@LaunchedEffect
        delay(PENDING_VOLUME_TIMEOUT_MS)
        if (pendingVolume?.token == activeToken) {
            pendingVolume = null
        }
    }

    val activePending = pendingVolume
    val visuallyMuted = muted && !dragging && activePending == null
    val effectiveVolume = when {
        dragging -> localVolume
        activePending != null -> activePending.target
        muted -> 0f
        else -> safeVolume
    }

    val volumeIcon = when {
        visuallyMuted || effectiveVolume <= 0.001f -> DesktopReveraIcons.VolumeMute
        effectiveVolume < 0.50f -> DesktopReveraIcons.VolumeLow
        else -> DesktopReveraIcons.VolumeHigh
    }

    val sliderInteraction = remember { MutableInteractionSource() }
    val sliderHovered by sliderInteraction.collectIsHoveredAsState()
    val resolvedActive by animateColorAsState(
        targetValue = when {
            visuallyMuted -> palette.textMuted
            activeColor != null -> activeColor
            dragging || sliderHovered -> palette.accent
            else -> Color.White
        },
        animationSpec = tween(if (palette.liteGpuMode) 0 else 140, easing = ReveraEaseOut),
        label = "volumeActiveColor",
    )
    val resolvedInactive = inactiveColor ?: Color.White.copy(alpha = 0.18f)

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        DesktopIconButton(
            icon = volumeIcon,
            contentDescription = if (visuallyMuted || effectiveVolume <= 0.001f) s.t("player.unmute") else s.t("player.mute"),
            onClick = {
                dragging = false
                pendingVolume = null
                onToggleMute()
            },
            active = visuallyMuted,
            activeTint = palette.textPrimary,
            activeFill = false,
            tint = iconTint,
            size = buttonSize,
            iconSize = 18.dp,
        )
        DesktopThinSlider(
            value = effectiveVolume,
            onValueChange = { v ->
                val clamped = sanitizeVolumeFraction(v, localVolume)
                dragging = true
                localVolume = clamped
                pendingVolumeToken += 1L
                pendingVolume = PendingVolumeState(target = clamped, token = pendingVolumeToken)
                onVolumeChange(clamped)
            },
            onValueChangeFinished = {
                dragging = false
            },
            onValueChangeCancelled = {
                dragging = false
            },
            idleHeight = 4.dp,
            activeHeight = 6.dp,
            activeColor = resolvedActive,
            inactiveColor = resolvedInactive,
            showThumbOnHover = true,
            modifier = Modifier
                .width(sliderWidth)
                .hoverable(sliderInteraction),
        )
    }
}
