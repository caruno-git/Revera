@file:OptIn(ExperimentalHorologistApi::class)

package app.myspoti.wear

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.foundation.rotary.rotaryScrollable
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.google.android.horologist.annotations.ExperimentalHorologistApi
import com.google.android.horologist.audio.ui.material3.VolumeLevelIndicator
import com.google.android.horologist.audio.ui.material3.components.actions.VolumeButton
import com.google.android.horologist.audio.ui.material3.volumeRotaryBehavior
import com.google.android.horologist.images.base.paintable.Paintable
import com.google.android.horologist.media.model.MediaPositionPredictor
import com.google.android.horologist.media.ui.material3.components.animated.AnimatedMediaControlButtons
import com.google.android.horologist.media.ui.material3.components.animated.MarqueeTextMediaDisplay
import com.google.android.horologist.media.ui.material3.components.background.RadialBackground
import com.google.android.horologist.media.ui.material3.components.display.MessageMediaDisplay
import com.google.android.horologist.media.ui.material3.screens.player.PlayerScreen
import com.google.android.horologist.media.ui.state.model.TrackPositionUiModel

@Composable
internal fun WatchPlayer(
    playing: WatchPlaying?,
    error: String?,
    artwork: Paintable?,
    onPrevious: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    volume: WatchVolumeUi,
    active: Boolean = true,
) {
    // The crown turns the volume on the player page, the level shown at the edge meanwhile.
    val focus = remember { FocusRequester() }
    val trackPosition = remember(playing) { playing.position() }
    LaunchedEffect(active) { if (active) runCatching { focus.requestFocus() } }
    ScreenScaffold(scrollIndicator = { VolumeLevelIndicator(volumeUiState = volume.state, displayIndicatorEvents = volume.shown) }) {
        PlayerScreen(
            modifier = Modifier
                .rotaryScrollable(volumeRotaryBehavior(volume.state, volume.set), focus)
                .focusRequester(focus)
                .focusable(),
            mediaDisplay = {
                if (playing == null) {
                    MessageMediaDisplay(message = stringResource(R.string.wear_nothing_playing))
                } else {
                    MarqueeTextMediaDisplay(title = playing.name, artist = playing.artists.takeIf { it.isNotBlank() })
                }
            },
            controlButtons = {
                AnimatedMediaControlButtons(
                    onPlayButtonClick = onToggle,
                    onPauseButtonClick = onToggle,
                    playPauseButtonEnabled = playing != null,
                    playing = playing?.playing == true,
                    onSeekToPreviousButtonClick = onPrevious,
                    seekToPreviousButtonEnabled = playing != null,
                    onSeekToNextButtonClick = onNext,
                    seekToNextButtonEnabled = playing != null,
                    trackPositionUiModel = trackPosition,
                )
            },
            buttons = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Top, modifier = Modifier.fillMaxSize()) {
                    // The engine's failure takes the volume button's room (the crown still sets the volume).
                    if (error != null) {
                        Text(
                            stringResource(R.string.wear_failed, error),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.fillMaxWidth(0.66f),
                        )
                    } else {
                        playing?.source?.let {
                            Text(
                                it,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.fillMaxWidth(0.62f),
                            )
                        }
                        VolumeButton(onVolumeClick = volume.open, volumeUiState = volume.state())
                    }
                }
            },
            background = {
                RadialBackground(color = MaterialTheme.colorScheme.primaryContainer)
                WatchArtwork(artwork)
            },
        )
    }
}

/**
 * The song's sleeve behind the player, dimmed and fading to black at the edge so the text and
 * buttons stay readable; nothing (the radial background) until it is loaded.
 */
@Composable
private fun WatchArtwork(artwork: Paintable?) {
    Crossfade(targetState = artwork, label = "artwork") { current ->
        val painter = current?.rememberPainter() ?: return@Crossfade
        if (painter.intrinsicSize == Size.Unspecified) return@Crossfade
        val background = MaterialTheme.colorScheme.background
        Image(
            painter = painter,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alpha = 0.55f,
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val scrim = Brush.radialGradient(
                        0f to background.copy(alpha = 0.35f),
                        0.7f to background.copy(alpha = 0.55f),
                        1f to background,
                    )
                    onDrawWithContent {
                        drawRect(background)
                        drawContent()
                        drawRect(scrim)
                    }
                },
        )
    }
}

/** The song's place for the ring round play and pause: predicted from its last known position while it plays. */
private fun WatchPlaying?.position(): TrackPositionUiModel = when {
    this == null -> TrackPositionUiModel.Hidden
    durationMs <= 0L -> if (buffering) TrackPositionUiModel.Loading(shouldAnimate = true) else TrackPositionUiModel.Hidden
    else -> TrackPositionUiModel.Predictive(
        MediaPositionPredictor(atElapsedMs, durationMs, positionMs.coerceIn(0L, durationMs), if (playing) 1f else 0f),
        shouldAnimate = true,
        isLoading = buffering,
    )
}
