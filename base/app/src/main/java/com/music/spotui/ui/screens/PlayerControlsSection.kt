package com.music.spotui.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.PlayerLyricsCardPref
import com.music.spotui.di.SongPlayer
import com.music.spotui.extensions.ExtensionPlayerButtons
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.MirrorIndicator
import com.music.spotui.radio.RadioPlayer
import com.music.spotui.ui.components.ArtistChooser
import com.music.spotui.ui.components.MinTouch
import com.music.spotui.ui.components.PlayPauseIcon
import com.music.spotui.ui.components.PlaybackSpeedNote
import com.music.spotui.ui.components.RepeatIcons
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.components.rememberArtistCredit
import com.music.spotui.ui.immersive.player.CurrentLyricLine
import com.music.spotui.ui.immersive.player.PlayerTimeLabels
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.viewmodel.LyricsViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.video.MusicVideoController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
internal fun ColumnScope.PlayerControlsSection(
    state: PlayerScreenState,
    navController: NavController,
    playerViewModel: PlayerViewModel,
    context: Context,
    lyricsState: LyricsViewModel.State,
    pillAboveTitle: Boolean,
    shortWindow: Boolean,
) {
    if (state.immersive) return
    val mv = MusicVideoController

    VideoSwitchPillSlot(
        show = state.videoReady || state.videoOn,
        pillAboveTitle = pillAboveTitle,
        videoOn = state.videoOn,
        shortWindow = shortWindow,
    )

    if (PlayerLyricsCardPref.shown && !state.adPlaying) {
        CurrentLyricLine(
            lyricsState = lyricsState,
            playing = state.songPlayingState && !state.audioBuffering,
            position = { state.blend?.takeIf { state.outgoing != null }?.positionMs() ?: mv.position() },
            onOpenLyrics = { if (!state.radioActive) state.showLyrics = true },
            modifier = Modifier.padding(horizontal = 24.dp),
            visible = !state.showLyrics,
        )
    }

    PlayerInfo(
        songTitle = state.outgoing?.title ?: state.songTitle,
        songSinger = state.outgoing?.artist ?: state.songSinger,
        wordsAlpha = { state.blend?.wordsAlpha() ?: 1f },
        explicit = state.outgoing == null && (state.np.explicit || state.currentTrack?.explicit == true),
        liked = RadioPlayer.likedOr(state.isLiked.value),
        onLikeClick = { playerViewModel.updateLikeState(!RadioPlayer.likedOr(state.isLiked.value)) },
        likeSong = { nowPlayingSong(playerViewModel) },
        adPlaying = state.adPlaying,
        onTitleClick = {
            openNowPlayingAlbum(playerViewModel, state.songSinger, state.titleScope, state.outgoing?.track) {
                navController.navigate(it)
            }
        },
        onArtistClick = {
            playerViewModel.goToArtist(SongPlayer.currentTrackId, state.songSinger) { route ->
                navController.navigate(route)
            }
        },
        artistCredit = rememberArtistCredit(state.displayedTrackId, state.outgoing?.artist ?: state.songSinger, Color.White.copy(alpha = 0.7f)) { a ->
            navController.navigate(ArtistChooser.routeOf(a))
        },
    )

    var isDragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val duration = state.outgoing?.durationMs ?: mv.duration()
    val outgoingAt = state.blend?.takeIf { state.outgoing != null }
    SpotifySeekBar(
        fraction = {
            state.frame.value
            if (isDragging) dragValue else {
                val d = if (outgoingAt != null) duration else mv.duration()
                val at = outgoingAt?.positionMs() ?: mv.position()
                if (d > 0) (at.toFloat() / d).coerceIn(0f, 1f) else 0f
            }
        },
        onDrag = { isDragging = true; dragValue = it },
        onRelease = {
            val target = (dragValue * mv.duration()).toLong()
            mv.seekTo(target)
            isDragging = false
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .padding(top = if (shortWindow) 6.dp else 11.dp),
    )
    PlayerTimeLabels(Modifier.padding(horizontal = 24.dp)) {
        ElapsedLabel(
            playing = state.songPlayingState,
            override = if (isDragging) (dragValue * duration).toLong() else null,
            position = outgoingAt?.let { o -> { o.positionMs() } } ?: mv::position,
        ) {
            playerViewModel.formatDuration(it)
        }
        Text(
            text = playerViewModel.formatDuration(duration.coerceAtLeast(0)),
            color = Color.White.copy(alpha = 0.7f),
            fontSize = 13.sp,
            lineHeight = 14.sp,
        )
    }

    PlaybackSpeedNote(
        Color.White.copy(alpha = 0.8f),
        AppAccent,
        Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp),
    )
    PlayerFull(
        state.songPlayingState,
        playerViewModel,
        context,
        state.shuffle,
        state.repeat,
        state.queueSongs,
        compact = shortWindow,
        onStepAnim = state.classicStepAnim,
    )

    PlayerConnectRow(
        context = context,
        title = state.songTitle,
        artist = state.songSinger,
        coverUri = state.songCoverUri,
        onDevices = { state.showDevices = true },
        onQueue = { state.showQueue = true },
        queueEnabled = !state.radioActive,
    )
    val extTrack = remember(state.songTitle, state.songSinger) { Extensions.currentTrack() }
    MirrorIndicator()
    ExtensionPlayerButtons(extTrack)
    Spacer(modifier = Modifier.height(4.dp))
}

/** Elapsed time text with its own ticker (doesn't recompose the whole player). */
@Composable
internal fun ElapsedLabel(playing: Boolean, override: Long?, position: () -> Long, format: (Long) -> String) {
    val mv = MusicVideoController
    val at by rememberUpdatedState(position)
    var now by remember { mutableLongStateOf(position()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(playing, mv.on.value, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = at()
                if (!playing) break
                delay(250L)
            }
        }
    }
    LaunchedEffect(override, position) { if (override == null) now = position() }
    Text(text = format(override ?: now), color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp, lineHeight = 14.sp)
}

/** Thin Spotify-style seek bar: 2dp track, small white thumb, drag to scrub. */
@Composable
fun SpotifySeekBar(
    fraction: () -> Float,
    onDrag: (Float) -> Unit,
    onRelease: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val widthPx = remember { floatArrayOf(1f) }
    val seekDescription = stringResource(R.string.playback_seek_description)
    val semanticProgress = remember(fraction) {
        derivedStateOf {
            val value = fraction()
            if (value.isFinite()) (value.coerceIn(0f, 1f) * 100f).roundToInt() / 100f else 0f
        }
    }
    Canvas(
        modifier = modifier
            .height(24.dp)
            .graphicsLayer()
            .semantics {
                contentDescription = seekDescription
                progressBarRangeInfo = ProgressBarRangeInfo(semanticProgress.value, 0f..1f)
                setProgress { requested ->
                    if (!requested.isFinite()) return@setProgress false
                    onDrag(requested.coerceIn(0f, 1f))
                    onRelease()
                    true
                }
            }
            .onSizeChanged { widthPx[0] = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(Unit) {
                detectTapGestures { o -> onDrag((o.x / widthPx[0]).coerceIn(0f, 1f)); onRelease() }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> onDrag((o.x / widthPx[0]).coerceIn(0f, 1f)) },
                    onDragEnd = { onRelease() },
                    onDragCancel = { onRelease() },
                ) { change, _ ->
                    change.consume()
                    onDrag((change.position.x / widthPx[0]).coerceIn(0f, 1f))
                }
            },
    ) {
        val y = size.height / 2
        val track = 2.dp.toPx()
        val f = fraction().coerceIn(0f, 1f)
        drawLine(Color.White.copy(alpha = 0.3f), Offset(0f, y), Offset(size.width, y), track, StrokeCap.Round)
        drawLine(Color.White, Offset(0f, y), Offset(size.width * f, y), track, StrokeCap.Round)
        drawCircle(Color.White, radius = 5.dp.toPx(), center = Offset(size.width * f, y))
    }
}

@Composable
fun PlayerFull(
    songPlayingState: Boolean,
    playerViewModel: PlayerViewModel,
    context: Context,
    shuffle: Boolean,
    repeat: Boolean,
    queueSongs: List<SongsModel>,
    compact: Boolean = false,
    onStepAnim: (Int) -> Unit = {},
) {
    val smartOn = SmartShuffle.on.value != null && SmartShuffle.on.value == SongPlayer.nowPlaying.value.contextUri
    val smartScope = rememberCoroutineScope()
    val prevKickX = remember { Animatable(0f) }
    val nextKickX = remember { Animatable(0f) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = if (compact) 8.dp else 18.dp, bottom = if (compact) 4.dp else 18.dp)
            .height(64.dp),
    ) {
        Icon(
            modifier = Modifier
                .size(MinTouch)
                .pressable {
                    val ctx = SongPlayer.nowPlaying.value.contextUri
                    when {
                        smartOn -> { SmartShuffle.on.value = null; playerViewModel.updateShuffleState(false) }
                        shuffle && SmartShuffle.canPlay(ctx) -> {
                            SmartShuffle.on.value = ctx
                            Toast.makeText(context, context.getString(R.string.smart_shuffle_on), Toast.LENGTH_SHORT).show()
                            smartScope.launch {
                                if (!SmartShuffle.startFor(ctx)) {
                                    SmartShuffle.on.value = null
                                    Toast.makeText(context, context.getString(R.string.page_load_failed), Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                        else -> playerViewModel.updateShuffleState(!shuffle)
                    }
                }
                .wrapContentSize()
                .size(28.dp)
                .drawWithContent {
                    drawContent()
                    if (shuffle || smartOn) drawCircle(
                        AppAccent,
                        radius = 2.dp.toPx(),
                        center = Offset(size.width / 2, size.height + 7.dp.toPx()),
                    )
                },
            tint = if (shuffle || smartOn) AppAccent else Color.White,
            painter = painterResource(id = if (smartOn) R.drawable.ic_shuffle_smart_active else R.drawable.ic_player_shuffle),
            contentDescription = stringResource(
                when {
                    smartOn -> R.string.notif_shuffle_disable_smart
                    shuffle -> R.string.notif_shuffle_disable
                    else -> R.string.notif_shuffle_enable
                },
            ),
        )

        Icon(
            modifier = Modifier
                .size(MinTouch)
                .pressable {
                    smartScope.launch {
                        prevKickX.snapTo(0f)
                        prevKickX.animateTo(-7f, tween(85, easing = FastOutSlowInEasing))
                        prevKickX.animateTo(0f, spring(dampingRatio = 0.52f, stiffness = 520f))
                    }
                    onStepAnim(1)
                    playerViewModel.playPreviousSong(queueSongs, context)
                }
                .wrapContentSize()
                .size(40.dp)
                .graphicsLayer { translationX = prevKickX.value.dp.toPx() },
            tint = Color.White,
            painter = painterResource(id = R.drawable.ic_player_back),
            contentDescription = stringResource(R.string.np_content_desc_prev),
        )

        Box(
            modifier = Modifier
                .requiredSize(64.dp)
                .pressable(pressedScale = 0.92f) {
                    val nextPlaying = !songPlayingState
                    if (songPlayingState) SongPlayer.pause() else SongPlayer.play()
                    playerViewModel.updateSongState(
                        playerViewModel.currentSongCoverUri.value,
                        playerViewModel.currentSongTitle.value,
                        playerViewModel.currentSongSinger.value,
                        nextPlaying,
                        playerViewModel.currentSongId.value,
                        playerViewModel.currentSongIndex.value,
                        playerViewModel.currentSongAlbum.value,
                    )
                }
                .clip(CircleShape)
                .background(Color.White),
            contentAlignment = Alignment.Center,
        ) {
            PlayPauseIcon(
                modifier = Modifier.size(36.dp),
                tint = Color.Black,
                playing = songPlayingState,
                contentDescription = stringResource(if (songPlayingState) R.string.notif_action_pause else R.string.notif_action_play),
            )
        }

        Icon(
            modifier = Modifier
                .size(MinTouch)
                .pressable {
                    smartScope.launch {
                        nextKickX.snapTo(0f)
                        nextKickX.animateTo(7f, tween(85, easing = FastOutSlowInEasing))
                        nextKickX.animateTo(0f, spring(dampingRatio = 0.52f, stiffness = 520f))
                    }
                    onStepAnim(-1)
                    playerViewModel.playNextSongs(queueSongs, context)
                }
                .wrapContentSize()
                .size(40.dp)
                .graphicsLayer { translationX = nextKickX.value.dp.toPx() },
            tint = Color.White,
            painter = painterResource(id = R.drawable.ic_player_skip),
            contentDescription = stringResource(R.string.np_content_desc_next),
        )

        Icon(
            modifier = Modifier
                .size(MinTouch)
                .pressable { SongPlayer.cycleRepeat() }
                .wrapContentSize()
                .size(28.dp),
            tint = if (repeat) AppAccent else Color.White,
            imageVector = when (SongPlayer.repeatMode.value) {
                2 -> PlayerIcons.repeatOne
                3 -> RepeatIcons.once
                else -> PlayerIcons.repeat
            },
            contentDescription = when (SongPlayer.repeatMode.value) {
                1 -> stringResource(R.string.repeat_on)
                2 -> stringResource(R.string.repeat_one)
                3 -> stringResource(R.string.repeat_once)
                else -> stringResource(R.string.repeat_off)
            },
        )
    }
}
