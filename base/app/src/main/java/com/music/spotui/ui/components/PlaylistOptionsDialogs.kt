package com.music.spotui.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.myspoti.api.PlaylistAccess
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.api.LibraryEdits
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.ui.screens.NameDialog
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppDestructive
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

internal enum class PlaylistDialog {
    MERGE_INTO,
    EDIT,
    RENAME_BLEND,
    LEAVE_BLEND,
    STOP_COLLAB,
    LEAVE_PLAYLIST,
    DELETE,
}

private sealed interface CoverChange {
    data object Keep : CoverChange
    data object Remove : CoverChange
    class New(val jpeg: ByteArray, val preview: Bitmap) : CoverChange
}

@Composable
internal fun PlaylistOptionsDialogHost(
    active: PlaylistDialog,
    page: ContextPageModel,
    published: Boolean?,
    context: Context,
    onCloseDialog: () -> Unit,
    onDismissSheet: () -> Unit,
    onChanged: () -> Unit,
    onEdited: (String, String) -> Unit,
    onDeleted: () -> Unit,
    onAccessUpdated: (PlaylistAccess) -> Unit,
    onRestore: () -> Unit,
) {
    when (active) {
        PlaylistDialog.MERGE_INTO -> AddCollectionToPlaylistSheet(
            page.uri,
            stringResource(R.string.add_playlist_to_playlist),
        ) {
            onCloseDialog()
            onDismissSheet()
        }

        PlaylistDialog.EDIT -> EditDetailsDialog(page, onDismiss = onCloseDialog) { name, description, cover ->
            onCloseDialog()
            // Name and description show at once, in the page and in the library; the cover needs the page again.
            if (name != page.name || description != page.description) onEdited(name, description)
            val renamed = if (name != page.name) LibraryEdits.Rename(page.uri, name) else null
            onDismissSheet()
            LibraryEdits.run(
                context,
                renamed,
                write = {
                    if (name != page.name) MyspotiRuntime.api.playlists.rename(page.uri, name)
                    if (description != page.description) MyspotiRuntime.api.playlists.setDescription(page.uri, description)
                    when (cover) {
                        is CoverChange.New -> MyspotiRuntime.api.playlists.setCover(page.uri, cover.jpeg)
                        CoverChange.Remove -> MyspotiRuntime.api.playlists.setCover(page.uri, null)
                        CoverChange.Keep -> {}
                    }
                },
                onDone = { ok ->
                    if (ok) Toast.makeText(context, R.string.playlist_saved, Toast.LENGTH_SHORT).show()
                    // Refused: the page goes back to what Spotify has; a new cover shows only once it is read again.
                    if (!ok || cover != CoverChange.Keep) onChanged()
                },
            )
        }

        PlaylistDialog.RENAME_BLEND -> NameDialog(
            stringResource(R.string.blend_rename),
            page.name,
            stringResource(R.string.local_rename),
            onDismiss = onCloseDialog,
        ) { name ->
            onCloseDialog()
            onDismissSheet()
            if (name == page.name) return@NameDialog
            onEdited(name, page.description)
            LibraryEdits.run(
                context,
                LibraryEdits.Rename(page.uri, name),
                write = { MyspotiRuntime.api.blends.rename(page.uri, name) },
                onDone = { ok -> if (!ok) onChanged() },
            )
        }

        PlaylistDialog.LEAVE_BLEND -> PlaylistDestructiveConfirmDialog(
            title = stringResource(R.string.blend_leave),
            message = stringResource(R.string.blend_leave_confirm, page.name),
            confirmLabel = stringResource(R.string.blend_leave_button),
            onDismiss = onCloseDialog,
            onConfirm = {
                onCloseDialog()
                // The Blend leaves the library and the page closes now; a refusal brings it back.
                BlendInfo.recent.remove(page.uri)
                LibraryEdits.run(
                    context,
                    LibraryEdits.Remove(page.uri),
                    write = { MyspotiRuntime.api.blends.leave(page.uri) },
                )
                onDismissSheet()
                onDeleted()
            },
        )

        PlaylistDialog.STOP_COLLAB -> {
            // Public (listed on the profile): collaborators are removed; private: they become listeners.
            val isPublic = published == true
            PlaylistDestructiveConfirmDialog(
                title = stringResource(R.string.playlist_stop_collab),
                message = stringResource(
                    if (isPublic) R.string.playlist_stop_collab_public else R.string.playlist_stop_collab_private,
                    page.name,
                ),
                confirmLabel = stringResource(R.string.playlist_stop_collab),
                onDismiss = onCloseDialog,
                onConfirm = {
                    onCloseDialog()
                    onAccessUpdated(if (isPublic) PlaylistAccess.PUBLIC else PlaylistAccess.PRIVATE)
                    Toast.makeText(context, R.string.playlist_now_solo, Toast.LENGTH_SHORT).show()
                    // Written in order with the other visibility taps; a refusal puts back what Spotify has.
                    SpotifySync.stopPlaylistCollaboration(page.uri) { ok -> if (ok) onChanged() else onRestore() }
                },
            )
        }

        PlaylistDialog.LEAVE_PLAYLIST -> PlaylistDestructiveConfirmDialog(
            title = stringResource(R.string.playlist_leave),
            message = stringResource(R.string.playlist_leave_confirm, page.name),
            confirmLabel = stringResource(R.string.playlist_leave_button),
            onDismiss = onCloseDialog,
            onConfirm = {
                onCloseDialog()
                // The page closes now (as in the Web Player); a refusal says so, and the library is read again.
                LibraryEdits.run(
                    context,
                    null,
                    write = { MyspotiRuntime.api.playlists.leave(page.uri) },
                    onDone = { ok -> if (ok) LibraryEdits.reloadSoon() },
                )
                onDismissSheet()
                onDeleted()
            },
        )

        PlaylistDialog.DELETE -> PlaylistDestructiveConfirmDialog(
            title = null,
            message = stringResource(R.string.playlist_delete_confirm, page.name),
            messageColor = AppText,
            confirmLabel = stringResource(R.string.actions_picker_delete),
            onDismiss = onCloseDialog,
            onConfirm = {
                onCloseDialog()
                // The playlist leaves the library and the page closes now; a refusal brings it back.
                LibraryEdits.run(
                    context,
                    LibraryEdits.Remove(page.uri),
                    write = { MyspotiRuntime.api.playlists.delete(page.uri) },
                )
                onDismissSheet()
                onDeleted()
            },
        )
    }
}

@Composable
private fun PlaylistDestructiveConfirmDialog(
    title: String?,
    message: String,
    confirmLabel: String,
    messageColor: androidx.compose.ui.graphics.Color = AppMuted,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    LookAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ClassicSheetBackground,
        title = title?.let { { Text(it, color = AppText) } },
        text = { Text(message, color = messageColor) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(confirmLabel, color = AppDestructive)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel), color = AppText)
            }
        },
    )
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun EditDetailsDialog(
    page: ContextPageModel,
    onDismiss: () -> Unit,
    onSave: (String, String, CoverChange) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(page.name) }
    var description by remember { mutableStateOf(page.description) }
    var cover by remember { mutableStateOf<CoverChange>(CoverChange.Keep) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val made = withContext(Dispatchers.Default) {
                try {
                    coverJpeg(context, uri)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
            if (made != null) cover = CoverChange.New(made.first, made.second)
        }
    }
    val fieldColors = classicOutlinedFieldColors()
    LookAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ClassicSheetBackground,
        title = { Text(stringResource(R.string.playlist_edit_details), color = AppText) },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val c = cover
                    Box(
                        Modifier
                            .size(96.dp)
                            .clip(ClassicCoverShape4)
                            .background(tone(0xFF3A3A3A))
                            .clickable { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    ) {
                        when (c) {
                            is CoverChange.New -> Image(c.preview.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.size(96.dp))
                            CoverChange.Remove -> {}
                            CoverChange.Keep -> GlideImage(
                                page.coverUri,
                                null,
                                contentScale = ContentScale.Crop,
                                failure = placeholder(R.drawable.placeholder),
                                modifier = Modifier.size(96.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        TextButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                            Text(stringResource(R.string.playlist_change_cover), color = AppText)
                        }
                        TextButton(onClick = { cover = CoverChange.Remove }) {
                            Text(stringResource(R.string.playlist_remove_cover), color = AppMuted)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    name,
                    { name = it },
                    label = { Text(stringResource(R.string.playlist_name_label)) },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    description,
                    { description = it },
                    label = { Text(stringResource(R.string.playlist_description_label)) },
                    minLines = 2,
                    maxLines = 4,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = { onSave(name.trim(), description.trim(), cover) }) {
                Text(stringResource(R.string.playlist_save), color = AppAccent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel), color = AppText)
            }
        },
    )
}

/** The picked image as Spotify takes a cover: square, 640 px, JPEG under 256 KB. */
private fun coverJpeg(context: Context, uri: Uri): Pair<ByteArray, Bitmap> {
    val source = context.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it) }
        ?: error("not an image")
    val side = minOf(source.width, source.height)
    val square = Bitmap.createBitmap(source, (source.width - side) / 2, (source.height - side) / 2, side, side)
    if (square !== source) source.recycle()
    val scaled = Bitmap.createScaledBitmap(square, 640, 640, true)
    if (scaled !== square) square.recycle()
    var quality = 90
    var bytes: ByteArray
    do {
        bytes = ByteArrayOutputStream().also { scaled.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
        quality -= 10
    } while (bytes.size > 256 * 1024 && quality > 30)
    return bytes to scaled
}
