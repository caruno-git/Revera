/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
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
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable

private val LookCardShape = RoundedCornerShape(14.dp)
private val MiniPreviewShape = RoundedCornerShape(10.dp)
private val ThreeColumnThreshold = 500.dp

private data class ThemePreviewOption(
    val mode: DesktopThemeMode,
    val title: String,
    val subtitle: String,
    val drawPreview: DrawScope.() -> Unit,
)

@Composable
internal fun DesktopLookPreviewCards(
    selectedMode: DesktopThemeMode,
    accentColor: Color,
    onSelect: (DesktopThemeMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalReveraStrings.current
    val amoledSubtitle = if (strings.isRussian) {
        "\u0413\u043B\u0443\u0431\u043E\u043A\u0438\u0439 \u0447\u0451\u0440\u043D\u044B\u0439 \u0444\u043E\u043D \u0434\u043B\u044F OLED-\u044D\u043A\u0440\u0430\u043D\u043E\u0432"
    } else {
        "Pure OLED black surfaces with crisp hairlines"
    }
    val options = listOf(
        ThemePreviewOption(
            mode = DesktopThemeMode.DARK,
            title = strings.t("settings.look_classic"),
            subtitle = strings.t("settings.look_classic_sub"),
            drawPreview = { drawClassicMiniPreview(accent = accentColor, isAmoled = false) },
        ),
        ThemePreviewOption(
            mode = DesktopThemeMode.AMOLED,
            title = "AMOLED",
            subtitle = amoledSubtitle,
            drawPreview = { drawClassicMiniPreview(accent = accentColor, isAmoled = true) },
        ),
        ThemePreviewOption(
            mode = DesktopThemeMode.IMMERSIVE,
            title = strings.t("settings.look_immersive"),
            subtitle = strings.t("settings.look_immersive_sub"),
            drawPreview = { drawImmersiveMiniPreview(accent = accentColor) },
        ),
    )

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        if (maxWidth >= ThreeColumnThreshold) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                options.forEach { option ->
                    LookPreviewCard(
                        option = option,
                        selected = selectedMode == option.mode,
                        onClick = { onSelect(option.mode) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                options.forEach { option ->
                    LookPreviewCard(
                        option = option,
                        selected = selectedMode == option.mode,
                        onClick = { onSelect(option.mode) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun LookPreviewCard(
    option: ThemePreviewOption,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    val borderColor by animateColorAsState(
        targetValue = when {
            selected -> palette.accent
            showFocus -> palette.accent
            hovered -> palette.textSecondary.copy(alpha = 0.36f)
            palette.isAmoled -> palette.border
            else -> Color.Transparent
        },
        animationSpec = if (palette.liteGpuMode) snap() else tween(140, easing = ReveraEaseOut),
        label = "lookCardBorder",
    )
    val borderWidth = when {
        selected || showFocus -> 2.dp
        hovered || palette.isAmoled -> 1.dp
        else -> 0.dp
    }
    val surfaceFill = when {
        selected -> palette.surfaceRaised
        hovered -> palette.surfaceHover.copy(alpha = 0.72f)
        palette.isImmersive -> palette.surface.copy(alpha = 0.78f)
        else -> palette.surface
    }

    Column(
        modifier = modifier
            .clip(LookCardShape)
            .background(surfaceFill)
            .then(if (borderWidth > 0.dp) Modifier.border(borderWidth, borderColor, LookCardShape) else Modifier)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                contentDescription = "${option.title}, ${option.subtitle}"
                this.selected = selected
            }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.985f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Canvas(
            modifier = Modifier.fillMaxWidth().height(104.dp).clip(MiniPreviewShape),
            onDraw = option.drawPreview,
        )

        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = option.title,
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 6.dp),
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(if (selected) palette.accent else Color.Transparent)
                        .then(if (!selected) Modifier.border(1.dp, palette.border, CircleShape) else Modifier),
                ) {
                    if (selected) {
                        Icon(Icons.Rounded.Check, null, tint = palette.onAccent, modifier = Modifier.size(11.dp))
                    }
                }
            }
            Text(
                text = option.subtitle,
                color = palette.textSecondary,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun DrawScope.drawClassicMiniPreview(accent: Color, isAmoled: Boolean) {
    val w = size.width
    val h = size.height
    val playerH = h * 0.23f
    val bodyH = h - playerH
    val sidebarW = w * 0.25f

    val sidebarBg = if (isAmoled) Color.Black else Color(0xFF0C0C0F)
    val contentBg = if (isAmoled) Color.Black else Color(0xFF121216)
    val playerBg = if (isAmoled) Color.Black else Color(0xFF101014)
    val hairline = if (isAmoled) Color(0xFF1F1F27) else Color.White.copy(alpha = 0.06f)
    val artTop = if (isAmoled) Color(0xFF121218) else Color(0xFF22222A)
    val artBottom = if (isAmoled) Color(0xFF08080C) else Color(0xFF19191F)

    drawRect(contentBg, Offset(sidebarW, 0f), Size(w - sidebarW, bodyH))
    drawRect(sidebarBg, Offset.Zero, Size(sidebarW, bodyH))
    drawLine(hairline, Offset(sidebarW, 0f), Offset(sidebarW, bodyH), strokeWidth = 1f)

    drawClassicSidebar(sidebarW, bodyH, accent)
    drawClassicContent(sidebarW, w - sidebarW, bodyH, accent, artTop, artBottom, hairline, isAmoled)
    drawClassicPlayerBar(w, bodyH, playerH, accent, playerBg, hairline)
    drawViewportFrame(w, h, isAmoled)
}

private fun DrawScope.drawClassicSidebar(sidebarW: Float, bodyH: Float, accent: Color) {
    val padX = sidebarW * 0.15f
    val dotR = (sidebarW * 0.065f).coerceIn(2.6f, 4.8f)
    val brandY = bodyH * 0.16f

    drawCircle(accent, radius = dotR, center = Offset(padX + dotR, brandY))
    drawRoundRect(Color.White.copy(alpha = 0.42f), Offset(padX + dotR * 2.8f, brandY - 1.8f), Size(sidebarW * 0.36f, 3.6f), CornerRadius(1.8f, 1.8f))

    val activeY = bodyH * 0.31f
    val pillH = bodyH * 0.15f
    drawRoundRect(Color.White.copy(alpha = 0.10f), Offset(padX * 0.65f, activeY), Size(sidebarW - padX * 1.3f, pillH), CornerRadius(4f, 4f))
    drawRoundRect(Color.White.copy(alpha = 0.85f), Offset(padX, activeY + pillH * 0.38f), Size(sidebarW * 0.48f, 2.8f), CornerRadius(1.4f, 1.4f))

    val rowWidths = floatArrayOf(0.52f, 0.42f, 0.48f)
    for (idx in rowWidths.indices) {
        drawRoundRect(Color.White.copy(alpha = 0.16f), Offset(padX, bodyH * (0.55f + idx * 0.14f)), Size(sidebarW * rowWidths[idx], 2.6f), CornerRadius(1.3f, 1.3f))
    }
}

private fun DrawScope.drawClassicContent(
    startX: Float,
    contentW: Float,
    bodyH: Float,
    accent: Color,
    artTop: Color,
    artBottom: Color,
    hairline: Color,
    isAmoled: Boolean,
) {
    val padX = contentW * 0.07f
    val searchY = bodyH * 0.11f
    val searchH = bodyH * 0.14f
    val searchW = (contentW * 0.56f).coerceAtMost(contentW - padX * 2f)
    val searchRadius = CornerRadius(searchH * 0.5f, searchH * 0.5f)

    drawRoundRect(Color(0xFF19191F).copy(alpha = if (isAmoled) 0.72f else 1f), Offset(startX + padX, searchY), Size(searchW, searchH), searchRadius)
    if (isAmoled) {
        drawRoundRect(hairline, Offset(startX + padX, searchY), Size(searchW, searchH), searchRadius, style = Stroke(width = 0.9f))
    }
    drawRoundRect(Color.White.copy(alpha = 0.24f), Offset(startX + padX + 6f, searchY + searchH * 0.38f), Size(searchW * 0.42f, 2.4f), CornerRadius(1.2f, 1.2f))
    drawRoundRect(Color.White.copy(alpha = 0.34f), Offset(startX + padX, bodyH * 0.33f), Size(contentW * 0.28f, 3f), CornerRadius(1.5f, 1.5f))

    val gap = contentW * 0.055f
    val artSize = minOf((contentW - padX * 2f - gap * 2f) / 3f, bodyH * 0.40f)
    val rowStartX = startX + padX
    val artY = bodyH * 0.43f

    for (idx in 0..2) {
        val cardX = rowStartX + idx * (artSize + gap)
        val topTint = if (idx == 0) lerp(artTop, accent, 0.20f) else artTop
        drawRoundRect(
            brush = Brush.linearGradient(listOf(topTint, artBottom), Offset(cardX, artY), Offset(cardX + artSize, artY + artSize)),
            topLeft = Offset(cardX, artY),
            size = Size(artSize, artSize),
            cornerRadius = CornerRadius(5f, 5f),
        )
        if (isAmoled) {
            drawRoundRect(hairline, Offset(cardX, artY), Size(artSize, artSize), CornerRadius(5f, 5f), style = Stroke(width = 0.9f))
        }
        if (idx == 0) {
            drawCircle(accent, (artSize * 0.16f).coerceIn(2.8f, 5.2f), Offset(cardX + artSize * 0.76f, artY + artSize * 0.76f))
        }
        drawRoundRect(Color.White.copy(alpha = 0.28f), Offset(cardX, artY + artSize + 4f), Size(artSize * 0.78f, 2.4f), CornerRadius(1.2f, 1.2f))
        drawRoundRect(Color.White.copy(alpha = 0.13f), Offset(cardX, artY + artSize + 8.5f), Size(artSize * 0.50f, 2f), CornerRadius(1f, 1f))
    }
}

private fun DrawScope.drawClassicPlayerBar(w: Float, bodyH: Float, playerH: Float, accent: Color, playerBg: Color, hairline: Color) {
    drawRect(playerBg, Offset(0f, bodyH), Size(w, playerH))
    drawLine(hairline, Offset(0f, bodyH), Offset(w, bodyH), strokeWidth = 1f)

    val thumbSize = playerH * 0.56f
    val thumbX = w * 0.05f
    val thumbY = bodyH + (playerH - thumbSize) * 0.5f
    drawRoundRect(lerp(Color(0xFF22222A), accent, 0.22f), Offset(thumbX, thumbY), Size(thumbSize, thumbSize), CornerRadius(3f, 3f))

    val metaX = thumbX + thumbSize + w * 0.03f
    drawRoundRect(Color.White.copy(alpha = 0.34f), Offset(metaX, bodyH + playerH * 0.33f), Size(w * 0.12f, 2.4f), CornerRadius(1.2f, 1.2f))
    drawRoundRect(Color.White.copy(alpha = 0.14f), Offset(metaX, bodyH + playerH * 0.58f), Size(w * 0.08f, 2f), CornerRadius(1f, 1f))

    drawCircle(accent, radius = (playerH * 0.23f).coerceIn(3.5f, 5.5f), center = Offset(w * 0.50f, bodyH + playerH * 0.38f))

    val trackW = w * 0.34f
    val trackX = w * 0.50f - trackW * 0.5f
    val trackY = bodyH + playerH * 0.76f
    drawRoundRect(Color.White.copy(alpha = 0.16f), Offset(trackX, trackY), Size(trackW, 2.2f), CornerRadius(1.1f, 1.1f))
    drawRoundRect(accent, Offset(trackX, trackY), Size(trackW * 0.46f, 2.2f), CornerRadius(1.1f, 1.1f))

    val volW = w * 0.095f
    drawRoundRect(Color.White.copy(alpha = 0.18f), Offset(w - w * 0.05f - volW, bodyH + playerH * 0.48f), Size(volW, 2.2f), CornerRadius(1.1f, 1.1f))
}

private fun DrawScope.drawImmersiveMiniPreview(accent: Color) {
    val w = size.width
    val h = size.height
    val sidebarW = w * 0.22f
    val contentW = w - sidebarW

    drawRect(Color(0xFF060609))
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(accent.copy(alpha = 0.18f), Color.Transparent),
            center = Offset(sidebarW + contentW * 0.42f, h * 0.28f),
            radius = maxOf(w, h) * 0.76f,
        ),
    )
    drawRect(Color(0xD60C0C10), Offset.Zero, Size(sidebarW, h))
    drawLine(Color.White.copy(alpha = 0.08f), Offset(sidebarW, 0f), Offset(sidebarW, h), strokeWidth = 1f)
    drawImmersiveRail(sidebarW, h, accent)
    drawImmersiveArtworkGrid(sidebarW, contentW, h, accent)

    val capsuleMarginX = contentW * 0.06f
    val capsuleW = contentW - capsuleMarginX * 2f

    val topPillH = h * 0.15f
    val topPillPos = Offset(sidebarW + capsuleMarginX, h * 0.08f)
    drawFloatingDockBar(topPillPos, Size(capsuleW, topPillH))
    drawCircle(Color.White.copy(alpha = 0.36f), (topPillH * 0.18f).coerceIn(1.8f, 3.2f), Offset(topPillPos.x + topPillH * 0.56f, topPillPos.y + topPillH * 0.50f))
    drawRoundRect(Color.White.copy(alpha = 0.26f), Offset(topPillPos.x + topPillH * 0.95f, topPillPos.y + topPillH * 0.43f), Size(capsuleW * 0.36f, 2.4f), CornerRadius(1.2f, 1.2f))

    val bottomPillH = h * 0.21f
    val bottomPillPos = Offset(sidebarW + capsuleMarginX, h * 0.72f)
    drawFloatingDockBar(bottomPillPos, Size(capsuleW, bottomPillH))

    val miniArtSize = bottomPillH * 0.58f
    val miniArtX = bottomPillPos.x + bottomPillH * 0.28f
    val miniArtY = bottomPillPos.y + (bottomPillH - miniArtSize) * 0.5f
    drawRoundRect(lerp(Color(0xFF242530), accent, 0.28f), Offset(miniArtX, miniArtY), Size(miniArtSize, miniArtSize), CornerRadius(3.5f, 3.5f))
    drawRoundRect(Color.White.copy(alpha = 0.38f), Offset(miniArtX + miniArtSize + 5f, bottomPillPos.y + bottomPillH * 0.39f), Size(capsuleW * 0.18f, 2.4f), CornerRadius(1.2f, 1.2f))

    drawCircle(accent, (bottomPillH * 0.26f).coerceIn(3.5f, 5.5f), Offset(bottomPillPos.x + capsuleW * 0.50f, bottomPillPos.y + bottomPillH * 0.50f))

    val progW = capsuleW * 0.24f
    val progX = bottomPillPos.x + capsuleW - progW - bottomPillH * 0.42f
    val progY = bottomPillPos.y + bottomPillH * 0.47f
    drawRoundRect(Color.White.copy(alpha = 0.20f), Offset(progX, progY), Size(progW, 2.2f), CornerRadius(1.1f, 1.1f))
    drawRoundRect(accent.copy(alpha = 0.92f), Offset(progX, progY), Size(progW * 0.52f, 2.2f), CornerRadius(1.1f, 1.1f))

    drawViewportFrame(w, h, isAmoled = false)
}

private fun DrawScope.drawImmersiveRail(sidebarW: Float, h: Float, accent: Color) {
    val padX = sidebarW * 0.20f
    val dotR = (sidebarW * 0.08f).coerceIn(2.5f, 4.4f)
    drawCircle(accent, radius = dotR, center = Offset(padX + dotR, h * 0.15f))
    for (row in 0..3) {
        val color = if (row == 0) Color.White.copy(alpha = 0.86f) else Color.White.copy(alpha = 0.18f)
        drawRoundRect(color, Offset(padX, h * (0.31f + row * 0.14f)), Size(sidebarW * if (row % 2 == 0) 0.56f else 0.44f, 2.6f), CornerRadius(1.3f, 1.3f))
    }
}

private fun DrawScope.drawImmersiveArtworkGrid(contentX: Float, contentW: Float, h: Float, accent: Color) {
    val padX = contentW * 0.06f
    val gapX = contentW * 0.045f
    val tileW = (contentW - padX * 2f - gapX * 2f) / 3f
    val tilePalettes = listOf(
        Color(0xFF1F202B) to Color(0xFF101016),
        lerp(Color(0xFF1D1E28), accent, 0.24f) to Color(0xFF0E0F15),
        Color(0xFF1B1F2A) to Color(0xFF0F1118),
        Color(0xFF1E1F27) to Color(0xFF0F1016),
        Color(0xFF23212E) to Color(0xFF111018),
        lerp(Color(0xFF191B23), accent, 0.16f) to Color(0xFF0D0E14),
    )

    for (row in 0..1) {
        val ty = if (row == 0) h * 0.05f else h * 0.55f
        val th = h * 0.44f
        for (col in 0..2) {
            val tx = contentX + padX + col * (tileW + gapX)
            val (startColor, endColor) = tilePalettes[row * 3 + col]
            drawRoundRect(
                brush = Brush.linearGradient(listOf(startColor, endColor), Offset(tx, ty), Offset(tx + tileW, ty + th)),
                topLeft = Offset(tx, ty),
                size = Size(tileW, th),
                cornerRadius = CornerRadius(6f, 6f),
            )
        }
    }
}

private fun DrawScope.drawFloatingDockBar(topLeft: Offset, barSize: Size) {
    val radius = barSize.height * 0.5f
    val corner = CornerRadius(radius, radius)

    drawRoundRect(Color.Black.copy(alpha = 0.56f), Offset(topLeft.x, topLeft.y + 1.5f), barSize, corner)
    drawRoundRect(Color(0xB80D0D12), topLeft, barSize, corner)
    drawRoundRect(
        brush = Brush.verticalGradient(
            colorStops = arrayOf(0.0f to Color.White.copy(alpha = 0.18f), 0.45f to Color.White.copy(alpha = 0.04f), 1.0f to Color.Transparent),
            startY = topLeft.y,
            endY = topLeft.y + barSize.height,
        ),
        topLeft = topLeft,
        size = barSize,
        cornerRadius = corner,
    )
    drawRoundRect(Color.White.copy(alpha = 0.24f), topLeft, barSize, corner, style = Stroke(width = 0.9f))
}

private fun DrawScope.drawViewportFrame(w: Float, h: Float, isAmoled: Boolean) {
    val r = 10.dp.toPx()
    val strokeColor = if (isAmoled) Color(0xFF1F1F27) else Color.White.copy(alpha = 0.08f)
    drawRoundRect(strokeColor, Offset(0.5f, 0.5f), Size(w - 1f, h - 1f), CornerRadius(r, r), style = Stroke(width = 0.9f))
}
