/*
 * Adapted from Apple Music TV (https://github.com/JObersi10/apple-music-tv), GPL-3.0,
 * android/app/src/main/java/com/applemusicktv/ui/components/TopNavBar.kt, AlbumCard.kt,
 * SpotlightCards.kt (GradientCard) and Skeleton.kt at 7e5c594.
 * Modified for Myspoti, 2026-11.
 *
 * Changes: built on Compose foundation instead of androidx.tv (no new library on weak TVs): the
 * focus scale, white halo and hairline border of tv-material's Card are drawn by hand. Myspoti's
 * accent, Material icons (no SF Symbols), Glide for the covers, no motion artwork, no beat-reactive
 * bars, no settings tab.
 */
// Parts adapted from Android's Jetcaster sample (https://github.com/android/compose-samples), Copyright 2024 The Android Open Source Project, Apache License 2.0.
// Parts adapted from Android's JetStream sample (https://github.com/android/tv-samples), Copyright 2023 Google LLC, Apache License 2.0.
package com.music.spotui.ui.tv

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage

internal val TvBg = Color(0xFF000000)
internal val TvAccent = Color(0xFFFF2D78)
internal val TvTitle = Color(0xFFF2F2F5)
internal val TvSubtle = Color(0xFF8A8A8E)

/** The tabs of the floating bar, in their order. */
internal enum class TvTab { Home, Library, Search, Extensions, NowPlaying, Settings }

internal val TvFocusAnimSpec = tween<Float>(150)
private val TvColorAnimSpec = tween<Color>(150)
private val PillShape = RoundedCornerShape(50)
private val GradientCardShape = RoundedCornerShape(16.dp)
private val TopBarGlossBrush = Brush.verticalGradient(0f to Color(0x14FFFFFF), 0.5f to Color.Transparent)
private val GradientCardScrim = Brush.verticalGradient(0.4f to Color.Transparent, 1f to Color(0xEB101012))
private val CoverPlaceholderBrush = SolidColor(Color(0xFF1C1C1E))

/**
 * How a focused card looks, as tv-material's Card and JetStream's MovieCard draw it: a soft scale, a
 * white glow around it and JetStream's 3 dp light border. [focused] is read by the caller, so the
 * focus can sit on a larger element (a card and its title) while only the picture moves.
 */
@Composable
internal fun Modifier.tvFocusLook(focused: Boolean, shape: RoundedCornerShape, corner: Dp, focusedScale: Float = 1.06f): Modifier {
    val fState = animateFloatAsState(if (focused) 1f else 0f, TvFocusAnimSpec, label = "cardFocus")
    return this
        .graphicsLayer {
            val s = 1f + (focusedScale - 1f) * fState.value
            scaleX = s
            scaleY = s
        }
        .drawWithContent {
            val f = fState.value
            if (f > 0f) {
                val glow = 20.dp.toPx()
                val baseCorner = corner.toPx()
                for (i in 1..4) {
                    val g = glow * i / 4f
                    drawRoundRect(
                        Color.White.copy(alpha = 0.06f * f * (5 - i) / 4f),
                        topLeft = Offset(-g, -g),
                        size = Size(size.width + 2 * g, size.height + 2 * g),
                        cornerRadius = CornerRadius(baseCorner + g),
                    )
                }
            }
            drawContent()
            if (f > 0f) {
                val stroke = TvFocusBorder.toPx()
                val half = stroke / 2f
                val r = (corner.toPx() - half).coerceAtLeast(0f)
                drawRoundRect(
                    color = TvOnSurface.copy(alpha = f),
                    topLeft = Offset(half, half),
                    size = Size(size.width - stroke, size.height - stroke),
                    cornerRadius = CornerRadius(r),
                    style = Stroke(width = stroke),
                )
            }
        }
}

/** A focusable card: [tvFocusLook] on the element that takes the focus. [onFocus] hears the focus too. */
@Composable
internal fun Modifier.tvCard(
    shape: RoundedCornerShape,
    corner: Dp,
    focusedScale: Float = 1.06f,
    onFocus: (Boolean) -> Unit = {},
    onClick: () -> Unit,
): Modifier {
    var focused by remember { mutableStateOf(false) }
    return this
        .tvFocusLook(focused, shape, corner, focusedScale)
        .clip(shape)
        .onFocusChanged { focused = it.isFocused || it.hasFocus; onFocus(focused) }
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
}

/** A focusable round or pill control with a light fill when focused. */
@Composable
internal fun Modifier.tvPill(
    shape: RoundedCornerShape = PillShape,
    base: Color = Color.Transparent,
    focusedFill: Color = Color(0x33FFFFFF),
    focusedScale: Float = 1.1f,
    onClick: () -> Unit,
): Modifier {
    var focused by remember { mutableStateOf(false) }
    val scaleState = animateFloatAsState(if (focused) focusedScale else 1f, TvFocusAnimSpec, label = "pillScale")
    val fillState = animateColorAsState(if (focused) focusedFill else base, TvColorAnimSpec, label = "pillFill")
    return this
        .graphicsLayer {
            val s = scaleState.value
            scaleX = s
            scaleY = s
        }
        .clip(shape)
        .drawBehind { drawRect(fillState.value) }
        .onFocusChanged { focused = it.isFocused }
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
}

private data class TabBounds(val left: Dp, val width: Dp, val height: Dp)

/**
 * The floating pill of tabs at the top. As JetStream's DashboardTopBar, one pill slides under the
 * tabs: bright under the focused tab while the remote is on the bar, dim under the open tab
 * otherwise (DashboardTopBarItemIndicator).
 */
@Composable
internal fun TvTopBar(selected: TvTab, labels: Map<TvTab, String>, onSelect: (TvTab) -> Unit, modifier: Modifier = Modifier) {
    var barFocused by remember { mutableStateOf(false) }
    var focusedTab by remember { mutableStateOf<TvTab?>(null) }
    val bounds = remember { mutableStateMapOf<TvTab, TabBounds>() }
    val density = LocalDensity.current
    // On Now Playing the bar fades away until the remote reaches it.
    val alphaState = animateFloatAsState(if (selected == TvTab.NowPlaying && !barFocused) 0f else 1f, tween(500), label = "barAlpha")
    Box(
        modifier.fillMaxWidth().onFocusChanged { barFocused = it.hasFocus }.graphicsLayer { this.alpha = alphaState.value }.padding(vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.clip(PillShape).background(Color(0xE61C1C1E))
                .background(TopBarGlossBrush)
                .padding(horizontal = 6.dp, vertical = 5.dp),
        ) {
            val target = (if (barFocused) focusedTab else null) ?: selected
            bounds[target]?.let { b ->
                TvTopBarIndicator(b, barFocused)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TvTab.entries.forEach { tab ->
                    val onPill = tab == target
                    val fg by animateColorAsState(
                        when {
                            onPill && barFocused -> TvInverseOnSurface
                            onPill || tab == selected -> Color.White
                            else -> Color(0xFF9A9A9A)
                        },
                        tween(180),
                        label = "tabFg",
                    )
                    Box(
                        Modifier
                            .onGloballyPositioned { c ->
                                val next = with(density) { TabBounds(c.positionInParent().x.toDp(), c.size.width.toDp(), c.size.height.toDp()) }
                                if (bounds[tab] != next) bounds[tab] = next
                            }
                            .onFocusChanged { if (it.isFocused) focusedTab = tab else if (focusedTab == tab) focusedTab = null }
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onSelect(tab) }
                            .padding(horizontal = 18.dp, vertical = 8.dp),
                    ) {
                        Text(
                            labels[tab].orEmpty(),
                            fontSize = 15.sp,
                            color = fg,
                            fontWeight = if (tab == selected || onPill) FontWeight.SemiBold else FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TvTopBarIndicator(bounds: TabBounds, barFocused: Boolean) {
    val leftState = animateDpAsState(bounds.left, label = "tabLeft")
    val width by animateDpAsState(bounds.width, label = "tabWidth")
    val pillState = animateColorAsState(if (barFocused) TvOnSurface else Color(0x40FFFFFF), label = "tabPill")
    Box(
        Modifier
            .offset { IntOffset(leftState.value.roundToPx(), 0) }
            .width(width)
            .height(bounds.height)
            .clip(PillShape)
            .drawBehind { drawRect(pillState.value) },
    )
}

/**
 * A square cover with its title and subtitle under it, for shelves and grids: Jetcaster's
 * PodcastCard in tv-material's StandardCardContainer. The card and its title take the focus as
 * one; the cover scales and gets the border, the title brightens.
 */
@Composable
internal fun TvAlbumCard(title: String, subtitle: String, coverUrl: String, size: Dp, round: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val corner = if (round) size / 2 else 12.dp
    val shape = remember(corner) { RoundedCornerShape(corner) }
    var focused by remember { mutableStateOf(false) }
    Column(
        modifier.width(size).onFocusChanged { focused = it.hasFocus }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        TvCover(coverUrl, Modifier.fillMaxWidth().aspectRatio(1f).tvFocusLook(focused, shape, corner), shape, seed = title)
        Column(Modifier.padding(start = 2.dp, end = 2.dp, top = 12.dp), horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start) {
            Text(
                title,
                style = TvType.titleSmall,
                fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                color = if (focused) Color.White else TvTitle.copy(alpha = 0.82f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(subtitle, style = TvType.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}

/** A big square card whose title sits on a dark scrim over the cover (the lead shelf of Home). */
@Composable
internal fun TvGradientCard(title: String, subtitle: String, coverUrl: String, width: Dp, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.width(width).aspectRatio(1f).tvCard(GradientCardShape, 16.dp, focusedScale = 1.05f, onClick = onClick)) {
        TvCover(coverUrl, Modifier.fillMaxSize(), GradientCardShape, seed = title)
        // A dark scrim, not the cover's own colour: a palette read for every card is too much for a weak TV.
        Box(Modifier.fillMaxSize().background(GradientCardScrim))
        Column(Modifier.align(Alignment.BottomStart).padding(16.dp)) {
            Text(
                title,
                style = TvType.titleLarge.copy(shadow = TvType.overImage),
                color = Color.White,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    style = TvType.bodyMedium,
                    color = Color.White.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

/** A cover; without one, JetStream's radial gradient in colours picked by [seed] (a title). */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun TvCover(url: String, modifier: Modifier, shape: RoundedCornerShape = RoundedCornerShape(8.dp), seed: String = "") {
    val placeholder = url.isBlank() && seed.isNotEmpty()
    Box(modifier.clip(shape).background(if (placeholder) tvSeedBrush(seed) else CoverPlaceholderBrush), contentAlignment = Alignment.Center) {
        if (url.isNotBlank()) GlideImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Icon(Icons.Default.MusicNote, null, tint = Color.White.copy(alpha = if (placeholder) 0.4f else 0.2f), modifier = Modifier.size(40.dp))
    }
}

/**
 * A Material icon in a focusable round button, as JetStream's VideoPlayerControlsIcon on
 * tv-material's ClickableSurface: a faint disc, light with a dark icon when focused.
 */
@Composable
internal fun TvIconButton(
    icon: ImageVector,
    label: String,
    size: Dp = 48.dp,
    tint: Color = Color.White,
    base: Color = Color(0x1FFFFFFF),
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val fState = animateFloatAsState(if (focused) 1f else 0f, TvFocusAnimSpec, label = "iconFocus")
    val focusedFill = if (base == Color.White) Color.White else TvOnSurface
    val iconTint = when {
        !focused -> tint
        tint == TvAccent -> TvAccent
        else -> TvInverseOnSurface
    }
    Box(
        modifier.size(size)
            .graphicsLayer {
                val s = 1f + 0.1f * fState.value
                scaleX = s
                scaleY = s
            }
            .drawBehind {
                val f = fState.value
                if (f > 0f) drawCircle(Color.White.copy(alpha = 0.16f * f), radius = this.size.minDimension / 2 + 6.dp.toPx())
            }
            .clip(CircleShape)
            .drawBehind { drawRect(lerp(base, focusedFill, fState.value)) }
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, tint = iconTint, modifier = Modifier.size(size * 0.55f))
    }
}
