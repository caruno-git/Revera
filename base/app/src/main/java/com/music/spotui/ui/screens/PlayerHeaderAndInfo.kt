package com.music.spotui.ui.screens

import android.content.Context
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.EditablePlaylists
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.radio.RadioPlayer
import com.music.spotui.ui.components.MinTouch
import com.music.spotui.ui.components.SavedInSheet
import com.music.spotui.ui.components.rememberArtistLineScrolls
import com.music.spotui.ui.components.savedSomewhere
import com.music.spotui.ui.components.titleMarquee
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.navigation.PlayerSheet
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.localAlbumRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** B26: the list the music plays from — the page's own label, else the name the app knows
 *  (the list the play started from), else the album's name. */
internal fun contextDisplayName(np: SongPlayer.NowPlaying, fallbackName: String): String =
    np.contextName.ifBlank { SongPlayer.knownContextName(np.contextUri) }.ifBlank { fallbackName }

/** The list name both the header and the queue sheet show (B26). */
internal fun playerContextName(playerViewModel: PlayerViewModel): String =
    contextDisplayName(SongPlayer.nowPlaying.value, playerViewModel.currentSongAlbum.value)

/** "Playing from <type>" + context name, or the queue (like the official app). */
@Composable
private fun playingFromLabels(np: SongPlayer.NowPlaying, fallbackName: String): Pair<String, String> {
    if (np.provider == "queue") return stringResource(R.string.context_type_description_play_queue) to ""
    val type = np.contextUri.split(":").getOrNull(1).orEmpty()
    val name = contextDisplayName(np, fallbackName)
    return when {
        isLikedContext(np.contextUri) -> stringResource(R.string.context_type_description_collection_your_library) to stringResource(R.string.collection_liked_songs_title)
        type == "playlist" -> stringResource(R.string.context_type_description_playlist) to name
        type == "album" -> stringResource(R.string.context_type_description_album) to name
        type == "artist" -> stringResource(R.string.context_type_description_artist) to name
        type == "show" -> stringResource(R.string.context_type_description_show) to name
        type == "search" -> stringResource(R.string.context_type_description_search) to name
        else -> stringResource(R.string.default_notification_channel_name) to name
    }
}

/** Spotify's uri of the user's Liked Songs: spotify:collection:tracks, or the older spotify:user:<name>:collection (by one artist: ...:artist:<id>). */
private val LIKED_CONTEXT = Regex("spotify:(collection(:tracks)?|user:[^:]+:collection(:artist:[^:]+)?)")

/** Only Liked Songs itself, not another collection (episodes) nor a radio that mentions one. */
private fun isLikedContext(uri: String) = LIKED_CONTEXT.matches(uri)

/**
 * Route of the page the music is playing from (playlist, album, artist, liked); null when there
 * is none to open. A radio (spotify:station:...) has no page of its own: it never falls back to
 * Liked Songs.
 */
private fun contextRoute(np: SongPlayer.NowPlaying): String? {
    val parts = np.contextUri.split(":")
    val id = parts.getOrNull(2).orEmpty()
    val name = contextDisplayName(np, "")
    return when {
        isLikedContext(np.contextUri) -> Routes.Liked.route
        parts.getOrNull(1) == "station" -> null
        parts.getOrNull(1) == "user" && parts.getOrNull(3) == "playlist" && parts.getOrNull(4).orEmpty().isNotBlank() ->
            playlistRoute(parts[4], name)
        parts.getOrNull(1) == "playlist" && id.isNotBlank() -> playlistRoute(id, name)
        parts.getOrNull(1) == "album" && id.isNotBlank() -> albumRoute(name, "", id)
        parts.getOrNull(1) == "artist" && id.isNotBlank() -> artistRoute(name, id)
        else -> null
    }
}

@Composable
fun PlayerTopBar(
    navController: NavController,
    onMenuClick: () -> Unit,
    np: SongPlayer.NowPlaying,
    fallbackName: String = "",
) {
    val (line1, line2) = playingFromLabels(np, fallbackName)
    val route = remember(np) { contextRoute(np) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 9.dp, end = 8.dp, top = 2.5.dp, bottom = 2.5.dp),
    ) {
        Icon(
            modifier = Modifier
                .size(MinTouch)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    PlayerSheet.close()
                }
                .wrapContentSize()
                .size(26.dp),
            imageVector = PlayerIcons.chevronDown,
            tint = Color.White,
            contentDescription = stringResource(R.string.a11y_close_player),
        )

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .weight(1f)
                .padding(start = 1.dp)
                .clickable(
                    enabled = route != null,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { route?.let { navController.navigate(it) } },
        ) {
            Text(
                text = line1,
                color = Color.White,
                fontSize = 12.sp,
                lineHeight = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (line2.isNotBlank()) Text(
                text = line2,
                color = Color.White,
                fontSize = 14.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.titleMarquee(iterations = 3),
            )
        }
        Icon(
            imageVector = Icons.Default.MoreVert,
            tint = Color.White,
            modifier = Modifier
                .size(MinTouch)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onMenuClick() }
                .wrapContentSize()
                .size(24.dp),
            contentDescription = stringResource(R.string.content_description_context_menu),
        )
    }
}

/** Small grey "E" badge for explicit tracks. */
@Composable
fun ExplicitBadge(modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(16.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(Color.White.copy(alpha = 0.65f)),
    ) {
        Text(
            stringResource(R.string.explicit_badge),
            color = Color.Black,
            fontWeight = FontWeight.Bold,
            style = TextStyle(
                fontSize = 10.sp,
                lineHeight = 10.sp,
                platformStyle = PlatformTextStyle(includeFontPadding = false),
                lineHeightStyle = LineHeightStyle(
                    alignment = LineHeightStyle.Alignment.Center,
                    trim = LineHeightStyle.Trim.Both,
                ),
            ),
        )
    }
}

/**
 * Liked = green disc with a check; not liked = outlined plus (official app). [touch]: the square
 * that answers the finger, the glyph centred in it at [size] (a 28 dp target was hard to hit).
 */
@Composable
fun LikeButton(liked: Boolean, size: Dp = 28.dp, touch: Dp = size, onClick: () -> Unit) {
    val scale = remember { Animatable(1f) }
    val firstShown = remember { booleanArrayOf(true) }
    val reduce = rememberReduceMotion()
    LaunchedEffect(liked) {
        if (firstShown[0]) { firstShown[0] = false; return@LaunchedEffect }
        if (reduce) return@LaunchedEffect
        scale.snapTo(0.6f)
        scale.animateTo(1f, spring(dampingRatio = 0.4f, stiffness = 600f))
    }
    val mod = Modifier
        .size(maxOf(size, touch))
        .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
        .clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
        ) { onClick() }
        .wrapContentSize()
        .size(size)
    val disc = animateColorAsState(
        if (liked) AppAccent else Color.Transparent,
        if (reduce) snap() else tween(180),
        label = "likeDisc",
    )
    Box(contentAlignment = Alignment.Center, modifier = mod.drawBehind { drawCircle(disc.value) }) {
        Crossfade(
            liked,
            animationSpec = if (reduce) snap() else tween(180),
            label = "likeGlyph",
        ) { on ->
            if (on) {
                Icon(PlayerIcons.check, contentDescription = stringResource(R.string.remove_from_liked), tint = Color.Black, modifier = Modifier.size(size * 0.7f))
            } else {
                Icon(painterResource(id = R.drawable.ic_add), contentDescription = stringResource(R.string.aligned_curation_context_menu_item_add_to_liked_songs), tint = Color.White, modifier = Modifier.size(size))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlayerInfo(
    songTitle: String,
    songSinger: String,
    explicit: Boolean,
    liked: Boolean,
    onLikeClick: () -> Unit,
    /** The track behind the +: with it, the + opens "Saved in" once the track is saved. */
    likeSong: (() -> SongsModel)? = null,
    onArtistClick: (() -> Unit)? = null,
    /** The artist line with each artist its own tap target (rememberArtistCredit), when known. */
    artistCredit: AnnotatedString? = null,
    onTitleClick: (() -> Unit)? = null,
    /** T4: an ad break is on: what the caller passes is the song from before it, not what plays. */
    adPlaying: Boolean = false,
    /** The words' dip through a crossfade's switch (SongBlend.wordsAlpha), read at draw. */
    wordsAlpha: () -> Float = { 1f },
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 14.dp),
    ) {
        val textAlpha = remember { Animatable(1f) }
        var shownTitle by remember { mutableStateOf(songTitle) }
        LaunchedEffect(songTitle) {
            if (songTitle == shownTitle) return@LaunchedEffect
            shownTitle = songTitle
            textAlpha.snapTo(0f)
            textAlpha.animateTo(1f, tween(200))
        }
        Column(modifier = Modifier.weight(1f).padding(end = 6.dp).graphicsLayer { alpha = textAlpha.value * wordsAlpha() }) {
            Text(
                modifier = Modifier
                    .then(
                        if (onTitleClick != null && !adPlaying) Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onTitleClick() } else Modifier,
                    )
                    .titleMarquee(iterations = 3),
                text = if (adPlaying) stringResource(R.string.ad_playing) else songTitle,
                color = Color.White,
                fontSize = 22.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
            )
            if (!adPlaying) Row(verticalAlignment = Alignment.CenterVertically) {
                if (explicit) {
                    ExplicitBadge()
                    Spacer(modifier = Modifier.width(6.dp))
                }
                val scrolls = rememberArtistLineScrolls(songSinger)
                Text(
                    text = artistCredit?.takeIf { !scrolls.value } ?: AnnotatedString(songSinger),
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { if (it.hasVisualOverflow) scrolls.value = true },
                    modifier = (if (onArtistClick != null) Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onArtistClick() } else Modifier).titleMarquee(enabled = scrolls.value, iterations = 3),
                )
            }
        }
        if (!adPlaying && SongPlayer.canLike) {
            if (likeSong != null) AddButton(song = likeSong, liked = liked, touch = MinTouch, onLike = onLikeClick)
            else LikeButton(liked = liked, touch = MinTouch, onClick = onLikeClick)
        }
    }
}

/**
 * Opens the album of the track shown in either player. A device file uses its MediaStore album.
 * For catalogue music, look up the album by track ID or name if the player has no album ID.
 */
fun openNowPlayingAlbum(
    playerViewModel: PlayerViewModel,
    singer: String,
    scope: CoroutineScope,
    outgoingTrack: LocalTrack? = null,
    navigate: (String) -> Unit,
) {
    val track = outgoingTrack ?: if (LocalPlayer.active.value) LocalPlayer.current()?.takeIf {
        SongPlayer.nowPlaying.value.uri == "local:${it.id}"
    } else null
    if (track != null && track.uri.scheme == "content" && track.uri.authority == MediaStore.AUTHORITY) {
        scope.launch { navigate(indexedLocalAlbumRoute(Graph.app, track)) }
        return
    }
    val song = nowPlayingSong(playerViewModel)
    val albumId = song.albumId
    val albumName = playerViewModel.currentSongAlbum.value.ifBlank { song.album }
    val resolvedSinger = singer.ifBlank { song.singer }
    if (albumId.isNotBlank()) { navigate(albumRoute(albumName, resolvedSinger, albumId)); return }
    val trackId = SongPlayer.currentTrackId
    scope.launch {
        val resolved = if (trackId.isBlank()) "" else withContext(Dispatchers.IO) {
            runCatching { MyspotiRuntime.api.catalog.track("spotify:track:$trackId").album?.uri }
                .getOrNull()?.substringAfterLast(":").orEmpty()
        }
        if (resolved.isNotBlank() || albumName.isNotBlank()) navigate(albumRoute(albumName, resolvedSinger, resolved))
    }
}

/** Older local playlist entries keep the file URI but may lack its indexed album fields. */
private suspend fun indexedLocalAlbumRoute(context: Context, track: LocalTrack): String {
    val indexed = if (track.albumId > 0) track
    else LocalMusic.tracks(context).firstOrNull { it.uri == track.uri } ?: track
    return localAlbumRoute(indexed)
}

/** The track that plays, as Spotify reports it (the local queue may not have it). */
fun nowPlayingSong(playerViewModel: PlayerViewModel): SongsModel {
    val np = SongPlayer.nowPlaying.value
    val songId = playerViewModel.currentSongId.value
    val known = playerViewModel.queue.value.firstOrNull { it.id == songId }
        ?: SongPlayer.engineQueue.value.current?.takeIf { it.url.removePrefix("catalog:") == np.uri }
    return SongsModel(
        id = songId,
        title = playerViewModel.currentSongTitle.value,
        album = known?.album?.ifBlank { null } ?: playerViewModel.currentSongAlbum.value,
        singer = playerViewModel.currentSongSinger.value,
        coverUri = playerViewModel.currentSongCoverUri.value,
        url = known?.url?.ifBlank { null } ?: np.uri.let { if (it.startsWith("ytmusic:")) "catalog:$it" else it.removePrefix("spotify:") },
        spotifyTrackId = SongPlayer.currentTrackId,
        explicit = np.explicit,
        albumId = if (np.albumUri.startsWith("ytmusic:")) np.albumUri else np.albumUri.substringAfterLast(":", "").ifBlank { known?.albumId.orEmpty() },
        artistIds = known?.artistIds.orEmpty(),
    )
}

/**
 * The + of a track, as in the official app: a first tap saves it in Liked Songs; once
 * saved (green check), a tap opens "Saved in" to add it to playlists or remove it.
 */
@Composable
fun AddButton(song: () -> SongsModel, liked: Boolean, size: Dp = 28.dp, touch: Dp = size, onLike: () -> Unit) {
    if (RadioPlayer.isActive()) {
        LikeButton(liked = RadioPlayer.likedOr(liked), size = size, touch = touch) { onLike() }
        return
    }
    val context = LocalContext.current
    var savedIn by remember { mutableStateOf<SongsModel?>(null) }
    savedIn?.let { s ->
        SavedInSheet(song = s, context = context, onDismiss = { savedIn = null })
    }
    val current = song()
    val contextUri = SongPlayer.nowPlaying.value.contextUri
    val inOwnList by produceState(false, contextUri) {
        value = contextUri.startsWith("spotify:playlist:") &&
            contextUri.substringAfterLast(':') in EditablePlaylists.ids()
    }
    val fromList = SongPlayer.nowPlaying.value.provider.let { it.isBlank() || it == "context" }
    val saved = savedSomewhere(
        liked = liked,
        isRecommendation = SmartShuffle.isRecommendation(current.spotifyTrackId),
        isPlayingTrack = current.spotifyTrackId.isNotBlank() && current.spotifyTrackId == SongPlayer.currentTrackId,
        playingFromOwnList = inOwnList,
        fromList = fromList,
    )
    if (SmartShuffle.isRecommendation(current.spotifyTrackId)) {
        Icon(
            Icons.Outlined.AddCircleOutline,
            contentDescription = stringResource(R.string.smart_shuffle_add),
            tint = Color.White,
            modifier = Modifier.size(maxOf(size, touch)).clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { SmartShuffle.keep(context, current) }.wrapContentSize().size(size).clip(CircleShape),
        )
        return
    }
    LikeButton(liked = saved, size = size, touch = touch) {
        if (saved) savedIn = song() else {
            onLike()
            Toast.makeText(context, context.getString(R.string.snackbar_added_to_liked_songs), Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * Glyphs drawn to look like the official player's (outlined, round-capped strokes). Material's
 * own repeat / queue / check differ in shape, and the app may not ship Spotify's artwork.
 */
internal object PlayerIcons {
    private fun stroked(name: String, w: Float = 2f, build: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = w,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = build,
            )
        }.build()

    val chevronDown: ImageVector = stroked("chevronDown", 1.8f) {
        moveTo(4f, 8.5f); lineTo(12f, 16.5f); lineTo(20f, 8.5f)
    }
    val check: ImageVector = stroked("check", 3f) {
        moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19f, 7f)
    }
    private fun PathBuilder.loop() {
        moveTo(3f, 12f); verticalLineTo(9f); arcTo(4f, 4f, 0f, false, true, 7f, 5f)
        horizontalLineTo(17f); arcTo(4f, 4f, 0f, false, true, 21f, 9f)
        verticalLineTo(12f); arcTo(4f, 4f, 0f, false, true, 17f, 16f)
        horizontalLineTo(8f)
        moveTo(11f, 12.5f); lineTo(7.5f, 16f); lineTo(11f, 19.5f)
    }
    val repeat: ImageVector = stroked("repeat") { loop() }
    val repeatOne: ImageVector = stroked("repeatOne") {
        loop()
        moveTo(10.5f, 8.8f); lineTo(12.5f, 7.8f); verticalLineTo(13f)
    }
    val device: ImageVector = stroked("device") {
        moveTo(6f, 5f); horizontalLineTo(18f); arcTo(1.5f, 1.5f, 0f, false, true, 19.5f, 6.5f)
        verticalLineTo(14f); arcTo(1.5f, 1.5f, 0f, false, true, 18f, 15.5f)
        horizontalLineTo(6f); arcTo(1.5f, 1.5f, 0f, false, true, 4.5f, 14f)
        verticalLineTo(6.5f); arcTo(1.5f, 1.5f, 0f, false, true, 6f, 5f)
        moveTo(3f, 19.5f); horizontalLineTo(21f)
    }
    val queue: ImageVector = stroked("queue", 1.8f) {
        moveTo(8.5f, 5f); horizontalLineTo(15.5f)
        moveTo(4.5f, 10f); horizontalLineTo(19.5f)
        moveTo(4.5f, 14.5f); horizontalLineTo(19.5f)
        moveTo(4.5f, 19f); horizontalLineTo(19.5f)
    }
}
