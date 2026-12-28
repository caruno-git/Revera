/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopPlaybackController
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopThinSlider
import app.revera.desktop.ui.look.LocalDesktopWindowFocused
import app.revera.desktop.ui.look.LocalDesktopWindowVisible
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.abs

private val LiveTimestampRed = Color(0xFFFF6675)
private val SeekTimestampStyle = TextStyle(fontSize = 11.sp, fontFeatureSettings = DesktopTabularNumsFeature)
private val SeekLiveTimestampStyle = SeekTimestampStyle.copy(fontWeight = FontWeight.SemiBold)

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
    activeHeight: Dp = 6.dp,
    activeColor: Color? = null,
    inactiveColor: Color? = null,
    showThumbOnHover: Boolean? = null,
    stackedTimestamps: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val windowFocused = LocalDesktopWindowFocused.current
    val minEmitGapMs = when {
        !windowFocused -> 1_000L
        palette.liteGpuMode -> 500L
        else -> 250L
    }
    var throttledPosMs by remember(playbackController, trackKey) {
        mutableLongStateOf(playbackController.playback.value.positionMs)
    }
    LaunchedEffect(playbackController, trackKey, isPlaying, minEmitGapMs) {
        var lastEmitWallMs = 0L
        playbackController.playback
            .map { it.positionMs }
            .distinctUntilChanged()
            .collect { pos ->
                val nowWallMs = System.nanoTime() / 1_000_000L
                val jumped = abs(pos - throttledPosMs) >= 1_000L
                if (!isPlaying || jumped || lastEmitWallMs == 0L || (nowWallMs - lastEmitWallMs) >= minEmitGapMs) {
                    throttledPosMs = pos
                    lastEmitWallMs = nowWallMs
                }
            }
    }

    DesktopSeekBar(
        trackKey = trackKey,
        positionMs = throttledPosMs,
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

private class SeekPositionAnchor(
    var posMs: Long,
    var wallMs: Long,
)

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
    activeHeight: Dp = 6.dp,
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

    val anchor = remember(trackKey) {
        SeekPositionAnchor(posMs = positionMs, wallMs = System.nanoTime() / 1_000_000L)
    }

    // Sync anchor and clear settled seeks without cancelling/relaunching coroutines every 200ms.
    SideEffect {
        if (anchor.posMs != positionMs) {
            anchor.posMs = positionMs
            anchor.wallMs = System.nanoTime() / 1_000_000L
            displayPosMs = positionMs
        }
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

    // Interpolate playback position at a calm cadence so idle/background windows don't churn Direct3D swaps.
    val windowVisible = LocalDesktopWindowVisible.current
    val windowFocused = LocalDesktopWindowFocused.current
    val safeSpeed = speedFactor.takeIf { it.isFinite() && it > 0.05f } ?: 1.0f
    val tickStepMs = when {
        !windowFocused -> 1_000L
        palette.liteGpuMode -> 500L
        else -> 250L
    }
    val hasPendingSeek = pendingSeekMs != null
    LaunchedEffect(
        trackKey,
        safeDuration,
        isPlaying,
        isBuffering,
        isLive,
        isDragging,
        hasPendingSeek,
        safeSpeed,
        tickStepMs,
        windowVisible,
        windowFocused,
    ) {
        displayPosMs = anchor.posMs
        if (!windowVisible || !isPlaying || isBuffering || isLive || isDragging || hasPendingSeek || safeDuration <= 0L) {
            return@LaunchedEffect
        }
        while (true) {
            delay(tickStepMs)
            val elapsedMs = ((System.nanoTime() / 1_000_000L) - anchor.wallMs).coerceAtLeast(0L)
            val estimated = (anchor.posMs + (elapsedMs * safeSpeed).toLong()).coerceIn(0L, safeDuration)
            if (estimated != displayPosMs) {
                displayPosMs = estimated
            }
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

    val sliderInteraction = remember { MutableInteractionSource() }
    val sliderHovered by sliderInteraction.collectIsHoveredAsState()
    val isInteracting = (isDragging || sliderHovered) && canSeek
    val resolvedActiveColor by animateColorAsState(
        targetValue = activeColor ?: if (isInteracting) palette.accent else Color.White,
        animationSpec = tween(if (palette.liteGpuMode) 0 else 140, easing = ReveraEaseOut),
        label = "seekBarActiveColor",
    )
    val resolvedInactiveColor = inactiveColor ?: Color.White.copy(alpha = 0.18f)
    val resolvedShowThumb = showThumbOnHover ?: true
    val elapsedColor = if (isDragging) palette.textPrimary else palette.textSecondary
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
            modifier = sliderModifier.hoverable(sliderInteraction, enabled = canSeek),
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
                    color = elapsedColor,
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
                color = elapsedColor,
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
