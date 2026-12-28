/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopReveraBrandLogo
import app.revera.desktop.ui.look.LocalDesktopWindowVisible
import app.revera.desktop.ui.look.ReveraEaseOut

/** Cold-start splash: only the Revera mark, softly breathing, then the shell fades in. */
@Composable
internal fun DesktopStartupLoadingScreen(modifier: Modifier = Modifier) {
    val palette = LocalReveraPalette.current
    val windowVisible = LocalDesktopWindowVisible.current
    val lite = palette.liteGpuMode
    val animate = !lite && windowVisible
    val appear = remember { Animatable(if (lite) 1f else 0f) }
    LaunchedEffect(lite) {
        if (!lite) {
            appear.animateTo(1f, tween(durationMillis = 480, easing = ReveraEaseOut))
        } else {
            appear.snapTo(1f)
        }
    }
    val breath = if (!animate) {
        1f
    } else {
        val transition = rememberInfiniteTransition(label = "splashBreath")
        val value by transition.animateFloat(
            initialValue = 0.96f,
            targetValue = 1.04f,
            animationSpec = infiniteRepeatable(tween(1_400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "splashScale",
        )
        value
    }

    Box(
        modifier = modifier.fillMaxSize().background(Color(0xFF060608)),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize().graphicsLayer { alpha = appear.value }) {
            val radius = size.minDimension * 0.42f * breath
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(palette.accent.copy(alpha = 0.16f), Color.Transparent),
                    center = Offset(size.width / 2f, size.height / 2f),
                    radius = radius.coerceAtLeast(1f),
                ),
                radius = radius,
                center = Offset(size.width / 2f, size.height / 2f),
            )
        }
        DesktopReveraBrandLogo(
            accent = palette.accent,
            modifier = Modifier
                .size(84.dp)
                .graphicsLayer {
                    alpha = appear.value
                    val s = (0.9f + 0.1f * appear.value) * breath
                    scaleX = s
                    scaleY = s
                },
        )
    }
}
