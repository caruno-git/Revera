/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/NowPlayingScreen.kt at edc1e6f.
 * Modified for Myspoti / Revera.
 */
package com.music.spotui.ui.immersive.player

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.extensions.ExtensionPlayerButtons
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.MirrorIndicator
import com.music.spotui.ui.components.rememberArtistCredit
import com.music.spotui.ui.components.rememberArtistLineScrolls
import com.music.spotui.ui.components.titleMarquee
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.motion.ImmersiveMotion
import com.music.spotui.ui.look.rememberReduceMotion

// Sizes and gaps of the portrait layout, as the player this follows has them.
internal val THUMB_SIZE = 54.dp
internal val HEADER_HEIGHT = 60.dp

// Covers.large is 640px: the cover is always decoded at that, whatever size the box has right now.
internal const val COVER_DECODE_PX = 640
internal val ART_TITLE_GAP = 20.dp
internal val ART_BOX_TOP_PAD = 8.dp
internal val DISMISS_STRIP_HEIGHT = 32.dp

/** How long the sleeve takes to travel between the full player and the header. */
internal const val PANEL_TRAVEL_MS = ImmersiveMotion.LONG_MS

internal val ArtCorner = RoundedCornerShape(8.dp)
internal const val HERO_FADE_FRACTION = 0.42f
internal const val MIX_BEAT_GROW = 0.025f

/** What the middle of the player shows. */
internal object PlayerPanel {
    const val NONE = 0
    const val LYRICS = 1
    const val QUEUE = 2
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RowScope.PlayerCredits(
    state: ImmersivePlayerState,
    actions: ImmersivePlayerActions,
    tint: Color,
    scrolls: Boolean,
    collapse: () -> Float,
    coverSwipe: CoverSwipeController,
    onMore: (() -> Unit)?,
    onCollapseLyrics: (() -> Unit)? = null,
) {
    val lineH = if (state.adPlaying) 24.sp else 23.sp
    Column(
        Modifier
            .weight(1f)
            .wrapContentHeight(unbounded = true)
            .graphicsLayer {
                val scale = 1f - 0.2f * collapse()
                translationX = coverSwipe.creditsOffsetX.value
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(0f, 0.5f)
                alpha = (state.blend?.wordsAlpha() ?: 1f) * coverSwipe.creditsAlpha.value
            },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (state.explicit && !state.adPlaying) {
                Box(
                    Modifier
                        .size(16.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(tint.copy(alpha = 0.52f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.explicit_badge),
                        style = Immersive.Caption.copy(fontSize = 10.sp, lineHeight = 10.sp, fontWeight = FontWeight.Bold),
                        color = Color.Black,
                    )
                }
                Spacer(Modifier.width(7.dp))
            }
            Text(
                text = if (state.adPlaying) stringResource(R.string.immersive_player_ad) else state.title,
                style = Immersive.Title.copy(fontSize = 20.sp, lineHeight = lineH, fontWeight = FontWeight.Bold),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { actions.openAlbum() }
                    .titleMarquee(enabled = scrolls, iterations = Int.MAX_VALUE),
            )
        }
        if (!state.adPlaying) {
            val credit = rememberArtistCredit(state.trackId, state.artist, tint.copy(alpha = 0.78f)) { a -> actions.openArtistRef(a) }
            val lineScrolls = rememberArtistLineScrolls(state.artist)
            Text(
                text = credit?.takeIf { !lineScrolls.value } ?: AnnotatedString(state.artist),
                style = Immersive.Title.copy(fontSize = 20.sp, lineHeight = lineH, fontWeight = FontWeight.W500),
                color = tint.copy(alpha = 0.78f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (it.hasVisualOverflow) lineScrolls.value = true },
                modifier = Modifier
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { actions.openArtist() }
                    .titleMarquee(enabled = scrolls && lineScrolls.value, iterations = Int.MAX_VALUE),
            )
        }
    }
    Spacer(Modifier.width(10.dp))
    val actionsWidth by animateDpAsState(
        if (onMore != null || onCollapseLyrics != null) 76.dp else 34.dp,
        tween(if (rememberReduceMotion()) 0 else PANEL_TRAVEL_MS),
        label = "lyricsHeaderActionsWidth",
    )
    // Keep the cover and credits in the same layout while the actions dissolve in place.
    Crossfade(targetState = onCollapseLyrics != null, modifier = Modifier.width(actionsWidth), label = "lyricsHeaderActions") { expanded ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (expanded) {
                LyricsFullscreenActions(onCollapse = { onCollapseLyrics?.invoke() })
            } else {
                CircleGlyph(
                    icon = if (state.liked) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    contentDescription = stringResource(if (state.liked) R.string.immersive_player_unlike else R.string.immersive_player_like),
                    onClick = actions.toggleLike,
                    active = state.liked,
                )
                if (onMore != null) {
                    Spacer(Modifier.width(8.dp))
                    CircleGlyph(
                        icon = Icons.Rounded.MoreHoriz,
                        contentDescription = stringResource(R.string.immersive_player_more),
                        onClick = onMore,
                    )
                }
            }
        }
    }
}

@Composable
internal fun PlayerControlsBlock(
    state: ImmersivePlayerState,
    actions: ImmersivePlayerActions,
    volume: PlayerVolume,
    lyricsOpen: Boolean,
    queueOpen: Boolean,
    showVolume: Boolean,
    onPreviousStep: () -> Unit,
    onNextStep: () -> Unit,
    onToggleLyrics: () -> Unit,
    onToggleQueue: () -> Unit,
    onOpenDevices: () -> Unit,
    onSource: (() -> Unit)? = null,
    onSourceLong: (() -> Unit)? = null,
    compact: Boolean = false,
) {
    PlayerScrubber(
        state = state,
        onSeek = actions.seekTo,
        onSource = onSource,
        onSourceLong = onSourceLong,
    )
    Spacer(Modifier.height(8.dp))
    TransportRow(
        isPlaying = state.playing,
        isLoading = state.buffering,
        onPrevious = onPreviousStep,
        onPlayPause = actions.playPause,
        onNext = onNextStep,
        compact = compact,
    )
    Spacer(Modifier.height(if (showVolume) 12.dp else 6.dp))
    if (showVolume) {
        VolumeRow(volume)
        Spacer(Modifier.height(6.dp))
    }
    PlayerActionRow(
        lyricsOpen = lyricsOpen,
        queueOpen = queueOpen,
        shuffleEnabled = state.shuffle || state.smart,
        smartEnabled = state.smart,
        repeatMode = state.repeatMode,
        deviceActive = state.deviceName != null,
        onToggleLyrics = onToggleLyrics,
        onToggleQueue = onToggleQueue,
        onToggleShuffle = actions.toggleShuffle,
        onCycleRepeat = actions.cycleRepeat,
        onOpenDevices = onOpenDevices,
    )
    // Buttons from extensions (player.buttons), under the player's own controls.
    val extTrack = remember(state.title, state.artist) { Extensions.currentTrack() }
    MirrorIndicator()
    ExtensionPlayerButtons(extTrack)
    Spacer(Modifier.height(18.dp))
}
