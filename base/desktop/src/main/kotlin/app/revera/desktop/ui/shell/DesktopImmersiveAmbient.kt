/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/**
 * Soft artwork-tinted ambient light behind Immersive content, so the floating glass chrome has
 * colour to blur instead of sitting on flat black. Cached radial brushes avoid per-frame allocs.
 */
@Composable
internal fun ImmersiveAmbientGlow(accent: Color, modifier: Modifier = Modifier) {
    val tint by animateColorAsState(targetValue = accent, animationSpec = tween(900), label = "immersiveAmbient")
    val cool = lerp(tint, Color(0xFF3B4BFF), 0.45f)
    Spacer(
        modifier = modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val big = size.maxDimension.coerceAtLeast(1f)
            val topGlow = Brush.radialGradient(
                colors = listOf(tint.copy(alpha = 0.28f), tint.copy(alpha = 0.09f), Color.Transparent),
                center = Offset(w * 0.18f, h * 0.02f),
                radius = big * 0.62f,
            )
            val rightGlow = Brush.radialGradient(
                colors = listOf(cool.copy(alpha = 0.18f), Color.Transparent),
                center = Offset(w * 0.92f, h * 0.30f),
                radius = big * 0.50f,
            )
            val bottomGlow = Brush.radialGradient(
                colors = listOf(tint.copy(alpha = 0.15f), Color.Transparent),
                center = Offset(w * 0.55f, h * 1.05f),
                radius = big * 0.55f,
            )
            onDrawBehind {
                drawRect(brush = topGlow)
                drawRect(brush = rightGlow)
                drawRect(brush = bottomGlow)
            }
        },
    )
}
