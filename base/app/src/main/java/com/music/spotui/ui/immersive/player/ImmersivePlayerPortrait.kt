/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/NowPlayingScreen.kt at edc1e6f.
 * Modified for Myspoti / Revera.
 */
package com.music.spotui.ui.immersive.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.zIndex
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.preferences.ImmersivePlayerCoverPref
import com.music.spotui.data.preferences.PlayerCoverSizing
import com.music.spotui.data.preferences.PlayerLyricsCardPref
import com.music.spotui.data.preferences.PlayerVolumePref
import com.music.spotui.ui.components.SongBlend
import com.music.spotui.ui.components.SongBlendCover
import com.music.spotui.ui.components.artworkLoop
import com.music.spotui.ui.immersive.lyrics.ImmersiveQueuePanel
import com.music.spotui.ui.navigation.PlayerSheet
import kotlin.math.abs

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun PortraitPlayer(
    state: ImmersivePlayerState,
    actions: ImmersivePlayerActions,
    tint: Color,
    panel: Int,
    lyricsContent: @Composable (PaddingValues) -> Unit,
    lyricsFullscreen: Boolean,
    lyricsMotionMs: Int,
    collapse: State<Float>,
    pauseScale: State<Float>,
    canvasOpen: Animatable<Float, *>,
    canvasOn: Boolean,
    blend: SongBlend?,
    volume: PlayerVolume,
    coverSwipe: CoverSwipeController,
    swipeSign: Int,
    shownCoverUrl: String,
    prevCoverUrl: String?,
    nextCoverUrl: String?,
    gapPx: Float,
    playerWidth: Dp,
    largeWindow: Boolean,
    onPreviousStep: () -> Unit,
    onNextStep: () -> Unit,
    onClosePanel: () -> Unit,
    onOpenLyrics: () -> Unit,
    onCollapseLyrics: () -> Unit,
    onToggleLyrics: () -> Unit,
    onToggleQueue: () -> Unit,
    onOpenDevices: () -> Unit,
    onMore: (() -> Unit)?,
    onSource: () -> Unit,
    onSourceLong: () -> Unit,
) {
    val lyricsOpen = panel == PlayerPanel.LYRICS
    val queueOpen = panel == PlayerPanel.QUEUE
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // Interpolate the expanded cover; every size collapses to the same queue/lyrics thumbnail.
    val coverSize = PlayerCoverSizing.expansion(
        ImmersivePlayerCoverPref.size,
        ImmersivePlayerCoverPref.fullScreen,
        largeWindow,
    )
    val heroMode = coverSize > 0f
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Box(Modifier.fillMaxWidth().zIndex(2f)) {
                PlayerDismissStrip(tint) { actions.close() }
            }

            val lyricPreview = PlayerLyricsCardPref.shown && !state.adPlaying
            val stripHeight = lyricPreviewHeight()
            val titleGap = ART_TITLE_GAP + if (lyricPreview) stripHeight else 0.dp
            val blockMax = if (largeWindow) {
                minOf(playerWidth - PLAYER_GUTTER * 2, PLAYER_MAX_WIDTH) +
                    ART_BOX_TOP_PAD + titleGap + HEADER_HEIGHT + 16.dp
            } else {
                Dp.Infinity
            }
            Column(Modifier.weight(1f).fillMaxWidth().zIndex(1f), verticalArrangement = Arrangement.Center) {
                BoxWithConstraints(Modifier.weight(1f, fill = !largeWindow).heightIn(max = blockMax).fillMaxWidth()) {
                    val contentWidth = minOf(maxWidth - PLAYER_GUTTER * 2, PLAYER_MAX_WIDTH)
                    val left = (maxWidth - contentWidth) / 2
                    val fullArt = minOf(contentWidth, maxHeight - ART_BOX_TOP_PAD - titleGap - HEADER_HEIGHT - 16.dp)
                        .coerceAtLeast(THUMB_SIZE)
                    val spare = (maxHeight - ART_BOX_TOP_PAD - fullArt - titleGap - HEADER_HEIGHT - 16.dp)
                        .coerceAtLeast(0.dp)
                    val groupTop = spare / 2
                    val heroBleedTop = statusTop + DISMISS_STRIP_HEIGHT
                    val heroBottomInBox = ART_BOX_TOP_PAD + spare + fullArt + ART_TITLE_GAP * 0.65f
                    fun p() = collapse.value
                    fun artWidth(): Dp = lerp(lerp(fullArt, maxWidth, coverSize), THUMB_SIZE, p())
                    fun artHeight(): Dp = lerp(lerp(fullArt, heroBleedTop + heroBottomInBox, coverSize), THUMB_SIZE, p())
                    fun artTop(): Dp = lerp(lerp(ART_BOX_TOP_PAD + groupTop, -heroBleedTop, coverSize), ART_BOX_TOP_PAD, p())
                    fun artStart(): Dp = lerp(lerp(left + (contentWidth - fullArt) / 2, 0.dp, coverSize), left, p())
                    fun titleTop(): Dp = ART_BOX_TOP_PAD + lerp(spare + fullArt + titleGap, 0.dp, p())
                    fun titleStart(): Dp = lerp(0.dp, THUMB_SIZE + 12.dp, p())
                    val scrolls by remember { derivedStateOf { collapse.value < 0.01f } }

                    val panelAlpha = { ((p() - 0.6f) / 0.4f).coerceIn(0f, 1f) }
                    Crossfade(
                        targetState = panel,
                        animationSpec = tween(250),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = ART_BOX_TOP_PAD + HEADER_HEIGHT)
                            .graphicsLayer { alpha = panelAlpha() },
                        label = "playerPanel",
                    ) { shown ->
                        val inset = PaddingValues(start = left, end = left, top = 12.dp, bottom = 12.dp)
                        when (shown) {
                            PlayerPanel.LYRICS -> lyricsContent(inset)
                            PlayerPanel.QUEUE -> ImmersiveQueuePanel(Modifier.fillMaxSize(), inset)
                            else -> Box(Modifier.fillMaxSize())
                        }
                    }

                    val activeGapPx = if (heroMode) 0f else gapPx
                    val heroFadeBrushCache = remember { HeroFadeBrushCache() }
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(artStart().roundToPx(), artTop().roundToPx()) }
                            .layout { measurable, _ ->
                                val w = artWidth().roundToPx().coerceAtLeast(1)
                                val h = artHeight().roundToPx().coerceAtLeast(1)
                                val placeable = measurable.measure(Constraints.fixed(w, h))
                                layout(w, h) { placeable.place(0, 0) }
                            }
                            .onSizeChanged { if (panel == PlayerPanel.NONE && it.width > 0) coverSwipe.spanPx = it.width + activeGapPx }
                            .graphicsLayer {
                                val corner = 8.dp * (1f - coverSize * (1f - p()))
                                shape = when {
                                    corner <= 0.05.dp -> RectangleShape
                                    corner >= 7.95.dp -> ArtCorner
                                    else -> RoundedCornerShape(corner)
                                }
                                clip = true
                                compositingStrategy = if (heroMode && p() < 0.995f) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                            }
                            .drawWithContent {
                                drawContent()
                                if (heroMode) {
                                    val fadeShare = (coverSize * (1f - p())).coerceIn(0f, 1f)
                                    if (fadeShare > 0.005f) {
                                        val startY = size.height * (1f - HERO_FADE_FRACTION)
                                        drawRect(
                                            brush = heroFadeBrushCache.get(startY, size.height, fadeShare),
                                            topLeft = Offset(0f, startY),
                                            size = Size(size.width, size.height - startY),
                                            blendMode = BlendMode.DstIn,
                                        )
                                    }
                                }
                            }
                            .dragToClose()
                            .swipeToChangeTrack(
                                enabled = panel == PlayerPanel.NONE,
                                actions = actions,
                                swipe = coverSwipe,
                                currentCoverUrl = shownCoverUrl,
                                prevCoverUrl = prevCoverUrl,
                                nextCoverUrl = nextCoverUrl,
                            )
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                                if (panel != PlayerPanel.NONE) onClosePanel()
                            },
                    ) {
                        val peekUrl = coverSwipe.incomingCoverUrl
                            ?: (if (swipeSign < 0) nextCoverUrl else if (swipeSign > 0) prevCoverUrl else null)?.takeIf { it != shownCoverUrl }
                        if (!peekUrl.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        val dx = coverSwipe.offsetX.value * (1f - p())
                                        val span = (size.width + activeGapPx).coerceAtLeast(1f)
                                        val progress = (abs(dx) / span).coerceIn(0f, 1f)
                                        val opened = canvasOpen.value * (1f - p())
                                        val baseScale = if (heroMode) {
                                            1f + 0.03f * (1f - progress)
                                        } else {
                                            (pauseScale.value + (1f - pauseScale.value) * p()) * (0.90f + 0.10f * progress)
                                        }
                                        translationX = if (dx < 0f) span + dx else -span + dx
                                        scaleX = baseScale
                                        scaleY = baseScale
                                        alpha = (if (heroMode) 0.55f + 0.45f * progress else 0.35f + 0.65f * progress) * (1f - opened) * (1f - p())
                                        if (!heroMode) {
                                            shadowElevation = 8.dp.toPx() * progress * (1f - p()) * (1f - opened)
                                            shape = ArtCorner
                                            clip = true
                                        }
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
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val opened = canvasOpen.value * (1f - p())
                                    val beat = 1f + MIX_BEAT_GROW * (state.mixPulse?.level() ?: 0f) * (1f - p())
                                    val dx = coverSwipe.offsetX.value * (1f - p())
                                    val span = (size.width + activeGapPx).coerceAtLeast(1f)
                                    val dragFrac = (abs(dx) / span).coerceIn(0f, 1f)
                                    val scale = if (heroMode) {
                                        (1f + CANVAS_COVER_GROW * opened) * beat * (1f + 0.02f * dragFrac)
                                    } else {
                                        (pauseScale.value + (1f - pauseScale.value) * p()) *
                                            (1f + CANVAS_COVER_GROW * opened) *
                                            beat *
                                            (1f - 0.06f * dragFrac)
                                    }
                                    translationX = dx
                                    rotationZ = if (heroMode) 0f else (dx / span) * 4.5f * (1f - p())
                                    scaleX = scale
                                    scaleY = scale
                                    alpha = (1f - opened) * (1f - 0.18f * dragFrac) * coverSwipe.enterAlpha.value
                                    if (!heroMode) {
                                        shadowElevation = 10.dp.toPx() * (1f - p()) * (1f - opened)
                                        shape = ArtCorner
                                        clip = true
                                    }
                                }
                                .background(Color.Black.copy(alpha = 0.18f)),
                        ) {
                            GlideImage(
                                model = shownCoverUrl.takeIf { it.isNotBlank() },
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                loading = placeholder(R.drawable.placeholder),
                                failure = placeholder(R.drawable.placeholder),
                                modifier = Modifier.fillMaxSize().artworkLoop(
                                    PlayerSheet.open.value && state.playing && !state.buffering && !state.adPlaying && !canvasOn && panel == PlayerPanel.NONE,
                                ),
                                requestBuilderTransform = { it.override(COVER_DECODE_PX) },
                            )
                            if (coverSwipe.overrideCoverUrl == null && coverSwipe.outgoingCoverUrl == null) {
                                SongBlendCover(blend, Modifier.fillMaxSize()) { it.override(COVER_DECODE_PX) }
                            }
                        }
                    }

                    CurrentLyricStrip(
                        state = state,
                        visible = lyricPreview && panel == PlayerPanel.NONE && scrolls,
                        onOpenLyrics = onOpenLyrics,
                        modifier = Modifier
                            .zIndex(2f)
                            .offset { IntOffset(left.roundToPx(), (titleTop() - stripHeight).roundToPx()) }
                            .width(contentWidth),
                    )
                    Row(
                        modifier = Modifier
                            .zIndex(2f)
                            .offset {
                                IntOffset(
                                    left.roundToPx(),
                                    (titleTop() - lerp(0.dp, (HEADER_HEIGHT - THUMB_SIZE) / 2, p())).roundToPx(),
                                )
                            }
                            .width(contentWidth)
                            .layout { measurable, constraints ->
                                val start = titleStart().roundToPx()
                                val placeable = measurable.measure(constraints.offset(horizontal = -start))
                                layout(
                                    constraints.constrainWidth(placeable.width + start),
                                    constraints.constrainHeight(placeable.height),
                                ) { placeable.placeRelative(start, 0) }
                            }
                            .height(HEADER_HEIGHT)
                            .dragToClose(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlayerCredits(
                            state = state,
                            actions = actions,
                            tint = tint,
                            scrolls = scrolls,
                            collapse = { p() },
                            coverSwipe = coverSwipe,
                            onMore = onMore,
                            onCollapseLyrics = if (lyricsFullscreen && lyricsOpen) onCollapseLyrics else null,
                        )
                    }
                }

                AnimatedVisibility(
                    visible = !lyricsFullscreen || !lyricsOpen,
                    enter = fadeIn(tween(lyricsMotionMs)) + expandVertically(
                        tween(lyricsMotionMs, easing = FastOutSlowInEasing),
                        expandFrom = Alignment.Bottom,
                    ) + slideInVertically(tween(lyricsMotionMs, easing = FastOutSlowInEasing)) { it / 2 },
                    exit = fadeOut(tween(lyricsMotionMs / 2)) + shrinkVertically(
                        tween(lyricsMotionMs, easing = FastOutSlowInEasing),
                        shrinkTowards = Alignment.Bottom,
                    ) + slideOutVertically(tween(lyricsMotionMs, easing = FastOutSlowInEasing)) { it / 2 },
                    modifier = Modifier.align(Alignment.CenterHorizontally).zIndex(2f),
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = PLAYER_MAX_WIDTH + PLAYER_GUTTER * 2)
                            .fillMaxWidth()
                            .padding(horizontal = PLAYER_GUTTER)
                            .zIndex(2f),
                    ) {
                        val showVolume = PlayerVolumePref.on
                        PlayerControlsBlock(
                            state = state,
                            actions = actions,
                            volume = volume,
                            lyricsOpen = lyricsOpen,
                            queueOpen = queueOpen,
                            showVolume = showVolume,
                            onPreviousStep = onPreviousStep,
                            onNextStep = onNextStep,
                            onToggleLyrics = onToggleLyrics,
                            onToggleQueue = onToggleQueue,
                            onOpenDevices = onOpenDevices,
                            onSource = onSource,
                            onSourceLong = onSourceLong,
                        )
                    }
                }
            }
        }
        if (heroMode) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(statusTop + DISMISS_STRIP_HEIGHT + 28.dp)
                    .align(Alignment.TopCenter)
                    .graphicsLayer { alpha = coverSize * (1f - collapse.value).coerceIn(0f, 1f) }
                    .background(TopHeroScrim),
            )
        }
    }
}
