package com.music.spotui.ui.look

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.music.spotui.data.preferences.Look
import kotlin.math.min

/*
 * The live preview of the onboarding's look step: each look drawn at a real phone's size, then
 * scaled down into a phone frame, playing DemoScript's loop with DemoSong. The pieces are small
 * and stateless on purpose: they never touch the real players, so the step cannot start a song.
 */

private val PhoneW = 360.dp
private val PhoneH = 760.dp
private val PhoneScreenShape = RoundedCornerShape(44.dp)

/** The preview's clock: where the loop is, and where the demo song is with it. */
@Stable
class DemoClock(startMs: Long) {
    val t = mutableLongStateOf(startMs)
    /** The song position, read by the lyric sweep in its draw phase. */
    val song = mutableLongStateOf(DemoScript.songMs(startMs))

    fun set(ms: Long) {
        t.longValue = ms
        song.longValue = DemoScript.songMs(ms)
    }
}

/** A clock that runs on the display's frames while [running], and holds still otherwise. */
@Composable
fun rememberDemoClock(running: Boolean): DemoClock {
    val clock = remember { DemoClock(0L) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(running, lifecycle) {
        if (!running) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var last = -1L
            var nanos = clock.t.longValue * 1_000_000L
            while (true) withFrameNanos { now ->
                if (last >= 0) {
                    nanos = (nanos + (now - last)) % (DemoScript.LOOP_MS * 1_000_000L)
                    clock.set(nanos / 1_000_000L)
                }
                last = now
            }
        }
    }
    return clock
}

/** A clock stopped at [ms], for the still frames. */
@Composable
fun rememberStillClock(ms: Long): DemoClock = remember(ms) { DemoClock(ms) }

/**
 * A phone, drawn: [content] is laid out at a real phone's size and scaled down to fit, so the
 * preview keeps the real proportions of text, icons and spacing.
 */
@Composable
fun PhoneFrame(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val bezel = 5.dp
        val scale = min((maxWidth - bezel * 2) / PhoneW, (maxHeight - bezel * 2) / PhoneH).coerceAtLeast(0.05f)
        val outer = RoundedCornerShape(44.dp * scale + bezel)
        Box(
            Modifier
                .size(PhoneW * scale + bezel * 2, PhoneH * scale + bezel * 2)
                .background(Color(0xFF050505), outer)
                .border(1.dp, Color.White.copy(alpha = 0.16f), outer),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .requiredSize(PhoneW, PhoneH)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        shape = PhoneScreenShape
                        clip = true
                    },
                content = content,
            )
        }
    }
}

/** One look, playing the demo loop on [clock]. [still] keeps the backdrop from drifting. */
@Composable
fun LookDemo(look: Look, clock: DemoClock, still: Boolean = false) {
    when (look) {
        Look.CLASSIC -> ClassicDemo(clock)
        Look.IMMERSIVE -> ImmersiveDemo(clock, still)
    }
}

/** The loop's moments, each recomposing only when it changes. */
internal class DemoPhases(clock: DemoClock) {
    val open = derivedStateOf { DemoScript.open(clock.t.longValue) }
    val lyrics = derivedStateOf { DemoScript.lyrics(clock.t.longValue) }
    val playing = derivedStateOf { DemoScript.playing(clock.t.longValue) }
    val progress = derivedStateOf { clock.song.longValue.toFloat() / DemoSong.DURATION_MS }
    val seconds = derivedStateOf { clock.song.longValue / 1000 }
    val active = derivedStateOf { DemoSong.activeLine(clock.song.longValue) }
}

@Composable
internal fun rememberPhases(clock: DemoClock) = remember(clock) { DemoPhases(clock) }

/** Where the cover is drawn, in phone dp. */
internal data class CoverRect(val x: Float, val y: Float, val size: Float)

internal fun lerpCoverRect(a: CoverRect, b: CoverRect, f: Float) = CoverRect(
    a.x + (b.x - a.x) * f,
    a.y + (b.y - a.y) * f,
    a.size + (b.size - a.size) * f,
)

/**
 * The cover, flying between where it sits on each screen. Drawn at [base] dp at the phone's
 * top left and moved with a graphics layer, so a flight only relayers; [pause] is the Immersive
 * step back, about the cover's centre.
 */
@Composable
internal fun FlyingCover(rect: () -> CoverRect, base: Float, radius: Dp, shadow: Boolean, pause: () -> Float = { 1f }) {
    val shape = RoundedCornerShape(radius)
    Box(
        Modifier
            .size(base.dp)
            .graphicsLayer {
                val r = rect()
                val p = pause()
                val s = r.size / base * p
                transformOrigin = TransformOrigin(0f, 0f)
                translationX = (r.x + r.size * (1f - p) / 2f).dp.toPx()
                translationY = (r.y + r.size * (1f - p) / 2f).dp.toPx()
                scaleX = s
                scaleY = s
                this.shape = shape
                clip = true
                if (shadow) shadowElevation = 20.dp.toPx()
            },
    ) { DemoCover(Modifier.fillMaxSize()) }
}

@Composable
internal fun DemoGlyph(icon: ImageVector, size: Dp, tint: Color = Color.White) =
    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(size))

@Composable
internal fun DemoGlyph(res: Int, size: Dp, tint: Color = Color.White) =
    Icon(painterResource(res), contentDescription = null, tint = tint, modifier = Modifier.size(size))

/** Play or pause, crossfading between the two glyphs. */
@Composable
internal fun DemoPlayGlyph(playing: Boolean, size: Dp, tint: Color) {
    Crossfade(playing, animationSpec = tween(150), label = "playGlyph") {
        DemoGlyph(if (it) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, size, tint)
    }
}

@Composable
internal fun DemoTimeRow(seconds: Long, color: Color, family: FontFamily, size: TextUnit, weight: FontWeight = FontWeight.Normal) {
    Row(Modifier.fillMaxWidth()) {
        Text(demoTime(seconds * 1000), color = color, fontSize = size, fontFamily = family, fontWeight = weight)
        Spacer(Modifier.weight(1f))
        Text("-" + demoTime(DemoSong.DURATION_MS - seconds * 1000), color = color, fontSize = size, fontFamily = family, fontWeight = weight)
    }
}
