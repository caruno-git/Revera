/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopDownloadQuality
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import kotlinx.coroutines.CancellationException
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
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    val scope = rememberCoroutineScope()
    val localLibrary by services.library.localLibrary.collectAsState()
    val downloads by services.downloads.items.collectAsState()
    val activeDownloadDir = remember(settings.downloadDirectory, services.os.paths.downloadsDir) {
        settings.downloadDirectory.ifBlank { services.os.paths.downloadsDir.absolutePath }
    }
    val downloadFolderDisplayName = remember(settings.downloadDirectory, activeDownloadDir, ru) {
        if (settings.downloadDirectory.isBlank()) {
            if (ru) "\u041F\u0430\u043F\u043A\u0430 \u0437\u0430\u0433\u0440\u0443\u0437\u043E\u043A Revera" else "Revera Downloads folder"
        } else {
            File(activeDownloadDir).name.ifBlank { activeDownloadDir }
        }
    }

    var folderMetrics by remember { mutableStateOf<Map<String, LocalFolderMetric>>(emptyMap()) }
    var measuringFolders by remember { mutableStateOf(false) }

    var storageSnapshot by remember { mutableStateOf<StorageBreakdownSnapshot?>(null) }
    var measuringStorage by remember { mutableStateOf(false) }
    var storageError by remember { mutableStateOf<String?>(null) }
    var clearingCategory by remember { mutableStateOf<StorageCategory?>(null) }
    var clearingAll by remember { mutableStateOf(false) }
    var storageRefreshTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(showLocalFolders, settings.localMusicDirectories, localLibrary.tracks.size, localLibrary.scanning) {
        if (!showLocalFolders) return@LaunchedEffect
        measuringFolders = true
        val trackPaths = localLibrary.tracks.mapNotNull { it.toAudioTrack().localPath }
        folderMetrics = try {
            withContext(Dispatchers.IO) {
                measureLocalFolders(settings.localMusicDirectories, trackPaths)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyMap()
        }
        measuringFolders = false
    }

    LaunchedEffect(showDownloads, activeDownloadDir, downloads.size, storageRefreshTick) {
        if (!showDownloads) return@LaunchedEffect
        measuringStorage = true
        storageError = null
        val outputPaths = downloads.mapNotNull { it.outputPath }
        try {
            storageSnapshot = withContext(Dispatchers.IO) {
                measureStorageBreakdown(
                    downloadsDir = File(activeDownloadDir),
                    downloadOutputPaths = outputPaths,
                    cacheDir = services.os.paths.cacheDir,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            storageError = if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0438\u0437\u043C\u0435\u0440\u0438\u0442\u044C \u0437\u0430\u043D\u044F\u0442\u043E\u0435 \u043C\u0435\u0441\u0442\u043E" else "Could not measure storage usage"
        } finally {
            measuringStorage = false
        }
    }

    val addFolderAction: () -> Unit = {
        scope.launch {
            val picked = withContext(Dispatchers.IO) {
                services.os.pickDirectory(if (ru) "\u0412\u044B\u0431\u0435\u0440\u0438\u0442\u0435 \u043F\u0430\u043F\u043A\u0443 \u0441 \u043C\u0443\u0437\u044B\u043A\u043E\u0439" else "Select Music Folder")
            }
            if (picked != null) {
                runTrackAction(navigator, if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0434\u043E\u0431\u0430\u0432\u0438\u0442\u044C \u043F\u0430\u043F\u043A\u0443" else "Failed to add folder") {
                    services.library.addLocalFolder(picked.absolutePath)
                    navigator.showStatus(if (ru) "\u0414\u043E\u0431\u0430\u0432\u043B\u0435\u043D\u0430 \u043F\u0430\u043F\u043A\u0430 ${picked.name}" else "Added ${picked.name}")
                }
            }
        }
    }

    val rescanAction: () -> Unit = {
        scope.launch {
            runTrackAction(navigator, if (ru) "\u041E\u0448\u0438\u0431\u043A\u0430 \u0441\u043A\u0430\u043D\u0438\u0440\u043E\u0432\u0430\u043D\u0438\u044F" else "Scan failed") {
                services.library.scanLocalFolders()
                navigator.showStatus(if (ru) "\u0421\u043A\u0430\u043D\u0438\u0440\u043E\u0432\u0430\u043D\u0438\u0435 \u0437\u0430\u0432\u0435\u0440\u0448\u0435\u043D\u043E" else "Local music scan finished")
            }
        }
    }

    val clearCategoryAction: (StorageCategory) -> Unit = { category ->
        scope.launch {
            clearingCategory = category
            try {
                var freedBytes = 0L
                withContext(Dispatchers.IO) {
                    freedBytes = clearCacheCategoryOnDisk(services.os.paths.cacheDir, category)
                }
                when (category) {
                    StorageCategory.ARTWORK_CACHE -> DesktopArtworkLoader.clearMemoryCache()
                    StorageCategory.LYRICS_CACHE -> services.lyrics.clearCache()
                    else -> Unit
                }
                storageRefreshTick += 1
                val label = localizedStorageCategoryLabel(category, ru)
                navigator.showStatus(
                    if (freedBytes > 0L) {
                        if (ru) "$label \u043E\u0447\u0438\u0449\u0435\u043D (\u043E\u0441\u0432\u043E\u0431\u043E\u0436\u0434\u0435\u043D\u043E ${formatBytes(freedBytes)})" else "$label cleared (${formatBytes(freedBytes)} freed)"
                    } else {
                        if (ru) "$label \u043E\u0447\u0438\u0449\u0435\u043D" else "$label cleared"
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                navigator.showStatus(if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043E\u0447\u0438\u0441\u0442\u0438\u0442\u044C \u043A\u044D\u0448" else "Failed to clear cache")
            } finally {
                clearingCategory = null
            }
        }
    }

    val clearAllCachesAction: () -> Unit = {
        scope.launch {
            clearingAll = true
            try {
                val cacheCategories = listOf(
                    StorageCategory.AUDIO_CACHE,
                    StorageCategory.ARTWORK_CACHE,
                    StorageCategory.CANVAS_LOOPS,
                    StorageCategory.LYRICS_CACHE,
                )
                var totalFreed = 0L
                withContext(Dispatchers.IO) {
                    for (category in cacheCategories) {
                        totalFreed += clearCacheCategoryOnDisk(services.os.paths.cacheDir, category)
                    }
                }
                DesktopArtworkLoader.clearMemoryCache()
                services.lyrics.clearCache()
                storageRefreshTick += 1
                navigator.showStatus(
                    if (totalFreed > 0L) {
                        if (ru) "\u0412\u0435\u0441\u044C \u043A\u044D\u0448 \u043E\u0447\u0438\u0449\u0435\u043D (\u043E\u0441\u0432\u043E\u0431\u043E\u0436\u0434\u0435\u043D\u043E ${formatBytes(totalFreed)})" else "All caches cleared (${formatBytes(totalFreed)} freed)"
                    } else {
                        if (ru) "\u0412\u0435\u0441\u044C \u043A\u044D\u0448 \u043E\u0447\u0438\u0449\u0435\u043D" else "All caches cleared"
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                navigator.showStatus(if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043E\u0447\u0438\u0441\u0442\u0438\u0442\u044C \u043A\u044D\u0448" else "Failed to clear caches")
            } finally {
                clearingAll = false
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (showLocalFolders) {
            val folderSummary = when {
                settings.localMusicDirectories.isEmpty() -> if (ru) {
                    "\u0418\u043D\u0434\u0435\u043A\u0441\u0438\u0440\u0443\u0439\u0442\u0435 \u043B\u043E\u043A\u0430\u043B\u044C\u043D\u044B\u0435 \u043F\u0430\u043F\u043A\u0438 FLAC, MP3, OGG, Opus, WAV \u0438 M4A \u0432 \u043C\u0435\u0434\u0438\u0430\u0442\u0435\u043A\u0443 \u0438 \u043F\u043E\u0438\u0441\u043A."
                } else {
                    "Scan local FLAC, MP3, OGG, Opus, WAV, and M4A folders into Library and search."
                }
                localLibrary.scanning -> if (ru) {
                    "\u0421\u043A\u0430\u043D\u0438\u0440\u043E\u0432\u0430\u043D\u0438\u0435 \u043F\u0430\u043F\u043E\u043A (${settings.localMusicDirectories.size})\u2026"
                } else {
                    "Scanning ${settings.localMusicDirectories.size} folder(s)\u2026"
                }
                else -> {
                    val count = settings.localMusicDirectories.size
                    val tracks = localLibrary.tracks.size
                    if (ru) {
                        "\u041F\u0430\u043F\u043E\u043A: $count \u00B7 \u0422\u0440\u0435\u043A\u043E\u0432: $tracks"
                    } else {
                        val folderWord = if (count == 1) "folder" else "folders"
                        val trackWord = if (tracks == 1) "track" else "tracks"
                        "$count $folderWord \u00B7 $tracks indexed $trackWord"
                    }
                }
            }
            SettingsGroup(title = if (ru) "\u041F\u0430\u043F\u043A\u0438 \u0441 \u043B\u043E\u043A\u0430\u043B\u044C\u043D\u043E\u0439 \u043C\u0443\u0437\u044B\u043A\u043E\u0439" else "Local Music Folders") {
                SettingsActionRow(
                    title = if (ru) "\u041F\u0440\u043E\u0438\u043D\u0434\u0435\u043A\u0441\u0438\u0440\u043E\u0432\u0430\u043D\u043D\u044B\u0435 \u043F\u0430\u043F\u043A\u0438" else "Indexed Audio Folders",
                    description = folderSummary,
                    icon = DesktopReveraIcons.LocalFiles,
                    iconTint = palette.textSecondary,
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DesktopSecondaryButton(
                            label = if (localLibrary.scanning) {
                                if (ru) "\u0421\u043A\u0430\u043D\u0438\u0440\u043E\u0432\u0430\u043D\u0438\u0435\u2026" else "Scanning\u2026"
                            } else {
                                if (ru) "\u041E\u0431\u043D\u043E\u0432\u0438\u0442\u044C" else "Rescan"
                            },
                            icon = Icons.Rounded.Refresh,
                            enabled = !localLibrary.scanning && settings.localMusicDirectories.isNotEmpty(),
                            onClick = rescanAction,
                        )
                        DesktopPrimaryButton(
                            label = if (ru) "\u0414\u043E\u0431\u0430\u0432\u0438\u0442\u044C \u043F\u0430\u043F\u043A\u0443" else "Add Folder",
                            icon = Icons.Rounded.CreateNewFolder,
                            onClick = addFolderAction,
                        )
                    }
                }

                SettingsRowDivider(insetStart = 16.dp)

                if (settings.localMusicDirectories.isEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = if (ru) "\u041F\u0430\u043F\u043A\u0438 \u0441 \u043C\u0443\u0437\u044B\u043A\u043E\u0439 \u043D\u0435 \u0434\u043E\u0431\u0430\u0432\u043B\u0435\u043D\u044B" else "No local music folders added",
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = if (ru) {
                                "\u0414\u043E\u0431\u0430\u0432\u044C\u0442\u0435 \u043F\u0430\u043F\u043A\u0443 \u0441 \u0430\u0443\u0434\u0438\u043E\u0444\u0430\u0439\u043B\u0430\u043C\u0438, \u0447\u0442\u043E\u0431\u044B \u0438\u043D\u0434\u0435\u043A\u0441\u0438\u0440\u043E\u0432\u0430\u0442\u044C \u0442\u0440\u0435\u043A\u0438, \u0430\u043B\u044C\u0431\u043E\u043C\u044B \u0438 \u0432\u0441\u0442\u0440\u043E\u0435\u043D\u043D\u044B\u0435 \u043E\u0431\u043B\u043E\u0436\u043A\u0438."
                            } else {
                                "Add a folder containing audio files to index local tracks, albums, and embedded artwork."
                            },
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                        )
                    }
                } else {
                    settings.localMusicDirectories.forEachIndexed { index, dir ->
                        if (index > 0) SettingsRowDivider(insetStart = 16.dp)
                        LocalFolderMetricRow(
                            dirPath = dir,
                            metric = folderMetrics[dir],
                            measuring = measuringFolders,
                            onOpen = {
                                scope.launch {
                                    withContext(Dispatchers.IO) { services.os.revealInFileManager(File(dir)) }
                                }
                            },
                            onRemove = {
                                scope.launch {
                                    services.library.removeLocalFolder(dir)
                                    val name = File(dir).name.ifBlank { dir }
                                    navigator.showStatus(if (ru) "\u0423\u0434\u0430\u043B\u0435\u043D\u0430 \u043F\u0430\u043F\u043A\u0430 $name" else "Removed $name")
                                }
                            },
                        )
                    }
                }
            }
        }

        if (showDownloads) {
            SettingsGroup(title = if (ru) "\u0417\u0430\u0433\u0440\u0443\u0437\u043A\u0438 \u0438 \u0445\u0440\u0430\u043D\u0438\u043B\u0438\u0449\u0435" else "Offline Downloads & Storage") {
                SettingsControlBlock(
                    title = if (ru) "\u041A\u0430\u0447\u0435\u0441\u0442\u0432\u043E \u0437\u0430\u0433\u0440\u0443\u0437\u043E\u043A" else "Download Quality",
                    description = if (ru) "\u041A\u0430\u0447\u0435\u0441\u0442\u0432\u043E \u0430\u0443\u0434\u0438\u043E \u0434\u043B\u044F \u0441\u043E\u0445\u0440\u0430\u043D\u0451\u043D\u043D\u044B\u0445 \u043E\u0444\u043B\u0430\u0439\u043D-\u0442\u0440\u0435\u043A\u043E\u0432." else "Audio quality saved for offline tracks.",
                    icon = DesktopReveraIcons.Downloads,
                    iconTint = palette.textSecondary,
                ) {
                    SettingsSegmentedPills(
                        options = DesktopDownloadQuality.entries,
                        selected = settings.downloadQuality,
                        labelOf = { downloadQualityLabel(it, ru) },
                        onSelect = { quality ->
                            scope.launch { services.settings.update { it.copy(downloadQuality = quality) } }
                        },
                    )
                }

                SettingsRowDivider()

                SettingsControlBlock(
                    title = if (ru) "\u041F\u0430\u043F\u043A\u0430 \u0437\u0430\u0433\u0440\u0443\u0437\u043E\u043A" else "Download Folder",
                    description = downloadFolderDisplayName,
                    icon = Icons.Rounded.Folder,
                    iconTint = palette.textSecondary,
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DesktopSecondaryButton(
                            label = if (ru) "\u0412\u044B\u0431\u0440\u0430\u0442\u044C \u043F\u0430\u043F\u043A\u0443\u2026" else "Choose Folder\u2026",
                            icon = Icons.Rounded.Folder,
                            onClick = {
                                scope.launch {
                                    val picked = withContext(Dispatchers.IO) {
                                        services.os.pickDirectory(
                                            if (ru) "\u0412\u044B\u0431\u0435\u0440\u0438\u0442\u0435 \u043F\u0430\u043F\u043A\u0443 \u0434\u043B\u044F \u0437\u0430\u0433\u0440\u0443\u0437\u043E\u043A" else "Select Download Folder",
                                            File(activeDownloadDir),
                                        )
                                    }
                                    if (picked != null) {
                                        services.settings.update { it.copy(downloadDirectory = picked.absolutePath) }
                                        navigator.showStatus(if (ru) "\u041F\u0430\u043F\u043A\u0430 \u0437\u0430\u0433\u0440\u0443\u0437\u043E\u043A \u043E\u0431\u043D\u043E\u0432\u043B\u0435\u043D\u0430" else "Download folder updated")
                                    }
                                }
                            },
                        )
                        HeroTooltip(text = activeDownloadDir) {
                            DesktopSecondaryButton(
                                label = if (ru) "\u041E\u0442\u043A\u0440\u044B\u0442\u044C \u043F\u0430\u043F\u043A\u0443" else "Open Folder",
                                icon = Icons.Rounded.FolderOpen,
                                onClick = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            val dir = File(activeDownloadDir).apply { if (!exists()) mkdirs() }
                                            services.os.revealInFileManager(dir)
                                        }
                                    }
                                },
                            )
                        }
                        if (settings.downloadDirectory.isNotBlank()) {
                            DesktopSecondaryButton(
                                label = if (ru) "\u041F\u043E \u0443\u043C\u043E\u043B\u0447\u0430\u043D\u0438\u044E" else "Use Default",
                                onClick = { scope.launch { services.settings.update { it.copy(downloadDirectory = "") } } },
                            )
                        }
                    }
                }

                SettingsRowDivider(insetStart = 16.dp)

                StorageBreakdownSection(
                    snapshot = storageSnapshot,
                    loading = measuringStorage,
                    errorMessage = storageError,
                    clearingCategory = clearingCategory,
                    clearingAll = clearingAll,
                    onRefresh = { storageRefreshTick += 1 },
                    onManageDownloads = { navigator.navigate(DesktopRoute.Downloads) },
                    onClearCategory = clearCategoryAction,
                    onClearAllCaches = clearAllCachesAction,
                )
            }
        }
    }
}

internal fun localizedStorageCategoryLabel(category: StorageCategory, ru: Boolean): String = when (category) {
    StorageCategory.OFFLINE_TRACKS -> if (ru) "\u041E\u0444\u043B\u0430\u0439\u043D-\u0442\u0440\u0435\u043A\u0438" else "Offline Tracks"
    StorageCategory.AUDIO_CACHE -> if (ru) "\u041A\u044D\u0448 \u0430\u0443\u0434\u0438\u043E\u043F\u043E\u0442\u043E\u043A\u043E\u0432" else "Audio Stream Cache"
    StorageCategory.ARTWORK_CACHE -> if (ru) "\u041A\u044D\u0448 \u043E\u0431\u043B\u043E\u0436\u0435\u043A" else "Artwork Cache"
    StorageCategory.CANVAS_LOOPS -> if (ru) "\u0410\u043D\u0438\u043C\u0430\u0446\u0438\u0438 Canvas" else "Canvas Loops"
    StorageCategory.LYRICS_CACHE -> if (ru) "\u0421\u0438\u043D\u0445\u0440\u043E\u043D\u0438\u0437\u0438\u0440\u043E\u0432\u0430\u043D\u043D\u044B\u0435 \u0442\u0435\u043A\u0441\u0442\u044B" else "Synced Lyrics"
}

private fun downloadQualityLabel(quality: DesktopDownloadQuality, ru: Boolean): String = when (quality) {
    DesktopDownloadQuality.BEST -> if (ru) "\u041B\u0443\u0447\u0448\u0435\u0435" else "Best"
    DesktopDownloadQuality.LOSSLESS_ONLY -> "Lossless"
    DesktopDownloadQuality.HIGH_320 -> "320 kbps"
    DesktopDownloadQuality.COMPACT -> if (ru) "\u041A\u043E\u043C\u043F\u0430\u043A\u0442\u043D\u043E\u0435" else "Compact"
}
