/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.look

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val BrandBadgeShape = RoundedCornerShape(percent = 24)
private val BrandDarkBase = Color(0xFF141418)
private val BrandDarkDeep = Color(0xFF0C0C10)

private val DownloadsCoverColors = listOf(
    Color(0xFF288E5C),
    Color(0xFF1D6B45),
    Color(0xFF12462D),
)

private val LocalFilesCoverColors = listOf(
    Color(0xFF3CA065),
    Color(0xFF2E7D4F),
    Color(0xFF1B5233),
)

private val LiveRadioCoverColors = listOf(
    Color(0xFF2991A0),
    Color(0xFF1C6E7A),
    Color(0xFF114852),
)

private val CoverSheenBrush = Brush.verticalGradient(
    0f to Color.White.copy(alpha = 0.14f),
    0.55f to Color.Transparent,
)

private val CoverBorderColor = Color.White.copy(alpha = 0.16f)

@Composable
fun DesktopReveraBrandLogo(
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val badgeBrush = Brush.linearGradient(
        colors = listOf(
            lerp(BrandDarkBase, accent, 0.16f),
            BrandDarkDeep,
        ),
    )
    val borderBrush = Brush.linearGradient(
        colors = listOf(
            accent.copy(alpha = 0.42f),
            Color.White.copy(alpha = 0.10f),
        ),
    )
    // Lift very dark custom accents so the stylized R stays legible against the obsidian badge.
    val glyphTint = if (accent.luminance() < 0.08f) {
        lerp(accent, Color.White, 0.45f)
    } else {
        accent
    }

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 28.dp, minHeight = 28.dp)
            .clip(BrandBadgeShape)
            .background(badgeBrush)
            .border(width = 1.dp, brush = borderBrush, shape = BrandBadgeShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = DesktopReveraIcons.ReveraLogo,
            contentDescription = null,
            tint = glyphTint,
            modifier = Modifier.fillMaxSize(0.76f),
        )
    }
}

@Composable
fun DesktopDownloadsCover(
    size: Dp,
    shape: Shape = RoundedCornerShape(6.dp),
    modifier: Modifier = Modifier,
) {
    DesktopPinnedCover(
        size = size,
        shape = shape,
        gradientColors = DownloadsCoverColors,
        icon = DesktopReveraIcons.Downloads,
        modifier = modifier,
    )
}

@Composable
fun DesktopLocalFilesCover(
    size: Dp,
    shape: Shape = RoundedCornerShape(6.dp),
    modifier: Modifier = Modifier,
) {
    DesktopPinnedCover(
        size = size,
        shape = shape,
        gradientColors = LocalFilesCoverColors,
        icon = DesktopReveraIcons.LocalFiles,
        modifier = modifier,
    )
}

@Composable
fun DesktopLiveRadioCover(
    size: Dp,
    shape: Shape = RoundedCornerShape(6.dp),
    modifier: Modifier = Modifier,
) {
    DesktopPinnedCover(
        size = size,
        shape = shape,
        gradientColors = LiveRadioCoverColors,
        icon = DesktopReveraIcons.Radio,
        modifier = modifier,
    )
}

@Composable
private fun DesktopPinnedCover(
    size: Dp,
    shape: Shape,
    gradientColors: List<Color>,
    icon: ImageVector,
    modifier: Modifier,
) {
    val iconSize = (size * 0.52f).coerceAtLeast(14.dp)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(Brush.linearGradient(colors = gradientColors))
            .border(width = 1.dp, color = CoverBorderColor, shape = shape),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(CoverSheenBrush),
        )
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(iconSize),
        )
    }
}
