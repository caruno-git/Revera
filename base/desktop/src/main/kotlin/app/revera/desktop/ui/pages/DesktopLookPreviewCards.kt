/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopThemeMode
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.reveraHoverLift
import app.revera.desktop.ui.look.reveraLiquidGlass
import app.revera.desktop.ui.look.reveraPressable

private val LookCardShape = RoundedCornerShape(14.dp)
private val MiniPreviewShape = RoundedCornerShape(10.dp)

private data class LookOption(
    val mode: DesktopThemeMode,
    val title: String,
    val subtitle: String,
)

private val LOOK_OPTIONS = listOf(
    LookOption(DesktopThemeMode.DARK, "Classic", "Clean dark studio"),
    LookOption(DesktopThemeMode.IMMERSIVE, "Immersive", "Liquid Glass + mesh"),
    LookOption(DesktopThemeMode.AMOLED, "AMOLED", "Pure OLED black"),
)

@Composable
internal fun DesktopLookPreviewCards(
    selectedMode: DesktopThemeMode,
    accentColor: Color,
    liteGpuMode: Boolean,
    onSelect: (DesktopThemeMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LOOK_OPTIONS.forEach { option ->
            LookPreviewCard(
                option = option,
                selected = selectedMode == option.mode,
                accentColor = accentColor,
                liteGpuMode = liteGpuMode,
                onClick = { onSelect(option.mode) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun LookPreviewCard(
    option: LookOption,
    selected: Boolean,
    accentColor: Color,
    liteGpuMode: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val animMs = if (liteGpuMode) 0 else 160

    val ringColor by animateColorAsState(
        targetValue = when {
            selected -> palette.accent
            hovered -> Color.White.copy(alpha = 0.28f)
            else -> palette.separator
        },
        animationSpec = tween(animMs),
        label = "lookRing",
    )
    val cardSurface = if (palette.isImmersive) {
        Modifier.reveraLiquidGlass(
            shape = LookCardShape,
            tint = if (selected) palette.accent.copy(alpha = 0.14f) else palette.glassFill.copy(alpha = 0.56f),
            hovered = hovered,
            liteGpuMode = liteGpuMode,
        )
    } else {
        Modifier
            .clip(LookCardShape)
            .background(if (selected) palette.surfaceRaised else palette.surface)
    }

    Column(
        modifier = modifier
            .reveraHoverLift(hovered = hovered, hoverScale = 1.02f, liteGpuMode = liteGpuMode)
            .then(cardSurface)
            .border(width = if (selected) 2.dp else 1.dp, color = ringColor, shape = LookCardShape)
            .hoverable(interaction)
            .semantics {
                contentDescription = "${option.title} theme, ${option.subtitle}"
                this.selected = selected
            }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.97f, liteGpuMode = liteGpuMode, onClick = onClick)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(104.dp)
                .clip(MiniPreviewShape),
        ) {
            when (option.mode) {
                DesktopThemeMode.DARK -> drawClassicMiniPreview(accentColor)
                DesktopThemeMode.IMMERSIVE -> drawImmersiveMiniPreview(accentColor)
                DesktopThemeMode.AMOLED -> drawAmoledMiniPreview(accentColor)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = option.title,
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(1.dp))
                Text(
                    text = option.subtitle,
                    color = palette.textSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(if (selected) palette.accent else Color.White.copy(alpha = 0.08f)),
            ) {
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = palette.onAccent,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawClassicMiniPreview(accent: Color) {
    val w = size.width
    val h = size.height
    val pad = w * 0.032f
    val sidebarW = w * 0.25f
    val playerH = h * 0.20f
    val topH = h - playerH - pad * 2f

    drawRect(Color(0xFF000000))
    drawRoundRect(Color(0xFF121212), Offset(pad, pad), Size(sidebarW, topH), CornerRadius(6f, 6f))
    drawRoundRect(Color(0xFF121212), Offset(pad * 2f + sidebarW, pad), Size(w - sidebarW - pad * 3f, topH), CornerRadius(6f, 6f))

    drawMiniSidebarDetails(pad, pad, sidebarW, topH, accent, Color.White.copy(alpha = 0.16f))
    drawMiniCanvasCards(pad * 2f + sidebarW, pad, w - sidebarW - pad * 3f, topH, accent, Color(0xFF202020))

    drawRect(Color(0xFF080808), Offset(0f, h - playerH), Size(w, playerH))
    drawCircle(accent, radius = playerH * 0.27f, center = Offset(w * 0.50f, h - playerH * 0.50f))
    drawRoundRect(Color.White.copy(alpha = 0.20f), Offset(w * 0.28f, h - playerH * 0.20f), Size(w * 0.44f, 2.5f), CornerRadius(2f, 2f))
    drawRoundRect(accent, Offset(w * 0.28f, h - playerH * 0.20f), Size(w * 0.20f, 2.5f), CornerRadius(2f, 2f))
}

private fun DrawScope.drawImmersiveMiniPreview(accent: Color) {
    val w = size.width
    val h = size.height
    val pad = w * 0.036f
    val sidebarW = w * 0.24f
    val playerH = h * 0.19f
    val topH = h - playerH - pad * 3f

    drawRect(Color(0xFF0C0A18))
    // Four-blob live mesh glow preview behind the glass chrome.
    drawCircle(
        brush = Brush.radialGradient(listOf(Color(0xFFE11D74).copy(alpha = 0.85f), Color.Transparent), Offset(w * 0.18f, h * 0.22f), w * 0.55f),
        radius = w * 0.55f,
        center = Offset(w * 0.18f, h * 0.22f),
    )
    drawCircle(
        brush = Brush.radialGradient(listOf(Color(0xFF7C3AED).copy(alpha = 0.85f), Color.Transparent), Offset(w * 0.82f, h * 0.26f), w * 0.58f),
        radius = w * 0.58f,
        center = Offset(w * 0.82f, h * 0.26f),
    )
    drawCircle(
        brush = Brush.radialGradient(listOf(Color(0xFF0D9488).copy(alpha = 0.78f), Color.Transparent), Offset(w * 0.74f, h * 0.84f), w * 0.54f),
        radius = w * 0.54f,
        center = Offset(w * 0.74f, h * 0.84f),
    )
    drawCircle(
        brush = Brush.radialGradient(listOf(Color(0xFFF59E0B).copy(alpha = 0.60f), Color.Transparent), Offset(w * 0.24f, h * 0.82f), w * 0.45f),
        radius = w * 0.45f,
        center = Offset(w * 0.24f, h * 0.82f),
    )

    val glassFill = Color(0x78141422)
    val glassRim = Color.White.copy(alpha = 0.34f)
    val panelCorner = CornerRadius(9f, 9f)
    val sidebarPos = Offset(pad, pad)
    val sidebarSize = Size(sidebarW, topH)
    drawGlassMiniPanel(sidebarPos, sidebarSize, panelCorner, glassFill, glassRim)

    val mainPos = Offset(pad * 2f + sidebarW, pad)
    val mainSize = Size(w - sidebarW - pad * 3f, topH)
    drawGlassMiniPanel(mainPos, mainSize, panelCorner, Color(0x62141422), glassRim)

    val pinkAccent = Color(0xFFFF4F7B)
    drawMiniSidebarDetails(sidebarPos.x, sidebarPos.y, sidebarSize.width, sidebarSize.height, pinkAccent, Color.White.copy(alpha = 0.24f))
    drawMiniCanvasCards(mainPos.x, mainPos.y, mainSize.width, mainSize.height, pinkAccent, Color.White.copy(alpha = 0.14f))

    // Floating liquid-glass player capsule.
    val capsulePos = Offset(pad, h - playerH - pad)
    val capsuleSize = Size(w - pad * 2f, playerH)
    drawGlassMiniPanel(capsulePos, capsuleSize, CornerRadius(playerH * 0.5f, playerH * 0.5f), Color(0x88161626), Color.White.copy(alpha = 0.42f))
    drawCircle(accent, radius = playerH * 0.28f, center = Offset(w * 0.50f, capsulePos.y + playerH * 0.50f))
    drawRoundRect(Color.White.copy(alpha = 0.34f), Offset(w * 0.24f, capsulePos.y + playerH * 0.46f), Size(w * 0.16f, 2.5f), CornerRadius(2f, 2f))
    drawRoundRect(Color.White.copy(alpha = 0.34f), Offset(w * 0.60f, capsulePos.y + playerH * 0.46f), Size(w * 0.16f, 2.5f), CornerRadius(2f, 2f))
}

private fun DrawScope.drawAmoledMiniPreview(accent: Color) {
    val w = size.width
    val h = size.height
    val pad = w * 0.032f
    val sidebarW = w * 0.25f
    val playerH = h * 0.20f
    val topH = h - playerH - pad * 2f

    drawRect(Color.Black)
    drawRoundRect(Color(0xFF070709), Offset(pad, pad), Size(sidebarW, topH), CornerRadius(6f, 6f))
    drawRoundRect(Color(0xFF070709), Offset(pad * 2f + sidebarW, pad), Size(w - sidebarW - pad * 3f, topH), CornerRadius(6f, 6f))

    drawMiniSidebarDetails(pad, pad, sidebarW, topH, accent, Color.White.copy(alpha = 0.18f))
    drawMiniCanvasCards(pad * 2f + sidebarW, pad, w - sidebarW - pad * 3f, topH, accent, Color(0xFF141418))

    drawRect(Color.Black, Offset(0f, h - playerH), Size(w, playerH))
    drawLine(Color.White.copy(alpha = 0.08f), Offset(0f, h - playerH), Offset(w, h - playerH), strokeWidth = 1f)
    drawCircle(accent, radius = playerH * 0.27f, center = Offset(w * 0.50f, h - playerH * 0.50f))
    drawRoundRect(Color.White.copy(alpha = 0.18f), Offset(w * 0.28f, h - playerH * 0.20f), Size(w * 0.44f, 2.5f), CornerRadius(2f, 2f))
    drawRoundRect(accent, Offset(w * 0.28f, h - playerH * 0.20f), Size(w * 0.22f, 2.5f), CornerRadius(2f, 2f))
}

private fun DrawScope.drawGlassMiniPanel(
    topLeft: Offset,
    panelSize: Size,
    corner: CornerRadius,
    fill: Color,
    rim: Color,
) {
    drawRoundRect(fill, topLeft, panelSize, corner)
    drawRoundRect(
        brush = Brush.verticalGradient(
            listOf(Color.White.copy(alpha = 0.18f), Color.Transparent),
            startY = topLeft.y,
            endY = topLeft.y + panelSize.height * 0.42f,
        ),
        topLeft = topLeft,
        size = panelSize,
        cornerRadius = corner,
    )
    drawRoundRect(rim, topLeft, panelSize, corner, style = Stroke(width = 1f))
}

private fun DrawScope.drawMiniSidebarDetails(
    x: Float,
    y: Float,
    w: Float,
    h: Float,
    accent: Color,
    lineColor: Color,
) {
    val inset = w * 0.18f
    drawCircle(accent, radius = w * 0.11f, center = Offset(x + inset + w * 0.10f, y + h * 0.17f))
    for (row in 0..2) {
        val barY = y + h * (0.34f + row * 0.17f)
        val barColor = if (row == 0) accent.copy(alpha = 0.85f) else lineColor
        drawRoundRect(barColor, Offset(x + inset, barY), Size(w * 0.62f, 3.2f), CornerRadius(2f, 2f))
    }
}

private fun DrawScope.drawMiniCanvasCards(
    x: Float,
    y: Float,
    w: Float,
    h: Float,
    accent: Color,
    cardFill: Color,
) {
    val inset = w * 0.08f
    // Mini search pill + greeting bar.
    drawRoundRect(Color.White.copy(alpha = 0.14f), Offset(x + inset, y + h * 0.12f), Size(w * 0.46f, h * 0.13f), CornerRadius(8f, 8f))
    drawRoundRect(accent.copy(alpha = 0.72f), Offset(x + inset, y + h * 0.34f), Size(w * 0.34f, 4f), CornerRadius(2f, 2f))

    val gap = w * 0.05f
    val cardW = (w - inset * 2f - gap * 2f) / 3f
    val cardY = y + h * 0.47f
    val cardH = h * 0.40f
    for (idx in 0..2) {
        val cardX = x + inset + idx * (cardW + gap)
        drawRoundRect(cardFill, Offset(cardX, cardY), Size(cardW, cardH), CornerRadius(5f, 5f))
        if (idx == 0) {
            drawCircle(accent, radius = minOf(cardW, cardH) * 0.18f, center = Offset(cardX + cardW * 0.74f, cardY + cardH * 0.72f))
        }
    }
}
