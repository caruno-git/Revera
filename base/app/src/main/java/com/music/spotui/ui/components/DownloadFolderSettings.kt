package com.music.spotui.ui.components

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.SafDownloadDir
import com.music.spotui.data.preferences.DownloadFolderPref
import com.music.spotui.data.preferences.isPublicDownloads
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText

/**
 * Launches Android's system SAF directory picker (`OpenDocumentTree`), persists read+write URI
 * permissions, and updates [DownloadFolderPref] + [OfflineStore].
 */
@Composable
internal fun rememberSafFolderPicker(context: Context): () -> Unit {
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (SafDownloadDir.takePersistablePermission(context, uri)) {
            val previous = DownloadFolderPref.treeUri
            DownloadFolderPref.set(context, uri.toString())
            if (previous != null && previous != uri.toString() && !OfflineStore.usesTreeUri(previous)) {
                SafDownloadDir.releasePersistablePermission(context, Uri.parse(previous))
            }
            Toast.makeText(
                context,
                context.getString(R.string.settings_download_folder_selected, SafDownloadDir.formatTreeLabel(uri.toString())),
                Toast.LENGTH_SHORT,
            ).show()
        } else {
            Toast.makeText(
                context,
                context.getString(R.string.settings_download_folder_permission_failed),
                Toast.LENGTH_LONG,
            ).show()
        }
    }
    return {
        val initial = DownloadFolderPref.treeUri?.let(Uri::parse)
        runCatching { launcher.launch(initial) }.onFailure {
            Toast.makeText(
                context,
                context.getString(R.string.settings_download_folder_picker_unavailable),
                Toast.LENGTH_LONG,
            ).show()
        }
    }
}

/** Resets custom SAF folder selection back to the default storage location without removing files. */
internal fun resetCustomDownloadFolder(context: Context) {
    val previous = DownloadFolderPref.treeUri
    DownloadFolderPref.clear(context)
    if (previous != null && !OfflineStore.usesTreeUri(previous)) {
        SafDownloadDir.releasePersistablePermission(context, Uri.parse(previous))
    }
    Toast.makeText(
        context,
        context.getString(R.string.settings_download_folder_reset_done),
        Toast.LENGTH_SHORT,
    ).show()
}

/** Human-readable path + access state for the current download destination. */
@Composable
internal fun downloadFolderDetail(context: Context): String {
    val customUri = DownloadFolderPref.treeUri
    if (customUri != null) {
        val label = SafDownloadDir.formatTreeLabel(customUri)
        val granted = OfflineStore.hasCustomTreeAccess(context)
        return if (granted) {
            stringResource(R.string.settings_download_folder_custom_ready, label)
        } else {
            stringResource(R.string.settings_download_folder_custom_lost, label)
        }
    }
    val legacy = com.music.spotui.data.local.MediaLibrary.legacyFolder(context)
    if (legacy != null && legacy.isDirectory) {
        return if (OfflineStore.canWritePublic(context)) {
            stringResource(R.string.settings_download_folder_custom_ready, legacy.path)
        } else {
            stringResource(R.string.settings_download_folder_custom_lost, legacy.path)
        }
    }
    return if (isPublicDownloads(context) && OfflineStore.canWritePublic(context)) {
        stringResource(R.string.settings_download_folder_default_public)
    } else {
        stringResource(R.string.settings_download_folder_default_private)
    }
}

/** Classic Settings rows for choosing a custom SAF / SD-card folder and resetting to default. */
@Composable
internal fun ClassicDownloadFolderSettings() {
    val ctx = LocalContext.current
    val customUri = DownloadFolderPref.treeUri
    val pickFolder = rememberSafFolderPicker(ctx)
    Column(
        Modifier
            .fillMaxWidth()
            .clickable { pickFolder() }
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.settings_download_folder_title), color = AppText, fontSize = 16.sp)
        Text(
            downloadFolderDetail(ctx),
            color = AppMuted,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
    if (customUri != null) {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable { resetCustomDownloadFolder(ctx) }
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            Text(stringResource(R.string.settings_download_folder_reset_title), color = AppAccent, fontSize = 15.sp)
            Text(
                stringResource(R.string.settings_download_folder_reset_detail),
                color = AppMuted,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
    val scope = rememberCoroutineScope()
    val pending = com.music.spotui.data.offline.OfflineMigration.pendingCount(ctx)
    val running = com.music.spotui.data.offline.OfflineMigration.running
    if (running || pending > 0) {
        val pendingSize = android.text.format.Formatter.formatShortFileSize(
            ctx, com.music.spotui.data.offline.OfflineMigration.pendingBytes(ctx)
        )
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = !running) {
                    scope.launch {
                        val (moved, failed) = com.music.spotui.data.offline.OfflineMigration.migrateAll(ctx)
                        Toast.makeText(ctx, ctx.getString(R.string.settings_download_migrate_done, moved, failed), Toast.LENGTH_LONG).show()
                    }
                }
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            Text(stringResource(R.string.settings_download_migrate_title), color = AppAccent, fontSize = 15.sp)
            Text(
                if (running) stringResource(
                    R.string.settings_download_migrate_progress,
                    com.music.spotui.data.offline.OfflineMigration.doneCount,
                    com.music.spotui.data.offline.OfflineMigration.totalCount,
                ) else stringResource(R.string.settings_download_migrate_detail, pending, pendingSize),
                color = AppMuted,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
internal fun MediaLibraryUsageRow() {
    if (!com.music.spotui.data.local.MediaLibrary.hasIndexedTracks) return
    val size = android.text.format.Formatter.formatShortFileSize(LocalContext.current, OfflineStore.libraryBytes())
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
        Text(stringResource(R.string.settings_section_media_library), color = AppText, fontSize = 16.sp)
        Text(stringResource(R.string.downloads_size, size), color = AppMuted, fontSize = 12.sp)
    }
}
