/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later.
 * Modified for Myspoti / Revera.
 */
package com.music.spotui.ui.immersive.player

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.data.preferences.PlayerSourceLinePref
import com.music.spotui.di.Haptics
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.extensions.LocalAudioQuality
import com.music.spotui.ui.components.playingSourceLabel
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.look.rememberReduceMotion

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PlaybackQualityBadge(
    state: ImmersivePlayerState,
    onSource: () -> Unit,
    onSourceLong: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!PlayerSourceLinePref.shown || state.adPlaying) return
    val mixing = state.blend != null
    if (mixing) {
        QualityBadgeRow(
            text = stringResource(R.string.player_badge_mixing),
            iconPainter = null,
            animated = false,
            pulsing = true,
            modifier = modifier,
        )
        return
    }
    val routing = SongPlayer.routing
    val sourceLabel = playingSourceLabel()
    val answers = ExtensionAudio.answers.intValue
    val localTrack = if (LocalPlayer.active.value) LocalPlayer.current() else null
    val stream = remember(localTrack, answers) {
        localTrack?.uri?.takeIf { it.scheme == ExtensionAudio.SCHEME }?.lastPathSegment?.let(ExtensionAudio::streamOf)
    }
    val clickableModifier = modifier.combinedClickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        onClick = { Haptics.click(); onSource() },
        onLongClick = { Haptics.click(); onSourceLong() },
    )
    if (routing) {
        QualityBadgeRow(
            text = stringResource(R.string.player_badge_upgrading),
            iconPainter = painterResource(R.drawable.ic_bc_lossless),
            animated = false,
            pulsing = true,
            modifier = clickableModifier,
        )
        return
    }
    val localQuality = remember(localTrack, answers, sourceLabel) {
        localTrack?.let { LocalAudioQuality.of(it) }
    }
    val codec = stream?.codec.orEmpty().ifBlank { localQuality?.codec.orEmpty() }
    val mime = stream?.mimeType.orEmpty()
    val isLossless = localQuality?.isLossless == true ||
        stream?.manifest != null ||
        codec.contains("flac", true) ||
        codec.contains("alac", true) ||
        codec.contains("wav", true) ||
        mime.contains("flac", true) ||
        mime.contains("alac", true) ||
        sourceLabel.contains("flac", true) ||
        sourceLabel.contains("alac", true) ||
        sourceLabel.contains("lossless", true)
    if (isLossless) {
        val isHiRes = localQuality?.isHiRes == true ||
            (stream?.bitDepth ?: 0) > 16 ||
            (stream?.sampleRate ?: 0) > 48_000 ||
            sourceLabel.contains("24-bit", true) ||
            sourceLabel.contains("96 kHz", true) ||
            sourceLabel.contains("192 kHz", true) ||
            sourceLabel.contains("88.2 kHz", true)
        QualityBadgeRow(
            text = stringResource(if (isHiRes) R.string.player_badge_hi_res_lossless else R.string.player_badge_lossless),
            iconPainter = painterResource(R.drawable.ic_bc_lossless),
            animated = true,
            modifier = clickableModifier,
        )
        return
    }
    if (sourceLabel.isBlank()) return
    val isHighQuality = (localQuality?.bitrate ?: 0) >= 250_000 ||
        sourceLabel.contains("320", true) ||
        sourceLabel.contains("256", true)
    if (isHighQuality) {
        QualityBadgeRow(
            text = stringResource(R.string.player_badge_high_quality),
            iconPainter = rememberVectorPainter(Icons.Rounded.Headphones),
            iconSize = 13.dp,
            animated = false,
            modifier = clickableModifier,
        )
    } else {
        QualityBadgeRow(
            text = sourceLabel,
            iconPainter = null,
            animated = false,
            modifier = clickableModifier,
        )
    }
}

@Composable
internal fun QualityBadgeRow(
    text: String,
    iconPainter: Painter?,
    animated: Boolean,
    modifier: Modifier = Modifier,
    pulsing: Boolean = false,
    iconSize: Dp = Dp.Unspecified,
) {
    val reduceMotion = rememberReduceMotion()
    val pulse = if (pulsing && !reduceMotion) {
        rememberInfiniteTransition(label = "badgePulse").animateFloat(
            initialValue = 1f,
            targetValue = 0.42f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "badgePulseAlpha",
        )
    } else {
        null
    }
    val badgeStyle = Immersive.Caption.copy(
        fontWeight = FontWeight.Medium,
        fontSize = 12.5.sp,
    )
    Row(
        modifier = modifier.graphicsLayer {
            alpha = pulse?.value ?: 1f
            compositingStrategy = CompositingStrategy.ModulateAlpha
        },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (iconPainter != null) {
            Icon(
                painter = iconPainter,
                contentDescription = null,
                tint = LocalPlayerTint.current.copy(alpha = if (animated) 0.88f else 0.68f),
                modifier = if (iconSize.isSpecified) Modifier.size(iconSize) else Modifier,
            )
            Spacer(Modifier.width(5.dp))
        }
        if (animated && !reduceMotion) {
            ShimmerText(text = text, style = badgeStyle, baseAlpha = 0.72f)
        } else {
            Text(
                text = text,
                style = badgeStyle,
                color = LocalPlayerTint.current.copy(alpha = if (animated) 0.88f else 0.68f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ShimmerText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    baseAlpha: Float = 0.55f,
) {
    val tint = LocalPlayerTint.current
    val baseColor = tint.copy(alpha = baseAlpha)
    val reduceMotion = rememberReduceMotion()
    if (reduceMotion) {
        Text(text, style = style, color = baseColor, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier)
        return
    }
    val transition = rememberInfiniteTransition(label = "losslessShimmer")
    val progress = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "losslessShimmerProgress",
    )
    Text(
        text = text,
        style = style,
        color = tint,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithCache {
                val width = size.width
                val band = width * 0.6f
                val bandWidth = band * 2f
                val sheenBrush = Brush.linearGradient(
                    colorStops = arrayOf(0f to baseColor, 0.5f to tint, 1f to baseColor),
                    start = Offset.Zero,
                    end = Offset(bandWidth, 0f),
                )
                onDrawWithContent {
                    drawContent()
                    val center = -band + progress.value * (width + bandWidth)
                    drawSweepBand(sheenBrush, baseColor, startX = center - band, bandWidth = bandWidth, blendMode = BlendMode.SrcIn)
                }
            },
    )
}
