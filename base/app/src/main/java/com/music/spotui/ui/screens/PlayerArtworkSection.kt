package com.music.spotui.ui.screens

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.LayoutInflater
import androidx.annotation.OptIn as AndroidOptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import app.myspoti.engine.R
import app.myspoti.host.android.Covers
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.radio.RadioPlayer
import com.music.spotui.ui.components.CanvasPlayer
import com.music.spotui.ui.components.SongBlendCover
import com.music.spotui.ui.components.VideoFullscreenButton
import com.music.spotui.ui.components.VideoFullscreenOverlay
import com.music.spotui.ui.components.VideoSurface
import com.music.spotui.ui.components.VideoSwitchPill
import com.music.spotui.ui.components.artworkLoop
import com.music.spotui.ui.components.mixBeat
import com.music.spotui.ui.components.titleMarquee
import com.music.spotui.video.MusicVideoController
import kotlin.math.abs

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun PlayerMediaArea(
    state: PlayerScreenState,
    contentWidth: Dp,
    screenHeight: Dp,
    pillAboveTitle: Boolean,
    modifier: Modifier,
    alignment: Alignment,
) {
    // Media area: the artwork (swipe to change track), the Canvas behind it.
    // Square, but never taller than what the controls leave (foldables, landscape-ish
    // screens): otherwise play / pause ends up under the lyrics card.
    BoxWithConstraints(
        modifier = modifier,
        contentAlignment = alignment,
    ) {
        val artSide = if (state.immersive) screenHeight
        else minOf(contentWidth, maxHeight).coerceAtLeast(0.dp)
        // The cover: the width less its 24dp margins, or all the height when that is shorter.
        val coverInset = ((artSide - minOf(contentWidth - 48.dp, maxHeight)) / 2).coerceAtLeast(0.dp)
        Box(
            modifier = Modifier
                .size(artSide)
                .pointerInput(state.immersive, state.videoOn, state.canvasOn) {
                    detectTapGestures(onTap = {
                        // A tap on a Canvas hides the rest to show the whole clip. A plain cover has
                        // nothing more to show, so tapping it does nothing.
                        if (!state.videoOn && state.canvasOn) state.immersive = !state.immersive
                    })
                }
                .pointerInput(Unit) {
                    val threshold = 80.dp.toPx()
                    val maxMs = 350L
                    while (true) awaitPointerEventScope {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        var dx = 0f
                        var dy = 0f
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            val d = change.positionChange()
                            dx += d.x
                            dy += d.y
                            if (!change.pressed) {
                                val quick = change.uptimeMillis - down.uptimeMillis <= maxMs
                                if (quick && RadioPlayer.current() == null && -dy > threshold && -dy > abs(dx) * 2f) {
                                    state.showLyrics = true
                                }
                                break
                            }
                        }
                    }
                },
        ) {
            if (state.showVideo) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Box {
                        VideoSurface(onTap = { MusicVideoController.fullscreen.value = true })
                        if (!state.immersive) VideoFullscreenButton(Modifier.align(Alignment.BottomEnd))
                    }
                }
            } else {
                key("artwork") {
                    LaunchedEffect(state.songId) {
                        if (state.artworkPagerState.currentPage != 1) {
                            state.artworkSwiped = false
                            state.artworkPagerState.scrollToPage(1)
                        }
                    }
                    HorizontalPager(
                        state = state.artworkPagerState,
                        modifier = if (state.immersive) Modifier.fillMaxSize()
                        else Modifier.fillMaxWidth().aspectRatio(1f),
                        userScrollEnabled = RadioPlayer.current() == null,
                    ) { page ->
                        val cover = when (page) {
                            0 -> state.np.prev?.coverUri
                            2 -> state.np.next?.coverUri
                            else -> null
                        } ?: state.songCoverUri
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                            GlideImage(
                                modifier = (if (state.immersive) Modifier.fillMaxSize()
                                else Modifier.padding(horizontal = coverInset).aspectRatio(1f).clip(RoundedCornerShape(8.dp)))
                                    .graphicsLayer {
                                        val shown = 1f - state.canvasProgress.value
                                        val slideFrac = if (page == 1) state.classicSlideX.value else 0f
                                        val slideAlpha = if (page == 1) state.classicSlideAlpha.value else 1f
                                        alpha = shown * slideAlpha
                                        translationX = slideFrac * size.width
                                        rotationZ = slideFrac * 4.5f
                                        val beat = if (page == 1) 1f + 0.025f * (state.mixPulse?.level() ?: 0f) else 1f
                                        val grow = (1f + (1f - shown) * 0.06f) * beat * (1f - 0.06f * abs(slideFrac))
                                        scaleX = grow
                                        scaleY = grow
                                    }
                                    .artworkLoop(page == 1 && state.songPlayingState && !state.audioBuffering && !state.canvasOn && !state.showLyrics && !state.adPlaying),
                                model = Covers.large(cover),
                                contentScale = ContentScale.Crop,
                                contentDescription = "",
                            )
                            if (page == 1) {
                                SongBlendCover(
                                    state.blend,
                                    (if (state.immersive) Modifier.fillMaxSize()
                                    else Modifier.padding(horizontal = coverInset).aspectRatio(1f).clip(RoundedCornerShape(8.dp)))
                                        .graphicsLayer { alpha = 1f - state.canvasProgress.value }
                                        .mixBeat(state.mixPulse),
                                )
                            }
                        }
                    }
                }
            }
            if (!state.immersive && (state.videoReady || state.videoOn) && !pillAboveTitle) {
                VideoSwitchPill(
                    on = state.videoOn,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp),
                )
            }
        }
    }
}

/**
 * The immersive player's single control strip (official app): cover, title, artists, like
 * and a thin progress line. No transport row, no timestamps, no Connect/Share/Queue — those
 * disappear with the rest of the player when the artwork is tapped.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun PlayerImmersiveStrip(
    modifier: Modifier = Modifier,
    coverUri: String,
    title: String,
    artists: String,
    liked: Boolean,
    onLike: () -> Unit,
    fraction: () -> Float,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(Unit) { detectTapGestures(onTap = {}) }
            .background(IMMERSIVE_SCRIM_BRUSH)
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlideImage(
                model = coverUri,
                contentDescription = "",
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(4.dp)),
            )
            Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.titleMarquee(iterations = 1),
                )
                if (artists.isNotBlank()) Text(
                    text = artists,
                    color = Color.White.copy(alpha = 0.75f),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.titleMarquee(iterations = 1),
                )
            }
            LikeButton(liked = liked, size = 26.dp, onClick = onLike)
        }
        Spacer(modifier = Modifier.height(10.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .clip(RoundedCornerShape(1.dp))
                .graphicsLayer()
                .drawBehind {
                    drawRect(Color.White.copy(alpha = 0.3f))
                    val played = fraction().coerceIn(0f, 1f)
                    drawRect(
                        color = Color.White,
                        size = Size(size.width * played, size.height),
                    )
                },
        )
    }
}

/** The clip filling the screen, landscape while it shows; back or the exit button leaves. */
@Composable
internal fun PlayerVideoFullscreen() {
    val activity = LocalContext.current as? Activity
    DisposableEffect(activity) {
        val before = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val window = activity?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            bars?.show(WindowInsetsCompat.Type.systemBars())
            activity?.requestedOrientation = before ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        VideoSurface(fitHeight = true)
        VideoFullscreenOverlay()
    }
}

/**
 * Plays a Spotify Canvas clip: a short, muted, looping video filling the
 * now-playing background, on the shared [CanvasPlayer] (separate from the audio engine),
 * paused when the composable leaves. [onFirstFrame]: the clip is visible.
 *
 * Loops are served from the media cache: without it every loop re-downloaded the
 * clip, and since ExoPlayer ignores the activity lifecycle it kept doing so in the
 * background (#87, gigabytes per hour). It also pauses while the app is not visible, and
 * its decoder is given back then (CanvasPlayer.onBackground).
 */
@AndroidOptIn(UnstableApi::class)
@Composable
internal fun CanvasVideo(url: String, playing: Boolean, onFirstFrame: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val exo = remember(url) { CanvasPlayer.get(context, url) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val requested by rememberUpdatedState(playing)
    val shown by rememberUpdatedState(onFirstFrame)
    LaunchedEffect(exo, playing, lifecycle) {
        exo.playWhenReady = playing && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }
    DisposableEffect(exo, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) CanvasPlayer.get(context, url)
            exo.playWhenReady = requested && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycle.addObserver(observer)
        val removeFrame = CanvasPlayer.onFirstFrame { shown() }
        onDispose {
            lifecycle.removeObserver(observer)
            removeFrame()
            exo.playWhenReady = false
        }
    }
    AndroidView(
        modifier = modifier,
        update = { it.player = exo },
        factory = { ctx ->
            (LayoutInflater.from(ctx).inflate(R.layout.canvas_player_view, null) as PlayerView).apply {
                setArtworkDisplayMode(PlayerView.ARTWORK_DISPLAY_MODE_OFF)
                setDefaultArtwork(null)
                player = exo
            }
        },
    )
}

/** Cover to Canvas cross-fade. */
internal const val CANVAS_FADE_MS = 680

/** How much of the lyrics card shows under the buttons (its 8dp margin included). */
internal const val PLAYER_PEEK_DP = 65

/** ...on a window under [SHORT_PLAYER_DP] tall, where every dp goes to the cover. */
internal const val SHORT_PLAYER_PEEK_DP = 40

/** Below this window height the player's fixed gaps shrink (small phones, phones on their side). */
internal const val SHORT_PLAYER_DP = 640

/** The gradient's bottom: near-black with a hint of blue, like the official page. */
internal val PLAYER_BASE = Color(0xFF0F1114)

internal val CANVAS_SCRIM_BRUSH = Brush.verticalGradient(
    colors = listOf(
        Color.Black.copy(alpha = 0.60f),
        Color.Black.copy(alpha = 0.25f),
        Color.Black.copy(alpha = 0.50f),
        Color.Black.copy(alpha = 0.85f),
    ),
)

internal val IMMERSIVE_SCRIM_BRUSH = Brush.verticalGradient(
    listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
)

/** Caches the player backdrop gradient across draw frames when the top colour has not changed. */
internal class BackdropBrushCache {
    private var lastTop: Color = Color.Unspecified
    private var lastBrush: Brush? = null

    fun get(top: Color): Brush {
        val cached = lastBrush
        if (cached != null && top == lastTop) return cached
        val created = Brush.verticalGradient(
            0f to top,
            0.55f to lerp(top, PLAYER_BASE, 0.40f),
            0.80f to lerp(top, PLAYER_BASE, 0.78f),
            1f to PLAYER_BASE,
        )
        lastTop = top
        lastBrush = created
        return created
    }
}
