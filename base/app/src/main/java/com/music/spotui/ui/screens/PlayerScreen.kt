package com.music.spotui.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.music.spotui.data.preferences.PlayerLyricsCardPref
import com.music.spotui.radio.RadioPlayer
import com.music.spotui.ui.components.DevicesSheet
import com.music.spotui.ui.components.QueueSheet
import com.music.spotui.ui.components.SavedInSheet
import com.music.spotui.ui.components.mixSqueeze
import com.music.spotui.ui.components.mixWave
import com.music.spotui.ui.components.windowSize
import com.music.spotui.ui.navigation.LocalPlayerReveal
import com.music.spotui.ui.viewmodel.LyricsViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.video.MusicVideoController

@Composable
fun PlayerScreen(navController: NavController) {
    val playerViewModel: PlayerViewModel = viewModel()
    val context = LocalContext.current
    val state = rememberPlayerScreenState(playerViewModel, context)
    val mv = MusicVideoController

    if (state.showDevices) DevicesSheet { state.showDevices = false }
    if (state.showQueue) QueueSheet(
        contextName = playerContextName(playerViewModel),
        onDismiss = { state.showQueue = false },
    )

    BackHandler(enabled = state.showLyrics) {
        state.showLyrics = false
    }
    BackHandler(enabled = state.immersive && !state.showLyrics) {
        state.immersive = false
    }

    if (state.showMenu) {
        PlayerOptionsSheet(
            navController = navController,
            playerViewModel = playerViewModel,
            context = context,
            onDismiss = { state.showMenu = false },
            onOpenQueue = { state.showQueue = true },
        )
    }

    if (state.showSavedIn) {
        playerViewModel.queue.value.firstOrNull { it.id == state.songId }?.let { track ->
            SavedInSheet(
                song = track,
                context = context,
                onDismiss = { state.showSavedIn = false },
                onLikedChanged = { state.isLiked.value = it },
            )
        } ?: run { state.showSavedIn = false }
    }

    BoxWithConstraints(
        modifier = Modifier
            .graphicsLayer { translationY = state.pullToClose.offset }
            .fillMaxSize()
            .drawBehind {
                val top = state.blend?.let { lerp(state.outgoingBackdrop, state.backdropColor, it.progress()) } ?: state.backdropColor
                drawRect(state.backdropBrushCache.get(top))
            },
    ) {
        val pageHeight = maxHeight
        val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val lyricsState = rememberLyricsState(
            viewModel<LyricsViewModel>(),
            state.songTitle,
            state.songSinger,
            hold = state.outgoing != null,
        )
        val shortWindow = windowSize().heightDp < SHORT_PLAYER_DP
        val lyricsPeek = if (!PlayerLyricsCardPref.shown) 0
        else if (shortWindow) SHORT_PLAYER_PEEK_DP else PLAYER_PEEK_DP
        val pillAboveTitle = state.canvasUrl != null && !state.videoOn

        if (state.canvasUrl != null && !state.videoOn) {
            CanvasVideo(
                url = state.canvasUrl,
                onFirstFrame = { state.canvasShown = true },
                playing = state.songPlayingState && !state.showLyrics && !state.audioBuffering,
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = state.canvasProgress.value },
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = state.canvasProgress.value * if (state.immersive) 0.35f else 1f }
                    .background(CANVAS_SCRIM_BRUSH),
            )
        }

        val reveal = LocalPlayerReveal.current
        val revealShift = with(LocalDensity.current) { 24.dp.toPx() }
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { val r = reveal(); alpha = r; translationY = (1f - r) * revealShift }
                .mixSqueeze(state.mixPulse)
                .mixWave(state.mixPulse, Color.White, Offset(0.5f, 0.3f))
                .nestedScroll(state.pullToClose.connection)
                .statusBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item(key = "player_main", contentType = "player_main") {
                BoxWithConstraints(
                    modifier = (if (state.immersive) Modifier.fillParentMaxHeight()
                    else Modifier.height((pageHeight - statusTop - lyricsPeek.dp).coerceAtLeast(300.dp))).fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    val twoPane = !state.immersive && windowSize().playerSideBySide(maxWidth, maxHeight, minWidth = 600.dp)
                    val contentWidth = if (twoPane) ((maxWidth - 72.dp) / 2).coerceIn(0.dp, 560.dp)
                    else maxWidth.coerceAtMost(520.dp)
                    val screenHeight = LocalConfiguration.current.screenHeightDp.dp

                    val topBar: @Composable () -> Unit = {
                        if (!state.immersive) {
                            PlayerTopBar(
                                navController = navController,
                                onMenuClick = { state.showMenu = true },
                                np = state.np,
                                fallbackName = playerViewModel.currentSongAlbum.value,
                            )
                            Spacer(modifier = Modifier.height(if (shortWindow) 4.dp else 14.dp))
                        }
                    }

                    if (twoPane) {
                        Column(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth()
                                .navigationBarsPadding(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(Modifier.width(contentWidth * 2 + 72.dp)) { Column { topBar() } }
                            Row(
                                modifier = Modifier.fillMaxWidth().weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(72.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PlayerMediaArea(
                                    state = state,
                                    contentWidth = contentWidth,
                                    screenHeight = screenHeight,
                                    pillAboveTitle = pillAboveTitle,
                                    modifier = Modifier.width(contentWidth).fillMaxHeight(),
                                    alignment = Alignment.Center,
                                )
                                Column(
                                    Modifier.width(contentWidth).verticalScroll(rememberScrollState()),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    PlayerControlsSection(
                                        state = state,
                                        navController = navController,
                                        playerViewModel = playerViewModel,
                                        context = context,
                                        lyricsState = lyricsState,
                                        pillAboveTitle = pillAboveTitle,
                                        shortWindow = shortWindow,
                                    )
                                }
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxHeight()
                                .width(contentWidth)
                                .navigationBarsPadding(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            topBar()
                            PlayerMediaArea(
                                state = state,
                                contentWidth = contentWidth,
                                screenHeight = screenHeight,
                                pillAboveTitle = pillAboveTitle,
                                modifier = if (state.immersive) Modifier else Modifier.fillMaxWidth().weight(1f),
                                alignment = Alignment.TopCenter,
                            )
                            PlayerControlsSection(
                                state = state,
                                navController = navController,
                                playerViewModel = playerViewModel,
                                context = context,
                                lyricsState = lyricsState,
                                pillAboveTitle = pillAboveTitle,
                                shortWindow = shortWindow,
                            )
                        }
                    }
                }
            }

            if (!state.immersive && lyricsState is LyricsViewModel.State.Loaded &&
                !state.audioBuffering && !state.adPlaying && PlayerLyricsCardPref.shown
            ) {
                item(key = "inline_lyrics", contentType = "inline_lyrics") {
                    InlineLyrics(
                        title = state.songTitle,
                        artist = state.songSinger,
                        album = playerViewModel.currentSongAlbum.value,
                        accentColor = state.dominantColor,
                        onExpand = { if (!state.radioActive) state.showLyrics = true },
                    )
                }
            }
        }

        if (state.immersive) {
            PlayerImmersiveStrip(
                modifier = Modifier.align(Alignment.BottomCenter),
                coverUri = state.songCoverUri,
                title = state.songTitle,
                artists = state.songSinger,
                liked = RadioPlayer.likedOr(state.isLiked.value),
                onLike = { playerViewModel.updateLikeState(!RadioPlayer.likedOr(state.isLiked.value)) },
                fraction = {
                    state.frame.value
                    val d = mv.duration()
                    if (d > 0) (mv.position().toFloat() / d).coerceIn(0f, 1f) else 0f
                },
            )
        }

        LyricsOverlay(
            visible = state.showLyrics,
            title = state.songTitle,
            artist = state.songSinger,
            album = playerViewModel.currentSongAlbum.value,
            accentColor = state.dominantColor,
            onClose = { state.showLyrics = false },
        )

        if (state.videoOn && mv.fullscreen.value) PlayerVideoFullscreen()
    }
}
