package com.music.spotui.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.PageFill
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.delay

private val Shape6 = RoundedCornerShape(6.dp)
private val LyricsSkeletonWidths = floatArrayOf(0.85f, 0.6f, 0.75f, 0.5f, 0.9f, 0.65f, 0.7f, 0.45f)
private val PlaceholderFadeSpec = tween<Float>(Motion.FADE_MS)
private val PlaceholderSnapSpec = snap<Float>()

/**
 * Loading placeholder, as in the official app: static grey shapes of the page to
 * come, no spinner. Shown only if loading lasts (cached pages appear without it),
 * with a short fade in, then still (no frames spent while waiting).
 */
@Composable
fun Loader(kind: SkeletonKind = SkeletonKind.List) {
    val shown = placeholderAlpha()
    val visible by remember(shown) { derivedStateOf { shown.value > 0f } }
    Column(
        Modifier
            .fillMaxSize()
            .background(PageFill)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        if (!visible) return@Column
        val tile = tone(0xFF242424)
        val line = tone(0xFF2A2A2A)
        // The shapes fade in, the page's background stays opaque under them.
        Column(Modifier.fillMaxWidth().graphicsLayer { alpha = shown.value }) {
            when (kind) {
                SkeletonKind.Home -> {
                    repeat(4) {
                        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            repeat(2) { Box(Modifier.weight(1f).height(56.dp).clip(ClassicCoverShape4).background(tile)) }
                        }
                    }
                    repeat(2) {
                        Box(Modifier.padding(top = 24.dp, bottom = 12.dp).width(180.dp).height(18.dp).clip(ClassicCoverShape4).background(line))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            repeat(3) { Box(Modifier.size(140.dp).clip(ClassicCoverShape4).background(tile)) }
                        }
                    }
                }
                SkeletonKind.Header -> {
                    Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 24.dp, bottom = 20.dp).size(220.dp).clip(ClassicCoverShape4).background(tile))
                    Box(Modifier.width(200.dp).height(22.dp).clip(ClassicCoverShape4).background(line))
                    Box(Modifier.padding(top = 10.dp, bottom = 20.dp).width(120.dp).height(14.dp).clip(ClassicCoverShape4).background(line))
                    SkeletonRows(tile, line, 6)
                }
                SkeletonKind.List -> SkeletonRows(tile, line, 9)
            }
        }
    }
}

/**
 * The opacity of a loading placeholder: 0 for its first 200 ms (a quick load shows nothing),
 * then a short fade in instead of a pop. At once under "Remove animations".
 */
@Composable
private fun placeholderAlpha(): State<Float> {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(200L)
        visible = true
    }
    val reduce = rememberReduceMotion()
    return animateFloatAsState(
        if (visible) 1f else 0f,
        if (reduce) PlaceholderSnapSpec else PlaceholderFadeSpec,
        label = "placeholder",
    )
}

enum class SkeletonKind { List, Home, Header }

/**
 * Rows of grey shapes for a list that is loading, inside a page already drawn (a search, a
 * profile's lists): the same static placeholder as [Loader], without taking the whole screen.
 * [round] draws circles (people) instead of covers.
 */
@Composable
fun SkeletonList(count: Int = 6, round: Boolean = false, modifier: Modifier = Modifier) {
    val shown = placeholderAlpha()
    val visible by remember(shown) { derivedStateOf { shown.value > 0f } }
    Column(modifier.fillMaxWidth().graphicsLayer { alpha = shown.value }.padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (!visible) return@Column
        if (round) {
            repeat(count) {
                Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(48.dp).clip(CircleShape).background(tone(0xFF242424)))
                    Box(Modifier.padding(start = 12.dp).width(150.dp).height(14.dp).clip(ClassicCoverShape4).background(tone(0xFF2A2A2A)))
                }
            }
        } else {
            SkeletonRows(tone(0xFF242424), tone(0xFF2A2A2A), count)
        }
    }
}

/** Lyrics loading: lines of grey bars of varied widths, in the lyrics' own colour. */
@Composable
fun SkeletonLyrics(color: Color, modifier: Modifier = Modifier) {
    val shown = placeholderAlpha()
    val visible by remember(shown) { derivedStateOf { shown.value > 0f } }
    Column(modifier.fillMaxWidth().graphicsLayer { alpha = shown.value }.padding(horizontal = 24.dp, vertical = 16.dp)) {
        if (!visible) return@Column
        val barColor = color.copy(alpha = 0.18f)
        for (w in LyricsSkeletonWidths) {
            Box(Modifier.padding(vertical = 9.dp).fillMaxWidth(w).height(22.dp).clip(Shape6).background(barColor))
        }
    }
}

@Composable
private fun SkeletonRows(tile: Color, line: Color, count: Int) {
    repeat(count) {
        Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(ClassicCoverShape4).background(tile))
            Column(Modifier.padding(start = 12.dp)) {
                Box(Modifier.width(170.dp).height(14.dp).clip(ClassicCoverShape4).background(line))
                Box(Modifier.padding(top = 8.dp).width(110.dp).height(12.dp).clip(ClassicCoverShape4).background(line))
            }
        }
    }
}

@Composable
fun MiniPlayer() = MiniPlayerContent()

@Composable
fun Snackbar(showMessage: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(ClassicCoverShape4)
            .background(AppText),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            fontWeight = FontWeight.W500,
            fontSize = 14.sp,
            color = AppBackground,
            text = showMessage,
        )
    }
}
