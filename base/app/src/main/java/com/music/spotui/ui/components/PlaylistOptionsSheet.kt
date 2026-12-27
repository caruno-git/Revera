package com.music.spotui.ui.components

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.GroupRemove
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.PlaylistAccess
import app.myspoti.engine.R
import app.myspoti.extensions.Surface
import app.myspoti.host.android.MyspotiRuntime
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.catalog.CatalogRuntime
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.di.CollectionQueue
import com.music.spotui.extensions.ExtensionMenuEntries
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A playlist's overflow menu. On your own playlists: edit the name, description and cover, choose
 * who can see it (public, private, collaborative) and delete it. On someone else's: their
 * profile. [onChanged] reloads the page after an edit; [onDeleted] leaves it. Changes show
 * at once and are written in the app's own scope, so closing the sheet does not cancel them.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class)
@Composable
fun PlaylistOptionsSheet(
    page: ContextPageModel,
    onDismiss: () -> Unit,
    onChanged: () -> Unit,
    /** The name and description just saved, to show before Spotify has answered. */
    onEdited: (String, String) -> Unit,
    onDeleted: () -> Unit,
    onProfile: (String) -> Unit,
    /** "Add to this playlist" (search and suggestions), on your own playlists. */
    onAddSongs: (() -> Unit)? = null,
) {
    if (page.uri.startsWith("ytmusic:")) {
        YtmItemMenu(
            LibraryEntry(page.uri, page.name, page.ownerName, page.coverUri, true, uri = page.uri),
            onDismiss,
            onChanged,
            onDeleted = onDeleted,
        )
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun isMine() = ProfileCache.id?.let { page.ownerUri == "spotify:user:$it" } == true
    // The profile id is fetched once per session and is no Compose state: read again until it
    // is there (opened before it was, the sheet never showed the owner's options at all).
    var mine by remember { mutableStateOf(isMine()) }
    LaunchedEffect(Unit) {
        ProfileCache.ensure(context)
        withTimeoutOrNull(5_000L) { while (ProfileCache.id == null) delay(100L) }
        mine = isMine()
    }
    var access by remember { mutableStateOf<PlaylistAccess?>(null) }
    var published by remember { mutableStateOf<Boolean?>(null) }
    var activeDialog by remember { mutableStateOf<PlaylistDialog?>(null) }

    suspend fun refreshAccessState() {
        access = try {
            MyspotiRuntime.api.playlists.access(page.uri)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        published = try {
            MyspotiRuntime.api.playlists.published(page.uri)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    LaunchedEffect(page.uri, mine) {
        if (mine) refreshAccessState()
    }

    // Taps are sent one at a time, in order (SpotifySync); a refused one puts back what Spotify really has.
    fun restore() {
        scope.launch {
            refreshAccessState()
            Toast.makeText(context, R.string.playlist_change_refused, Toast.LENGTH_SHORT).show()
        }
    }

    fun setAccess(target: PlaylistAccess) {
        if (access == target) return
        access = target
        // Made private, it leaves the profile too (as in the official apps).
        if (target == PlaylistAccess.PRIVATE) published = false
        SpotifySync.setPlaylistAccess(page.uri, target) { ok -> if (!ok) restore() }
    }

    fun setPublished(on: Boolean) {
        if (published == on) return
        published = on
        SpotifySync.setPlaylistPublished(page.uri, on) { ok -> if (!ok) restore() }
    }

    val onSpotify = !CatalogRuntime.isCatalogUri(page.uri)
    LookSheet(onDismissRequest = onDismiss, containerColor = ClassicSheetBackground) {
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(20.dp, 0.dp, 20.dp, 12.dp)) {
                GlideImage(
                    model = page.coverUri,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(52.dp).clip(ClassicCoverShape4),
                )
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(page.name, color = AppText, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (page.ownerName.isNotBlank()) {
                        Text(
                            stringResource(R.string.playlist_by, page.ownerName),
                            color = AppMuted,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            HorizontalDivider(color = AppText.copy(alpha = 0.08f))
            Spacer(Modifier.height(6.dp))
            OptionRow(Icons.Outlined.Share, stringResource(R.string.context_menu_share)) {
                SpotifyCode.show(ShareTarget(page.uri, page.name, page.ownerName, page.coverUri))
                onDismiss()
            }
            OptionRow(Icons.Outlined.ContentCopy, stringResource(R.string.copy_link)) {
                SpotifyCode.copyLink(context, page.uri)
                onDismiss()
            }
            if (onSpotify) {
                QueueListRows(page.uri, page, onDismiss)
                if (page.uri.startsWith("spotify:playlist:")) {
                    OptionRow(Icons.Outlined.AddCircleOutline, stringResource(R.string.add_playlist_to_playlist)) {
                        activeDialog = PlaylistDialog.MERGE_INTO
                    }
                }
                when {
                    page.isBlend -> {
                        OptionRow(Icons.Outlined.Edit, stringResource(R.string.blend_rename)) {
                            activeDialog = PlaylistDialog.RENAME_BLEND
                        }
                        OptionRow(Icons.Outlined.PersonAdd, stringResource(R.string.blend_invite_more)) {
                            scope.launch {
                                val link = BlendInfo.recent[page.uri]?.group?.link ?: try {
                                    MyspotiRuntime.api.blends.group(page.uri).link
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    null
                                }
                                if (link == null) {
                                    Toast.makeText(context, R.string.blend_failed, Toast.LENGTH_SHORT).show()
                                } else {
                                    BlendInfo.share(context, link)
                                    onDismiss()
                                }
                            }
                        }
                        OptionRow(Icons.AutoMirrored.Outlined.Logout, stringResource(R.string.blend_leave)) {
                            activeDialog = PlaylistDialog.LEAVE_BLEND
                        }
                    }
                    mine -> {
                        onAddSongs?.let { add ->
                            OptionRow(Icons.Outlined.AddCircleOutline, stringResource(R.string.add_songs_title)) {
                                onDismiss()
                                add()
                            }
                        }
                        OptionRow(Icons.Outlined.Edit, stringResource(R.string.playlist_edit_details)) {
                            activeDialog = PlaylistDialog.EDIT
                        }
                        OptionRow(Icons.Outlined.PersonAdd, stringResource(R.string.playlist_invite_collaborators)) {
                            if (access != PlaylistAccess.COLLABORATIVE) setAccess(PlaylistAccess.COLLABORATIVE)
                            scope.launch {
                                val link = try {
                                    MyspotiRuntime.api.playlists.collaboratorInvite(page.uri)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    null
                                }
                                if (link == null) {
                                    Toast.makeText(context, R.string.playlist_invite_failed, Toast.LENGTH_SHORT).show()
                                    return@launch
                                }
                                val send = Intent(Intent.ACTION_SEND)
                                    .setType("text/plain")
                                    .putExtra(Intent.EXTRA_TEXT, context.getString(R.string.playlist_invite_message, page.name, link))
                                context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                onDismiss()
                            }
                        }
                        val a = access
                        fun change(target: PlaylistAccess, said: Int) {
                            setAccess(target)
                            Toast.makeText(context, said, Toast.LENGTH_SHORT).show()
                        }
                        when (a) {
                            null -> OptionRow(Icons.Outlined.Lock, stringResource(R.string.playlist_access_title), enabled = false) {}
                            PlaylistAccess.PRIVATE -> OptionRow(Icons.Outlined.Public, stringResource(R.string.playlist_make_public)) {
                                change(PlaylistAccess.PUBLIC, R.string.playlist_now_public)
                            }
                            PlaylistAccess.COLLABORATIVE -> OptionRow(Icons.Outlined.GroupRemove, stringResource(R.string.playlist_stop_collab)) {
                                activeDialog = PlaylistDialog.STOP_COLLAB
                            }
                            else -> OptionRow(Icons.Outlined.Lock, stringResource(R.string.playlist_make_private)) {
                                change(PlaylistAccess.PRIVATE, R.string.playlist_now_private)
                            }
                        }
                        if (a != null && a != PlaylistAccess.PRIVATE && published != null) {
                            val on = published == true
                            OptionRow(
                                if (on) Icons.Outlined.PersonRemove else Icons.Outlined.Person,
                                stringResource(if (on) R.string.playlist_remove_profile else R.string.playlist_add_profile),
                            ) {
                                setPublished(!on)
                                Toast.makeText(
                                    context,
                                    if (on) R.string.playlist_now_off_profile else R.string.playlist_now_on_profile,
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                        OptionRow(Icons.Outlined.Delete, stringResource(R.string.local_delete_playlist)) {
                            activeDialog = PlaylistDialog.DELETE
                        }
                    }
                    else -> {
                        if (page.canLeave) {
                            OptionRow(Icons.AutoMirrored.Outlined.Logout, stringResource(R.string.playlist_leave)) {
                                activeDialog = PlaylistDialog.LEAVE_PLAYLIST
                            }
                        }
                    }
                }
            }
            if (!mine && !page.isBlend && page.ownerUri.startsWith("spotify:user:")) {
                OptionRow(Icons.Outlined.Person, stringResource(R.string.go_to_profile)) {
                    onDismiss()
                    onProfile(page.ownerUri.substringAfterLast(':'))
                }
            }
            // Entries from extensions (menu.items), after the app's own.
            ExtensionMenuEntries(
                if (page.type == "album") Surface.ALBUM_MENU else Surface.PLAYLIST_MENU,
                page.uri,
                page.name,
                page.ownerName,
                onDone = onDismiss,
            )
        }
    }

    activeDialog?.let { dialog ->
        PlaylistOptionsDialogHost(
            active = dialog,
            page = page,
            published = published,
            context = context,
            onCloseDialog = { activeDialog = null },
            onDismissSheet = onDismiss,
            onChanged = onChanged,
            onEdited = onEdited,
            onDeleted = onDeleted,
            onAccessUpdated = { access = it },
            onRestore = ::restore,
        )
    }
}

@Composable
internal fun OptionRow(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp)
            .then(if (enabled) Modifier else Modifier.alpha(0.4f)),
    ) {
        Icon(icon, null, tint = AppText, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Text(label, color = AppText, fontSize = 16.sp)
    }
}

/** "Play next" and "Add to queue" for the whole list [uri]; [known] is its page when the screen has it. */
@Composable
internal fun QueueListRows(uri: String, known: ContextPageModel?, onDismiss: () -> Unit) {
    OptionRow(Icons.AutoMirrored.Outlined.PlaylistPlay, stringResource(R.string.context_menu_play_next)) {
        CollectionQueue.queue(uri, next = true, known = known)
        onDismiss()
    }
    OptionRow(Icons.AutoMirrored.Outlined.QueueMusic, stringResource(R.string.context_menu_add_to_queue)) {
        CollectionQueue.queue(uri, next = false, known = known)
        onDismiss()
    }
}
