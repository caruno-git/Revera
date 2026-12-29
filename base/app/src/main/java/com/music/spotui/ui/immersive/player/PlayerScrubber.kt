/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later.
 * Modified for Myspoti / Revera.
 */
package com.music.spotui.ui.immersive.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.PlaybackSpeedNote
import com.music.spotui.ui.components.formatAbMs
import com.music.spotui.ui.components.rememberFrameClock
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.look.ThinSlider

@Composable
internal fun PlayerScrubber(
    state: ImmersivePlayerState,
    onSeek: (Long) -> Unit,
    onSource: (() -> Unit)? = null,
    onSourceLong: (() -> Unit)? = null,
) {
    val scrub = rememberPlayerScrub(state.title, state.positionMs, state.durationMs)
    val frame = rememberFrameClock(state.playing && !state.buffering, fps = 15)
    val tint = LocalPlayerTint.current
    Column(Modifier.fillMaxWidth().graphicsLayer { alpha = state.blend?.let { 0.3f + 0.7f * it.wordsAlpha() } ?: 1f }) {
        ThinSlider(
            value = { frame.value; scrub.shown(state.positionMs(), state.durationMs) },
            onValueChange = scrub::drag,
            onValueChangeFinished = { scrub.release { onSeek((it * (state.seekLengthMs?.invoke() ?: state.durationMs)).toLong()) } },
            loading = state.buffering && !scrub.scrubbing,
            activeColor = lerp(Color.White, tint, 0.30f).copy(alpha = 0.95f),
            inactiveColor = tint.copy(alpha = 0.30f),
        )
        PlayerScrubberReadout(
            times = { ScrubTimes(frame, scrub, state) },
            source = {
                if (onSource != null) PlaybackQualityBadge(
                    state = state,
                    onSource = onSource,
                    onSourceLong = onSourceLong ?: {},
                )
            },
        )
        PlaybackSpeedNote(
            LocalPlayerTint.current.copy(alpha = 0.8f),
            Immersive.Accent,
            Modifier.align(Alignment.CenterHorizontally),
        )
        val ab by SongPlayer.abLoop
        val aMs = ab.aMs
        if (aMs != null) {
            val aStr = formatAbMs(aMs)
            val bStr = ab.bMs?.let { formatAbMs(it) }
            val text = if (bStr != null) stringResource(R.string.ab_loop_active, aStr, bStr) else stringResource(R.string.ab_loop_waiting_b, aStr)
            Text(
                text = text,
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(top = 4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Immersive.Accent.copy(alpha = 0.85f))
                    .clickable {
                        if (ab.bMs == null) SongPlayer.setAbLoopB()
                        else SongPlayer.clearAbLoop()
                    }
                    .padding(horizontal = 10.dp, vertical = 3.dp),
            )
        }
    }
}

/** Keep the source below the times rather than layering a variable-width badge between them. */
@Composable
internal fun PlayerScrubberReadout(times: @Composable () -> Unit, source: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        times()
        source()
    }
}

@Composable
private fun ScrubTimes(
    frame: State<Long>,
    scrub: PlayerScrub,
    state: ImmersivePlayerState,
) {
    frame.value
    val shown = scrub.shown(state.positionMs(), state.durationMs)
    val duration = state.durationMs.coerceAtLeast(0L)
    val elapsed = (shown * duration).toLong()
    PlayerTimeLabels {
        Text(
            text = formatTime(elapsed),
            style = Immersive.Caption,
            color = LocalPlayerTint.current.copy(alpha = 0.72f),
        )
        Text(
            text = "-" + formatTime(duration - elapsed),
            style = Immersive.Caption,
            color = LocalPlayerTint.current.copy(alpha = 0.72f),
        )
    }
}

/** Source metadata never shares this row. Very large times can wrap onto separate rows. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerTimeLabels(modifier: Modifier = Modifier, labels: @Composable () -> Unit) {
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        labels()
    }
}
