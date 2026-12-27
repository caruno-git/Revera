/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/NowPlayingScreen.kt at edc1e6f.
 * Modified for Myspoti / Revera.
 */
package com.music.spotui.ui.immersive.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.preferences.PlayerLyricsCardPref
import com.music.spotui.data.preferences.PlayerVolumePref
import com.music.spotui.ui.components.SongBlendCover
import com.music.spotui.ui.immersive.lyrics.ImmersiveQueuePanel
import kotlin.math.abs

/** A window at least this wide shows the lyrics and the queue beside the cover and the controls. */
internal val SIDE_PANE_MIN_WIDTH = 1100.dp

/** The right-hand column needs about this much height to show the volume bar as well. */
private val LANDSCAPE_VOLUME_MIN_HEIGHT = 400.dp

/**
 * The landscape layout: the cover on the left (the lyrics or the queue take its place when they
 * are up), on the right the credits, the scrubber, every transport control and the bottom row.
 * The right side scrolls if a small window cannot hold it, so no control is out of reach.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun LandscapePlayer(
    state: ImmersivePlayerState,
    actions: ImmersivePlayerActions,
    tint: Color,
    panel: Int,
    lyricsContent: @Composable (PaddingValues) -> Unit,
    lyricsFullscreen: Boolean,
    onCollapseLyrics: () -> Unit,
    lyricsMotionMs: Int,
    pauseScale: State<Float>,
    volume: PlayerVolume,
    coverSwipe: CoverSwipeController,
    swipeSign: Int,
    shownCoverUrl: String,
    prevCoverUrl: String?,
    nextCoverUrl: String?,
    gapPx: Float,
    onPreviousStep: () -> Unit,
    onNextStep: () -> Unit,
    onToggleLyrics: () -> Unit,
    onToggleQueue: () -> Unit,
    onOpenDevices: () -> Unit,
    onMore: (() -> Unit)?,
    onSource: () -> Unit,
    onSourceLong: () -> Unit = {},
    sidePane: Boolean = false,
) {
    val expansion = animateFloatAsState(
        if (lyricsFullscreen) 1f else 0f,
        tween(lyricsMotionMs, easing = FastOutSlowInEasing),
        label = "landscapeLyricsExpansion",
    )
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        PlayerDismissStrip(tint) { actions.close() }
        AnimatedVisibility(
            visible = lyricsFullscreen,
            enter = fadeIn(tween(lyricsMotionMs)) + expandVertically(tween(lyricsMotionMs, easing = FastOutSlowInEasing)),
            exit = fadeOut(tween(lyricsMotionMs / 2)) + shrinkVertically(tween(lyricsMotionMs, easing = FastOutSlowInEasing)),
        ) {
            FullscreenLyricsHeader(state, onCollapseLyrics)
        }
        BoxWithConstraints(
            Modifier.weight(1f).fillMaxWidth().padding(start = PLAYER_GUTTER, end = PLAYER_GUTTER, bottom = 8.dp),
        ) {
            val progress = expansion.value
            val panes = if (sidePane && panel != PlayerPanel.NONE) 3.1f else 2f
            val normalPane = (maxWidth - PLAYER_GUTTER * if (panes > 2f) 2 else 1) / panes
            val fullWidth = maxWidth
            Row(
                Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(PLAYER_GUTTER * (1f - progress)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!sidePane || progress < 1f) BoxWithConstraints(
                    Modifier.width(lerp(normalPane, if (sidePane) 0.dp else fullWidth, progress))
                        .fillMaxHeight()
                        .clipToBounds()
                        .graphicsLayer { if (sidePane) alpha = (1f - progress * 2f).coerceAtLeast(0f) },
                    contentAlignment = Alignment.Center,
                ) {
                    val side = minOf(maxWidth, maxHeight)
                    Crossfade(
                        targetState = if (sidePane) PlayerPanel.NONE else panel,
                        animationSpec = tween(250),
                        modifier = Modifier.fillMaxSize(),
                        label = "playerLandscapePanel",
                    ) { shown ->
                        when (shown) {
                            PlayerPanel.LYRICS -> lyricsContent(PaddingValues(vertical = 4.dp))
                            PlayerPanel.QUEUE -> ImmersiveQueuePanel(Modifier.fillMaxSize(), PaddingValues(vertical = 4.dp))
                            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Box(
                                    Modifier
                                        .size(side)
                                        .onSizeChanged { if (it.width > 0) coverSwipe.spanPx = it.width + gapPx }
                                        .dragToClose()
                                        .swipeToChangeTrack(
                                            enabled = true,
                                            actions = actions,
                                            swipe = coverSwipe,
                                            currentCoverUrl = shownCoverUrl,
                                            prevCoverUrl = prevCoverUrl,
                                            nextCoverUrl = nextCoverUrl,
                                        ),
                                ) {
                                    val peekUrl = coverSwipe.incomingCoverUrl
                                        ?: (if (swipeSign < 0) nextCoverUrl else if (swipeSign > 0) prevCoverUrl else null)?.takeIf { it != shownCoverUrl }
                                    if (!peekUrl.isNullOrBlank()) {
                                        Box(
                                            Modifier
                                                .fillMaxSize()
                                                .graphicsLayer {
                                                    val dx = coverSwipe.offsetX.value
                                                    val span = size.width + TRACK_SWIPE_CARD_GAP.toPx()
                                                    val dragProgress = (abs(dx) / span.coerceAtLeast(1f)).coerceIn(0f, 1f)
                                                    val s = pauseScale.value * (0.90f + 0.10f * dragProgress)
                                                    translationX = if (dx < 0f) span + dx else -span + dx
                                                    scaleX = s
                                                    scaleY = s
                                                    alpha = 0.35f + 0.65f * dragProgress
                                                    shadowElevation = 8.dp.toPx() * dragProgress
                                                    shape = ArtCorner
                                                    clip = true
                                                }
                                                .background(Color.Black.copy(alpha = 0.18f)),
                                        ) {
                                            GlideImage(
                                                model = peekUrl,
                                                contentDescription = null,
                                                contentScale = ContentScale.Crop,
                                                loading = placeholder(R.drawable.placeholder),
                                                failure = placeholder(R.drawable.placeholder),
                                                modifier = Modifier.fillMaxSize(),
                                                requestBuilderTransform = { it.override(COVER_DECODE_PX) },
                                            )
                                        }
                                    }
                                    Box(
                                        Modifier
                                            .fillMaxSize()
                                            .graphicsLayer {
                                                val beat = 1f + MIX_BEAT_GROW * (state.mixPulse?.level() ?: 0f)
                                                val dx = coverSwipe.offsetX.value
                                                val span = (size.width + TRACK_SWIPE_CARD_GAP.toPx()).coerceAtLeast(1f)
                                                val dragFrac = (abs(dx) / span).coerceIn(0f, 1f)
                                                val s = pauseScale.value * beat * (1f - 0.06f * dragFrac)
                                                translationX = dx
                                                rotationZ = (dx / span) * 4.5f
                                                scaleX = s
                                                scaleY = s
                                                alpha = (1f - 0.20f * dragFrac) * coverSwipe.enterAlpha.value
                                                shadowElevation = 10.dp.toPx()
                                                shape = ArtCorner
                                                clip = true
                                            }
                                            .background(Color.Black.copy(alpha = 0.18f)),
                                    ) {
                                        GlideImage(
                                            model = shownCoverUrl.takeIf { it.isNotBlank() },
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            loading = placeholder(R.drawable.placeholder),
                                            failure = placeholder(R.drawable.placeholder),
                                            modifier = Modifier.fillMaxSize(),
                                            requestBuilderTransform = { it.override(COVER_DECODE_PX) },
                                        )
                                        if (coverSwipe.overrideCoverUrl == null && coverSwipe.outgoingCoverUrl == null) {
                                            SongBlendCover(state.blend, Modifier.fillMaxSize()) { it.override(COVER_DECODE_PX) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (progress < 1f) BoxWithConstraints(
                    Modifier.width(normalPane * (1f - progress))
                        .fillMaxHeight()
                        .clipToBounds()
                        .graphicsLayer { alpha = (1f - progress * 2f).coerceAtLeast(0f) },
                    contentAlignment = Alignment.Center,
                ) {
                    val showVolume = PlayerVolumePref.on && maxHeight >= LANDSCAPE_VOLUME_MIN_HEIGHT
                    Column(Modifier.widthIn(max = PLAYER_MAX_WIDTH).verticalScroll(rememberScrollState())) {
                        CurrentLyricStrip(
                            state = state,
                            visible = panel == PlayerPanel.NONE && !state.adPlaying && PlayerLyricsCardPref.shown,
                            onOpenLyrics = onToggleLyrics,
                        )
                        Row(Modifier.fillMaxWidth().height(HEADER_HEIGHT), verticalAlignment = Alignment.CenterVertically) {
                            PlayerCredits(state, actions, tint, scrolls = true, collapse = { 0f }, coverSwipe = coverSwipe, onMore = onMore)
                        }
                        Spacer(Modifier.height(4.dp))
                        PlayerControlsBlock(
                            state = state,
                            actions = actions,
                            volume = volume,
                            lyricsOpen = panel == PlayerPanel.LYRICS,
                            queueOpen = panel == PlayerPanel.QUEUE,
                            showVolume = showVolume,
                            onPreviousStep = onPreviousStep,
                            onNextStep = onNextStep,
                            onToggleLyrics = onToggleLyrics,
                            onToggleQueue = onToggleQueue,
                            onOpenDevices = onOpenDevices,
                            onSource = onSource,
                            onSourceLong = onSourceLong,
                            compact = true,
                        )
                    }
                }
                if (sidePane && panel != PlayerPanel.NONE) Box(Modifier.width(lerp(normalPane * 1.1f, fullWidth, progress)).fillMaxHeight()) {
                    Crossfade(
                        targetState = panel,
                        animationSpec = tween(250),
                        modifier = Modifier.fillMaxSize(),
                        label = "playerSidePane",
                    ) { shown ->
                        when (shown) {
                            PlayerPanel.LYRICS -> lyricsContent(PaddingValues(vertical = 4.dp))
                            PlayerPanel.QUEUE -> ImmersiveQueuePanel(Modifier.fillMaxSize(), PaddingValues(vertical = 4.dp))
                            else -> Box(Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }
    }
}
