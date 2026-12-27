package com.music.spotui.ui.screens

import android.content.Context
import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.myspoti.power.EnergySettings
import com.music.spotui.data.DataSaver
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.MusicVideoPref
import com.music.spotui.data.preferences.isCanvasWifiOnly
import com.music.spotui.di.Graph
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.radio.RadioPlayer
import com.music.spotui.ui.components.ArtistChooser
import com.music.spotui.ui.components.CanvasPlayer
import com.music.spotui.ui.components.MixPulse
import com.music.spotui.ui.components.PullToDismissState
import com.music.spotui.ui.components.SongBlend
import com.music.spotui.ui.components.rememberFrameClock
import com.music.spotui.ui.components.rememberMixCue
import com.music.spotui.ui.components.rememberMixPulse
import com.music.spotui.ui.components.rememberPullToDismiss
import com.music.spotui.ui.components.rememberSongBlend
import com.music.spotui.ui.navigation.LocalPageSettled
import com.music.spotui.ui.navigation.PlayerSheet
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.viewmodel.confirmedTrackIdForDisplay
import com.music.spotui.ui.viewmodel.confirmedTrackIdFromUri
import com.music.spotui.video.MusicVideoController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

internal class PlayerScreenState(
    val songTitle: String,
    val songSinger: String,
    val songCoverUri: String,
    val songPlayingState: Boolean,
    val audioBuffering: Boolean,
    val adPlaying: Boolean,
    val songId: Int,
    val isLiked: MutableState<Boolean>,
    val titleScope: CoroutineScope,
    val radioActive: Boolean,
    showMenuState: MutableState<Boolean>,
    showLyricsState: MutableState<Boolean>,
    showSavedInState: MutableState<Boolean>,
    showDevicesState: MutableState<Boolean>,
    showQueueState: MutableState<Boolean>,
    immersiveState: MutableState<Boolean>,
    val dominantColor: Color,
    val backdropColor: Color,
    val outgoingBackdrop: Color,
    val blend: SongBlend?,
    val outgoing: SongPlayer.FadingSong?,
    val mixPulse: MixPulse?,
    val shuffle: Boolean,
    val repeat: Boolean,
    val queueSongs: List<SongsModel>,
    val np: SongPlayer.NowPlaying,
    val currentTrack: SongsModel?,
    val displayedTrackId: String,
    val frame: State<Long>,
    val artworkPagerState: PagerState,
    val classicSlideX: Animatable<Float, AnimationVector1D>,
    val classicSlideAlpha: Animatable<Float, AnimationVector1D>,
    val classicStepAnim: (Int) -> Unit,
    artworkSwipedState: MutableState<Boolean>,
    val canvasUrl: String?,
    canvasShownState: MutableState<Boolean>,
    val canvasOn: Boolean,
    val canvasProgress: Animatable<Float, AnimationVector1D>,
    val videoReady: Boolean,
    val videoOn: Boolean,
    val showVideo: Boolean,
    val pullToClose: PullToDismissState,
    val backdropBrushCache: BackdropBrushCache,
) {
    var showMenu: Boolean by showMenuState
    var showLyrics: Boolean by showLyricsState
    var showSavedIn: Boolean by showSavedInState
    var showDevices: Boolean by showDevicesState
    var showQueue: Boolean by showQueueState
    var immersive: Boolean by immersiveState
    var artworkSwiped: Boolean by artworkSwipedState
    var canvasShown: Boolean by canvasShownState
}

@Composable
internal fun rememberPlayerScreenState(
    playerViewModel: PlayerViewModel,
    context: Context,
): PlayerScreenState {
    val songTitle = playerViewModel.currentSongTitle.value
    val songSinger = playerViewModel.currentSongSinger.value
    val songCoverUri = playerViewModel.currentSongCoverUri.value
    val songPlayingState = playerViewModel.currentSongPlayingState.value
    val audioBuffering = SongPlayer.isBuffering
    val adPlaying = SongPlayer.adPlaying
    val songId = playerViewModel.currentSongId.value
    val energy by EnergySettings.state.collectAsStateWithLifecycle()
    val isLiked = playerViewModel.likeState
    val titleScope = rememberCoroutineScope()
    val showMenuState = rememberSaveable { mutableStateOf(false) }
    val showLyricsState = rememberSaveable { mutableStateOf(false) }
    val showSavedInState = remember { mutableStateOf(false) }
    val showDevicesState = remember { mutableStateOf(false) }
    val showQueueState = rememberSaveable { mutableStateOf(false) }
    val radioActive = RadioPlayer.isActive()
    val immersiveState = remember { mutableStateOf(false) }

    var coverColor by remember {
        mutableStateOf(Palette.cachedSecond(songCoverUri) ?: AppBackground)
    }
    LaunchedEffect(songCoverUri) {
        Palette.cachedSecond(songCoverUri)?.let { coverColor = it; return@LaunchedEffect }
        if (songCoverUri.isNotBlank()) Palette().extractSecondColorFromCoverUrl(context = context, songCoverUri) { color ->
            coverColor = color
        }
    }
    val dominantColor by animateColorAsState(coverColor, tween(450), label = "cover")

    var tintColor by remember { mutableStateOf(Palette.cachedFirst(songCoverUri)) }
    LaunchedEffect(songCoverUri) {
        Palette.cachedFirst(songCoverUri)?.let { tintColor = it; return@LaunchedEffect }
        if (songCoverUri.isNotBlank()) Palette().extractFirstColorFromImageUrl(context, songCoverUri) { tintColor = it }
    }
    val backdropColor by animateColorAsState(tintColor ?: coverColor, tween(450), label = "backdrop")
    val blend = rememberSongBlend()
    val outgoing = blend?.takeIf { it.outgoingWords }?.song
    val mixCue = rememberMixCue()
    val mixPulse = rememberMixPulse(mixCue)
    val outgoingBackdrop = remember(blend) { backdropColor }

    val shuffle = playerViewModel.shuffleState.value
    val repeat = playerViewModel.repeatState.value
    val queueSongs = playerViewModel.queue.value
    val np by SongPlayer.nowPlaying
    val currentTrack = remember(queueSongs, songId) { queueSongs.firstOrNull { it.id == songId } }
    val actualTrackId = confirmedTrackIdFromUri(np.uri)
    val displayedTrackId = confirmedTrackIdForDisplay(np.uri, songId)
    LaunchedEffect(displayedTrackId) { ArtistChooser.prefetch(displayedTrackId) }

    val barFps = run {
        val d = MusicVideoController.duration()
        val widthPx = context.resources.displayMetrics.widthPixels
        if (d > 0) (widthPx * 1000L / d).toInt().coerceIn(4, 15) else 15
    }
    val frame = rememberFrameClock(songPlayingState && !audioBuffering, fps = barFps)

    val artworkPagerState = rememberPagerState(initialPage = 1, pageCount = { 3 })
    val classicSlideX = remember { Animatable(0f) }
    val classicSlideAlpha = remember { Animatable(1f) }
    var classicLastRewindMs by remember { mutableLongStateOf(0L) }
    val classicStepAnim: (Int) -> Unit = remember(titleScope) {
        { dir ->
            val now = SystemClock.elapsedRealtime()
            val pos = SongPlayer.getCurrentPosition()
            if (dir > 0 && pos > 3_000L && now - classicLastRewindMs > 3_000L) {
                classicLastRewindMs = now
                titleScope.launch {
                    classicSlideAlpha.snapTo(1f)
                    classicSlideX.snapTo(0f)
                    classicSlideX.animateTo(0.12f, tween(90, easing = FastOutSlowInEasing))
                    classicSlideX.animateTo(0f, spring(dampingRatio = 0.64f, stiffness = 500f))
                }
            } else {
                classicLastRewindMs = 0L
                titleScope.launch {
                    classicSlideAlpha.snapTo(1f)
                    classicSlideX.snapTo(0f)
                    launch {
                        classicSlideAlpha.animateTo(0.25f, tween(160, easing = FastOutSlowInEasing))
                    }
                    classicSlideX.animateTo(dir * 0.85f, tween(190, easing = FastOutSlowInEasing))
                    classicSlideX.snapTo(-dir * 0.55f)
                    launch {
                        classicSlideAlpha.animateTo(1f, tween(190, easing = FastOutSlowInEasing))
                    }
                    classicSlideX.animateTo(0f, spring(dampingRatio = 0.82f, stiffness = 460f))
                }
            }
        }
    }
    LaunchedEffect(songId) {
        if (artworkPagerState.currentPage != 1) artworkPagerState.scrollToPage(1)
    }
    val artworkSwipedState = remember { mutableStateOf(false) }
    LaunchedEffect(artworkPagerState) {
        artworkPagerState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) artworkSwipedState.value = true
        }
    }
    LaunchedEffect(artworkPagerState) {
        snapshotFlow { artworkPagerState.settledPage }
            .distinctUntilChanged()
            .collect { page ->
                if (page == 1) return@collect
                if (!artworkSwipedState.value) { artworkPagerState.scrollToPage(1); return@collect }
                artworkSwipedState.value = false
                when (page) {
                    2 -> SongPlayer.swipeNext()
                    0 -> SongPlayer.swipePrevious()
                }
            }
    }

    LaunchedEffect(displayedTrackId, energy.policy.allowCanvas, audioBuffering) {
        playerViewModel.loadCanvas(
            if (energy.policy.allowCanvas && !DataSaver.active &&
                !(DataSaver.metered && isCanvasWifiOnly(context))) displayedTrackId else "",
            allowFetch = !audioBuffering,
        )
    }
    val canvas = playerViewModel.canvasState.value
    val knownCanvas = remember(displayedTrackId) { Graph.api.knownCanvas(displayedTrackId)?.getOrNull() }
    val canvasAllowed = energy.policy.allowCanvas && !DataSaver.active &&
        !(DataSaver.metered && isCanvasWifiOnly(context))
    val canvasUrl = (if (canvas.trackId == displayedTrackId) canvas.url else knownCanvas).takeIf {
        canvasAllowed && displayedTrackId.isNotBlank()
    }
    val canvasShownState = remember(canvasUrl) { mutableStateOf(canvasUrl != null && CanvasPlayer.isReady(canvasUrl)) }
    val canvasOn = canvasUrl != null && canvasShownState.value

    LaunchedEffect(immersiveState.value, canvasUrl, canvasAllowed, displayedTrackId) {
        if (!immersiveState.value || canvasUrl != null || displayedTrackId.isBlank()) return@LaunchedEffect
        withTimeoutOrNull(8000) {
            while (canvasAllowed && Graph.api.knownCanvas(displayedTrackId) == null) delay(250)
        }
        immersiveState.value = false
    }
    val canvasProgress = remember { Animatable(if (canvasOn) 1f else 0f) }
    LaunchedEffect(canvasOn) {
        val target = if (canvasOn) 1f else 0f
        val left = abs(target - canvasProgress.value)
        if (left > 0f) canvasProgress.animateTo(
            target,
            tween((CANVAS_FADE_MS * left).toInt(), easing = FastOutSlowInEasing),
        )
    }

    val mv = MusicVideoController
    DisposableEffect(mv) {
        mv.attachPlayerScreen()
        SongPlayer.refreshLikedIfStale()
        onDispose { mv.detachPlayerScreen() }
    }
    LaunchedEffect(actualTrackId, songTitle, audioBuffering) {
        if (!audioBuffering && MusicVideoPref.on) mv.prepare(actualTrackId, songTitle, songSinger, SongPlayer.getDuration())
    }
    val remote = SongPlayer.activeDevice.value != null
    val readyVideo = mv.state.value as? MusicVideoController.State.Ready
    val videoMatchesTrack = displayedTrackId.isNotBlank() && actualTrackId == displayedTrackId && readyVideo?.trackId == actualTrackId
    val videoReady = videoMatchesTrack && !remote && !audioBuffering && !DataSaver.active && MusicVideoPref.on
    LaunchedEffect(DataSaver.active) {
        if (DataSaver.active && mv.on.value) mv.setOn(false)
    }
    val videoOn = mv.on.value && videoMatchesTrack && !remote && MusicVideoPref.on
    val settled by LocalPageSettled.current
    var mediaReady by remember { mutableStateOf(false) }
    LaunchedEffect(settled) { if (settled) mediaReady = true }
    val showVideo = videoOn && !showLyricsState.value && !mv.fullscreen.value && mediaReady
    LaunchedEffect(mv.state.value, remote, audioBuffering, displayedTrackId) { if (videoReady && !audioBuffering) mv.warm() }

    val pullToClose = rememberPullToDismiss(PlayerSheet.open.value) { PlayerSheet.close() }
    pullToClose.enabled = !showLyricsState.value && !mv.fullscreen.value
    val backdropBrushCache = remember { BackdropBrushCache() }

    return PlayerScreenState(
        songTitle = songTitle,
        songSinger = songSinger,
        songCoverUri = songCoverUri,
        songPlayingState = songPlayingState,
        audioBuffering = audioBuffering,
        adPlaying = adPlaying,
        songId = songId,
        isLiked = isLiked,
        titleScope = titleScope,
        radioActive = radioActive,
        showMenuState = showMenuState,
        showLyricsState = showLyricsState,
        showSavedInState = showSavedInState,
        showDevicesState = showDevicesState,
        showQueueState = showQueueState,
        immersiveState = immersiveState,
        dominantColor = dominantColor,
        backdropColor = backdropColor,
        outgoingBackdrop = outgoingBackdrop,
        blend = blend,
        outgoing = outgoing,
        mixPulse = mixPulse,
        shuffle = shuffle,
        repeat = repeat,
        queueSongs = queueSongs,
        np = np,
        currentTrack = currentTrack,
        displayedTrackId = displayedTrackId,
        frame = frame,
        artworkPagerState = artworkPagerState,
        classicSlideX = classicSlideX,
        classicSlideAlpha = classicSlideAlpha,
        classicStepAnim = classicStepAnim,
        artworkSwipedState = artworkSwipedState,
        canvasUrl = canvasUrl,
        canvasShownState = canvasShownState,
        canvasOn = canvasOn,
        canvasProgress = canvasProgress,
        videoReady = videoReady,
        videoOn = videoOn,
        showVideo = showVideo,
        pullToClose = pullToClose,
        backdropBrushCache = backdropBrushCache,
    )
}
