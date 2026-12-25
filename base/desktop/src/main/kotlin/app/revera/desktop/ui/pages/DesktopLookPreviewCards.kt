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
import app.revera.desktop.ui.look.reveraHoverLift
import app.revera.desktop.ui.look.reveraPressable

private val LookCardShape = RoundedCornerShape(14.dp)
private val MiniPreviewShape = RoundedCornerShape(10.dp)

@Composable
internal fun DesktopLookPreviewCards(
    selectedMode: DesktopThemeMode,
    accentColor: Color,
    onSelect: (DesktopThemeMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalReveraStrings.current
    val classicSelected = selectedMode == DesktopThemeMode.DARK || selectedMode == DesktopThemeMode.AMOLED
    val classicAmoled = selectedMode == DesktopThemeMode.AMOLED
    val immersiveSelected = selectedMode == DesktopThemeMode.IMMERSIVE

    Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LookPreviewCard(
            title = strings.t("settings.look_classic"),
            subtitle = strings.t("settings.look_classic_sub"),
            selected = classicSelected,
            onClick = { onSelect(if (classicAmoled) DesktopThemeMode.AMOLED else DesktopThemeMode.DARK) },
            drawPreview = { drawClassicMiniPreview(accent = accentColor, isAmoled = classicAmoled) },
            modifier = Modifier.weight(1f),
        )
        LookPreviewCard(
            title = strings.t("settings.look_immersive"),
            subtitle = strings.t("settings.look_immersive_sub"),
            selected = immersiveSelected,
            onClick = { onSelect(DesktopThemeMode.IMMERSIVE) },
            drawPreview = { drawImmersiveMiniPreview(accent = accentColor) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun LookPreviewCard(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    drawPreview: DrawScope.() -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val ringColor by animateColorAsState(
        targetValue = when {
            selected -> palette.accent
            hovered -> Color.White.copy(alpha = 0.28f)
            else -> palette.separator
        },
        animationSpec = tween(160),
        label = "lookRing",
    )

    Column(
        modifier = modifier
            .reveraHoverLift(hovered = hovered, hoverScale = 1.016f)
            .clip(LookCardShape)
            .background(if (selected) palette.surfaceRaised else palette.surface)
            .border(width = if (selected) 2.dp else 1.dp, color = ringColor, shape = LookCardShape)
            .hoverable(interaction)
            .semantics {
                contentDescription = "$title, $subtitle"
                this.selected = selected
            }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.975f, onClick = onClick)
            .padding(11.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(116.dp).clip(MiniPreviewShape), onDraw = drawPreview)

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = title,
                    color = palette.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(1.dp))
                Text(
                    text = subtitle,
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
                    .background(if (selected) palette.accent else Color.White.copy(alpha = 0.05f))
                    .then(if (!selected) Modifier.border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape) else Modifier),
            ) {
                if (selected) {
                    Icon(Icons.Rounded.Check, null, tint = palette.onAccent, modifier = Modifier.size(13.dp))
                }
            }
        }
    }
}

private fun DrawScope.drawClassicMiniPreview(accent: Color, isAmoled: Boolean) {
    val w = size.width
    val h = size.height
    val playerH = h * 0.23f
    val bodyH = h - playerH
    val sidebarW = w * 0.255f

    val sidebarBg = if (isAmoled) Color(0xFF060608) else Color(0xFF12121A)
    val contentBg = if (isAmoled) Color.Black else Color(0xFF1A1A24)
    val playerBg = if (isAmoled) Color.Black else Color(0xFF101018)
    val hairline = Color.White.copy(alpha = if (isAmoled) 0.11f else 0.09f)
    val artTop = if (isAmoled) Color(0xFF16161E) else Color(0xFF282836)
    val artBottom = if (isAmoled) Color(0xFF0B0B10) else Color(0xFF1E1E2A)

    drawRect(contentBg, Offset(sidebarW, 0f), Size(w - sidebarW, bodyH))
    drawRect(sidebarBg, Offset.Zero, Size(sidebarW, bodyH))
    drawLine(hairline, Offset(sidebarW, 0f), Offset(sidebarW, bodyH), strokeWidth = 1f)

    drawClassicSidebar(sidebarW, bodyH, accent)
    drawClassicContent(sidebarW, w - sidebarW, bodyH, accent, artTop, artBottom, hairline)
    drawClassicPlayerBar(w, bodyH, playerH, accent, playerBg, hairline)
    drawViewportFrame(w, h)
}

private fun DrawScope.drawClassicSidebar(sidebarW: Float, bodyH: Float, accent: Color) {
    val padX = sidebarW * 0.14f
    val dotR = (sidebarW * 0.065f).coerceIn(3f, 5.5f)
    val brandY = bodyH * 0.15f

    drawCircle(accent, radius = dotR, center = Offset(padX + dotR, brandY))
    drawRoundRect(Color.White.copy(alpha = 0.42f), Offset(padX + dotR * 2.8f, brandY - 2f), Size(sidebarW * 0.36f, 4f), CornerRadius(2f, 2f))

    val activePillY = bodyH * 0.29f
    val pillH = bodyH * 0.15f
    drawRoundRect(accent.copy(alpha = 0.20f), Offset(padX * 0.65f, activePillY), Size(sidebarW - padX * 1.3f, pillH), CornerRadius(4f, 4f))
    drawRoundRect(accent.copy(alpha = 0.92f), Offset(padX, activePillY + pillH * 0.38f), Size(sidebarW * 0.48f, 3f), CornerRadius(1.5f, 1.5f))

    val rowWidths = floatArrayOf(0.54f, 0.44f, 0.50f)
    for (idx in rowWidths.indices) {
        drawRoundRect(Color.White.copy(alpha = 0.15f), Offset(padX, bodyH * (0.53f + idx * 0.14f)), Size(sidebarW * rowWidths[idx], 3f), CornerRadius(1.5f, 1.5f))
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
) {
    val padX = contentW * 0.065f
    val searchY = bodyH * 0.10f
    val searchH = bodyH * 0.135f
    val navDotR = (searchH * 0.28f).coerceIn(2.2f, 3.8f)
    val navDotY = searchY + searchH * 0.5f

    drawCircle(Color.White.copy(alpha = 0.14f), navDotR, Offset(startX + padX + navDotR, navDotY))
    drawCircle(Color.White.copy(alpha = 0.10f), navDotR, Offset(startX + padX + navDotR * 3.8f, navDotY))

    val searchX = startX + padX + navDotR * 6.2f
    val searchW = (contentW * 0.54f).coerceAtMost(contentW - padX * 2f - navDotR * 6.2f)
    val searchRadius = CornerRadius(searchH * 0.5f, searchH * 0.5f)
    drawRoundRect(Color.White.copy(alpha = 0.07f), Offset(searchX, searchY), Size(searchW, searchH), searchRadius)
    drawRoundRect(hairline, Offset(searchX, searchY), Size(searchW, searchH), searchRadius, style = Stroke(width = 0.9f))
    drawRoundRect(Color.White.copy(alpha = 0.20f), Offset(searchX + searchH * 0.55f, navDotY - 1.4f), Size(searchW * 0.42f, 2.8f), CornerRadius(1.4f, 1.4f))
    drawRoundRect(Color.White.copy(alpha = 0.34f), Offset(startX + padX, bodyH * 0.31f), Size(contentW * 0.26f, 3.4f), CornerRadius(1.7f, 1.7f))

    val gap = contentW * 0.055f
    val artSize = minOf((contentW - padX * 2f - gap * 2f) / 3f, bodyH * 0.41f)
    val rowStartX = startX + padX + ((contentW - padX * 2f) - (artSize * 3f + gap * 2f)).coerceAtLeast(0f) * 0.25f
    val artY = bodyH * 0.41f

    for (idx in 0..2) {
        val cardX = rowStartX + idx * (artSize + gap)
        val topTint = if (idx == 0) lerp(artTop, accent, 0.20f) else artTop
        drawRoundRect(
            brush = Brush.linearGradient(listOf(topTint, artBottom), Offset(cardX, artY), Offset(cardX + artSize, artY + artSize)),
            topLeft = Offset(cardX, artY),
            size = Size(artSize, artSize),
            cornerRadius = CornerRadius(5f, 5f),
        )
        drawRoundRect(Color.White.copy(alpha = 0.11f), Offset(cardX, artY), Size(artSize, artSize), CornerRadius(5f, 5f), style = Stroke(width = 0.9f))
        if (idx == 0) {
            drawCircle(accent, (artSize * 0.16f).coerceIn(3.2f, 6f), Offset(cardX + artSize * 0.76f, artY + artSize * 0.76f))
        }
        drawRoundRect(Color.White.copy(alpha = 0.28f), Offset(cardX, artY + artSize + 4.5f), Size(artSize * 0.80f, 2.8f), CornerRadius(1.4f, 1.4f))
        drawRoundRect(Color.White.copy(alpha = 0.13f), Offset(cardX, artY + artSize + 9.5f), Size(artSize * 0.54f, 2.2f), CornerRadius(1.1f, 1.1f))
    }
}

private fun DrawScope.drawClassicPlayerBar(w: Float, bodyH: Float, playerH: Float, accent: Color, playerBg: Color, hairline: Color) {
    drawRect(playerBg, Offset(0f, bodyH), Size(w, playerH))
    drawLine(hairline, Offset(0f, bodyH), Offset(w, bodyH), strokeWidth = 1f)

    val thumbSize = playerH * 0.56f
    val thumbX = w * 0.045f
    val thumbY = bodyH + (playerH - thumbSize) * 0.5f
    drawRoundRect(lerp(Color(0xFF242432), accent, 0.22f), Offset(thumbX, thumbY), Size(thumbSize, thumbSize), CornerRadius(3f, 3f))
    drawRoundRect(Color.White.copy(alpha = 0.12f), Offset(thumbX, thumbY), Size(thumbSize, thumbSize), CornerRadius(3f, 3f), style = Stroke(width = 0.8f))

    val metaX = thumbX + thumbSize + w * 0.025f
    drawRoundRect(Color.White.copy(alpha = 0.34f), Offset(metaX, bodyH + playerH * 0.34f), Size(w * 0.12f, 2.6f), CornerRadius(1.3f, 1.3f))
    drawRoundRect(Color.White.copy(alpha = 0.15f), Offset(metaX, bodyH + playerH * 0.57f), Size(w * 0.08f, 2.2f), CornerRadius(1.1f, 1.1f))

    drawCircle(accent, radius = (playerH * 0.24f).coerceIn(4f, 6.5f), center = Offset(w * 0.50f, bodyH + playerH * 0.39f))

    val trackW = w * 0.34f
    val trackX = w * 0.50f - trackW * 0.5f
    val trackY = bodyH + playerH * 0.77f
    drawRoundRect(Color.White.copy(alpha = 0.16f), Offset(trackX, trackY), Size(trackW, 2.4f), CornerRadius(1.2f, 1.2f))
    drawRoundRect(accent, Offset(trackX, trackY), Size(trackW * 0.46f, 2.4f), CornerRadius(1.2f, 1.2f))

    val volW = w * 0.095f
    drawRoundRect(Color.White.copy(alpha = 0.18f), Offset(w - w * 0.045f - volW, bodyH + playerH * 0.48f), Size(volW, 2.4f), CornerRadius(1.2f, 1.2f))
}

private fun DrawScope.drawImmersiveMiniPreview(accent: Color) {
    val w = size.width
    val h = size.height
    val sidebarW = w * 0.21f
    val contentW = w - sidebarW

    drawRect(Color.Black)
    drawRect(Color(0xFF060608), Offset.Zero, Size(sidebarW, h))
    drawLine(Color.White.copy(alpha = 0.08f), Offset(sidebarW, 0f), Offset(sidebarW, h), strokeWidth = 1f)
    drawImmersiveRail(sidebarW, h, accent)
    drawImmersiveArtworkGrid(sidebarW, contentW, h, accent)

    val capsuleMarginX = contentW * 0.055f
    val capsuleW = contentW - capsuleMarginX * 2f

    val topPillH = h * 0.16f
    val topPillPos = Offset(sidebarW + capsuleMarginX, h * 0.075f)
    drawLiquidGlassCapsule(topPillPos, Size(capsuleW, topPillH))
    drawCircle(Color.White.copy(alpha = 0.38f), (topPillH * 0.18f).coerceIn(2f, 3.4f), Offset(topPillPos.x + topPillH * 0.58f, topPillPos.y + topPillH * 0.50f))
    drawRoundRect(Color.White.copy(alpha = 0.26f), Offset(topPillPos.x + topPillH * 0.95f, topPillPos.y + topPillH * 0.43f), Size(capsuleW * 0.38f, 2.6f), CornerRadius(1.3f, 1.3f))
    drawCircle(Color.White.copy(alpha = 0.18f), (topPillH * 0.20f).coerceIn(2.2f, 3.8f), Offset(topPillPos.x + capsuleW - topPillH * 0.55f, topPillPos.y + topPillH * 0.50f))

    val bottomPillH = h * 0.195f
    val bottomPillPos = Offset(sidebarW + capsuleMarginX, h * 0.74f)
    drawLiquidGlassCapsule(bottomPillPos, Size(capsuleW, bottomPillH))

    val miniArtSize = bottomPillH * 0.58f
    val miniArtX = bottomPillPos.x + bottomPillH * 0.28f
    val miniArtY = bottomPillPos.y + (bottomPillH - miniArtSize) * 0.5f
    drawRoundRect(lerp(Color(0xFF242532), accent, 0.32f), Offset(miniArtX, miniArtY), Size(miniArtSize, miniArtSize), CornerRadius(miniArtSize * 0.3f, miniArtSize * 0.3f))
    drawRoundRect(Color.White.copy(alpha = 0.38f), Offset(miniArtX + miniArtSize + 6f, bottomPillPos.y + bottomPillH * 0.38f), Size(capsuleW * 0.18f, 2.6f), CornerRadius(1.3f, 1.3f))

    drawCircle(accent, (bottomPillH * 0.27f).coerceIn(4f, 6.2f), Offset(bottomPillPos.x + capsuleW * 0.50f, bottomPillPos.y + bottomPillH * 0.50f))

    val progW = capsuleW * 0.24f
    val progX = bottomPillPos.x + capsuleW - progW - bottomPillH * 0.45f
    val progY = bottomPillPos.y + bottomPillH * 0.47f
    drawRoundRect(Color.White.copy(alpha = 0.20f), Offset(progX, progY), Size(progW, 2.4f), CornerRadius(1.2f, 1.2f))
    drawRoundRect(accent.copy(alpha = 0.90f), Offset(progX, progY), Size(progW * 0.52f, 2.4f), CornerRadius(1.2f, 1.2f))

    drawViewportFrame(w, h)
}

private fun DrawScope.drawImmersiveRail(sidebarW: Float, h: Float, accent: Color) {
    val padX = sidebarW * 0.20f
    val dotR = (sidebarW * 0.08f).coerceIn(2.8f, 5f)
    drawCircle(accent, radius = dotR, center = Offset(padX + dotR, h * 0.14f))
    for (row in 0..3) {
        val color = if (row == 0) accent.copy(alpha = 0.88f) else Color.White.copy(alpha = 0.15f)
        drawRoundRect(color, Offset(padX, h * (0.30f + row * 0.14f)), Size(sidebarW * if (row % 2 == 0) 0.58f else 0.46f, 3f), CornerRadius(1.5f, 1.5f))
    }
}

private fun DrawScope.drawImmersiveArtworkGrid(contentX: Float, contentW: Float, h: Float, accent: Color) {
    val padX = contentW * 0.06f
    val gapX = contentW * 0.045f
    val tileW = (contentW - padX * 2f - gapX * 2f) / 3f
    val tilePalettes = listOf(
        Color(0xFF232634) to Color(0xFF13151E),
        lerp(Color(0xFF1E202C), accent, 0.24f) to Color(0xFF12131B),
        Color(0xFF1C212E) to Color(0xFF11141D),
        Color(0xFF20212B) to Color(0xFF12131A),
        Color(0xFF252333) to Color(0xFF14131D),
        lerp(Color(0xFF1B1D27), accent, 0.16f) to Color(0xFF101118),
    )

    for (row in 0..1) {
        val ty = if (row == 0) h * 0.04f else h * 0.55f
        val th = h * 0.45f
        for (col in 0..2) {
            val tx = contentX + padX + col * (tileW + gapX)
            val (startColor, endColor) = tilePalettes[row * 3 + col]
            drawRoundRect(
                brush = Brush.linearGradient(listOf(startColor, endColor), Offset(tx, ty), Offset(tx + tileW, ty + th)),
                topLeft = Offset(tx, ty),
                size = Size(tileW, th),
                cornerRadius = CornerRadius(6f, 6f),
            )
            drawCircle(Color.White.copy(alpha = 0.055f), minOf(tileW, th) * 0.26f, Offset(tx + tileW * 0.50f, ty + th * 0.48f), style = Stroke(width = 1f))
            drawRoundRect(Color.White.copy(alpha = 0.08f), Offset(tx, ty), Size(tileW, th), CornerRadius(6f, 6f), style = Stroke(width = 0.8f))
        }
    }
}

private fun DrawScope.drawLiquidGlassCapsule(topLeft: Offset, capsuleSize: Size) {
    val radius = capsuleSize.height * 0.5f
    val corner = CornerRadius(radius, radius)

    drawRoundRect(Color.Black.copy(alpha = 0.46f), Offset(topLeft.x, topLeft.y + 2f), capsuleSize, corner)
    drawRoundRect(Color(0xBA141520), topLeft, capsuleSize, corner)
    drawRoundRect(
        brush = Brush.verticalGradient(
            colorStops = arrayOf(0.0f to Color.White.copy(alpha = 0.19f), 0.45f to Color.White.copy(alpha = 0.04f), 1.0f to Color.Transparent),
            startY = topLeft.y,
            endY = topLeft.y + capsuleSize.height,
        ),
        topLeft = topLeft,
        size = capsuleSize,
        cornerRadius = corner,
    )
    drawLine(
        brush = Brush.horizontalGradient(
            colorStops = arrayOf(0.0f to Color.Transparent, 0.18f to Color.White.copy(alpha = 0.46f), 0.82f to Color.White.copy(alpha = 0.46f), 1.0f to Color.Transparent),
            startX = topLeft.x,
            endX = topLeft.x + capsuleSize.width,
        ),
        start = Offset(topLeft.x + radius * 0.7f, topLeft.y + 1.1f),
        end = Offset(topLeft.x + capsuleSize.width - radius * 0.7f, topLeft.y + 1.1f),
        strokeWidth = 1.1f,
    )
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.42f), Color.White.copy(alpha = 0.15f)), topLeft.y, topLeft.y + capsuleSize.height),
        topLeft = topLeft,
        size = capsuleSize,
        cornerRadius = corner,
        style = Stroke(width = 1.1f),
    )
}

private fun DrawScope.drawViewportFrame(w: Float, h: Float) {
    val r = 10.dp.toPx()
    drawRoundRect(Color.White.copy(alpha = 0.10f), Offset(0.5f, 0.5f), Size(w - 1f, h - 1f), CornerRadius(r, r), style = Stroke(width = 1f))
}
