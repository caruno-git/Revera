package com.music.spotui.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.api.Album
import app.myspoti.api.PlaylistMember
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineStatus
import com.music.spotui.data.preferences.HiddenSongs
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.DownloadBadge
import com.music.spotui.ui.components.LyricsBadge
import com.music.spotui.ui.components.MinTouch
import com.music.spotui.ui.components.ProfileAvatar
import com.music.spotui.ui.components.SkeletonList
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val UnfoldIn = expandVertically(tween(280, easing = FastOutSlowInEasing)) + fadeIn(tween(220, delayMillis = 60))
internal val FoldOut = shrinkVertically(tween(220)) + fadeOut(tween(120))

/**
 * The pull that unfolds a page's folded parts (search, Blend line). It sits between the list and
 * the pull-to-refresh: a drag past the top goes here first, and the whole gesture is kept from
 * the refresh, so unfolding never also reloads the page.
 */
internal class ExtrasReveal : NestedScrollConnection {
    var enabled = false
    var onReveal: () -> Unit = {}
    private var swallowing = false

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
        if (enabled && !swallowing) { swallowing = true; onReveal() }
        return if (swallowing) available else Offset.Zero
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (!swallowing) return Velocity.Zero
        swallowing = false
        return available
    }
}

/** The suggestions under an own playlist: tap to listen, "+" to add, "Refresh" for others. */
internal fun LazyListScope.recommendedItems(vm: ContextViewModel, p: ContextPageModel, context: Context, currentSongId: Int) {
    item(key = "recs-title") {
        LaunchedEffect(p.uri) { vm.loadRecs(p) }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(16.dp, 28.dp, 8.dp, 4.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.recommended_songs), color = AppText, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(
                    stringResource(if (p.tracks.isEmpty()) R.string.recommended_songs_from_name else R.string.recommended_songs_from_songs),
                    color = AppMuted,
                    fontSize = 13.sp,
                )
            }
            TextButton(onClick = { vm.loadRecs(p, refresh = true) }) {
                Text(stringResource(R.string.recommended_songs_refresh), color = AppText, fontWeight = FontWeight.Bold)
            }
        }
    }
    val recs = vm.recs.value
    if (recs == null) item(key = "recs-loading", contentType = "recs_loading") { SkeletonList(count = 3) }
    else items(recs, key = { "rec-" + it.spotifyTrackId }, contentType = { "rec_row" }) { song ->
        RecommendedRow(
            song,
            isCurrent = song.id == currentSongId,
            onPlay = { SongPlayer.playSong(song.url, context, songs = listOf(song), alone = true) },
            onAdd = {
                vm.takeRec(p, song)
                SpotifySync.addTrackToPlaylist(context, p.uri.substringAfterLast(':'), song.spotifyTrackId) { ok ->
                    if (ok) vm.reload()
                    else Toast.makeText(context, context.getString(R.string.playlist_change_refused), Toast.LENGTH_SHORT).show()
                }
            },
            modifier = Modifier.animateItem(),
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun RecommendedRow(song: SongsModel, isCurrent: Boolean, onPlay: () -> Unit, onAdd: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth().clickable(onClick = onPlay).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
    ) {
        GlideImage(
            model = song.coverUri,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(4.dp)),
        )
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
            Text(song.title, color = if (isCurrent) AppAccent else AppText, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(song.singer, color = AppMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onAdd) {
            Icon(Icons.Outlined.AddCircleOutline, contentDescription = stringResource(R.string.recommended_songs_add), tint = AppText)
        }
    }
}

/** How long a greyed track is given to start before the app says why it did not. */
private const val UNAVAILABLE_CHECK_MS = 4_000L

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun TrackRow(
    song: SongsModel,
    showCover: Boolean,
    isCurrent: Boolean,
    saved: Boolean,
    offline: OfflineStatus?,
    onClick: () -> Unit,
    onMore: () -> Unit,
    /** The green check tapped: where the song is saved, to take it out (as in the official app). */
    onSaved: () -> Unit = {},
    addedBy: PlaylistMember? = null,
    /** The song can be moved: a drag on this handle carries it. */
    handle: Modifier? = null,
) {
    val scope = rememberCoroutineScope()
    val appContext = LocalContext.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (song.playable && !HiddenSongs.isHidden(song.spotifyTrackId)) Modifier else Modifier.alpha(0.4f))
            .clickable {
                onClick()
                if (!song.playable) scope.launch {
                    delay(UNAVAILABLE_CHECK_MS)
                    val playing = SongPlayer.nowPlaying.value.uri
                    if (song.spotifyTrackId.isNotBlank() && !playing.endsWith(song.spotifyTrackId)) {
                        Toast.makeText(
                            appContext,
                            R.string.track_unavailable_region,
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
            .padding(start = 16.dp, end = if (handle == null) 4.dp else 16.dp),
    ) {
        if (showCover) {
            GlideImage(
                model = song.coverUri,
                contentDescription = "",
                contentScale = ContentScale.Crop,
                modifier = Modifier.padding(vertical = 8.dp).size(48.dp),
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(
                song.title,
                color = if (isCurrent) AppAccent else AppText,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                if (offline != null) {
                    DownloadBadge(offline, size = 14.dp)
                    Spacer(Modifier.width(6.dp))
                }
                LyricsBadge(song, size = 14.dp)
                if (song.explicit) {
                    ExplicitBadge()
                    Spacer(Modifier.width(6.dp))
                }
                Text(song.singer, color = AppText.copy(alpha = 0.7f), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        addedBy?.let { m ->
            ProfileAvatar(m.imageUrl, m.name, 20.dp)
            Spacer(Modifier.width(2.dp))
        }
        if (saved) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onSaved),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(20.dp).clip(CircleShape).background(AppAccent),
                ) {
                    Icon(Icons.Default.Check, contentDescription = stringResource(R.string.liked_song), tint = Color.Black, modifier = Modifier.size(14.dp))
                }
            }
        }
        Icon(
            Icons.Default.MoreVert,
            contentDescription = stringResource(R.string.content_description_context_menu),
            tint = AppText.copy(alpha = 0.7f),
            modifier = Modifier.size(MinTouch).pressable(0.96f) { onMore() }
                .wrapContentSize()
                .size(24.dp),
        )
        handle?.let { h ->
            Icon(
                Icons.Default.DragHandle,
                contentDescription = stringResource(R.string.edit_playlist_items_move_chip),
                tint = AppText.copy(alpha = 0.7f),
                modifier = h.size(28.dp),
            )
        }
    }
}

/** "More like this" under an album: Spotify's similar albums, from its first song. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun SimilarAlbums(navController: NavController, firstTrackId: String, albumUri: String) {
    val albums by produceState(emptyList<Album>(), firstTrackId) {
        if (firstTrackId.isBlank()) return@produceState
        value = runCatching { MyspotiRuntime.api.catalog.similarAlbums("spotify:track:$firstTrackId", 12) }
            .getOrDefault(emptyList()).filter { it.uri != albumUri }
    }
    if (albums.isEmpty()) return
    Column(Modifier.padding(top = 24.dp)) {
        Text(
            stringResource(R.string.more_like_this),
            color = AppText,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(
                count = albums.size,
                key = { i -> albums[i].uri.ifBlank { "${albums[i].name}#$i" } },
                contentType = { "similar_album" },
            ) { i ->
                val a = albums[i]
                val artists = remember(a.artists) { a.artists.joinToString(", ") { it.name } }
                val coverUrl = remember(a.images) { a.images.maxByOrNull { it.width ?: 0 }?.url }
                Column(
                    Modifier.width(140.dp).pressable(0.96f) {
                        navController.navigate(albumRoute(a.name, artists, a.uri.substringAfterLast(':')))
                    },
                ) {
                    GlideImage(
                        model = coverUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(140.dp).clip(RoundedCornerShape(4.dp)),
                    )
                    Text(a.name, color = AppText, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                    Text(artists, color = AppMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
