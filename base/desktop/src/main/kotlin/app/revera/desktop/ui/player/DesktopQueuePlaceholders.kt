/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.LocalDesktopWindowFocused
import app.revera.desktop.ui.look.LocalDesktopWindowVisible
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

private const val PLACEHOLDER_PULSE_PERIOD_MS = 1_800L
private const val PLACEHOLDER_PULSE_STEP_MS = 80L
private val PlaceholderBarShape = RoundedCornerShape(4.dp)
private val TitleBarFractions = floatArrayOf(0.68f, 0.56f, 0.74f, 0.62f, 0.52f, 0.70f)
private val ArtistBarFractions = floatArrayOf(0.42f, 0.34f, 0.48f, 0.38f, 0.32f, 0.44f)

// Shared clock keeps all visible unresolved queue skeletons synchronized on one coroutine.
private object QueuePlaceholderPulseClock {
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val factor = mutableFloatStateOf(1f)
    private var subscribers = 0
    private var job: Job? = null

    val state: State<Float> get() = factor

    fun subscribe() {
        synchronized(lock) {
            subscribers += 1
            if (subscribers == 1 && job == null) {
                val startNs = System.nanoTime()
                job = scope.launch {
                    while (isActive) {
                        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                        val phase = (elapsedMs % PLACEHOLDER_PULSE_PERIOD_MS).toDouble() / PLACEHOLDER_PULSE_PERIOD_MS.toDouble()
                        val wave = 0.5 + 0.5 * sin(phase * 2.0 * PI)
                        factor.floatValue = (0.62 + 0.38 * wave).toFloat()
                        delay(PLACEHOLDER_PULSE_STEP_MS)
                    }
                }
            }
        }
    }

    fun unsubscribe() {
        synchronized(lock) {
            subscribers = (subscribers - 1).coerceAtLeast(0)
            if (subscribers == 0) {
                job?.cancel()
                job = null
                factor.floatValue = 1f
            }
        }
    }
}

internal fun isUnresolvedQueueTrack(track: DesktopAudioTrack): Boolean {
    val trimmedTitle = track.title.trim()
    if (trimmedTitle.isEmpty()) return true
    if (trimmedTitle.equals("Unknown Track", ignoreCase = true) ||
        trimmedTitle.equals("Unknown", ignoreCase = true) ||
        trimmedTitle.equals("Loading...", ignoreCase = true) ||
        trimmedTitle.equals("Loading\u2026", ignoreCase = true)
    ) {
        return true
    }
    val hasArtist = track.artist.isNotBlank() && !track.artist.trim().equals("Unknown Artist", ignoreCase = true)
    val hasArtwork = !track.coverUrl.isNullOrBlank() || !track.localPath.isNullOrBlank()
    val isRawUriTitle = trimmedTitle.startsWith("spotify:track:", ignoreCase = true) ||
        trimmedTitle.startsWith("spotify:episode:", ignoreCase = true) ||
        trimmedTitle.startsWith("spotify:local:", ignoreCase = true)
    return isRawUriTitle && !hasArtist && !hasArtwork
}

internal fun queueTrackAccessibleName(track: DesktopAudioTrack): String =
    if (isUnresolvedQueueTrack(track)) "queued track" else track.title.trim()

@Composable
internal fun rememberQueuePlaceholderAlpha(): Float {
    val palette = LocalReveraPalette.current
    val windowVisible = LocalDesktopWindowVisible.current
    val windowFocused = LocalDesktopWindowFocused.current
    val animate = !palette.liteGpuMode && windowVisible && windowFocused
    if (animate) {
        DisposableEffect(Unit) {
            QueuePlaceholderPulseClock.subscribe()
            onDispose { QueuePlaceholderPulseClock.unsubscribe() }
        }
    }
    return if (animate) QueuePlaceholderPulseClock.state.value else 0.85f
}

@Composable
internal fun QueuePlaceholderArtwork(
    size: Dp,
    cornerRadius: Dp,
    pulseAlpha: Float,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.08f * pulseAlpha)),
    )
}

@Composable
internal fun QueuePlaceholderMeta(
    seedKey: String,
    pulseAlpha: Float,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val bucket = abs(seedKey.hashCode()) % TitleBarFractions.size
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(TitleBarFractions[bucket])
                .height(if (compact) 10.dp else 11.dp)
                .clip(PlaceholderBarShape)
                .background(Color.White.copy(alpha = 0.11f * pulseAlpha)),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth(ArtistBarFractions[bucket])
                .height(if (compact) 8.dp else 9.dp)
                .clip(PlaceholderBarShape)
                .background(Color.White.copy(alpha = 0.06f * pulseAlpha)),
        )
    }
}

@Composable
internal fun QueuePlaceholderDuration(
    pulseAlpha: Float,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .width(28.dp)
            .height(9.dp)
            .clip(PlaceholderBarShape)
            .background(Color.White.copy(alpha = 0.07f * pulseAlpha)),
    )
}
