package com.music.spotui.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import app.myspoti.engine.R
import com.music.spotui.data.preferences.StreamingQuality

/**
 * Name of the output playing now: the Connect device, else the headphones this phone
 * plays into (their Bluetooth name), else "This phone".
 */
@Composable
fun activeDeviceLabel(): String = activeDeviceLabelContent()

/** The icon of the output playing now, matching [activeDeviceLabel]: a phone when this phone plays. */
@Composable
fun activeDeviceIcon(): ImageVector = activeDeviceIconContent()

/**
 * Where the sound comes from while the app's own player plays a song (an extension's stream: its
 * name and the quality it announced; a download; Spotify's codec and bitrate), shown under the
 * output device. Spotify music has a label even before codec and bitrate are known.
 */
@Composable
fun playingSourceLabel(): String = playingSourceLabelContent()

internal fun formatSpotifySourceLabel(
    uri: String,
    details: String,
    name: String,
    qualityFormat: String,
): String = when {
    details.isNotBlank() -> qualityFormat.format(details)
    uri.startsWith("spotify:track:") && uri.length > "spotify:track:".length -> name
    else -> ""
}

/** The name of the extension streaming the song playing, for the mini player; null otherwise (see [playingSourceLabel]). */
@Composable
fun playingExtensionName(): String? = playingExtensionNameContent()

// ── Connect: where the music plays ──

@Composable
fun DevicesSheet(onDismiss: () -> Unit) = DevicesSheetContent(onDismiss)

internal fun streamingLabel(q: StreamingQuality): Int = when (q) {
    StreamingQuality.AUTO -> R.string.quality_streaming_auto
    StreamingQuality.LOW -> R.string.quality_streaming_low
    StreamingQuality.NORMAL -> R.string.quality_streaming_normal
    StreamingQuality.HIGH -> R.string.quality_streaming_high
    StreamingQuality.VERY_HIGH -> R.string.quality_streaming_very_high
}

/** The sound quality page: what plays now (codec and bitrate, the downloaded file, or what an extension announced), and the setting. */
@Composable
fun QualitySheet(onDismiss: () -> Unit) = QualitySheetContent(onDismiss)

internal fun codecName(mime: String): String = when {
    "mp4a" in mime -> "AAC"
    "flac" in mime -> "FLAC"
    "opus" in mime -> "Opus"
    "vorbis" in mime -> "Ogg Vorbis"
    "mpeg" in mime -> "MP3"
    else -> mime.substringBefore(';').substringAfter('/').uppercase()
}

// ── Sleep timer ──

@Composable
fun SleepTimerSheet(onDismiss: () -> Unit) = SleepTimerSheetContent(onDismiss)

// ── Queue (official layout: sheet over the now-playing screen) ──

@Composable
fun QueueSheet(contextName: String, onDismiss: () -> Unit) = QueueSheetContent(contextName, onDismiss)

/**
 * Top of the queue block in viewport pixels (negative once scrolled past the top).
 * The sheet's list holds the current track (optional) and the queue block, so
 * [queueContentTop] is that first item's height; [firstVisibleIndex] / [firstVisibleScrollOffset]
 * are `LazyListState`'s own numbers, which keeps this in step with the scroll.
 */
internal fun queueTopInViewport(
    totalItems: Int,
    firstVisibleIndex: Int,
    firstVisibleScrollOffset: Int,
    queueContentTop: Float,
): Float {
    if (totalItems == 0) return 0f
    val firstItemTop = if (firstVisibleIndex > 0 && totalItems > 1) queueContentTop else 0f
    return queueContentTop - (firstItemTop + firstVisibleScrollOffset)
}

/** The y (in the queue block) of the gap a dragged item would drop into; mirrors the drop's own placement. */
internal fun queueDropGap(firstRow: Int, rowCount: Int, sourceRow: Int, slot: Int): Int? {
    val inSection = sourceRow >= firstRow && sourceRow < firstRow + rowCount
    val remaining = rowCount - if (inSection) 1 else 0
    if (remaining <= 0) return null
    val clamped = slot.coerceIn(0, remaining)
    if (clamped == remaining) {
        return firstRow + rowCount - if (inSection && sourceRow == firstRow + rowCount - 1) 1 else 0
    }
    val index = firstRow + clamped
    return index + if (inSection && index >= sourceRow) 1 else 0
}
