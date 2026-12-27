package com.music.spotui.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import app.myspoti.extensions.Artwork
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.api.LikedGenre
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.catalog.CatalogRuntime
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineStatus
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.HeaderFontPref
import com.music.spotui.di.Haptics
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.DownloadAsk
import com.music.spotui.ui.components.DownloadListButton
import com.music.spotui.ui.components.FitText
import com.music.spotui.ui.components.MinTouch
import com.music.spotui.ui.components.Motion
import com.music.spotui.ui.components.PageArtworkTitle
import com.music.spotui.ui.components.PlayPauseIcon
import com.music.spotui.ui.components.ProfileAvatar
import com.music.spotui.ui.components.ShareTarget
import com.music.spotui.ui.components.SpotifyCode
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.components.rememberLinkedText
import com.music.spotui.ui.components.rememberPageArtwork
import com.music.spotui.ui.components.wideClickable
import com.music.spotui.ui.components.windowSize
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.profileRoute
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import com.music.spotui.ui.viewmodel.PlayerViewModel

@OptIn(ExperimentalGlideComposeApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun ContextHeader(
    navController: NavController,
    vm: ContextViewModel,
    playerVm: PlayerViewModel,
    context: Context,
    p: ContextPageModel,
    headerBg: Brush,
    ownPlaylist: Boolean,
    contextSaved: Boolean,
    findable: Boolean,
    all: List<SongsModel>,
    playTracks: List<SongsModel>,
    sort: TrackOrder,
    onSort: (TrackOrder) -> Unit,
    canMove: Boolean,
    moving: Boolean,
    onToggleMoving: () -> Unit,
    shuffle: Boolean,
    isThisContext: Boolean,
    playing: Boolean,
    currentSongId: Int,
    selectedGenre: LikedGenre?,
    playedGenre: LikedGenre?,
    onPlayGenreSong: (SongsModel) -> Unit,
    onOpenAddSongs: () -> Unit,
    onAskRemoveDownloads: () -> Unit,
    onOpenPlaylistMenu: () -> Unit,
    onOpenAlbumMenu: () -> Unit,
    onAskLeave: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(headerBg)
            .statusBarsPadding(),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .padding(12.dp)
                .wideClickable { navController.navigateUp() }
                .size(40.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.35f)),
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.accessibility_navigate_back), tint = AppText)
        }

        val window = windowSize()
        val coverShape = RoundedCornerShape(4.dp)
        val cover: @Composable (Dp) -> Unit = { side ->
            if (p.type == "liked" || p.type == "liked-artist") LikedCover(Modifier.size(side).shadow(16.dp, coverShape))
            else GlideImage(
                model = p.coverUri,
                contentDescription = "",
                contentScale = ContentScale.Crop,
                failure = placeholder(R.drawable.placeholder),
                modifier = Modifier
                    .size(side)
                    .shadow(16.dp, coverShape)
                    .clip(coverShape),
            )
        }

        val details: @Composable () -> Unit = {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                val albumLogo = if (p.type == "album") rememberPageArtwork(Artwork.ALBUM_LOGO, p.uri, p.name, p.ownerName) else null
                PageArtworkTitle(albumLogo, p.name) {
                    FitText(
                        p.name,
                        fontSize = 26.sp,
                        minSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        fontFamily = if (p.type == "album") HeaderFontPref.family(HeaderFontPref.Kind.ALBUM) else null,
                    )
                }
                if (p.description.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        rememberLinkedText(p.description, AppAccent),
                        color = AppText.copy(alpha = 0.7f),
                        fontSize = 14.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val crew = vm.members.value
                if (crew.size > 1) {
                    Spacer(Modifier.height(10.dp))
                    var showMembers by remember { mutableStateOf(false) }
                    if (showMembers) MembersSheet(
                        members = crew,
                        navController = navController,
                        ownPlaylist = ownPlaylist,
                        me = ProfileCache.id,
                        canLeave = p.canLeave,
                        onChange = { m, collaborator ->
                            vm.changeMember(p, m, collaborator) { ok ->
                                if (!ok) Toast.makeText(context, R.string.playlist_change_refused, Toast.LENGTH_SHORT).show()
                            }
                        },
                        onLeave = { showMembers = false; onAskLeave() },
                    ) { showMembers = false }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.pressable(0.96f) { showMembers = true }) {
                        Box(Modifier.width((24 + 16 * (crew.size.coerceAtMost(4) - 1)).dp).height(24.dp)) {
                            crew.take(4).forEachIndexed { n, m ->
                                Box(Modifier.padding(start = (16 * n).dp).size(24.dp).clip(CircleShape).background(tone(0xFF121212)).padding(1.dp)) {
                                    ProfileAvatar(m.imageUrl, m.name, 22.dp)
                                }
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (crew.size <= 2) crew.joinToString(", ") { it.name }
                            else stringResource(R.string.playlist_members_more, crew.first().name, crew.size - 1),
                            color = AppText,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else if (p.ownerName.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.pressable(0.96f) {
                            if (p.ownerUri.startsWith("spotify:artist:")) {
                                navController.navigate(artistRoute(p.ownerName.substringBefore(",").trim(), p.ownerUri.substringAfterLast(":")))
                            } else if (CatalogRuntime.isCatalogUri(p.ownerUri)) {
                                navController.navigate(artistRoute(p.ownerName.substringBefore(",").trim(), p.ownerUri))
                            } else if (p.ownerUri.startsWith("spotify:user:")) {
                                navController.navigate(profileRoute(p.ownerUri.substringAfterLast(":"), p.ownerName))
                            }
                        },
                    ) {
                        if (p.ownerAvatar.isNotBlank()) {
                            GlideImage(
                                model = p.ownerAvatar,
                                contentDescription = "",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(24.dp).clip(CircleShape),
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(p.ownerName, color = AppText, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (p.metaLine.isNotBlank() || p.explicit) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (p.explicit && p.type == "album") {
                            ExplicitBadge()
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(p.metaLine, color = AppText.copy(alpha = 0.7f), fontSize = 13.sp)
                    }
                }
            }
        }

        val actions: @Composable () -> Unit = {
            val addFirst = p.type == "playlist" && vm.editableContext.value && !p.isBlend
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = if (addFirst) 10.dp else 6.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
            ) {
                FlowRow(modifier = Modifier.weight(1f)) {
                    if (addFirst) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(end = 4.dp).size(MinTouch)
                                .pressable(0.9f) { onOpenAddSongs() }
                                .wrapContentSize().size(36.dp).clip(CircleShape).background(AppText.copy(alpha = 0.12f)),
                        ) {
                            Icon(Icons.Default.Add, contentDescription = stringResource(R.string.add_songs_title), tint = AppText, modifier = Modifier.size(24.dp))
                        }
                    }
                    val onSpotify = !CatalogRuntime.isCatalogUri(p.uri)
                    if (onSpotify && p.type != "liked" && !(p.type == "playlist" && ownPlaylist)) {
                        LikeButton(liked = SongPlayer.library[p.uri] ?: contextSaved, size = 28.dp, touch = MinTouch) { vm.toggleContextSaved(p) }
                    }
                    val ids = remember(p.tracks) { p.tracks.map { it.spotifyTrackId }.filter { it.isNotBlank() }.distinct() }
                    val downloadedCount = p.tracks.distinctBy { it.spotifyTrackId }.count { song ->
                        val id = song.spotifyTrackId
                        id.isNotBlank() && (
                            OfflineStore.playbackStatus(song) == OfflineStatus.Done ||
                                OfflineStore.status[id] is OfflineStatus.Unavailable
                            )
                    }
                    val busy = ids.any {
                        val st = OfflineStore.status[it]
                        st == OfflineStatus.Queued || st is OfflineStatus.Downloading
                    }
                    val listKept = OfflineCollections.isDownloaded(p.uri)
                    LaunchedEffect(listKept, p.complete, p.tracks.size) { if (listKept && p.complete) OfflineCollections.sync(p) }
                    if (onSpotify) DownloadListButton(downloadedCount, ids.size, busy, kept = listKept, touch = MinTouch) {
                        if (listKept) onAskRemoveDownloads()
                        else {
                            DownloadAsk.start(context) { q ->
                                Haptics.confirm()
                                OfflineCollections.download(p, q)
                                Toast.makeText(context, context.getString(R.string.download_notification_downloading), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    if ((p.type == "playlist" || p.type == "album") && p.uri.isNotBlank()) {
                        Icon(
                            Icons.Outlined.Share,
                            stringResource(R.string.context_menu_share),
                            tint = AppText.copy(alpha = 0.8f),
                            modifier = Modifier
                                .size(MinTouch)
                                .pressable(0.9f) {
                                    SpotifyCode.show(ShareTarget(p.uri, p.name, p.ownerName, p.coverUri))
                                }
                                .wrapContentSize()
                                .size(24.dp),
                        )
                    }
                    if (onSpotify && p.type in setOf("playlist", "album", "liked", "liked-artist")) {
                        Icon(
                            Icons.Default.MoreVert,
                            stringResource(R.string.content_description_context_menu),
                            tint = AppText.copy(alpha = 0.8f),
                            modifier = Modifier.size(MinTouch).pressable(0.9f) {
                                if (p.type == "playlist") onOpenPlaylistMenu() else onOpenAlbumMenu()
                            }.wrapContentSize().size(26.dp),
                        )
                    }
                    if (findable && all.isNotEmpty()) {
                        TrackSortButton(sort, onSort)
                    }
                    if (canMove) {
                        Icon(
                            Icons.Default.DragHandle,
                            contentDescription = stringResource(if (moving) R.string.done else R.string.edit_playlist_items_move_chip),
                            tint = if (moving) AppAccent else AppText.copy(alpha = 0.8f),
                            modifier = Modifier.size(MinTouch).pressable(0.9f) { onToggleMoving() }.wrapContentSize().size(26.dp),
                        )
                    }
                }
                val smart = SmartShuffle.on.value == p.uri
                val shuffleLit = shuffle || smart
                val reduceMotion = rememberReduceMotion()
                val shuffleTint by animateColorAsState(
                    if (shuffleLit) AppAccent else AppText.copy(alpha = 0.8f),
                    if (reduceMotion) snap() else tween(Motion.FADE_MS),
                    label = "shuffleTint",
                )
                val shuffleDot by animateFloatAsState(
                    if (shuffleLit) 1f else 0f,
                    if (reduceMotion) snap() else tween(Motion.FADE_MS),
                    label = "shuffleDot",
                )
                Box {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_player_shuffle),
                        contentDescription = stringResource(if (smart) R.string.smart_shuffle_title else R.string.play_mode_item_shuffle_title),
                        tint = shuffleTint,
                        modifier = Modifier
                            .size(MinTouch)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                when {
                                    (!isThisContext || (selectedGenre != null && playedGenre != selectedGenre)) && !smart && playTracks.isNotEmpty() -> {
                                        playerVm.updateShuffleState(true)
                                        onPlayGenreSong(playTracks.random())
                                    }
                                    smart -> { SmartShuffle.on.value = null; playerVm.updateShuffleState(false) }
                                    shuffle && selectedGenre == null && (p.type == "playlist" || p.type == "liked") -> {
                                        SmartShuffle.on.value = p.uri
                                        Toast.makeText(context, context.getString(R.string.smart_shuffle_on), Toast.LENGTH_SHORT).show()
                                        if (isThisContext) vm.playSmart(p, p.tracks.firstOrNull { it.id == currentSongId })
                                    }
                                    else -> playerVm.updateShuffleState(!shuffle)
                                }
                            }
                            .wrapContentSize()
                            .size(26.dp)
                            .drawWithContent {
                                drawContent()
                                if (shuffleDot > 0f) drawCircle(
                                    AppAccent.copy(alpha = shuffleDot),
                                    radius = 2.dp.toPx(),
                                    center = Offset(size.width / 2, size.height + 7.dp.toPx()),
                                )
                            },
                    )
                    if (smart) Icon(
                        Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = AppAccent,
                        modifier = Modifier.align(Alignment.TopEnd).offset(x = (-5).dp, y = 5.dp).size(11.dp),
                    )
                }
                Spacer(Modifier.width(9.dp))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(56.dp)
                        .pressable(pressedScale = 0.92f) {
                            when {
                                selectedGenre != null && playedGenre != selectedGenre && playTracks.isNotEmpty() ->
                                    onPlayGenreSong(if (shuffle) playTracks.random() else sort.apply(playTracks).first())
                                isThisContext && playing -> SongPlayer.pause()
                                isThisContext -> SongPlayer.play()
                                playTracks.isNotEmpty() && SmartShuffle.on.value == p.uri -> vm.playSmart(p, null)
                                playTracks.isNotEmpty() -> onPlayGenreSong(if (shuffle) playTracks.random() else sort.apply(playTracks).first())
                            }
                        }
                        .clip(CircleShape)
                        .background(AppAccent),
                ) {
                    PlayPauseIcon(
                        playing = isThisContext && playing,
                        contentDescription = if (isThisContext && playing) stringResource(R.string.content_description_pause_button) else stringResource(R.string.content_description_play_button),
                        tint = Color.Black,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }

        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val side = minOf(maxWidth * 0.66f, (window.heightDp * 0.4f).dp, 360.dp)
            val actionsBeside = maxWidth - side - 24.dp >= 380.dp
            if (window.large) {
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 4.dp),
                    ) {
                        cover(side)
                        Column(Modifier.weight(1f).padding(start = 8.dp)) {
                            details()
                            if (actionsBeside) actions()
                        }
                    }
                    if (!actionsBeside) actions()
                }
            } else Column(Modifier.fillMaxWidth()) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth()) { cover(side) }
                Spacer(Modifier.height(20.dp))
                details()
                actions()
            }
        }
    }
}
