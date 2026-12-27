package com.music.spotui.ui.components

import android.widget.Toast
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.ArrowCircleDown
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.NotInterested
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.ThumbDownOffAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.myspoti.engine.R
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.ytmusic.YtmActions
import app.myspoti.ytmusic.YtmHome
import app.myspoti.ytmusic.YtmHomeParse
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.providerUri
import com.music.spotui.di.Graph
import com.music.spotui.di.YtmRuntime
import com.music.spotui.ui.immersive.sheets.ImmersiveSheet
import com.music.spotui.ui.immersive.sheets.ImmersiveSheetDivider
import com.music.spotui.ui.immersive.sheets.ImmersiveSheetHeader
import com.music.spotui.ui.immersive.sheets.ImmersiveSheetRow
import com.music.spotui.ui.immersive.sheets.LocalImmersiveSheetTint
import com.music.spotui.ui.navigation.isImmersive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The same menu surface as the rest of Immersive; account mutations stay on YTM. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YtmItemMenu(
    entry: LibraryEntry,
    onDismiss: () -> Unit,
    onChanged: () -> Unit = {},
    song: com.music.spotui.data.entity.SongsModel? = null,
    onOpen: (() -> Unit)? = null,
    navController: androidx.navigation.NavController? = null,
    nowPlaying: Boolean = false,
    onOpenQueue: (() -> Unit)? = null,
    currentPlaylistId: String? = null,
    onDeleted: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var showPlaylists by remember { mutableStateOf(false) }
    var showSleep by remember { mutableStateOf(false) }
    var showTrackSources by remember { mutableStateOf(false) }
    val ratings by YtmRuntime.account.actions.ratings.collectAsState()
    val rating = ratings[entry.uri]
    var editable by remember(entry.uri) { mutableStateOf(false) }
    var removable by remember(entry.uri, currentPlaylistId) { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    LaunchedEffect(entry.uri) {
        try {
            if (song != null) {
                YtmRuntime.account.actions.rating(entry.uri)
                if (currentPlaylistId != null && currentPlaylistId != "LM") removable = YtmRuntime.account.actions.editablePlaylist("ytmusic:playlist:$currentPlaylistId")
            } else if (entry.uri.startsWith("ytmusic:playlist:")) editable = YtmRuntime.account.actions.editablePlaylist(entry.uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.d("ytm menu: init failed: ${e.message}")
        }
    }
    fun mutate(action: suspend () -> Unit) {
        MyspotiRuntime.scope.launch {
            try { action(); onChanged() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { Toast.makeText(context, R.string.library_change_failed, Toast.LENGTH_SHORT).show() }
        }
        onDismiss()
    }
    if (showPlaylists && song != null) { YtmPlaylistPicker(song, onDismiss); return }
    if (showTrackSources && song != null) { TrackSourceSheet(song, nowPlaying = nowPlaying, onDismiss = { showTrackSources = false; onDismiss() }); return }
    if (showSleep) { com.music.spotui.ui.immersive.sheets.ImmersiveSleepTimerSheet(onDismiss); return }
    if (rename) {
        com.music.spotui.ui.screens.NameDialog(stringResource(R.string.ytm_rename_playlist), entry.name,
            stringResource(R.string.ytm_save), { rename = false }) { title -> mutate { YtmRuntime.account.actions.renamePlaylist(entry.uri, title) } }
        return
    }
    if (delete) {
        androidx.compose.material3.AlertDialog(onDismissRequest = { delete = false },
            title = { androidx.compose.material3.Text(stringResource(R.string.ytm_delete_playlist)) },
            text = { androidx.compose.material3.Text(entry.name) },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { mutate { YtmRuntime.account.actions.deletePlaylist(entry.uri); onDeleted?.invoke() } }) { androidx.compose.material3.Text(stringResource(R.string.ytm_delete_playlist)) } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { delete = false }) { androidx.compose.material3.Text(stringResource(R.string.add_to_playlist_button_cancel)) } })
        return
    }
    var attempt by remember { mutableIntStateOf(0) }
    var failed by remember(entry.uri) { mutableStateOf(false) }
    val state by produceState<YtmHomeParse.Actions?>(null, entry.uri, attempt) {
        failed = false
        try { value = YtmRuntime.account.home.actions(entry.uri) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    fun act(action: YtmHome.Action) {
        com.music.spotui.di.Haptics.confirm()
        MyspotiRuntime.scope.launch {
            try { YtmRuntime.account.home.act(entry.uri, action); onChanged() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { Toast.makeText(context, R.string.library_change_failed, Toast.LENGTH_SHORT).show() }
        }
        onDismiss()
    }
    fun queue(next: Boolean) {
        if (song != null) SongQueue.add(context, song, next)
        else com.music.spotui.di.CollectionQueue.queue(entry.uri, next)
        onDismiss()
    }
    val body: @Composable ColumnScope.() -> Unit = {
        ImmersiveSheetHeader(entry.name, entry.subtitle, entry.coverUri, round = entry.uri.startsWith("ytmusic:artist:"))
        ImmersiveSheetDivider()
        val current = state
        if (current?.pinned != null) ImmersiveSheetRow(Icons.Rounded.PushPin,
            stringResource(if (current.pinned == true) R.string.ytm_unpin_speed_dial else R.string.ytm_pin_speed_dial)) {
            act(if (current.pinned == true) YtmHome.Action.UNPIN else YtmHome.Action.PIN)
        }
        if (current?.saved != null) ImmersiveSheetRow(if (current.saved == true) Icons.Rounded.CheckCircle else Icons.Rounded.AddCircleOutline,
            stringResource(if (current.saved == true) R.string.ytm_remove_library else R.string.ytm_save_library)) {
            act(if (current.saved == true) YtmHome.Action.UNSAVE else YtmHome.Action.SAVE)
        }
        if (song == null && current?.liked != null) ImmersiveSheetRow(if (current.liked == true) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            stringResource(if (current.liked == true) R.string.ytm_unlike else R.string.aligned_curation_context_menu_item_add_to_liked_songs)) {
            act(if (current.liked == true) YtmHome.Action.UNLIKE else YtmHome.Action.LIKE)
        }
        if (song != null) {
            val downloadKey = com.music.spotui.data.offline.OfflineSongKey.of(song)
            val offline = com.music.spotui.data.offline.OfflineStore.playbackStatus(song)
            val busy = offline is com.music.spotui.data.offline.OfflineStatus.Downloading || offline == com.music.spotui.data.offline.OfflineStatus.Queued
            ImmersiveSheetRow(if (offline == com.music.spotui.data.offline.OfflineStatus.Done) Icons.Rounded.DeleteOutline else Icons.Rounded.ArrowCircleDown,
                stringResource(when {
                    offline == com.music.spotui.data.offline.OfflineStatus.Done -> R.string.context_menu_undownload
                    busy -> R.string.download_cancel
                    else -> R.string.context_menu_download
                })) {
                onDismiss()
                when {
                    offline == com.music.spotui.data.offline.OfflineStatus.Done -> {
                        val gone = com.music.spotui.data.offline.OfflineCollections.removeSong(downloadKey)
                        Toast.makeText(context, if (gone) context.getString(R.string.toast_undownload)
                            else com.music.spotui.data.offline.OfflineCollections.keptMessage(context, downloadKey), Toast.LENGTH_SHORT).show()
                    }
                    busy -> com.music.spotui.data.offline.OfflineDownloader.cancel(downloadKey)
                    else -> DownloadAsk.startTrack(context, song) { quality, src ->
                        com.music.spotui.data.offline.OfflineCollections.downloadSong(song, quality, sourceId = src)
                    }
                }
            }
            if (downloadKey.isNotBlank() &&
                (com.music.spotui.extensions.Extensions.audioChoices().size > 1 || com.music.spotui.extensions.Extensions.hasDownloadSource())
            ) {
                val hasOverride = com.music.spotui.extensions.TrackSourceOverrides.hasOverride(downloadKey)
                ImmersiveSheetRow(
                    Icons.Rounded.Tune,
                    stringResource(R.string.track_sources_title),
                    tint = if (hasOverride) LocalImmersiveSheetTint.current.accent else null,
                ) { showTrackSources = true }
            }
            ImmersiveSheetRow(if (rating == YtmActions.Rating.LIKE) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                stringResource(if (rating == YtmActions.Rating.LIKE) R.string.ytm_unlike else R.string.ytm_like)) {
                mutate { YtmRuntime.account.actions.rate(entry.uri, if (rating == YtmActions.Rating.LIKE) YtmActions.Rating.INDIFFERENT else YtmActions.Rating.LIKE) }
            }
            ImmersiveSheetRow(Icons.Rounded.ThumbDownOffAlt,
                stringResource(if (rating == YtmActions.Rating.DISLIKE) R.string.ytm_undislike else R.string.ytm_dislike)) {
                mutate { YtmRuntime.account.actions.rate(entry.uri, if (rating == YtmActions.Rating.DISLIKE) YtmActions.Rating.INDIFFERENT else YtmActions.Rating.DISLIKE) }
            }
            ImmersiveSheetRow(Icons.AutoMirrored.Rounded.PlaylistAdd, stringResource(R.string.context_menu_add_to_playlist)) { showPlaylists = true }
            if (removable && currentPlaylistId != null) ImmersiveSheetRow(Icons.Rounded.DeleteOutline, stringResource(R.string.context_menu_remove_from_playlist)) {
                mutate {
                    if (song.rowUid.isNotBlank()) {
                        YtmRuntime.account.api.execute(buildJsonObject { putJsonObject("playlistEditEndpoint") {
                            put("playlistId", currentPlaylistId)
                            put("actions", buildJsonArray { add(buildJsonObject {
                                put("action", "ACTION_REMOVE_VIDEO"); put("removedVideoId", entry.uri.substringAfterLast(':')); put("setVideoId", song.rowUid)
                            }) })
                        } })
                        YtmRuntime.account.home.changed()
                    } else {
                        val pl = YtmRuntime.account.actions.playlists(entry.uri).first { it.id == currentPlaylistId }
                        YtmRuntime.account.actions.inPlaylist(entry.uri, pl, false)
                    }
                }
            }
            ImmersiveSheetRow(Icons.Rounded.Radio, stringResource(R.string.context_menu_go_to_song_radio)) {
                mutate {
                    val songs = YtmRuntime.account.actions.radio(entry.uri).map(Graph.api::songOf)
                    check(songs.isNotEmpty())
                    com.music.spotui.di.YtmWebPlayback.start(songs.first().url, songs, "ytmusic:radio:${entry.uri.substringAfterLast(':')}", entry.name)
                }
            }
            if (navController != null && song.albumId.startsWith("ytmusic:")) ImmersiveSheetRow(Icons.Rounded.Album, stringResource(R.string.context_menu_browse_album)) {
                onDismiss(); navController.navigate(com.music.spotui.ui.navigation.albumRoute(song.album, song.singer, song.albumId))
            }
            if (navController != null && song.artistIds.any { it.startsWith("ytmusic:") }) ImmersiveSheetRow(Icons.Rounded.Person, stringResource(R.string.context_menu_browse_artist)) {
                onDismiss(); navController.navigate(com.music.spotui.ui.navigation.artistRoute(song.singer, song.artistIds.first { it.startsWith("ytmusic:") }))
            }
            if (nowPlaying) {
                ImmersiveSheetRow(Icons.Rounded.Bedtime, stringResource(R.string.context_menu_sleep_timer)) { showSleep = true }
                if (onOpenQueue != null) ImmersiveSheetRow(Icons.AutoMirrored.Rounded.QueueMusic, stringResource(R.string.context_menu_go_to_queue)) { onDismiss(); onOpenQueue() }
            }
        }
        if (editable) {
            ImmersiveSheetRow(Icons.Rounded.Edit, stringResource(R.string.ytm_rename_playlist)) { rename = true }
            ImmersiveSheetRow(Icons.Rounded.DeleteOutline, stringResource(R.string.ytm_delete_playlist)) { delete = true }
        }
        if ((song != null && SongQueue.canQueue(song)) || (song == null && (entry.isPlaylist || entry.uri.startsWith("ytmusic:album:")))) {
            ImmersiveSheetRow(Icons.AutoMirrored.Rounded.PlaylistPlay, stringResource(R.string.context_menu_play_next)) { queue(true) }
            ImmersiveSheetRow(Icons.AutoMirrored.Rounded.QueueMusic, stringResource(R.string.context_menu_add_to_queue)) { queue(false) }
        }
        if (onOpen != null) ImmersiveSheetRow(Icons.Rounded.OpenInNew, stringResource(R.string.ytm_open)) { onDismiss(); onOpen() }
        ImmersiveSheetRow(Icons.Rounded.Share, stringResource(R.string.context_menu_share)) {
            SpotifyCode.show(ShareTarget(entry.uri, entry.name, entry.subtitle, entry.coverUri)); onDismiss()
        }
        ImmersiveSheetRow(Icons.Rounded.ContentCopy, stringResource(R.string.copy_link)) { SpotifyCode.copyLink(context, entry.uri); onDismiss() }
        if (current?.hide != null) ImmersiveSheetRow(Icons.Rounded.NotInterested, stringResource(R.string.ytm_not_interested)) { act(YtmHome.Action.HIDE) }
        if (failed) ImmersiveSheetRow(Icons.Rounded.Refresh, stringResource(R.string.home_retry)) { attempt++ }
    }
    if (isImmersive()) ImmersiveSheet(onDismiss = onDismiss, imageUrl = entry.coverUri, content = body)
    else LookSheet(onDismissRequest = onDismiss, containerColor = com.music.spotui.ui.theme.tone(0xFF282828), content = body)
}

internal fun HomeItem.asLibraryEntry(): LibraryEntry = LibraryEntry(
    spotifyId = when (this) {
        is HomeItem.Playlist -> id; is HomeItem.Album -> id; is HomeItem.Artist -> id
        is HomeItem.Show -> id; is HomeItem.Song -> song.spotifyTrackId
    },
    name = name, subtitle = when (this) {
        is HomeItem.Song -> song.singer; is HomeItem.Album -> artists.ifBlank { subtitle }
        is HomeItem.Playlist -> subtitle; is HomeItem.Show -> subtitle; is HomeItem.Artist -> ""
    }, coverUri = imageUrl, isPlaylist = this is HomeItem.Playlist,
    uri = if (this is HomeItem.Playlist && id == com.music.spotui.data.api.Api.LIKED_SONGS_ID) "spotify:collection:tracks" else providerUri(),
)

@Composable
internal fun HomeItemMenu(item: HomeItem, navController: androidx.navigation.NavController, onDismiss: () -> Unit, onOpen: () -> Unit) {
    val entry = item.asLibraryEntry()
    if (entry.uri.startsWith("ytmusic:")) YtmItemMenu(entry, onDismiss, song = (item as? HomeItem.Song)?.song, onOpen = onOpen, navController = navController)
    else if (item is HomeItem.Song) com.music.spotui.ui.immersive.sheets.ImmersiveSongOptionsSheet(item.song, navController, LocalContext.current, onDismiss)
    else com.music.spotui.ui.screens.LibraryItemSheet(entry, onDismiss, onChanged = {})
}

@Composable
internal fun YtmSongMenu(song: com.music.spotui.data.entity.SongsModel, navController: androidx.navigation.NavController,
    onDismiss: () -> Unit, nowPlaying: Boolean = false, onOpenQueue: (() -> Unit)? = null, currentPlaylistId: String? = null) {
    YtmItemMenu(HomeItem.Song(song).asLibraryEntry(), onDismiss, song = song, navController = navController,
        nowPlaying = nowPlaying, onOpenQueue = onOpenQueue, currentPlaylistId = currentPlaylistId)
}
