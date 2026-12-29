/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/NowPlayingScreen.kt at edc1e6f.
 * Modified for Myspoti, 2026-10.
 *
 * Changes: only the portrait layout is taken: the artwork with its step back on pause, the move
 * of the artwork to a small header (title beside it) when the lyrics or the queue open, the
 * title row with its round glyphs, the scrubber, transport, volume and bottom rows, and the
 * sheet's drag to close. The full-bleed banner, Canvas clips, BitChord's track-swipe on the cover,
 * version switching, the lyric strip and the dock are left out. The landscape layout (cover beside
 * the controls), the Canvas behind the player (with the cover opening into it) and the swipe
 * along the cover that changes track (the mini player's) are Myspoti's own.
 */
package com.music.spotui.ui.immersive.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.preferences.ImmersiveChromePref
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.CanvasPlayer
import com.music.spotui.ui.components.DevicesSheet
import com.music.spotui.ui.components.QualitySheet
import com.music.spotui.ui.components.StatsForNerdsSheet
import com.music.spotui.ui.components.mixSqueeze
import com.music.spotui.ui.components.mixWave
import com.music.spotui.ui.components.windowSize
import com.music.spotui.ui.immersive.lyrics.ImmersiveLyricsPanel
import com.music.spotui.ui.immersive.motion.ImmersiveMotion
import com.music.spotui.ui.immersive.sheets.ImmersiveSongOptionsSheet
import com.music.spotui.ui.look.rememberArtworkColors
import com.music.spotui.ui.look.rememberPauseScale
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.navigation.PlayerSheet
import com.music.spotui.ui.screens.CanvasVideo
import kotlin.math.abs

/** The player's side margin. Scrollable panels reach back across it. */
internal val PLAYER_GUTTER = 30.dp

/**
 * How wide the player's content is ever allowed to get: a sleeve and a volume slider stretched
 * across a tablet aren't a bigger player, just a coarser one.
 */
internal val PLAYER_MAX_WIDTH = 560.dp

/**
 * The sheet the player sits in, as the player sees it: dragged down from the top of the player
 * (the handle, the artwork, the credits) it follows the finger, and lets go with its speed.
 */
internal interface PlayerSheetDrag {
    fun drag(delta: Float)
    fun release(velocity: Float)
}

internal val LocalPlayerSheetDrag = staticCompositionLocalOf<PlayerSheetDrag?> { null }

/**
 * The downward half of a vertical drag on this element, handed to the sheet. Upward is not ours:
 * the crossing of the touch slop is left alone and nothing is consumed, so a tap, a scroll or a
 * child's own gesture keeps working.
 */
@Composable
internal fun Modifier.dragToClose(): Modifier {
    val sheet = LocalPlayerSheetDrag.current ?: return this
    val current by rememberUpdatedState(sheet)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var pulled = 0f
            val drag = awaitVerticalTouchSlopOrCancellation(down.id) { change, overSlop ->
                if (overSlop > 0f) {
                    pulled = overSlop
                    change.consume()
                }
            }
            if (drag == null || pulled <= 0f) return@awaitEachGesture
            val velocity = VelocityTracker()
            velocity.addPointerInputChange(drag)
            current.drag(pulled)
            val finished = verticalDrag(drag.id) { change ->
                velocity.addPointerInputChange(change)
                current.drag(change.positionChange().y)
                change.consume()
            }
            current.release(if (finished) velocity.calculateVelocity().y else 0f)
        }
    }
}

/** The grab handle over the full player: a drag down closes the sheet, and so does a tap. */
@Composable
internal fun PlayerDismissStrip(tint: Color, onClose: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(DISMISS_STRIP_HEIGHT).dragToClose()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
        contentAlignment = Alignment.Center,
    ) {
        if (ImmersiveChromePref.handle) {
            Box(Modifier.width(36.dp).height(5.dp).clip(CircleShape).background(tint.copy(alpha = 0.35f)))
        }
    }
}

/**
 * The Immersive look's player: the cover's colours drifting behind a large cover, the credits,
 * a scrubber, the transport, the volume and a row of lyrics, devices and queue.
 *
 * Opening the lyrics or the queue moves the cover up into a small header with the credits beside
 * it; [ImmersiveLyricsPanel] or [com.music.spotui.ui.immersive.lyrics.ImmersiveQueuePanel] takes
 * the middle and the controls below stay where they are. [navController] is for the "more" sheet
 * (artist, album, playlists…): without it the button is not shown.
 */
@Composable
fun ImmersivePlayer(
    state: ImmersivePlayerState,
    actions: ImmersivePlayerActions,
    modifier: Modifier = Modifier,
    navController: NavController? = null,
) {
    val context = LocalContext.current
    val palette = rememberArtworkColors(state.coverUrl.takeIf { it.isNotBlank() })
    val blend = state.blend
    val outgoingPalette = remember(blend) { palette }
    val tintPalette = if (blend?.outgoingWords == true) outgoingPalette else palette
    val tint by animateColorAsState(playerTintOf(tintPalette), tween(ImmersiveMotion.TINT_MS), label = "playerTint")

    var panel by rememberSaveable { mutableIntStateOf(PlayerPanel.NONE) }
    var lyricsFullscreen by rememberSaveable { mutableStateOf(false) }
    val reduceMotion = rememberReduceMotion()
    val lyricsMotionMs = if (reduceMotion) 0 else PANEL_TRAVEL_MS
    // Move the same list between layouts: expanding keeps manual scroll, translation, selection
    // and the playhead alive, including when the window switches to the landscape layout.
    val lyricsContent = remember {
        movableContentOf<PaddingValues> { insets ->
            ImmersiveLyricsPanel(
                Modifier.fillMaxSize(),
                insets,
                onExpand = if (lyricsFullscreen) null else ({ lyricsFullscreen = true }),
            )
        }
    }
    var showMenu by remember { mutableStateOf(false) }
    var showDevices by remember { mutableStateOf(false) }
    var showQuality by remember { mutableStateOf(false) }
    var showNerd by remember { mutableStateOf(false) }
    val lyricsOpen = panel == PlayerPanel.LYRICS
    val queueOpen = panel == PlayerPanel.QUEUE

    // 0 with the full player, 1 with the cover in the header. Read at measure, placement and draw.
    val collapse = animateFloatAsState(
        targetValue = if (panel == PlayerPanel.NONE) 0f else 1f,
        animationSpec = tween(PANEL_TRAVEL_MS, easing = FastOutSlowInEasing),
        label = "playerCollapse",
    )
    val pauseScale = rememberPauseScale(state.playing)
    val volume = rememberPlayerVolume()
    val density = LocalDensity.current
    val fallbackSpanPx = with(density) { 340.dp.toPx() }
    val gapPx = with(density) { TRACK_SWIPE_CARD_GAP.toPx() }
    val coverSwipe = rememberCoverSwipeController(state.coverUrl)
    val (prevCoverUrl, nextCoverUrl) = rememberNeighborCovers()
    val shownCoverUrl = coverSwipe.outgoingCoverUrl ?: coverSwipe.overrideCoverUrl ?: state.coverUrl
    val swipeSign by remember(coverSwipe) {
        derivedStateOf {
            when {
                coverSwipe.offsetX.value < -0.5f -> -1
                coverSwipe.offsetX.value > 0.5f -> 1
                else -> 0
            }
        }
    }
    val curShownCover by rememberUpdatedState(shownCoverUrl)
    val curPrevCover by rememberUpdatedState(prevCoverUrl)
    val curNextCover by rememberUpdatedState(nextCoverUrl)
    val curActions by rememberUpdatedState(actions)
    val curPositionMs by rememberUpdatedState(state.positionMs)
    val onNextWithAnim: () -> Unit = remember(coverSwipe, fallbackSpanPx) {
        {
            coverSwipe.stepByButton(
                direction = -1,
                fallbackSpanPx = fallbackSpanPx,
                currentCover = curShownCover,
                neighborCover = curNextCover,
                positionMs = curPositionMs(),
            ) { curActions.next() }
        }
    }
    val onPreviousWithAnim: () -> Unit = remember(coverSwipe, fallbackSpanPx) {
        {
            coverSwipe.stepByButton(
                direction = 1,
                fallbackSpanPx = fallbackSpanPx,
                currentCover = curShownCover,
                neighborCover = curPrevCover,
                positionMs = curPositionMs(),
            ) { curActions.previous() }
        }
    }

    val canvasUrl = rememberImmersiveCanvas(state)
    var canvasShown by remember(canvasUrl) {
        mutableStateOf(canvasUrl != null && CanvasPlayer.isReady(canvasUrl))
    }
    val canvasOn = canvasUrl != null && canvasShown && !state.adPlaying && panel == PlayerPanel.NONE
    val canvasOpen = remember { Animatable(if (canvasOn) 1f else 0f) }
    LaunchedEffect(Unit) { SongPlayer.refreshLikedIfStale() }
    LaunchedEffect(canvasOn) {
        val target = if (canvasOn) 1f else 0f
        val left = abs(target - canvasOpen.value)
        val ms = if (!canvasOn && panel != PlayerPanel.NONE) PANEL_TRAVEL_MS else CANVAS_OPEN_MS
        if (left > 0f) canvasOpen.animateTo(target, tween((ms * left).toInt(), easing = FastOutSlowInEasing))
    }

    BackHandler(enabled = panel != PlayerPanel.NONE) {
        if (lyricsFullscreen) lyricsFullscreen = false else panel = PlayerPanel.NONE
    }

    val mixMotion = state.mixPulse.takeIf { panel == PlayerPanel.NONE && !canvasOn }
    val onToggleLyrics = { lyricsFullscreen = false; panel = if (lyricsOpen) PlayerPanel.NONE else PlayerPanel.LYRICS }
    val onToggleQueue = { lyricsFullscreen = false; panel = if (queueOpen) PlayerPanel.NONE else PlayerPanel.QUEUE }
    val onMore = if (navController != null && state.song != null) ({ showMenu = true }) else null

    BoxWithConstraints(modifier.fillMaxSize().background(Color.Black).mixWave(mixMotion, Color.White)) {
        val window = windowSize()
        val landscape = window.playerSideBySide(maxWidth, maxHeight)
        val sidePane = window.large && maxWidth >= SIDE_PANE_MIN_WIDTH
        val playerWidth = maxWidth
        PlayerBackdrop(palette, outgoingPalette, blend, state.coverUrl, shownCoverUrl, portrait = !landscape)
        if (canvasUrl != null) {
            CanvasVideo(
                url = canvasUrl,
                onFirstFrame = { canvasShown = true },
                playing = PlayerSheet.open.value && state.playing && !state.buffering && panel == PlayerPanel.NONE,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    val o = canvasOpen.value
                    alpha = o
                    val s = 1f + CANVAS_OPEN_ZOOM * (1f - o)
                    scaleX = s
                    scaleY = s
                },
            )
            Box(
                Modifier.fillMaxSize().graphicsLayer { alpha = canvasOpen.value * (0.55f + 0.45f * collapse.value) }
                    .background(CanvasShade),
            )
        }
        var canvasControls by remember(canvasOn, canvasUrl, ImmersiveChromePref.canvas) { mutableStateOf(false) }
        if (canvasOn && ImmersiveChromePref.canvas && !canvasControls) {
            Box(Modifier.fillMaxSize().clickable(onClickLabel = stringResource(R.string.chrome_canvas_detail)) { canvasControls = true })
        } else {
            Box(Modifier.fillMaxSize().mixSqueeze(mixMotion)) {
                CompositionLocalProvider(LocalPlayerTint provides tint) {
                    if (landscape) {
                        LandscapePlayer(
                            state = state,
                            actions = actions,
                            tint = tint,
                            panel = panel,
                            lyricsContent = lyricsContent,
                            lyricsFullscreen = lyricsFullscreen && lyricsOpen,
                            onCollapseLyrics = { lyricsFullscreen = false },
                            lyricsMotionMs = lyricsMotionMs,
                            pauseScale = pauseScale,
                            volume = volume,
                            coverSwipe = coverSwipe,
                            swipeSign = swipeSign,
                            shownCoverUrl = shownCoverUrl,
                            prevCoverUrl = prevCoverUrl,
                            nextCoverUrl = nextCoverUrl,
                            gapPx = gapPx,
                            onPreviousStep = onPreviousWithAnim,
                            onNextStep = onNextWithAnim,
                            onToggleLyrics = onToggleLyrics,
                            onToggleQueue = onToggleQueue,
                            onOpenDevices = { showDevices = true },
                            onMore = onMore,
                            onSource = { showQuality = true },
                            onSourceLong = { showNerd = true },
                            sidePane = sidePane,
                        )
                    } else {
                        PortraitPlayer(
                            state = state,
                            actions = actions,
                            tint = tint,
                            panel = panel,
                            lyricsContent = lyricsContent,
                            lyricsFullscreen = lyricsFullscreen,
                            lyricsMotionMs = lyricsMotionMs,
                            collapse = collapse,
                            pauseScale = pauseScale,
                            canvasOpen = canvasOpen,
                            canvasOn = canvasOn,
                            blend = blend,
                            volume = volume,
                            coverSwipe = coverSwipe,
                            swipeSign = swipeSign,
                            shownCoverUrl = shownCoverUrl,
                            prevCoverUrl = prevCoverUrl,
                            nextCoverUrl = nextCoverUrl,
                            gapPx = gapPx,
                            playerWidth = playerWidth,
                            largeWindow = window.large,
                            onPreviousStep = onPreviousWithAnim,
                            onNextStep = onNextWithAnim,
                            onClosePanel = { panel = PlayerPanel.NONE },
                            onOpenLyrics = { panel = PlayerPanel.LYRICS },
                            onCollapseLyrics = { lyricsFullscreen = false },
                            onToggleLyrics = onToggleLyrics,
                            onToggleQueue = onToggleQueue,
                            onOpenDevices = { showDevices = true },
                            onMore = onMore,
                            onSource = { showQuality = true },
                            onSourceLong = { showNerd = true },
                        )
                    }
                }
            }
            if (ImmersiveChromePref.stats && panel == PlayerPanel.NONE) {
                IconButton(
                    onClick = { showNerd = true },
                    modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 4.dp),
                ) {
                    Icon(Icons.Rounded.Equalizer, stringResource(R.string.nerd_title), tint = tint)
                }
            }
        }
    }

    if (showDevices) DevicesSheet { showDevices = false }
    if (showQuality) QualitySheet { showQuality = false }
    if (showNerd) StatsForNerdsSheet { showNerd = false }
    val song = state.song
    if (showMenu && song != null && navController != null) {
        ImmersiveSongOptionsSheet(
            song = song,
            navController = navController,
            context = context,
            onDismiss = { showMenu = false },
            nowPlaying = true,
            onOpenQueue = { panel = PlayerPanel.QUEUE },
            lyricsOpen = lyricsOpen,
        )
    }
}
