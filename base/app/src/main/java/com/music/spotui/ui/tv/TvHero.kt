/*
 * Adapted from Apple Music TV (https://github.com/JObersi10/apple-music-tv), GPL-3.0,
 * android/app/src/main/java/com/applemusicktv/ui/components/Skeleton.kt at 7e5c594.
 * Modified for Myspoti, 2026-11.
 */
// Parts adapted from Android's Jetcaster sample (https://github.com/android/compose-samples), Copyright 2024 The Android Open Source Project, Apache License 2.0.
// Parts adapted from Android's JetStream sample (https://github.com/android/tv-samples), Copyright 2023 Google LLC, Apache License 2.0.
package com.music.spotui.ui.tv

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import kotlinx.coroutines.delay

private val HeroShape = RoundedCornerShape(14.dp)
private val HeroCoverShape = RoundedCornerShape(10.dp)
private val HeroHorizontalVeil = Brush.horizontalGradient(0f to Color.Black.copy(alpha = 0.85f), 0.55f to Color.Black.copy(alpha = 0.3f), 1f to Color.Transparent)
private val HeroVerticalVeil = Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.5f)))

/** A card of Home's featured carousel. */
internal data class TvHeroItem(val title: String, val subtitle: String, val kind: String, val imageUrl: String)

/**
 * Home's featured banner, after JetStream's FeaturedMoviesCarousel: a wide card over a blurred,
 * veiled copy of the cover, the title large on the left, the cover sharp on the right and the
 * position dots at the bottom (CarouselIndicator). Focused it gets the light border; left and right move
 * through the items, OK opens the one shown. Unfocused it moves on by itself.
 */
@Composable
internal fun TvHero(items: List<TvHeroItem>, modifier: Modifier = Modifier, onOpen: (Int) -> Unit) {
    if (items.isEmpty()) return
    var index by remember(items) { mutableIntStateOf(0) }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused, index, items.size) {
        if (!focused && items.size > 1) { delay(8_000); index = (index + 1) % items.size }
    }
    val borderState = animateFloatAsState(if (focused) 1f else 0f, TvFocusAnimSpec, label = "heroBorder")
    Box(
        modifier.fillMaxWidth().height(300.dp)
            .drawWithContent {
                drawContent()
                val a = borderState.value
                if (a > 0f) {
                    val stroke = TvFocusBorder.toPx()
                    val half = stroke / 2f
                    val r = (14.dp.toPx() - half).coerceAtLeast(0f)
                    drawRoundRect(
                        color = TvOnSurface.copy(alpha = a),
                        topLeft = Offset(half, half),
                        size = Size(size.width - stroke, size.height - stroke),
                        cornerRadius = CornerRadius(r),
                        style = Stroke(width = stroke),
                    )
                }
            }
            .clip(HeroShape)
            .onFocusChanged { focused = it.isFocused }
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                when {
                    e.key == Key.DirectionLeft && index > 0 -> { index--; true }
                    e.key == Key.DirectionRight && index < items.lastIndex -> { index++; true }
                    else -> false
                }
            }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onOpen(index) },
    ) {
        // Keep the outgoing slide's item even if a refresh shortens the list.
        Crossfade(items[index.coerceIn(0, items.lastIndex)], animationSpec = tween(1000), label = "hero") { item ->
            TvHeroSlide(item)
        }
        if (items.size > 1) {
            Row(
                Modifier.align(Alignment.BottomEnd).padding(24.dp).clip(RoundedCornerShape(4.dp)).background(Color.White.copy(alpha = 0.1f)).padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items.indices.forEach { i ->
                    Box(Modifier.size(8.dp).clip(CircleShape).background(if (i == index) TvOnSurface else TvOnSurface.copy(alpha = 0.3f)))
                }
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun TvHeroSlide(item: TvHeroItem) {
    val tint = rememberTvTint(item.imageUrl, item.title)
    Box(Modifier.fillMaxSize().background(lerp(tint, Color.Black, 0.45f))) {
        if (item.imageUrl.isNotBlank()) {
            GlideImage(
                model = item.imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().alpha(0.6f),
                requestBuilderTransform = { it.override(128, 128) },
            )
        } else {
            val (a, b) = tvSeedColors(item.title)
            Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(b, a))))
        }
        // JetStream's veils: dark from the left where the words are, and towards the bottom.
        Box(Modifier.fillMaxSize().background(HeroHorizontalVeil))
        Box(Modifier.fillMaxSize().background(HeroVerticalVeil))
        TvCover(item.imageUrl, Modifier.align(Alignment.CenterEnd).padding(end = 56.dp).size(212.dp).shadow(24.dp, HeroCoverShape), HeroCoverShape, seed = item.title)
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth(0.58f).padding(start = 36.dp, bottom = 32.dp, end = 16.dp)) {
            if (item.kind.isNotBlank()) {
                Text(item.kind.uppercase(), color = TvAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.6.sp)
            }
            Text(
                item.title,
                style = TvType.displayMedium.copy(shadow = TvType.overImage),
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp),
            )
            if (item.subtitle.isNotBlank()) {
                Text(
                    item.subtitle,
                    style = TvType.titleMedium.copy(shadow = TvType.overImage),
                    color = Color.White.copy(alpha = 0.65f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

/** A shimmering placeholder while a page loads: Home's banner or a big shelf first, then the standard ones. */
@Composable
internal fun TvShelfSkeleton(rows: Int = 3, hero: Boolean = false) {
    val t = rememberInfiniteTransition(label = "sk")
    val alphaState = t.animateFloat(0.05f, 0.16f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "a")
    val alphaProvider = remember(alphaState) { { alphaState.value } }
    Column(Modifier.fillMaxSize().padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(TvSpace.section)) {
        if (hero) {
            Box(
                Modifier.padding(horizontal = TvSpace.start).fillMaxWidth().height(300.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .drawBehind { drawRect(Color.White.copy(alpha = alphaProvider())) },
            )
        } else {
            SkeletonRow(alphaProvider, 196.dp, 5)
        }
        repeat(rows) { SkeletonRow(alphaProvider, 156.dp, 7) }
    }
}

@Composable
private fun SkeletonRow(alphaProvider: () -> Float, cardSize: Dp, cards: Int) {
    Column {
        Box(
            Modifier.padding(start = TvSpace.start, bottom = 16.dp).width(200.dp).height(22.dp)
                .clip(RoundedCornerShape(5.dp))
                .drawBehind { drawRect(Color.White.copy(alpha = alphaProvider())) },
        )
        Row(Modifier.padding(start = TvSpace.start), horizontalArrangement = Arrangement.spacedBy(TvSpace.item)) {
            repeat(cards) {
                Column {
                    Box(
                        Modifier.size(cardSize).clip(RoundedCornerShape(12.dp))
                            .drawBehind { drawRect(Color.White.copy(alpha = alphaProvider())) },
                    )
                    Box(
                        Modifier.padding(top = 12.dp).width(cardSize * 0.7f).height(12.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .drawBehind { drawRect(Color.White.copy(alpha = alphaProvider())) },
                    )
                }
            }
        }
    }
}
