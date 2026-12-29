/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * app/src/main/java/com/music/bitchord/ui/screens/DetailScreen.kt at edc1e6f. Modified for Myspoti, 2026-10.
 */
package com.music.spotui.ui.immersive.screens

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import app.myspoti.api.Album
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.InviteLinks
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.trackSaved
import com.music.spotui.ui.components.ProfileAvatar
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveListRow
import com.music.spotui.ui.immersive.components.ImmersiveRowDividerInset
import com.music.spotui.ui.immersive.components.ImmersiveShelf
import com.music.spotui.ui.immersive.components.ImmersiveShelfCard
import com.music.spotui.ui.immersive.components.ImmersiveShimmerBox
import com.music.spotui.ui.immersive.components.ImmersiveSongRow
import com.music.spotui.ui.immersive.components.SectionHeader
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.immersive.motion.immersiveItemPlacement
import com.music.spotui.ui.immersive.shell.immersiveGlassSurface
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.screens.ContextViewModel
import com.music.spotui.ui.screens.PlaylistDrag
import com.music.spotui.ui.screens.movableRow

private const val RECS_COUNT_SHOWN = 10

/** Where the divider of a numbered row starts: clear of the track number. */
private val NumberedDividerInset = Immersive.Gutter + 24.dp + Immersive.Gutter

/** Banner shown for someone else's collaborative playlist this account was not invited to. */
internal fun LazyListScope.contextCollabLockedBanner(p: ContextPageModel) {
    item(key = "collab-locked") {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = Immersive.Gutter, vertical = 6.dp).fillMaxWidth()
                .clip(RoundedCornerShape(12.dp)).background(Immersive.Raised).padding(12.dp),
        ) {
            Icon(Icons.Outlined.Group, contentDescription = null, tint = Immersive.TextSecondary, modifier = Modifier.size(20.dp))
            Text(
                stringResource(R.string.playlist_collab_locked, p.ownerName.ifBlank { stringResource(R.string.playlist_collab_owner) }),
                style = Immersive.Caption.copy(color = Immersive.TextSecondary),
                modifier = Modifier.padding(start = 10.dp),
            )
        }
    }
}

/** Main song rows of a release, playlist or Liked Songs list, including drag handles and dividers. */
internal fun LazyListScope.contextTrackRows(
    vm: ContextViewModel,
    drag: PlaylistDrag,
    listed: List<SongsModel>,
    keys: List<String>,
    totalRows: Int,
    numbered: Boolean,
    reordering: Boolean,
    currentSongId: Int,
    playing: Boolean,
    savedTracks: Set<String>,
    onSongClick: (SongsModel) -> Unit,
    onSongMore: (SongsModel) -> Unit,
) {
    itemsIndexed(listed, key = { i, _ -> keys[i] }) { index, song ->
        Column(if (reordering) movableRow(drag, song, Immersive.Raised) else Modifier) {
            ImmersiveSwipeToQueue(song) {
                ImmersiveSongRow(
                    song = song,
                    playing = song.id == currentSongId && playing,
                    current = song.id == currentSongId,
                    onClick = { onSongClick(song) },
                    onMore = { onSongMore(song) },
                    trackNumber = if (numbered) index + 1 else null,
                    showDuration = numbered,
                    showAlbum = !numbered,
                    // As in the Classic list: the heart and the download of the song, from the same state
                    // (what Spotify last reported, the list's one batch check, the downloads kept on the phone).
                    liked = trackSaved(song, savedTracks),
                    offline = OfflineStore.playbackStatus(song),
                    // Collaborative: the small face of who added the song. Being moved: its handle.
                    trailing = vm.adders.value.let { a -> a["row:" + song.rowUid] ?: a["song:" + song.spotifyTrackId] }.let { m ->
                        val face: @Composable () -> Unit = {
                            if (m != null) ProfileAvatar(m.imageUrl, m.name, 22.dp)
                            if (reordering) Icon(
                                Icons.Rounded.DragHandle,
                                contentDescription = stringResource(R.string.edit_playlist_items_move_chip),
                                tint = Immersive.TextSecondary,
                                modifier = Modifier.padding(start = if (m != null) 8.dp else 0.dp).then(drag.handle(song.rowUid)).size(28.dp),
                            )
                        }
                        if (m == null && !reordering) null else face
                    },
                )
            }
            if (index < totalRows - 1) ImmersiveRowDivider(if (numbered) NumberedDividerInset else ImmersiveRowDividerInset)
        }
    }
}

/** Under an album's songs: its release date, label and copyright lines. */
internal fun LazyListScope.contextAlbumFooter(lines: List<String>) {
    item(key = "album-footer") {
        Column(Modifier.padding(horizontal = Immersive.Gutter, vertical = 14.dp)) {
            lines.forEachIndexed { i, line ->
                Text(
                    line,
                    style = Immersive.Caption.copy(color = if (i == 0) Immersive.TextSecondary else Immersive.TextTertiary),
                    modifier = Modifier.padding(vertical = 1.dp),
                )
            }
        }
    }
}

/** Phone files added to this playlist on this phone (the catalogue cannot hold them). */
internal fun LazyListScope.contextLocalAdditions(p: ContextPageModel, playingUri: String) {
    val playlistId = p.uri.substringAfterLast(":")
    val additions = LocalPlaylists.additions[playlistId].orEmpty()
    if (additions.isEmpty()) return
    item(key = "local-header") { SectionHeader(stringResource(R.string.local_added_section), modifier = Modifier.padding(top = 14.dp)) }
    itemsIndexed(additions, key = { _, item -> "local:${item.key}" }) { index, item ->
        val track = item.toTrack()
        ImmersiveListRow(
            title = item.title,
            subtitle = item.artist,
            imageUrl = item.artUri,
            round = false,
            playing = LocalPlayer.active.value && playingUri == "local:${track.id}",
            onClick = { LocalPlayer.play(additions.map { it.toTrack() }, index, context = p.name) },
            trailing = {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.immersive_detail_remove_local),
                    tint = Immersive.TextSecondary,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .immersiveClickable(onClick = { LocalPlaylists.removeFromSpotify(playlistId, item.key) })
                        .padding(8.dp),
                )
            },
        )
    }
}

/** "More like this" under an album: the catalogue's similar albums, from its first song. */
@Composable
internal fun SimilarAlbums(navController: NavController, firstTrackId: String, albumUri: String) {
    val albums by produceState(emptyList<Album>(), firstTrackId) {
        if (firstTrackId.isBlank()) return@produceState
        value = runCatching { MyspotiRuntime.api.catalog.similarAlbums("spotify:track:$firstTrackId", 12) }
            .getOrDefault(emptyList()).filter { it.uri != albumUri }
    }
    if (albums.isEmpty()) return
    ImmersiveShelf(title = stringResource(R.string.more_like_this), modifier = Modifier.padding(top = 24.dp)) {
        items(albums.size, key = { albums[it].uri }) { i ->
            val a = albums[i]
            val artists = a.artists.joinToString(", ") { it.name }
            ImmersiveShelfCard(
                title = a.name,
                subtitle = artists,
                imageUrl = a.images.maxByOrNull { it.width ?: 0 }?.url,
                onClick = { navController.navigate(albumRoute(a.name, artists, a.uri.substringAfterLast(':'))) },
            )
        }
    }
}

/** The suggestions under an own playlist: tap to listen, "+" to add, "Refresh" for others. */
internal fun LazyListScope.immersiveRecommended(
    vm: ContextViewModel,
    p: ContextPageModel,
    context: Context,
    currentSongId: Int,
) {
    item(key = "recs-title") {
        LaunchedEffect(p.uri) { vm.loadRecs(p) }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(start = Immersive.Gutter, end = 8.dp, top = 28.dp, bottom = 4.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.recommended_songs), style = Immersive.Headline)
                Text(
                    stringResource(if (p.tracks.isEmpty()) R.string.recommended_songs_from_name else R.string.recommended_songs_from_songs),
                    style = Immersive.Caption.copy(color = Immersive.TextSecondary),
                )
            }
            TextButton(onClick = { vm.loadRecs(p, refresh = true) }) {
                Text(stringResource(R.string.recommended_songs_refresh), color = Immersive.Accent, fontWeight = FontWeight.SemiBold)
            }
        }
    }
    val recs = vm.recs.value
    if (recs == null) item(key = "recs-loading") {
        Column(Modifier.padding(horizontal = Immersive.Gutter)) {
            repeat(3) { ImmersiveShimmerBox(Modifier.fillMaxWidth().height(52.dp).padding(vertical = 4.dp), RoundedCornerShape(8.dp)) }
        }
    }
    else items(recs.take(RECS_COUNT_SHOWN), key = { "rec-" + it.spotifyTrackId }) { song ->
        ImmersiveSongRow(
            song = song,
            playing = false,
            current = song.id == currentSongId,
            onClick = { SongPlayer.playSong(song.url, context, songs = listOf(song), alone = true) },
            onMore = null,
            modifier = immersiveItemPlacement(),
            trailing = {
                Icon(
                    Icons.Outlined.AddCircleOutline,
                    contentDescription = stringResource(R.string.recommended_songs_add),
                    tint = Immersive.Text,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .immersiveClickable(onClick = {
                            vm.takeRec(p, song)
                            SpotifySync.addTrackToPlaylist(context, p.uri.substringAfterLast(':'), song.spotifyTrackId) { ok ->
                                if (ok) vm.reload()
                                else Toast.makeText(context, context.getString(R.string.playlist_change_refused), Toast.LENGTH_SHORT).show()
                            }
                        })
                        .padding(8.dp),
                )
            },
        )
    }
}

/** A collaborative-playlist invitation for this page: "Join" over the list, as on the Classic page. */
@Composable
internal fun InviteJoinBar(vm: ContextViewModel, p: ContextPageModel, modifier: Modifier) {
    val context = LocalContext.current
    val invite by InviteLinks.pending.collectAsState()
    var joining by remember { mutableStateOf(false) }
    val offered = invite?.takeIf { p.type == "playlist" && it.uri == p.uri && !vm.editableContext.value } ?: return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            // Floats over the list: glass, not an opaque card.
            .immersiveGlassSurface(RoundedCornerShape(16.dp))
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Text(stringResource(R.string.playlist_invite_banner), style = Immersive.Body, modifier = Modifier.weight(1f).padding(end = 12.dp))
        Button(
            enabled = !joining,
            colors = ButtonDefaults.buttonColors(containerColor = Immersive.Accent, contentColor = Color.White),
            onClick = {
                joining = true
                InviteLinks.join(context, offered, p) { ok ->
                    joining = false
                    if (ok) {
                        vm.editableContext.value = true
                        vm.contextSaved.value = true
                        SongPlayer.library[p.uri] = true
                        vm.reload()
                        Toast.makeText(context, context.getString(R.string.playlist_invite_joined), Toast.LENGTH_SHORT).show()
                    }
                }
            },
        ) { Text(stringResource(R.string.playlist_invite_join), fontWeight = FontWeight.Bold) }
    }
}
