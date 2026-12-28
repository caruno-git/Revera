/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.colorToHsl
import app.revera.desktop.ui.look.hslToColor

private data class AmbientWashTones(
    val primary: Color,
    val warmAnalog: Color,
    val deepShadow: Color,
)

private fun deriveAmbientWashTones(accent: Color): AmbientWashTones {
    val hsl = colorToHsl(accent)
    val hue = hsl[0]
    val sat = hsl[1]
    val light = hsl[2]
    if (sat < 0.06f) {
        return AmbientWashTones(
            primary = hslToColor(hue, 0f, 0.22f),
            warmAnalog = hslToColor(hue, 0f, 0.17f),
            deepShadow = hslToColor(hue, 0f, 0.11f),
        )
    }
    val clampedSat = sat.coerceIn(0.18f, 0.50f)
    return AmbientWashTones(
        primary = hslToColor(hue, clampedSat, light.coerceIn(0.20f, 0.38f)),
        warmAnalog = hslToColor((hue + 20f) % 360f, (clampedSat * 0.74f).coerceAtMost(0.42f), 0.22f),
        deepShadow = hslToColor((hue - 24f + 360f) % 360f, (clampedSat * 0.58f).coerceAtMost(0.34f), 0.15f),
    )
}

@Composable
internal fun ImmersiveAmbientGlow(
    accent: Color,
    modifier: Modifier = Modifier,
    hoverTint: Color? = null,
) {
    val liteGpuMode = LocalReveraPalette.current.liteGpuMode
    val targetTint = hoverTint ?: accent
    val tint by animateColorAsState(
        targetValue = targetTint,
        animationSpec = if (liteGpuMode) snap() else tween(durationMillis = 850, easing = ReveraEaseOut),
        label = "immersiveAmbient",
    )
    val tones = remember(tint) { deriveAmbientWashTones(tint) }
    Spacer(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val big = size.maxDimension.coerceAtLeast(1f)
            val topWash = Brush.radialGradient(
                colors = listOf(tones.primary.copy(alpha = 0.22f), tones.primary.copy(alpha = 0.07f), Color.Transparent),
                center = Offset(w * 0.20f, h * 0.02f),
                radius = big * 0.56f,
            )
            val sideWash = Brush.radialGradient(
                colors = listOf(tones.warmAnalog.copy(alpha = 0.13f), Color.Transparent),
                center = Offset(w * 0.88f, h * 0.30f),
                radius = big * 0.46f,
            )
            val dockWash = Brush.radialGradient(
                colors = listOf(tones.deepShadow.copy(alpha = 0.17f), Color.Transparent),
                center = Offset(w * 0.52f, h * 1.02f),
                radius = big * 0.50f,
            )
            onDrawBehind {
                drawRect(brush = topWash)
                drawRect(brush = sideWash)
                drawRect(brush = dockWash)
            }
        },
    )
}
