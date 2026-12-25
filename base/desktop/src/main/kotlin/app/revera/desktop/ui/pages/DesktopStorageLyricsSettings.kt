/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopDownloadQuality
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun LyricsSettingsSection(
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()

    SettingsSectionCard(
        title = "Lyrics Display & Sync",
        subtitle = "Control karaoke timing, secondary lines, and opt-in providers.",
    ) {
        SettingsToggleRow(
            title = "Word-by-Word Karaoke Sync",
            description = "Highlight individual words when word-level timings are available.",
            checked = settings.wordSyncedLyrics,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(wordSyncedLyrics = enabled) } }
            },
        )
        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))
        SettingsToggleRow(
            title = "Show Translations",
            description = "Display translated lyric lines beneath original text when provided.",
            checked = settings.showLyricsTranslation,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(showLyricsTranslation = enabled) } }
            },
        )
        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))
        SettingsToggleRow(
            title = "Show Romanization",
            description = "Display phonetic romanized lines for non-Latin scripts.",
            checked = settings.showLyricsRomanization,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(showLyricsRomanization = enabled) } }
            },
        )
        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))
        SettingsToggleRow(
            title = "Extra Opt-In Sources (NetEase / Genius)",
            description = "Query NetEase and Genius as additional fallbacks when primary sources return no match.",
            checked = settings.lyricsExtraSources,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(lyricsExtraSources = enabled) } }
            },
        )
        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DesktopSecondaryButton(
                label = "Clear Lyrics Cache",
                icon = Icons.Rounded.DeleteOutline,
                onClick = {
                    scope.launch {
                        try {
                            services.lyrics.clearCache()
                            navigator.showStatus("Lyrics cache cleared")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            navigator.showStatus(e.message ?: "Failed to clear lyrics cache")
                        }
                    }
                },
            )
            DesktopSecondaryButton(
                label = "Provider Priority Order",
                icon = Icons.Rounded.Extension,
                onClick = { navigator.navigate(DesktopRoute.Extensions) },
            )
        }
    }
}

@Composable
internal fun StorageSettingsSection(
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val localLibrary by services.library.localLibrary.collectAsState()
    val activeDownloadDir = remember(settings.downloadDirectory, services.os.paths.downloadsDir) {
        settings.downloadDirectory.ifBlank { services.os.paths.downloadsDir.absolutePath }
    }

    SettingsSectionCard(
        title = "Downloads",
        subtitle = "Preferred offline audio quality and destination folder.",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Download Quality",
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DesktopDownloadQuality.entries.forEach { quality ->
                    DesktopFilterChip(
                        label = downloadQualityLabel(quality),
                        selected = settings.downloadQuality == quality,
                        onClick = {
                            scope.launch { services.settings.update { it.copy(downloadQuality = quality) } }
                        },
                    )
                }
            }
        }

        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Download Folder",
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = activeDownloadDir,
                color = palette.textSecondary,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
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
                        onClick = {
                            scope.launch { services.settings.update { it.copy(downloadDirectory = "") } }
                        },
                    )
                }
            }
        }
    }

    SettingsSectionCard(
        title = "Local Music Folders",
        subtitle = "Folders indexed into Local Files and desktop search.",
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
                        val picked = withContext(Dispatchers.IO) {
                            services.os.pickDirectory("Select Music Folder")
                        }
                        if (picked != null) {
                            try {
                                services.library.addLocalFolder(picked.absolutePath)
                                navigator.showStatus("Added ${picked.name}")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                navigator.showStatus(e.message ?: "Failed to add folder")
                            }
                        }
                    }
                },
            )
            DesktopSecondaryButton(
                label = if (localLibrary.scanning) "Scanning..." else "Rescan Folders",
                icon = Icons.Rounded.Refresh,
                enabled = !localLibrary.scanning && settings.localMusicDirectories.isNotEmpty(),
                onClick = {
                    scope.launch {
                        try {
                            services.library.scanLocalFolders()
                            navigator.showStatus("Local music scan finished")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            navigator.showStatus(e.message ?: "Scan failed")
                        }
                    }
                },
            )
        }

        if (settings.localMusicDirectories.isEmpty()) {
            Text(
                text = "No local folders configured yet.",
                color = palette.textSecondary,
                fontSize = 13.sp,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                settings.localMusicDirectories.forEach { dir ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(7.dp))
                            .background(palette.surfaceRaised)
                            .border(1.dp, palette.border.copy(alpha = 0.7f), RoundedCornerShape(7.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Folder,
                            contentDescription = null,
                            tint = palette.accent,
                            modifier = Modifier.size(16.dp),
                        )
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
                            onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) { services.os.revealInFileManager(File(dir)) }
                                }
                            },
                            size = 28.dp,
                            iconSize = 16.dp,
                        )
                        DesktopIconButton(
                            icon = Icons.Rounded.Close,
                            contentDescription = "Remove folder",
                            onClick = {
                                scope.launch { services.library.removeLocalFolder(dir) }
                            },
                            size = 28.dp,
                            iconSize = 16.dp,
                        )
                    }
                }
            }
        }
    }
}

private fun downloadQualityLabel(quality: DesktopDownloadQuality): String = when (quality) {
    DesktopDownloadQuality.BEST -> "Best Available"
    DesktopDownloadQuality.LOSSLESS_ONLY -> "Lossless Only"
    DesktopDownloadQuality.HIGH_320 -> "High (320 kbps)"
    DesktopDownloadQuality.COMPACT -> "Compact"
}
