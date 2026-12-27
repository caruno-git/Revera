/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopDownloadQuality
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopReveraIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun LibraryStorageSettingsSection(
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    showDownloads: Boolean = true,
    showLocalFolders: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val localLibrary by services.library.localLibrary.collectAsState()
    val activeDownloadDir = remember(settings.downloadDirectory, services.os.paths.downloadsDir) {
        settings.downloadDirectory.ifBlank { services.os.paths.downloadsDir.absolutePath }
    }

    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (showDownloads) {
            SettingsGroup(title = "Downloads") {
                SettingsControlBlock(
                    title = "Download Quality",
                    description = "Audio quality saved for offline tracks.",
                    icon = DesktopReveraIcons.Downloads,
                    iconTint = palette.accent,
                ) {
                    SettingsSegmentedPills(
                        options = DesktopDownloadQuality.entries,
                        selected = settings.downloadQuality,
                        labelOf = ::downloadQualityLabel,
                        onSelect = { quality ->
                            scope.launch { services.settings.update { it.copy(downloadQuality = quality) } }
                        },
                    )
                }

                SettingsRowDivider()

                SettingsControlBlock(
                    title = "Download Folder",
                    description = activeDownloadDir,
                    icon = Icons.Rounded.Folder,
                    iconTint = Color(0xFF3B82F6),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DesktopSecondaryButton(
                            label = "Choose Folder...",
                            icon = Icons.Rounded.Folder,
                            onClick = {
                                scope.launch {
                                    val picked = withContext(Dispatchers.IO) {
                                        services.os.pickDirectory("Select Download Folder", File(activeDownloadDir))
                                    }
                                    if (picked != null) {
                                        services.settings.update { it.copy(downloadDirectory = picked.absolutePath) }
                                        navigator.showStatus("Download folder updated")
                                    }
                                }
                            },
                        )
                        DesktopSecondaryButton(
                            label = "Open Folder",
                            icon = Icons.Rounded.FolderOpen,
                            onClick = {
                                scope.launch {
                                    val dir = File(activeDownloadDir).apply { if (!exists()) mkdirs() }
                                    withContext(Dispatchers.IO) { services.os.revealInFileManager(dir) }
                                }
                            },
                        )
                        if (settings.downloadDirectory.isNotBlank()) {
                            DesktopSecondaryButton(
                                label = "Use Default",
                                onClick = { scope.launch { services.settings.update { it.copy(downloadDirectory = "") } } },
                            )
                        }
                    }
                }
            }
        }

        if (showLocalFolders) {
            SettingsGroup(title = "Local Music Folders") {
                SettingsControlBlock(
                    title = "Indexed Audio Folders",
                    description = "Folders scanned into Local Files and search.",
                    icon = DesktopReveraIcons.LocalFiles,
                    iconTint = Color(0xFF14B8A6),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DesktopPrimaryButton(
                            label = "Add Folder...",
                            icon = Icons.Rounded.CreateNewFolder,
                            onClick = {
                                scope.launch {
                                    val picked = withContext(Dispatchers.IO) { services.os.pickDirectory("Select Music Folder") }
                                    if (picked != null) {
                                        runTrackAction(navigator, "Failed to add folder") {
                                            services.library.addLocalFolder(picked.absolutePath)
                                            navigator.showStatus("Added ${picked.name}")
                                        }
                                    }
                                }
                            },
                        )
                        DesktopSecondaryButton(
                            label = if (localLibrary.scanning) "Scanning..." else "Rescan",
                            icon = Icons.Rounded.Refresh,
                            enabled = !localLibrary.scanning && settings.localMusicDirectories.isNotEmpty(),
                            onClick = {
                                scope.launch {
                                    runTrackAction(navigator, "Scan failed") {
                                        services.library.scanLocalFolders()
                                        navigator.showStatus("Local music scan finished")
                                    }
                                }
                            },
                        )
                    }

                    if (settings.localMusicDirectories.isEmpty()) {
                        Text("No local folders configured yet.", color = palette.textMuted, fontSize = 12.sp)
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            settings.localMusicDirectories.forEach { dir ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color.White.copy(alpha = 0.06f))
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Rounded.Folder, contentDescription = null, tint = palette.accent, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = dir,
                                        color = palette.textPrimary,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    DesktopIconButton(
                                        icon = Icons.Rounded.FolderOpen,
                                        contentDescription = "Open folder",
                                        onClick = { scope.launch { withContext(Dispatchers.IO) { services.os.revealInFileManager(File(dir)) } } },
                                        size = 28.dp,
                                        iconSize = 15.dp,
                                    )
                                    DesktopIconButton(
                                        icon = Icons.Rounded.Close,
                                        contentDescription = "Remove folder",
                                        onClick = { scope.launch { services.library.removeLocalFolder(dir) } },
                                        size = 28.dp,
                                        iconSize = 15.dp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun downloadQualityLabel(quality: DesktopDownloadQuality): String = when (quality) {
    DesktopDownloadQuality.BEST -> "Best"
    DesktopDownloadQuality.LOSSLESS_ONLY -> "Lossless"
    DesktopDownloadQuality.HIGH_320 -> "320 kbps"
    DesktopDownloadQuality.COMPACT -> "Compact"
}
