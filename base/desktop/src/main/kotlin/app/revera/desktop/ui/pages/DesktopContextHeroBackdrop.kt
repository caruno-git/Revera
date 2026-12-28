/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.LocalReveraPalette

private val HeroBackdropMaxHeight = 350.dp
private val HeroBackdropBlurRadius = 56.dp
private val HeroArtworkFadeMask = Brush.verticalGradient(
    0.00f to Color.Black,
    0.45f to Color.Black.copy(alpha = 0.72f),
    0.85f to Color.Transparent,
    1.00f to Color.Transparent,
)

internal fun resolveContextDetailCanvasColor(palette: DesktopUiPalette): Color = palette.pageFill

@Composable
internal fun DesktopContextHeroBackdrop(
    bitmap: ImageBitmap?,
    heroTint: Color,
    canvasColor: Color,
    isLikedCollection: Boolean,
    topInset: Dp,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val transparentCanvas = canvasColor.alpha < 0.01f
    val coverBitmap = if (!palette.liteGpuMode && !palette.isAmoled && !isLikedCollection) bitmap else null
    val scrimBrush = remember(canvasColor, transparentCanvas) {
        if (transparentCanvas) {
            Brush.verticalGradient(
                0.00f to Color.Black.copy(alpha = 0.30f),
                0.55f to Color.Black.copy(alpha = 0.14f),
                0.90f to Color.Transparent,
                1.00f to Color.Transparent,
            )
        } else {
            Brush.verticalGradient(
                0.00f to Color.Black.copy(alpha = 0.30f),
                0.52f to canvasColor.copy(alpha = 0.78f),
                0.86f to canvasColor,
                1.00f to canvasColor,
            )
        }
    }
    val tintWashBrush = remember(heroTint, palette.isImmersive) {
        Brush.verticalGradient(
            0.00f to heroTint.copy(alpha = if (palette.isImmersive) 0.30f else 0.38f),
            0.52f to heroTint.copy(alpha = 0.12f),
            0.88f to Color.Transparent,
            1.00f to Color.Transparent,
        )
    }
    val gradientFallbackBrush = remember(heroTint, canvasColor, palette.isAmoled, palette.isImmersive) {
        val topAlpha = when {
            palette.isAmoled -> 0.32f
            palette.isImmersive -> 0.36f
            else -> 0.48f
        }
        val midAlpha = when {
            palette.isAmoled -> 0.10f
            palette.isImmersive -> 0.14f
            else -> 0.20f
        }
        Brush.verticalGradient(
            0.00f to heroTint.copy(alpha = topAlpha),
            0.48f to heroTint.copy(alpha = midAlpha),
            0.88f to canvasColor,
            1.00f to canvasColor,
        )
    }

    BoxWithConstraints(modifier = modifier.background(canvasColor).clipToBounds()) {
        val washHeight = minOf(maxHeight, HeroBackdropMaxHeight + topInset)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(washHeight)
                .align(Alignment.TopCenter)
                .clipToBounds(),
        ) {
            if (coverBitmap != null) {
                Image(
                    bitmap = coverBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alpha = if (palette.isImmersive) 0.18f else 0.22f,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            compositingStrategy = CompositingStrategy.Offscreen
                            scaleX = 1.12f
                            scaleY = 1.12f
                        }
                        .blur(HeroBackdropBlurRadius)
                        .drawWithContent {
                            drawContent()
                            drawRect(brush = HeroArtworkFadeMask, blendMode = BlendMode.DstIn)
                        },
                )
                Box(modifier = Modifier.fillMaxSize().background(scrimBrush))
                Box(modifier = Modifier.fillMaxSize().background(tintWashBrush))
            } else {
                Box(modifier = Modifier.fillMaxSize().background(gradientFallbackBrush))
            }
        }
    }
}
