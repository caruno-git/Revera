/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.look

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette

// Alpha 0.56 over pure white keeps WCAG AA >= 4.9:1 for white text while letting blurred cover art glow through.
internal val ReveraGlassBodyTint = Color(0xA60E0E14)
private val FallbackGlassRim = Color.White.copy(alpha = 0.14f)
private val GlassShadowAmbient = Color.Black.copy(alpha = 0.42f)
private val GlassShadowSpot = Color.Black.copy(alpha = 0.54f)
private val TabTrackTint = Color.White.copy(alpha = 0.08f)
private val TabActiveTint = Color.White.copy(alpha = 0.16f)
private val TabChipHoverTint = Color.White.copy(alpha = 0.08f)
private val DefaultLiquidGlassShape = RoundedCornerShape(10.dp)
private val TabPillShape = RoundedCornerShape(8.dp)

private val GlassPressSpec = tween<Float>(durationMillis = 120)
private val TabLabelColorSpec = tween<Color>(durationMillis = 140)
private val TabSlideSpringSpec = spring<Dp>(
    dampingRatio = 0.80f,
    stiffness = 440f,
)

@Composable
fun Modifier.reveraLiquidGlass(
    shape: Shape = DefaultLiquidGlassShape,
    tint: Color? = null,
    elevated: Boolean = false,
    hovered: Boolean = false,
    pressed: Boolean = false,
    liteGpuMode: Boolean = false,
    useBackdrop: Boolean = true,
    refraction: Boolean = true,
    rim: Boolean = true,
): Modifier {
    val palette = LocalReveraPalette.current
    val backdrop = if (useBackdrop) LocalDesktopBackdrop.current else null
    // Frosted iOS-style material everywhere: a plain blur is cheap enough for Lite GPU mode too.
    val liteShadowOff = liteGpuMode || palette.liteGpuMode

    val baseBody = tint ?: ReveraGlassBodyTint
    val glassBody = if (hovered || pressed) {
        val lift = if (pressed) 0.06f else 0.03f
        lerp(baseBody, Color.White.copy(alpha = baseBody.alpha), lift)
    } else {
        baseBody
    }

    if (backdrop == null) {
        val fallbackBody = if (tint != null) glassBody else Color(0xEB16161B)
        val shadowMod = if (elevated && !liteShadowOff) {
            Modifier.shadow(
                elevation = 14.dp,
                shape = shape,
                clip = false,
                ambientColor = GlassShadowAmbient,
                spotColor = GlassShadowSpot,
            )
        } else {
            Modifier
        }
        return this
            .then(shadowMod)
            .clip(shape)
            .background(fallbackBody, shape)
            .border(width = 0.75.dp, color = FallbackGlassRim, shape = shape)
    }

    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.985f else 1f,
        animationSpec = GlassPressSpec,
        label = "reveraGlassPressScale",
    )
    val shadowMod = if (elevated && !liteShadowOff) {
        Modifier.shadow(
            elevation = 18.dp,
            shape = shape,
            clip = false,
            ambientColor = GlassShadowAmbient,
            spotColor = GlassShadowSpot,
        )
    } else {
        Modifier
    }

    return this
        .then(shadowMod)
        .desktopBackdropGlass(
            backdrop = backdrop,
            shape = shape,
            tint = glassBody,
            adaptiveTint = tint == null,
            refraction = refraction,
            rim = rim,
            pressScale = pressScale,
        )
}

@Composable
fun <T> DesktopGlassTabRow(
    items: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    liteGpuMode: Boolean = false,
) {
    if (items.isEmpty()) {
        Box(modifier = modifier)
        return
    }

    val palette = LocalReveraPalette.current
    val effectiveLite = liteGpuMode || palette.liteGpuMode
    val density = LocalDensity.current
    val selectedIndex = items.indexOf(selected)

    val tabMetrics = remember(items) { mutableStateMapOf<Int, GlassTabMetric>() }
    var rowHeightPx by remember { mutableIntStateOf(0) }
    var hoveredIndex by remember(items) { mutableIntStateOf(-1) }

    val selectedMetric = if (selectedIndex >= 0) tabMetrics[selectedIndex] else null
    val slidingReady = selectedMetric != null && rowHeightPx > 0
    val activePillTint = lerp(
        start = TabActiveTint,
        stop = palette.accent.copy(alpha = 0.24f),
        fraction = 0.20f,
    )

    Box(
        modifier = modifier
            .clip(TabPillShape)
            .background(TabTrackTint, TabPillShape)
            .padding(3.dp),
    ) {
        if (selectedMetric != null && rowHeightPx > 0) {
            val targetLeft = with(density) { selectedMetric.leftPx.toDp() }
            val targetWidth = with(density) { selectedMetric.widthPx.toDp() }
            val pillHeight = with(density) { rowHeightPx.toDp() }
            val slideSpec: AnimationSpec<Dp> = if (effectiveLite) snap() else TabSlideSpringSpec
            val animatedLeft by animateDpAsState(
                targetValue = targetLeft,
                animationSpec = slideSpec,
                label = "reveraTabLeft",
            )
            val animatedWidth by animateDpAsState(
                targetValue = targetWidth,
                animationSpec = slideSpec,
                label = "reveraTabWidth",
            )

            val thumbFill = if (hoveredIndex == selectedIndex) {
                lerp(activePillTint, Color.White.copy(alpha = 0.22f), 0.35f)
            } else {
                activePillTint
            }
            Box(
                modifier = Modifier
                    .offset { IntOffset(animatedLeft.roundToPx(), 0) }
                    .width(animatedWidth)
                    .height(pillHeight)
                    .clip(TabPillShape)
                    .background(thumbFill, TabPillShape),
            )
        }

        Row(
            modifier = Modifier.onSizeChanged { rowHeightPx = it.height },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items.forEachIndexed { index, item ->
                val isSelected = index == selectedIndex
                GlassTabChip(
                    label = labelOf(item),
                    isSelected = isSelected,
                    drawInitialPill = isSelected && !slidingReady,
                    activePillTint = activePillTint,
                    liteGpuMode = effectiveLite,
                    onHoverChanged = { isHovered ->
                        if (isHovered) {
                            hoveredIndex = index
                        } else if (hoveredIndex == index) {
                            hoveredIndex = -1
                        }
                    },
                    onMeasured = { leftPx, widthPx ->
                        val next = GlassTabMetric(leftPx, widthPx)
                        if (tabMetrics[index] != next) {
                            tabMetrics[index] = next
                        }
                    },
                    onClick = { onSelect(item) },
                )
            }
        }
    }
}

private data class GlassTabMetric(
    val leftPx: Float,
    val widthPx: Float,
)

@Composable
private fun GlassTabChip(
    label: String,
    isSelected: Boolean,
    drawInitialPill: Boolean,
    activePillTint: Color,
    liteGpuMode: Boolean,
    onHoverChanged: (Boolean) -> Unit,
    onMeasured: (Float, Float) -> Unit,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val latestOnHover by rememberUpdatedState(onHoverChanged)
    LaunchedEffect(hovered) {
        latestOnHover(hovered)
    }

    val labelColorSpec: AnimationSpec<Color> = if (liteGpuMode) snap() else TabLabelColorSpec
    val textColor by animateColorAsState(
        targetValue = when {
            isSelected -> Color.White
            hovered -> Color.White.copy(alpha = 0.94f)
            else -> Color.White.copy(alpha = 0.74f)
        },
        animationSpec = labelColorSpec,
        label = "reveraTabLabel",
    )

    val chipBackground = when {
        drawInitialPill -> Modifier
            .clip(TabPillShape)
            .background(activePillTint, TabPillShape)

        !isSelected && hovered -> Modifier
            .clip(TabPillShape)
            .background(TabChipHoverTint, TabPillShape)

        else -> Modifier.clip(TabPillShape)
    }

    Box(
        modifier = Modifier
            .onGloballyPositioned { coords ->
                onMeasured(coords.positionInParent().x, coords.size.width.toFloat())
            }
            .then(chipBackground)
            .semantics { selected = isSelected }
            .hoverable(interactionSource = interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 12.sp,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}
