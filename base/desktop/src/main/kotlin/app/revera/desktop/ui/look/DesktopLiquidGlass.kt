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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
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

private val ElevatedGlassBody = Color(0x781A1A26)
private val PanelGlassBody = Color(0x9A14141E)
private val WarmSpecularWhite = Color(0xFFFFFAF2)
private val LiteGlassBorder = Color.White.copy(alpha = 0.14f)
private val GlassShadowAmbient = Color.Black.copy(alpha = 0.45f)
private val GlassShadowSpot = Color.Black.copy(alpha = 0.55f)
private val TrackGlassTint = Color(0x66101018)
private val ActivePillBaseTint = Color(0x3EFFFFFF)
private val TabPillShape = RoundedCornerShape(999.dp)

private const val ACCENT_VIBRANCY_FRACTION = 0.04f

private val GlassInteractionSpec = tween<Float>(durationMillis = 150)
private val TabLabelColorSpec = tween<Color>(durationMillis = 150)
private val TabSlideSpringSpec = spring<Dp>(
    dampingRatio = 0.78f,
    stiffness = 420f,
)

private val BottomBounceBrush = Brush.verticalGradient(
    0.88f to Color.Transparent,
    1f to WarmSpecularWhite.copy(alpha = 0.06f),
)

@Composable
fun Modifier.reveraLiquidGlass(
    shape: Shape = RoundedCornerShape(16.dp),
    tint: Color? = null,
    elevated: Boolean = false,
    hovered: Boolean = false,
    pressed: Boolean = false,
    liteGpuMode: Boolean = false,
): Modifier {
    val palette = LocalReveraPalette.current
    val effectiveLite = liteGpuMode || palette.liteGpuMode

    val baseBody = if (tint != null) {
        tint
    } else {
        val neutralGlass = if (elevated) ElevatedGlassBody else PanelGlassBody
        lerp(
            start = neutralGlass,
            stop = palette.accent.copy(alpha = neutralGlass.alpha),
            fraction = ACCENT_VIBRANCY_FRACTION,
        )
    }
    val glassBody = if (tint == null && (hovered || pressed)) {
        val lift = if (pressed) 0.08f else 0.04f
        lerp(baseBody, Color.White.copy(alpha = baseBody.alpha), lift)
    } else {
        baseBody
    }

    if (effectiveLite) {
        return this
            .clip(shape)
            .background(glassBody, shape)
            .border(width = 1.dp, color = LiteGlassBorder, shape = shape)
    }

    val active = hovered || pressed
    val rimTop by animateFloatAsState(
        targetValue = if (active) 0.68f else 0.44f,
        animationSpec = GlassInteractionSpec,
        label = "reveraGlassRimTop",
    )
    val rimBottom by animateFloatAsState(
        targetValue = if (active) 0.28f else 0.16f,
        animationSpec = GlassInteractionSpec,
        label = "reveraGlassRimBottom",
    )
    val topSheenAlpha by animateFloatAsState(
        targetValue = if (active) 0.22f else 0.14f,
        animationSpec = GlassInteractionSpec,
        label = "reveraGlassSheenTop",
    )

    val topSheenBrush = Brush.verticalGradient(
        0f to Color.White.copy(alpha = topSheenAlpha),
        0.42f to Color.White.copy(alpha = 0.02f),
        1f to Color.Black.copy(alpha = 0.14f),
    )
    val rimBrush = Brush.linearGradient(
        0f to Color.White.copy(alpha = rimTop),
        0.30f to Color.White.copy(alpha = 0.10f),
        0.68f to Color.White.copy(alpha = 0.04f),
        1f to Color.White.copy(alpha = rimBottom),
    )

    return this
        .shadow(
            elevation = if (elevated) 16.dp else 8.dp,
            shape = shape,
            clip = false,
            ambientColor = GlassShadowAmbient,
            spotColor = GlassShadowSpot,
        )
        .clip(shape)
        .background(glassBody, shape)
        .drawWithContent {
            drawRect(brush = topSheenBrush)
            drawRect(brush = BottomBounceBrush)
            drawContent()
        }
        .border(
            width = 1.dp,
            brush = rimBrush,
            shape = shape,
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
        start = ActivePillBaseTint,
        stop = palette.accent.copy(alpha = 0.34f),
        fraction = 0.24f,
    )

    Box(
        modifier = modifier
            .reveraLiquidGlass(
                shape = TabPillShape,
                tint = TrackGlassTint,
                elevated = false,
                liteGpuMode = effectiveLite,
            )
            .padding(4.dp),
    ) {
        if (selectedMetric != null && rowHeightPx > 0) {
            val targetLeft = with(density) { selectedMetric.leftPx.toDp() }
            val targetWidth = with(density) { selectedMetric.widthPx.toDp() }
            val pillHeight = with(density) { rowHeightPx.toDp() }
            val slideSpec: AnimationSpec<Dp> = if (effectiveLite) snap() else TabSlideSpringSpec
            val animatedLeft by animateDpAsState(
                targetValue = targetLeft,
                animationSpec = slideSpec,
                label = "reveraGlassTabLeft",
            )
            val animatedWidth by animateDpAsState(
                targetValue = targetWidth,
                animationSpec = slideSpec,
                label = "reveraGlassTabWidth",
            )

            Box(
                modifier = Modifier
                    .offset { IntOffset(animatedLeft.roundToPx(), 0) }
                    .width(animatedWidth)
                    .height(pillHeight)
                    .reveraLiquidGlass(
                        shape = TabPillShape,
                        tint = activePillTint,
                        elevated = true,
                        hovered = hoveredIndex == selectedIndex,
                        liteGpuMode = effectiveLite,
                    ),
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
                    // Render the active glass pill inline on frame 0 before placement metrics arrive.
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
            hovered -> Color.White.copy(alpha = 0.92f)
            else -> Color.White.copy(alpha = 0.70f)
        },
        animationSpec = labelColorSpec,
        label = "reveraGlassTabLabel",
    )

    val chipBackground = when {
        drawInitialPill -> Modifier.reveraLiquidGlass(
            shape = TabPillShape,
            tint = activePillTint,
            elevated = true,
            hovered = hovered,
            liteGpuMode = liteGpuMode,
        )

        !isSelected && hovered -> Modifier
            .clip(TabPillShape)
            .background(Color.White.copy(alpha = 0.08f), TabPillShape)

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
