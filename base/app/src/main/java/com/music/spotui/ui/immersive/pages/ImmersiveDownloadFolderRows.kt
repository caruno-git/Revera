package com.music.spotui.ui.immersive.pages

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.myspoti.engine.R
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.SafDownloadDir
import com.music.spotui.data.preferences.DownloadFolderPref
import com.music.spotui.ui.components.downloadFolderDetail
import com.music.spotui.ui.components.rememberSafFolderPicker
import com.music.spotui.ui.components.resetCustomDownloadFolder

/** Immersive Settings group for selecting a custom SAF/SD-card download folder or resetting to default. */
internal fun LazyListScope.immersiveDownloadFolderGroup() {
    immersiveGroup("download-folder", footerRes = R.string.settings_download_folder_footer) {
        row {
            val ctx = LocalContext.current
            val customUri = DownloadFolderPref.treeUri
            val pickFolder = rememberSafFolderPicker(ctx)
            val badge = when {
                customUri == null -> stringResource(R.string.settings_download_folder_badge_default)
                OfflineStore.hasCustomTreeAccess(ctx) -> stringResource(R.string.settings_download_folder_badge_ready)
                else -> stringResource(R.string.settings_download_folder_badge_lost)
            }
            ImmersiveGroupRow(
                title = stringResource(R.string.settings_download_folder_title),
                detail = downloadFolderDetail(ctx),
                value = badge,
                chevron = true,
                onClick = pickFolder,
            )
        }
        if (DownloadFolderPref.treeUri != null) {
            row {
                val ctx = LocalContext.current
                val label = SafDownloadDir.formatTreeLabel(DownloadFolderPref.treeUri.orEmpty())
                ImmersiveGroupRow(
                    title = stringResource(R.string.settings_download_folder_reset_title),
                    detail = if (label.isNotBlank()) {
                        stringResource(R.string.settings_download_folder_reset_from, label)
                    } else {
                        stringResource(R.string.settings_download_folder_reset_detail)
                    },
                    onClick = { resetCustomDownloadFolder(ctx) },
                )
            }
        }
        row {
            val ctx = LocalContext.current
            val scope = rememberCoroutineScope()
            val pending = com.music.spotui.data.offline.OfflineMigration.pendingCount(ctx)
            val running = com.music.spotui.data.offline.OfflineMigration.running
            if (running || pending > 0) {
                val pendingSize = android.text.format.Formatter.formatShortFileSize(
                    ctx, com.music.spotui.data.offline.OfflineMigration.pendingBytes(ctx)
                )
                ImmersiveGroupRow(
                    title = stringResource(R.string.settings_download_migrate_title),
                    detail = if (running) stringResource(
                        R.string.settings_download_migrate_progress,
                        com.music.spotui.data.offline.OfflineMigration.doneCount,
                        com.music.spotui.data.offline.OfflineMigration.totalCount,
                    ) else stringResource(R.string.settings_download_migrate_detail, pending, pendingSize),
                    onClick = {
                        if (!running) scope.launch {
                            val (moved, failed) = com.music.spotui.data.offline.OfflineMigration.migrateAll(ctx)
                            android.widget.Toast.makeText(
                                ctx, ctx.getString(R.string.settings_download_migrate_done, moved, failed),
                                android.widget.Toast.LENGTH_LONG,
                            ).show()
                        }
                    },
                )
            }
        }
    }
}
