package com.music.spotui.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.api.BlendInvitation
import app.myspoti.api.BlendInvitationState
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.InviteLinks
import com.music.spotui.data.api.LibraryEdits
import com.music.spotui.data.api.LibraryFolders
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.local.LibraryOrder
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.di.YtmRuntime
import com.music.spotui.ui.components.LookSheet
import com.music.spotui.ui.components.ProfileAvatar
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.localPlaylistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.navigation.profileRoute
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal val LibrarySheetColor: Color get() = tone(0xFF282828)

@Composable
internal fun LibrarySheetRow(icon: ImageVector, label: String, detail: String? = null, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        Icon(icon, null, tint = AppMuted, modifier = Modifier.size(26.dp))
        Spacer(Modifier.width(16.dp))
        Column {
            Text(label, color = AppText, fontSize = 16.sp)
            if (detail != null) Text(detail, color = AppMuted, fontSize = 12.sp)
        }
    }
}

/** A name prompt (new playlist / folder, rename). */
@Composable
fun NameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = LibrarySheetColor,
        title = { Text(title, color = AppText) },
        text = {
            TextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = tone(0xFF3A3A3A),
                    unfocusedContainerColor = tone(0xFF3A3A3A),
                    focusedTextColor = AppText,
                    unfocusedTextColor = AppText,
                    cursorColor = AppAccent,
                    focusedIndicatorColor = AppAccent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank(), onClick = { onConfirm(text.trim()) }) { Text(confirm, color = AppAccent) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.add_to_playlist_button_cancel), color = AppText) }
        },
    )
}

/** The Library's "+": a Spotify playlist, a Spotify folder, or a playlist on this phone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryCreateSheet(navController: NavController, onDismiss: () -> Unit, onLibraryChanged: () -> Unit) {
    val context = LocalContext.current
    var asking by remember { mutableStateOf<String?>(null) }
    when (asking) {
        "playlist" -> NameDialog(
            stringResource(R.string.create_playlist_content_description),
            context.getString(R.string.my_playlist),
            stringResource(R.string.create_playlist_create_button),
            onDismiss = onDismiss,
        ) { name ->
            if (YtmRuntime.chosen) MyspotiRuntime.scope.launch {
                try {
                    YtmRuntime.account.actions.createPlaylist(name)
                    onLibraryChanged()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    Toast.makeText(context, R.string.playlist_change_refused, Toast.LENGTH_SHORT).show()
                }
            } else SpotifySync.createPlaylistWithTrack(context, name, "")
            onDismiss()
        }
        "folder" -> NameDialog(
            stringResource(R.string.create_menu_item_folder_title),
            context.getString(R.string.create_folder_name_suggested_folder_name),
            stringResource(R.string.create_playlist_create_button),
            onDismiss = onDismiss,
        ) { name ->
            LibraryFolders.create(context, name)
            onDismiss()
        }
        "local" -> NameDialog(
            stringResource(R.string.local_playlist_new),
            context.getString(R.string.my_playlist),
            stringResource(R.string.create_playlist_create_button),
            onDismiss = onDismiss,
        ) { name ->
            val p = LocalPlaylists.create(name)
            onDismiss()
            navController.navigate(localPlaylistRoute(p.id))
        }
        "blend" -> BlendSheet(navController, onDismiss)
        else -> LookSheet(onDismissRequest = onDismiss, containerColor = LibrarySheetColor) {
            Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
                LibrarySheetRow(Icons.AutoMirrored.Filled.PlaylistAdd, stringResource(R.string.assisted_curation_search_playlist)) { asking = "playlist" }
                if (!YtmRuntime.chosen) {
                    LibrarySheetRow(Icons.Outlined.Group, stringResource(R.string.blend_title), stringResource(R.string.blend_detail)) { asking = "blend" }
                    LibrarySheetRow(Icons.Outlined.CreateNewFolder, stringResource(R.string.create_menu_item_folder_title)) { asking = "folder" }
                }
                LibrarySheetRow(Icons.Outlined.PhoneAndroid, stringResource(R.string.local_playlist_new), stringResource(R.string.local_add_note)) { asking = "local" }
            }
        }
    }
}

/**
 * Spotify Blend: an invitation link to send, or one received to join with.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BlendSheet(navController: NavController, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val blends = MyspotiRuntime.api.blends
    var joining by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    fun say(res: Int) = Toast.makeText(context, context.getString(res), Toast.LENGTH_SHORT).show()
    if (joining) NameDialog(
        stringResource(R.string.blend_join_title),
        "",
        stringResource(R.string.blend_join_button),
        onDismiss = { joining = false },
    ) { link ->
        joining = false
        busy = true
        scope.launch {
            val opened = runCatching {
                val invitation = blends.invitation(link)
                when (invitation.state) {
                    BlendInvitationState.JOINABLE, BlendInvitationState.UNKNOWN -> blends.join(link)
                    BlendInvitationState.JOINED -> invitation.playlist
                    BlendInvitationState.WAITING -> { say(R.string.blend_own_invite); null }
                    BlendInvitationState.FULL -> { say(R.string.blend_full); null }
                    BlendInvitationState.DELETED -> { say(R.string.blend_deleted); null }
                }
            }.onFailure {
                say(if (it is IllegalArgumentException) R.string.blend_bad_link else R.string.blend_failed)
            }.getOrNull()
            busy = false
            if (opened != null) { onDismiss(); navController.navigate(playlistRoute(opened.substringAfterLast(':'))) }
        }
    }
    LookSheet(onDismissRequest = onDismiss, containerColor = LibrarySheetColor) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                stringResource(R.string.blend_title),
                color = AppText,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(20.dp, 0.dp, 20.dp, 8.dp),
            )
            if (busy) Text(stringResource(R.string.blend_working), color = AppMuted, fontSize = 14.sp, modifier = Modifier.padding(20.dp, 12.dp))
            else {
                LibrarySheetRow(Icons.Outlined.Share, stringResource(R.string.blend_invite)) {
                    busy = true
                    scope.launch {
                        val link = runCatching { blends.invite().link }.getOrNull()
                        busy = false
                        if (link == null) return@launch say(R.string.blend_failed)
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, context.getString(R.string.blend_invite_message, link))
                        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        onDismiss()
                    }
                }
                LibrarySheetRow(Icons.Outlined.Link, stringResource(R.string.blend_join)) { joining = true }
            }
        }
    }
}

/**
 * A Blend invitation link opened from outside (see InviteLinks.blend): who invites, and "Join".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlendInviteSheet(link: InviteLinks.BlendLink, navController: NavController, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val api = MyspotiRuntime.api
    var invitation by remember(link) { mutableStateOf<BlendInvitation?>(null) }
    var failed by remember(link) { mutableStateOf(false) }
    var busy by remember(link) { mutableStateOf(false) }
    fun open(uri: String) { onDismiss(); navController.navigate(playlistRoute(uri.substringAfterLast(':'))) }
    LaunchedEffect(link) {
        api.ready.first { it }
        runCatching { api.blends.invitation(link.id) }
            .onSuccess { v ->
                val joinedPlaylist = v.playlist
                if (v.state == BlendInvitationState.JOINED && joinedPlaylist != null) open(joinedPlaylist)
                else invitation = v
            }
            .onFailure { failed = true }
    }
    LookSheet(onDismissRequest = onDismiss, containerColor = LibrarySheetColor) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(24.dp, 0.dp, 24.dp, 20.dp),
        ) {
            val v = invitation
            val inviter = v?.inviter
            val own = v?.state == BlendInvitationState.WAITING
            val joinable = v?.state == BlendInvitationState.JOINABLE || v?.state == BlendInvitationState.UNKNOWN
            ProfileAvatar(inviter?.imageUrl, inviter?.name, 88.dp)
            Spacer(Modifier.height(16.dp))
            val title = when {
                failed -> stringResource(R.string.blend_failed)
                v == null -> stringResource(R.string.blend_title)
                joinable && inviter != null -> stringResource(R.string.blend_invited_by, inviter.name)
                else -> v.title ?: stringResource(R.string.blend_title)
            }
            Text(title, color = AppText, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            val detail = when {
                v == null && !failed -> stringResource(R.string.blend_working)
                v == null -> null
                joinable -> stringResource(R.string.blend_detail)
                else -> v.subtitle
            }
            if (detail != null) Text(detail, color = AppMuted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
            Spacer(Modifier.height(24.dp))
            if (joinable) Button(
                enabled = !busy,
                onClick = {
                    busy = true
                    scope.launch {
                        val uri = runCatching { api.blends.join(link.id) }.getOrNull()
                        busy = false
                        if (uri == null) Toast.makeText(context, context.getString(R.string.blend_failed), Toast.LENGTH_SHORT).show()
                        else {
                            Api.HomeCache.libraryRoot = null
                            LibraryEdits.reloadSoon()
                            open(uri)
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = AppAccent, contentColor = Color.Black),
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) { Text(stringResource(if (busy) R.string.blend_working else R.string.blend_join_button), fontWeight = FontWeight.Bold, fontSize = 16.sp) }
            if (own) Button(
                onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, context.getString(R.string.blend_invite_message, "https://open.spotify.com/blend/taste-match/${link.id}"))
                    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = AppText, contentColor = AppBackground),
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) { Text(stringResource(R.string.blend_invite), fontWeight = FontWeight.Bold, fontSize = 16.sp) }
            TextButton(onClick = onDismiss, modifier = Modifier.padding(top = 4.dp)) {
                Text(stringResource(R.string.blend_later), color = AppText)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryAccountSheet(
    account: AccountModel,
    navController: NavController,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current
    LookSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = tone(0xFF1A1A1A),
    ) {
        Column(modifier = Modifier.navigationBarsPadding()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(16.dp, 4.dp, 16.dp, 16.dp),
            ) {
                Box(
                    modifier = Modifier.size(56.dp).clip(CircleShape).background(tone(0xFF3A3A3A)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (account.imageUrl.isNotBlank()) AccountAvatar(account.imageUrl, 56.dp)
                    else Icon(Icons.Default.Person, contentDescription = null, tint = AppText, modifier = Modifier.size(30.dp))
                }
                Spacer(modifier = Modifier.width(14.dp))
                Column {
                    Text(account.name.ifBlank { stringResource(R.string.spotify_user) }, color = AppText, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (account.email.isNotBlank()) Text(account.email, color = AppMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (account.plan.isNotBlank()) Text(stringResource(R.string.spotify_plan, account.plan), color = AppAccent, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
            HorizontalDivider(color = tone(0xFF2A2A2A))
            ProfileCache.id?.let { myId ->
                AccountRow(stringResource(R.string.view_profile)) {
                    onDismiss()
                    navController.navigate(profileRoute(myId, account.name))
                }
            }
            AccountRow(stringResource(R.string.settings_title)) {
                onDismiss()
                navController.navigate(Routes.Settings.route)
            }
            AccountRow(stringResource(R.string.account_page_title) + "  \u2197") {
                onDismiss()
                AccountBrowser.open(context, AccountBrowser.ACCOUNT_URL)
            }
            HorizontalDivider(color = tone(0xFF2A2A2A))
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun AccountRow(label: String, tint: Color = AppText, onClick: () -> Unit) {
    Text(
        text = label,
        color = tint,
        fontSize = 15.sp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(20.dp, 16.dp),
    )
}

/** "Sort by": custom order (moved by hand), alphabetical or by creator. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibrarySortSheet(onDismiss: () -> Unit) {
    LookSheet(onDismissRequest = onDismiss, containerColor = LibrarySheetColor) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(
                stringResource(R.string.filter_and_sort_sort_section_title),
                color = AppText,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            for (sort in LibraryOrder.Sort.entries) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable { LibraryOrder.choose(sort); onDismiss() }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                ) {
                    val selected = LibraryOrder.sort == sort
                    Text(
                        stringResource(sortLabel(sort)),
                        color = if (selected) AppAccent else AppText,
                        fontSize = 16.sp,
                        modifier = Modifier.weight(1f),
                    )
                    if (selected) Icon(Icons.Default.Check, contentDescription = null, tint = AppAccent, modifier = Modifier.size(20.dp))
                }
            }
            Text(
                stringResource(R.string.library_reorder_hint),
                color = AppMuted,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            Text(
                stringResource(R.string.library_reorder_reset),
                color = AppText,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.fillMaxWidth().clickable { LibraryOrder.reset(); onDismiss() }.padding(horizontal = 20.dp, vertical = 14.dp),
            )
        }
    }
}
