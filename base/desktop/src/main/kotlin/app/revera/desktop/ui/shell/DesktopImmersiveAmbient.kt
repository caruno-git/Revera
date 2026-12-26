/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/**
 * Soft artwork-tinted ambient light behind Immersive content, so the floating glass chrome has
 * colour to refract instead of sitting on flat black. Static (no per-frame redraw) to stay cheap.
 */
@Composable
internal fun ImmersiveAmbientGlow(accent: Color, modifier: Modifier = Modifier) {
    val tint by animateColorAsState(targetValue = accent, animationSpec = tween(900), label = "immersiveAmbient")
    val cool = lerp(tint, Color(0xFF3B4BFF), 0.45f)
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val big = size.maxDimension
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(tint.copy(alpha = 0.30f), tint.copy(alpha = 0.10f), Color.Transparent),
                center = Offset(w * 0.18f, h * 0.02f),
                radius = big * 0.62f,
            ),
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(cool.copy(alpha = 0.20f), Color.Transparent),
                center = Offset(w * 0.92f, h * 0.30f),
                radius = big * 0.50f,
            ),
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(tint.copy(alpha = 0.16f), Color.Transparent),
                center = Offset(w * 0.55f, h * 1.05f),
                radius = big * 0.55f,
            ),
        )
    }
}
