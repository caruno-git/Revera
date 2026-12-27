package com.music.spotui.ui.screens

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.api.LibraryItem
import app.myspoti.api.MediaKind
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.api.EditablePlaylists
import com.music.spotui.data.api.LibraryEdits
import com.music.spotui.data.api.LibraryFolders
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.local.LibraryOrder
import com.music.spotui.data.local.LocalItem
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.di.CollectionQueue
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.AddCollectionToPlaylistSheet
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.LookSheet
import com.music.spotui.ui.components.ShareTarget
import com.music.spotui.ui.components.SkeletonKind
import com.music.spotui.ui.components.SpotifyCode
import com.music.spotui.ui.components.SwipeToRemove
import com.music.spotui.ui.components.YtmItemMenu
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppDestructive
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.PageFill
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
private fun PageHeader(title: String, subtitle: String?, navController: NavController, onMenu: (() -> Unit)?) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp, 8.dp, 8.dp, 4.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(44.dp).clip(CircleShape).pressable { navController.navigateUp() },
        ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.accessibility_navigate_back), tint = AppText) }
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(title, color = AppText, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, color = AppMuted, fontSize = 13.sp)
        }
        if (onMenu != null) Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(44.dp).clip(CircleShape).pressable { onMenu() },
        ) { Icon(Icons.Default.MoreVert, stringResource(R.string.content_description_context_menu), tint = AppText) }
    }
}

/** A Spotify library folder: its folders and playlists, opened level by level. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderScreen(navController: NavController, uri: String, initialName: String) {
    val context = LocalContext.current
    var name by remember { mutableStateOf(initialName) }
    var server by remember { mutableStateOf<List<LibraryEntry>?>(null) }
    val edits by LibraryEdits.version.collectAsState()
    val entries = remember(server, edits) { server?.let { LibraryEdits.applyTo(uri, it) } }
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var newPlaylist by remember { mutableStateOf(false) }
    var deletingFolder by remember { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }
    LaunchedEffect(uri, generation) {
        withContext(Dispatchers.IO) {
            Graph.repository.provideLibraryFolder(uri).collect { r ->
                if (r is Response.Success) server = r.data
                else if (r is Response.Error && server == null) server = emptyList()
            }
        }
        refreshing = false
    }
    LaunchedEffect(uri) { LibraryEdits.reloads.collect { generation++ } }
    if (menu) LookSheet(onDismissRequest = { menu = false }, containerColor = LibrarySheetColor) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            LibrarySheetRow(Icons.AutoMirrored.Filled.PlaylistAdd, stringResource(R.string.add_to_playlist_new_playlist_button_text)) { menu = false; newPlaylist = true }
            LibrarySheetRow(Icons.Outlined.Edit, stringResource(R.string.context_menu_rename_folder)) { menu = false; renaming = true }
            LibrarySheetRow(Icons.Outlined.Delete, stringResource(R.string.folder_delete)) { menu = false; deletingFolder = true }
        }
    }
    if (deletingFolder) AlertDialog(
        onDismissRequest = { deletingFolder = false },
        containerColor = LibrarySheetColor,
        text = { Text(stringResource(R.string.folder_delete_confirm, name), color = AppText) },
        confirmButton = {
            TextButton(onClick = {
                deletingFolder = false
                LibraryFolders.delete(context, uri)
                navController.navigateUp()
            }) { Text(stringResource(R.string.actions_picker_delete), color = AppDestructive) }
        },
        dismissButton = { TextButton(onClick = { deletingFolder = false }) { Text(stringResource(R.string.cancel), color = AppText) } },
    )
    if (newPlaylist) NameDialog(
        stringResource(R.string.create_playlist_content_description),
        context.getString(R.string.my_playlist),
        stringResource(R.string.create_playlist_create_button),
        onDismiss = { newPlaylist = false },
    ) { playlistName ->
        newPlaylist = false
        SpotifySync.createPlaylistWithTrack(context, playlistName, "", folderUri = uri)
    }
    if (renaming) NameDialog(
        stringResource(R.string.context_menu_rename_folder),
        name,
        stringResource(R.string.local_rename),
        onDismiss = { renaming = false },
    ) { newName ->
        renaming = false
        val before = name
        name = newName
        LibraryFolders.rename(context, uri, newName) { ok -> if (!ok) name = before }
    }
    Column(Modifier.fillMaxSize().background(PageFill)) {
        val n = entries?.size
        PageHeader(name, n?.let { pluralStringResource(R.plurals.add_to_playlist_folder_subtitle_playlists_count, it, it.toString()) }, navController) { menu = true }
        when (val list = entries) {
            null -> Loader(SkeletonKind.Header)
            else -> {
                LibraryOrder.version
                val arranged = LibraryOrder.run { arrange(list, sort, custom(uri), 0) }
                PullToRefreshBox(
                    isRefreshing = refreshing,
                    onRefresh = { refreshing = true; generation++ },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    SumUpLibraryScreen(PaddingValues(0.dp), arranged, emptyList(), navController, reorderLevel = uri, onChanged = { generation++ })
                }
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun LocalItemRow(item: LocalItem, current: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().pressable(0.97f, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        GlideImage(
            model = item.artUri,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            loading = placeholder(R.drawable.placeholder),
            failure = placeholder(R.drawable.local_files_cover),
            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(4.dp)),
        )
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(item.title, color = if (current) AppAccent else AppText, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item.artist.isNotBlank()) Text(item.artist, color = AppMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Phone files in a list ([items]), played by the local player; swipe right to left to remove. */
fun LazyListScope.localItems(items: List<LocalItem>, context: String, onRemove: (LocalItem) -> Unit) {
    itemsIndexed(items, key = { _, i -> i.key }, contentType = { _, _ -> "local_item" }) { index, item ->
        val np = SongPlayer.nowPlaying.value
        val track = remember(item) { item.toTrack() }
        SwipeToRemove(item.key, onRemove = { onRemove(item) }) {
            LocalItemRow(item, LocalPlayer.active.value && np.uri == "local:${track.id}") {
                LocalPlayer.play(items.map { it.toTrack() }, index, context = context)
            }
        }
    }
}

/** A playlist kept on this phone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalPlaylistScreen(navController: NavController, id: String) {
    val playlist = LocalPlaylists.playlists[id]
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    if (playlist == null) {
        LaunchedEffect(Unit) { navController.navigateUp() }
        return
    }
    if (menu) LookSheet(onDismissRequest = { menu = false }, containerColor = LibrarySheetColor) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            LibrarySheetRow(Icons.Outlined.Edit, stringResource(R.string.local_rename)) { menu = false; renaming = true }
            LibrarySheetRow(Icons.Outlined.Delete, stringResource(R.string.local_delete_playlist)) {
                menu = false
                navController.navigateUp()
                LocalPlaylists.delete(id)
            }
        }
    }
    if (renaming) NameDialog(
        stringResource(R.string.local_rename),
        playlist.name,
        stringResource(R.string.local_rename),
        onDismiss = { renaming = false },
    ) { renaming = false; LocalPlaylists.rename(id, it) }
    Column(Modifier.fillMaxSize().background(PageFill)) {
        PageHeader(
            playlist.name,
            stringResource(R.string.local_playlist_subtitle) + " • " +
                pluralStringResource(R.plurals.add_to_playlist_subtitle_songs_count, playlist.items.size, playlist.items.size.toString()),
            navController,
        ) { menu = true }
        if (playlist.items.isEmpty()) Text(
            stringResource(R.string.local_playlist_empty),
            color = AppMuted,
            fontSize = 14.sp,
            modifier = Modifier.padding(20.dp),
        )
        else LazyColumn(contentPadding = PaddingValues(bottom = bottomBarsSpace()), modifier = Modifier.fillMaxSize()) {
            item {
                Row(Modifier.fillMaxWidth().padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.weight(1f))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(52.dp).pressable(0.92f) {
                            LocalPlayer.play(playlist.items.map { it.toTrack() }, 0, context = playlist.name)
                        }.clip(CircleShape).background(AppAccent),
                    ) {
                        Icon(painterResource(R.drawable.play_svgrepo_com), stringResource(R.string.content_description_play_button), tint = Color.Black, modifier = Modifier.size(24.dp))
                    }
                }
            }
            localItems(playlist.items, playlist.name) { LocalPlaylists.remove(id, it.key) }
        }
    }
}

/**
 * "Add to playlist" for a phone file: a playlist on this phone (or a new one), or one of
 * the user's Spotify playlists, where it is shown under "Added on this device".
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class)
@Composable
fun AddLocalToPlaylistSheet(track: LocalTrack, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var spotifyLists by remember { mutableStateOf(EditablePlaylists.cachedWithCovers()) }
    var creating by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        spotifyLists = EditablePlaylists.loadWithCovers()
    }
    fun added(name: String) {
        Toast.makeText(context, context.getString(R.string.local_added_to, name), Toast.LENGTH_SHORT).show()
        onDismiss()
    }
    if (creating) {
        NameDialog(
            stringResource(R.string.local_playlist_new),
            context.getString(R.string.my_playlist),
            stringResource(R.string.create_playlist_create_button),
            onDismiss = { creating = false },
        ) { name ->
            val p = LocalPlaylists.create(name)
            LocalPlaylists.add(p.id, track)
            added(p.name)
        }
        return
    }
    LookSheet(onDismissRequest = onDismiss, containerColor = LibrarySheetColor) {
        LazyColumn(Modifier.navigationBarsPadding().heightIn(max = 560.dp)) {
            item(key = "header", contentType = "header") {
                Text(
                    stringResource(R.string.context_menu_add_to_playlist),
                    color = AppText,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(20.dp, 4.dp, 20.dp, 4.dp),
                )
                Text(
                    stringResource(R.string.local_add_note),
                    color = AppMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(20.dp, 0.dp, 20.dp, 8.dp),
                )
                LibrarySheetRow(
                    Icons.AutoMirrored.Filled.PlaylistAdd,
                    stringResource(R.string.add_to_playlist_new_playlist_button_text),
                    stringResource(R.string.local_playlist_subtitle),
                ) { creating = true }
            }
            items(LocalPlaylists.list(), key = { "l:" + it.id }, contentType = { "local_playlist" }) { p ->
                PickRow(name = p.name, detail = stringResource(R.string.local_playlist_subtitle), cover = null) {
                    LocalPlaylists.add(p.id, track)
                    added(p.name)
                }
            }
            when (val lists = spotifyLists) {
                null -> item(key = "loading", contentType = "loading") {
                    Text(stringResource(R.string.loading_playlists), color = Color.Gray, fontSize = 14.sp, modifier = Modifier.padding(20.dp, 12.dp))
                }
                else -> items(lists, key = { "s:" + it.id }, contentType = { "spotify_playlist" }) { p ->
                    PickRow(name = p.name, detail = stringResource(R.string.local_added_section), cover = p.imageUrl) {
                        LocalPlaylists.addToSpotify(p.id, track)
                        added(p.name)
                    }
                }
            }
            item(key = "spacer", contentType = "spacer") { Spacer(Modifier.height(12.dp)) }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun PickRow(name: String, detail: String, cover: String?, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        if (cover == null) Image(painterResource(R.drawable.local_files_cover), null, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(4.dp)))
        else GlideImage(
            model = cover,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            loading = placeholder(R.drawable.placeholder),
            failure = placeholder(R.drawable.placeholder),
            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(4.dp)),
        )
        Column(Modifier.padding(start = 12.dp)) {
            Text(name, color = AppText, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, color = AppMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * Whether the row's ⋯ menu offers "Remove from Your Library": a playlist of someone else (its
 * owner known), an album, an artist or a show. The user's own playlists are deleted, not removed.
 */
internal fun removable(entry: LibraryEntry, me: String? = ProfileCache.id): Boolean {
    val uri = entry.uri
    if (entry.isFolder) return false
    if (uri.startsWith("spotify:playlist:")) return me != null && entry.ownerUri.isNotBlank() && entry.ownerUri != "spotify:user:$me"
    return uri.startsWith("spotify:album:") || uri.startsWith("spotify:artist:") || uri.startsWith("spotify:show:")
}

/**
 * A library row's ⋯ menu: pin it at the top, move a playlist or folder into another folder
 * (or back to the top level), delete a folder, remove what is not the user's own ([removable]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryItemSheet(entry: LibraryEntry, onDismiss: () -> Unit, onChanged: () -> Unit) {
    if (entry.uri.startsWith("ytmusic:")) {
        YtmItemMenu(entry, onDismiss, onChanged)
        return
    }
    val context = LocalContext.current
    var moving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var merging by remember { mutableStateOf(false) }
    fun act(edit: LibraryEdits.Edit, block: suspend () -> Unit) {
        LibraryEdits.run(context, edit, write = { block(); LibraryFolders.changed() })
        onDismiss()
    }
    val api = MyspotiRuntime.api
    LookSheet(onDismissRequest = onDismiss, containerColor = LibrarySheetColor) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                entry.name,
                color = AppText,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(20.dp, 0.dp, 20.dp, 8.dp),
            )
            if (!moving) {
                val shareable = entry.uri.startsWith("spotify:playlist:") ||
                    entry.uri.startsWith("spotify:album:") ||
                    entry.uri.startsWith("spotify:artist:") ||
                    entry.uri.startsWith("spotify:show:") ||
                    entry.uri.startsWith("ytmusic:")
                if (shareable) {
                    LibrarySheetRow(Icons.Outlined.Share, stringResource(R.string.context_menu_share)) {
                        SpotifyCode.show(ShareTarget(entry.uri, entry.name, entry.subtitle, entry.coverUri))
                        onDismiss()
                    }
                    LibrarySheetRow(Icons.Outlined.ContentCopy, stringResource(R.string.copy_link)) {
                        SpotifyCode.copyLink(context, entry.uri)
                        onDismiss()
                    }
                }
                if (entry.uri.startsWith("spotify:playlist:") || entry.uri.startsWith("spotify:album:")) {
                    LibrarySheetRow(Icons.AutoMirrored.Outlined.PlaylistPlay, stringResource(R.string.context_menu_play_next)) {
                        CollectionQueue.queue(entry.uri, next = true)
                        onDismiss()
                    }
                    LibrarySheetRow(Icons.AutoMirrored.Outlined.QueueMusic, stringResource(R.string.context_menu_add_to_queue)) {
                        CollectionQueue.queue(entry.uri, next = false)
                        onDismiss()
                    }
                }
                if (entry.uri.startsWith("spotify:")) {
                    LibrarySheetRow(Icons.Outlined.PushPin, stringResource(if (entry.pinned) R.string.library_unpin else R.string.library_pin)) {
                        act(LibraryEdits.Pin(entry.uri, !entry.pinned)) { if (entry.pinned) api.library.unpin(entry.uri) else api.library.pin(entry.uri) }
                    }
                }
                if (entry.uri.startsWith("spotify:") && (entry.isPlaylist || entry.isFolder)) {
                    LibrarySheetRow(Icons.Outlined.DriveFileMove, stringResource(R.string.library_move_to_folder)) { moving = true }
                }
                if (entry.uri.startsWith("spotify:playlist:") || entry.uri.startsWith("spotify:album:")) {
                    LibrarySheetRow(Icons.AutoMirrored.Filled.PlaylistAdd, stringResource(R.string.context_menu_add_to_playlist)) { merging = true }
                }
                if (entry.isFolder) {
                    LibrarySheetRow(Icons.Outlined.Delete, stringResource(R.string.folder_delete)) { deleting = true }
                }
                if (removable(entry)) {
                    LibrarySheetRow(Icons.Outlined.RemoveCircleOutline, stringResource(R.string.whats_new_remove_library)) {
                        SongPlayer.setSaved(entry.uri, false)
                        onDismiss()
                    }
                }
            } else {
                val folders by produceState<List<LibraryItem>?>(null) {
                    value = runCatching { api.library.items(folderUri = null, limit = 200).items.filter { it.kind == MediaKind.FOLDER && it.uri != entry.uri } }
                        .getOrDefault(emptyList())
                }
                LibrarySheetRow(Icons.Outlined.Home, stringResource(R.string.library_top_level)) {
                    act(LibraryEdits.Move(entry, null)) { api.library.moveToFolder(entry.uri, null) }
                }
                folders?.forEach { f ->
                    LibrarySheetRow(Icons.Outlined.Folder, f.name) {
                        act(LibraryEdits.Move(entry, f.uri)) { api.library.moveToFolder(entry.uri, f.uri) }
                    }
                }
            }
        }
    }
    if (merging) AddCollectionToPlaylistSheet(entry.uri, entry.name) { merging = false; onDismiss() }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        containerColor = LibrarySheetColor,
        text = { Text(stringResource(R.string.folder_delete_confirm, entry.name), color = AppText) },
        confirmButton = {
            TextButton(onClick = { deleting = false; act(LibraryEdits.Remove(entry.uri)) { api.library.deleteFolder(entry.uri) } }) {
                Text(stringResource(R.string.actions_picker_delete), color = AppDestructive)
            }
        },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.cancel), color = AppText) } },
    )
}
