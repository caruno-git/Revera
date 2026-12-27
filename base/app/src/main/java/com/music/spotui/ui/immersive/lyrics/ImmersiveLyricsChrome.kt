/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerLyrics.kt at edc1e6f.
 * Modified for Myspoti / Revera.
 */
package com.music.spotui.ui.immersive.lyrics

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.myspoti.engine.R
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveButton
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.immersive.glass
import com.music.spotui.ui.immersive.player.drawSweepBand
import com.music.spotui.ui.look.rememberReduceMotion

/** A round toggle over the lyrics, lit white while what it shows is on; a spinner while that is fetched. */
@Composable
internal fun LyricsToggle(
    icon: ImageVector,
    description: String,
    on: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(if (on) Color.White else Color.White.copy(alpha = 0.14f))
            .immersiveClickable(onClick = onClick, enabled = !loading, pressedScale = 0.9f),
    ) {
        if (loading) {
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
        } else {
            Icon(
                icon,
                contentDescription = description,
                tint = if (on) Color.Black else Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** Over the foot of the panel while lines are picked: what to do, then Cancel and Share. */
@Composable
internal fun ShareBar(
    canShare: Boolean,
    onCancel: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().glass(RoundedCornerShape(26.dp)).padding(12.dp)) {
        Text(
            text = stringResource(R.string.lyrics_select_hint),
            style = Immersive.Caption,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ImmersiveButton(stringResource(R.string.cancel), onCancel, Modifier.weight(1f))
            ImmersiveButton(
                stringResource(R.string.lyrics_fullscreen_chip_label_share),
                onShare,
                Modifier.weight(1f),
                icon = Icons.Rounded.Share,
                filled = true,
                enabled = canShare,
            )
        }
    }
}

/**
 * The shape of the page the lyrics are going to fill: one entry per line of the song, and one
 * number per row that line wraps to. Text is blocks with ragged bottoms.
 */
private val SKELETON_BLOCKS = listOf(
    floatArrayOf(0.97f, 0.54f),
    floatArrayOf(0.92f, 0.99f, 0.41f),
    floatArrayOf(0.68f),
    floatArrayOf(0.95f, 0.73f),
    floatArrayOf(0.89f, 0.96f, 0.37f),
)
private val SKELETON_BAR = 26.dp
private val SKELETON_LEADING = 15.dp
private val SKELETON_BLOCK_GAP = 35.dp
private const val SKELETON_PERIOD_MS = 1_400
private val SkeletonBarShape = RoundedCornerShape(4.dp)
private val SkeletonBaseColor = Color.White.copy(alpha = 0.10f)
private val SkeletonHighlightColor = Color.White.copy(alpha = 0.26f)

@Composable
internal fun LyricsSkeleton(modifier: Modifier = Modifier) {
    // Under "reduce motion" the band stays off the bars: flat placeholders, nothing endless running.
    val sweep = if (rememberReduceMotion()) null else rememberInfiniteTransition(label = "lyricsSkeleton").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(SKELETON_PERIOD_MS, easing = LinearEasing)),
        label = "sweep",
    )
    BoxWithConstraints(modifier.padding(top = 40.dp)) {
        // Every bar sweeps against the width of the column rather than its own, so one band
        // crosses the whole page.
        val column = maxWidth
        Column(verticalArrangement = Arrangement.spacedBy(SKELETON_BLOCK_GAP)) {
            SKELETON_BLOCKS.forEach { rows ->
                Column(verticalArrangement = Arrangement.spacedBy(SKELETON_LEADING)) {
                    rows.forEach { fraction ->
                        Box(
                            Modifier
                                .fillMaxWidth(fraction)
                                .height(SKELETON_BAR)
                                .clip(SkeletonBarShape)
                                .drawWithCache {
                                    val full = column.toPx()
                                    val band = full * 0.45f
                                    val brush = Brush.horizontalGradient(
                                        colors = listOf(
                                            SkeletonBaseColor,
                                            SkeletonHighlightColor,
                                            SkeletonBaseColor,
                                        ),
                                        startX = 0f,
                                        endX = band,
                                    )
                                    onDrawBehind {
                                        val s = sweep
                                        if (s == null) {
                                            drawRect(SkeletonBaseColor)
                                            return@onDrawBehind
                                        }
                                        drawSweepBand(brush, SkeletonBaseColor, startX = -band + s.value * (full + band * 2f), bandWidth = band)
                                    }
                                },
                        )
                    }
                }
            }
        }
    }
}
