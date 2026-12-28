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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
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

// Alpha 0.65 over white holds WCAG AA >= 6.1:1 while preserving blurred cover chroma.
internal val ReveraGlassBodyTint = Color(0xA60D0D12)
private val FallbackGlassRim = Color.White.copy(alpha = 0.10f)
private val TabTrackTint = Color.White.copy(alpha = 0.06f)
private val TabActiveTint = Color.White.copy(alpha = 0.14f)
private val TabActiveHoverTint = Color.White.copy(alpha = 0.18f)
private val TabChipHoverTint = Color.White.copy(alpha = 0.07f)
private val DefaultLiquidGlassShape = RoundedCornerShape(16.dp)
private val TabTrackShape = RoundedCornerShape(10.dp)
private val TabThumbShape = RoundedCornerShape(8.dp)

private val GlassPressSpec = tween<Float>(durationMillis = 130, easing = ReveraEaseOut)
private val TabLabelColorSpec = tween<Color>(durationMillis = 150, easing = ReveraEaseOut)
private val TabSlideSpringSpec = spring<Dp>(
    dampingRatio = 0.92f,
    stiffness = 500f,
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
    val reduceMotion = liteGpuMode || palette.liteGpuMode
    val backdrop = if (useBackdrop && !reduceMotion) LocalDesktopBackdrop.current else null

    val baseBody = tint ?: ReveraGlassBodyTint
    val glassBody = if (hovered || pressed) {
        val lift = if (pressed) 0.06f else 0.03f
        lerp(baseBody, Color.White.copy(alpha = baseBody.alpha), lift)
    } else {
        baseBody
    }

    if (backdrop == null) {
        val fallbackBody = if (tint != null) glassBody else Color(0xEB16161B)
        return this
            .clip(shape)
            .background(fallbackBody, shape)
            .border(width = 0.75.dp, color = FallbackGlassRim, shape = shape)
    }

    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.985f else 1f,
        animationSpec = if (reduceMotion) snap() else GlassPressSpec,
        label = "reveraGlassPressScale",
    )

    // Skip expensive full-panel drop-shadow masks on dark canvas; crisp frosted rim separates floating chrome.
    val resolvedTint = if (elevated && tint == null) glassBody.copy(alpha = 0.68f) else glassBody

    return this.desktopBackdropGlass(
        backdrop = backdrop,
        shape = shape,
        tint = resolvedTint,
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

    Box(
        modifier = modifier
            .clip(TabTrackShape)
            .background(TabTrackTint, TabTrackShape)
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

            val thumbFill = if (hoveredIndex == selectedIndex) TabActiveHoverTint else TabActiveTint
            Box(
                modifier = Modifier
                    .offset { IntOffset(animatedLeft.roundToPx(), 0) }
                    .width(animatedWidth)
                    .height(pillHeight)
                    .clip(TabThumbShape)
                    .background(thumbFill, TabThumbShape),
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
                    activePillTint = TabActiveTint,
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
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)
    val latestOnHover by rememberUpdatedState(onHoverChanged)
    LaunchedEffect(hovered) {
        latestOnHover(hovered)
    }

    val labelColorSpec: AnimationSpec<Color> = if (liteGpuMode) snap() else TabLabelColorSpec
    val textColor by animateColorAsState(
        targetValue = when {
            isSelected -> palette.textPrimary
            hovered -> palette.textPrimary.copy(alpha = 0.94f)
            else -> palette.textSecondary
        },
        animationSpec = labelColorSpec,
        label = "reveraTabLabel",
    )

    val chipBackground = when {
        drawInitialPill -> Modifier
            .clip(TabThumbShape)
            .background(activePillTint, TabThumbShape)

        !isSelected && hovered -> Modifier
            .clip(TabThumbShape)
            .background(TabChipHoverTint, TabThumbShape)

        else -> Modifier.clip(TabThumbShape)
    }

    Box(
        modifier = Modifier
            .onGloballyPositioned { coords ->
                onMeasured(coords.positionInParent().x, coords.size.width.toFloat())
            }
            .then(chipBackground)
            .then(if (showFocus) Modifier.border(1.5.dp, palette.accent, TabThumbShape) else Modifier)
            .semantics { selected = isSelected }
            .hoverable(interactionSource = interactionSource)
            .onFocusChanged { focused = it.isFocused }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
    }
}
