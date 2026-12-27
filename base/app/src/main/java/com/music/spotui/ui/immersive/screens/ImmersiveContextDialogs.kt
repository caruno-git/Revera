/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * app/src/main/java/com/music/bitchord/ui/screens/DetailScreen.kt at edc1e6f. Modified for Myspoti, 2026-10.
 */
package com.music.spotui.ui.immersive.screens

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import app.myspoti.api.PlaylistMember
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.LibraryEdits
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.ui.components.AddSongsScreen
import com.music.spotui.ui.components.AlbumOptionsSheet
import com.music.spotui.ui.components.PlaylistOptionsSheet
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.sheets.ImmersiveAlertDialog
import com.music.spotui.ui.immersive.sheets.ImmersiveGlassSheet
import com.music.spotui.ui.immersive.sheets.ImmersiveSongOptionsSheet
import com.music.spotui.ui.navigation.profileRoute
import com.music.spotui.ui.screens.ContextViewModel
import com.music.spotui.ui.screens.MembersSheet
import com.music.spotui.ui.screens.TrackOrder
import com.music.spotui.ui.screens.TrackSort

@Composable
internal fun ContextDialogsAndSheets(
    navController: NavController,
    vm: ContextViewModel,
    p: ContextPageModel,
    ownPlaylist: Boolean,
    crew: List<PlaylistMember>,
    showMembers: Boolean,
    onDismissMembers: () -> Unit,
    onRequestLeave: () -> Unit,
    leaveAsk: Boolean,
    onDismissLeave: () -> Unit,
    addingSongs: Boolean,
    onDismissAddingSongs: () -> Unit,
    onOpenAddingSongs: () -> Unit,
    sortMenu: Boolean,
    sort: TrackOrder,
    onDismissSort: () -> Unit,
    onSelectSort: (TrackOrder) -> Unit,
    albumMenu: Boolean,
    onDismissAlbumMenu: () -> Unit,
    playlistMenu: Boolean,
    onDismissPlaylistMenu: () -> Unit,
    askRemoveDownloads: Boolean,
    onDismissRemoveDownloads: () -> Unit,
    menuSong: SongsModel?,
    onDismissMenuSong: () -> Unit,
    onRemoveFromPlaylist: (SongsModel) -> Unit,
) {
    val context = LocalContext.current
    if (showMembers && crew.size > 1) MembersSheet(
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
        onLeave = { onDismissMembers(); onRequestLeave() },
    ) { onDismissMembers() }
    if (leaveAsk) ImmersiveAlertDialog(
        onDismissRequest = onDismissLeave,
        title = { Text(stringResource(R.string.playlist_leave), color = Immersive.Text) },
        text = { Text(stringResource(R.string.playlist_leave_confirm, p.name), color = Immersive.TextSecondary) },
        confirmButton = {
            TextButton(onClick = {
                onDismissLeave()
                LibraryEdits.run(
                    context,
                    null,
                    write = { MyspotiRuntime.api.playlists.leave(p.uri) },
                    onDone = { ok -> if (ok) LibraryEdits.reloadSoon() },
                )
                navController.navigateUp()
            }) { Text(stringResource(R.string.playlist_leave_button), color = Immersive.Destructive) }
        },
        dismissButton = {
            TextButton(onClick = onDismissLeave) { Text(stringResource(R.string.cancel), color = Immersive.Text) }
        },
    )
    if (addingSongs) AddSongsScreen(p) { added ->
        onDismissAddingSongs()
        if (added) vm.reload()
    }
    if (sortMenu) TrackSortSheet(
        sort = sort,
        onDismiss = onDismissSort,
        onSort = onSelectSort,
    )
    if (albumMenu) AlbumOptionsSheet(p.uri, p.name, known = p) { onDismissAlbumMenu() }
    if (playlistMenu) PlaylistOptionsSheet(
        page = p,
        onAddSongs = if (p.type == "playlist" && vm.editableContext.value && !p.isBlend) onOpenAddingSongs else null,
        onDismiss = onDismissPlaylistMenu,
        onChanged = { vm.reload() },
        onEdited = { name, description -> vm.showDetails(name, description) },
        onDeleted = { navController.navigateUp() },
        onProfile = { navController.navigate(profileRoute(it, p.ownerName)) },
    )
    if (askRemoveDownloads) ImmersiveAlertDialog(
        onDismissRequest = onDismissRemoveDownloads,
        title = { Text(stringResource(R.string.playlist_entity_remove_download_dialog_title), style = Immersive.Headline) },
        text = { Text(stringResource(R.string.playlist_entity_remove_download_dialog_description), style = Immersive.Subhead) },
        confirmButton = {
            TextButton(onClick = {
                onDismissRemoveDownloads()
                OfflineCollections.remove(p.uri)
                Toast.makeText(context, context.getString(R.string.toast_undownload), Toast.LENGTH_SHORT).show()
            }) { Text(stringResource(R.string.playlist_entity_remove_download_dialog_positive_button), style = Immersive.BodyStrong.copy(color = Immersive.Accent)) }
        },
        dismissButton = {
            TextButton(onClick = onDismissRemoveDownloads) {
                Text(stringResource(R.string.add_to_playlist_button_cancel), style = Immersive.BodyStrong)
            }
        },
    )
    menuSong?.let { sel ->
        val inPlaylist = p.type == "playlist"
        val canRemove = inPlaylist && vm.editableContext.value
        ImmersiveSongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = onDismissMenuSong,
            // The removal entry only exists on a playlist page the user may change: nowhere else
            // is there a list to take the track out of.
            onRemoveFromPlaylist = if (canRemove) ({ onRemoveFromPlaylist(sel) }) else null,
            currentPlaylistId = if (inPlaylist) p.uri.substringAfterLast(':') else null,
        )
    }
}

/** Picking the current sort again reverses its direction. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrackSortSheet(sort: TrackOrder, onDismiss: () -> Unit, onSort: (TrackOrder) -> Unit) {
    ImmersiveGlassSheet(onDismiss) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(
                text = stringResource(R.string.filter_and_sort_sort_section_title),
                style = Immersive.Title,
                modifier = Modifier.padding(horizontal = Immersive.Gutter, vertical = 8.dp),
            )
            for (option in TrackSort.entries) {
                val selected = option == sort.sort
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) {
                            onSort(if (selected) sort.copy(reversed = !sort.reversed) else TrackOrder(option))
                            onDismiss()
                        }
                        .padding(horizontal = Immersive.Gutter, vertical = 14.dp),
                ) {
                    Text(
                        text = stringResource(option.label),
                        style = Immersive.Body.copy(color = if (selected) Immersive.Accent else Immersive.Text),
                        modifier = Modifier.weight(1f),
                    )
                    if (selected) {
                        Icon(
                            if (sort.reversed) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                            contentDescription = null,
                            tint = Immersive.Accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}
