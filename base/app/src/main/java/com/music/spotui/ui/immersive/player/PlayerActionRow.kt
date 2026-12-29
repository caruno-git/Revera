/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later.
 * Modified for Myspoti / Revera.
 */
package com.music.spotui.ui.immersive.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.data.preferences.PlayerCapsulePref
import com.music.spotui.data.preferences.PlayerModesPref
import com.music.spotui.di.Haptics
import com.music.spotui.radio.RadioPlayer
import com.music.spotui.ui.components.RepeatIcons
import kotlin.math.roundToInt

private val BOTTOM_ACTION_SIZE = 44.dp
private val PILL_SEGMENT_WIDTH = 58.dp
private val PILL_ICON_SIZE = 23.dp
private const val PILL_SLIDE_MS = 320

private fun pillWidth(segments: Int): Dp = PILL_SEGMENT_WIDTH * segments + 1.dp * (segments - 1)

@Composable
private fun Pill(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier
            .height(BOTTOM_ACTION_SIZE)
            .clip(CircleShape)
            .background(LocalPlayerTint.current.copy(alpha = 0.12f))
            .animateContentSize(
                animationSpec = spring(
                    dampingRatio = 0.82f,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            ),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun PillDivider() {
    Box(
        Modifier
            .width(1.dp)
            .fillMaxHeight()
            .background(LocalPlayerTint.current.copy(alpha = 0.20f)),
    )
}

@Composable
private fun PillSegment(
    contentDescription: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    label: String? = null,
    highlighted: Boolean = false,
    width: Dp = PILL_SEGMENT_WIDTH,
) {
    Box(
        modifier = Modifier
            .width(width)
            .height(BOTTOM_ACTION_SIZE)
            .background(if (highlighted) LocalPlayerTint.current.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                Haptics.click()
                onClick()
            }
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        val tint = LocalPlayerTint.current.copy(alpha = if (highlighted) 1f else 0.72f)
        if (icon != null) {
            Crossfade(
                targetState = icon,
                animationSpec = tween(durationMillis = 200),
                label = "pillSegmentIcon",
            ) { current ->
                Icon(imageVector = current, contentDescription = null, tint = tint, modifier = Modifier.size(PILL_ICON_SIZE))
            }
        } else if (label != null) {
            Text(
                text = label,
                color = tint,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun BottomGlyph(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    highlighted: Boolean = false,
    /** False: greyed out and not clickable (lyrics and queue while a Live Radio station plays). */
    enabled: Boolean = true,
) {
    Box(
        modifier = Modifier
            .size(BOTTOM_ACTION_SIZE)
            .clip(CircleShape)
            .background(if (highlighted) LocalPlayerTint.current.copy(alpha = 0.20f) else Color.Transparent)
            .then(if (enabled) Modifier else Modifier.alpha(0.3f))
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                Haptics.click()
                onClick()
            }
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = LocalPlayerTint.current.copy(alpha = if (highlighted) 1f else 0.84f),
            modifier = Modifier.size(25.dp),
        )
    }
}

@Composable
internal fun PlayerActionRow(
    lyricsOpen: Boolean,
    queueOpen: Boolean,
    shuffleEnabled: Boolean,
    smartEnabled: Boolean,
    repeatMode: Int,
    deviceActive: Boolean,
    onToggleLyrics: () -> Unit,
    onToggleQueue: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onOpenDevices: () -> Unit,
) {
    // A Live Radio station has no lyrics and no queue: both are greyed out (one that is open can still be closed).
    val radio = RadioPlayer.isActive()
    val alwaysModes = PlayerModesPref.on
    val capsule = PlayerCapsulePref.shown
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val widestRow = BOTTOM_ACTION_SIZE * 2 + pillWidth(3)
        val edgeInset = ((maxWidth - widestRow) / 4).coerceAtLeast(0.dp)
        val toStart = animateFloatAsState(
            targetValue = if (queueOpen) 1f else 0f,
            animationSpec = tween(PILL_SLIDE_MS, easing = FastOutSlowInEasing),
            label = "playerBottomPillSlide",
        )
        Box(
            modifier = Modifier.fillMaxWidth().padding(horizontal = edgeInset),
            contentAlignment = Alignment.CenterStart,
        ) {
            AnimatedVisibility(
                visible = !queueOpen,
                enter = fadeIn(tween(180, delayMillis = 120)),
                exit = fadeOut(tween(120)),
                modifier = Modifier.align(Alignment.CenterStart),
            ) {
                BottomGlyph(
                    icon = BitChordPlayerIcons.LyricsQuote,
                    contentDescription = stringResource(if (lyricsOpen) R.string.immersive_player_lyrics_close else R.string.immersive_player_lyrics),
                    onClick = onToggleLyrics,
                    highlighted = lyricsOpen,
                    enabled = !radio || lyricsOpen,
                )
            }
            if (capsule) {
                val showPill = queueOpen || alwaysModes
                AnimatedContent(
                    modifier = Modifier.layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints.copy(minWidth = 0))
                        layout(constraints.maxWidth, placeable.height) {
                            val centred = (constraints.maxWidth - placeable.width) / 2f
                            placeable.place((centred * (1f - toStart.value)).roundToInt(), 0)
                        }
                    },
                    targetState = showPill,
                    transitionSpec = {
                        (fadeIn(tween(180, delayMillis = 80)) togetherWith fadeOut(tween(120)))
                            .using(SizeTransform(clip = false) { _, _ -> tween(220) })
                    },
                    label = "playerBottomCenter",
                ) { pillMode ->
                    if (pillMode) {
                        Pill {
                            PillSegment(
                                icon = if (smartEnabled) Icons.Rounded.AutoAwesome else BitChordPlayerIcons.Shuffle,
                                contentDescription = stringResource(
                                    when {
                                        smartEnabled -> R.string.smart_shuffle_title
                                        shuffleEnabled -> R.string.immersive_player_shuffle_on
                                        else -> R.string.immersive_player_shuffle_off
                                    },
                                ),
                                onClick = onToggleShuffle,
                                highlighted = shuffleEnabled,
                            )
                            PillDivider()
                            PillSegment(
                                icon = when (repeatMode) {
                                    ImmersiveRepeat.ONE -> null
                                    ImmersiveRepeat.ONCE -> RepeatIcons.once
                                    else -> BitChordPlayerIcons.Repeat
                                },
                                label = if (repeatMode == ImmersiveRepeat.ONE) "1" else null,
                                contentDescription = when (repeatMode) {
                                    ImmersiveRepeat.ONE -> stringResource(R.string.immersive_player_repeat_one)
                                    ImmersiveRepeat.ONCE -> stringResource(R.string.immersive_player_repeat_once)
                                    ImmersiveRepeat.ALL -> stringResource(R.string.immersive_player_repeat_all)
                                    else -> stringResource(R.string.immersive_player_repeat_off)
                                },
                                onClick = onCycleRepeat,
                                highlighted = repeatMode != ImmersiveRepeat.OFF,
                            )
                            PillDivider()
                            PillSegment(
                                icon = if (deviceActive) Icons.Rounded.CastConnected else Icons.Rounded.Cast,
                                contentDescription = stringResource(R.string.immersive_player_devices),
                                onClick = onOpenDevices,
                                highlighted = deviceActive,
                            )
                        }
                    } else {
                        BottomGlyph(
                            icon = if (deviceActive) Icons.Rounded.CastConnected else Icons.Rounded.Cast,
                            contentDescription = stringResource(R.string.immersive_player_devices),
                            onClick = onOpenDevices,
                            highlighted = deviceActive,
                        )
                    }
                }
            }
            Box(Modifier.align(Alignment.CenterEnd)) {
                BottomGlyph(
                    icon = BitChordPlayerIcons.Queue,
                    contentDescription = stringResource(if (queueOpen) R.string.immersive_player_queue_close else R.string.immersive_player_queue),
                    onClick = onToggleQueue,
                    highlighted = queueOpen,
                    enabled = !radio || queueOpen,
                )
            }
        }
    }
}
