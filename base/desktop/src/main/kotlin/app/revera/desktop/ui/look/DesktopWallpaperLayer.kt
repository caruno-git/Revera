/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.look

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.revera.desktop.ui.rememberDesktopFileImage

@Composable
fun DesktopWallpaperLayer(
    wallpaperPath: String?,
    dimPercent: Int,
    blurDp: Int,
    scrimColor: Color,
    liteGpuMode: Boolean,
    modifier: Modifier = Modifier,
) {
    val bitmap = rememberDesktopFileImage(wallpaperPath) ?: return
    val scrimAlpha = dimPercent.coerceIn(15, 95) / 100f
    val blurRadius = if (blurDp > 0 && !liteGpuMode) blurDp.dp else 0.dp
    val resolvedScrim = remember(scrimColor, scrimAlpha) { scrimColor.copy(alpha = scrimAlpha) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds(),
    ) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (blurRadius > 0.dp) {
                        // Slight overscale hides clamped transparent borders introduced by blur.
                        Modifier
                            .graphicsLayer {
                                scaleX = 1.08f
                                scaleY = 1.08f
                            }
                            .blur(blurRadius)
                    } else {
                        Modifier
                    },
                ),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(resolvedScrim),
        )
    }
}
