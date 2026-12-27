/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class DownloadsFilter(val label: String) {
    ALL("All"),
    COMPLETED("Completed"),
    IN_PROGRESS("In Progress"),
    FAILED("Failed"),
}

@Composable
fun DesktopDownloadsPage(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()

    val items by services.downloads.items.collectAsState()
    val settings by services.settings.settings.collectAsState()
    val playback by rememberTrackPlaybackSlice(services.playback)

    var activeFilter by remember { mutableStateOf(DownloadsFilter.ALL) }

    val activeDownloadDir = remember(settings.downloadDirectory, services.os.paths.downloadsDir) {
        settings.downloadDirectory.ifBlank { services.os.paths.downloadsDir.absolutePath }
    }
    val completedItems = remember(items) { items.filter { it.state == DesktopDownloadState.COMPLETED } }
    val completedTracks = remember(completedItems) { completedItems.map(::downloadItemToTrack) }
    val inProgressItems = remember(items) { items.filter(::isDownloadActive) }
    val failedItems = remember(items) {
        items.filter { it.state == DesktopDownloadState.FAILED || it.state == DesktopDownloadState.UNAVAILABLE }
    }

    val visibleItems = remember(items, activeFilter) {
        when (activeFilter) {
            DownloadsFilter.ALL -> items
            DownloadsFilter.COMPLETED -> items.filter { it.state == DesktopDownloadState.COMPLETED }
            DownloadsFilter.IN_PROGRESS -> items.filter(::isDownloadActive)
            DownloadsFilter.FAILED -> items.filter {
                it.state == DesktopDownloadState.FAILED || it.state == DesktopDownloadState.UNAVAILABLE
            }
        }
    }

    val listState = rememberLazyListState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.page)
            .padding(start = 24.dp, end = 18.dp, top = 20.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = strings.t("downloads.title"),
                    color = palette.textPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "Folder: $activeDownloadDir",
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (failedItems.isNotEmpty()) {
                    DesktopPrimaryButton(
                        label = "${strings.t("downloads.retry_all")} (${failedItems.size})",
                        icon = Icons.Rounded.Replay,
                        onClick = {
                            scope.launch {
                                try {
                                    val count = services.downloads.retryAllFailed()
                                    navigator.showStatus("Retrying $count failed download(s)")
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    navigator.showStatus(e.message ?: "Retry failed")
                                }
                            }
                        },
                    )
                }
                DesktopSecondaryButton(
                    label = "Change Folder",
                    icon = Icons.Rounded.Folder,
                    onClick = {
                        scope.launch {
                            val chosen = withContext(Dispatchers.IO) {
                                services.os.pickDirectory("Choose Download Folder", File(activeDownloadDir))
                            }
                            if (chosen != null) {
                                services.settings.update { it.copy(downloadDirectory = chosen.absolutePath) }
                                navigator.showStatus("Download folder updated: ${chosen.absolutePath}")
                            }
                        }
                    },
                )
                DesktopSecondaryButton(
                    label = strings.t("downloads.open_folder"),
                    icon = Icons.Rounded.FolderOpen,
                    onClick = {
                        scope.launch {
                            val dir = File(activeDownloadDir).apply { if (!exists()) mkdirs() }
                            val opened = withContext(Dispatchers.IO) {
                                services.os.revealInFileManager(dir)
                            }
                            if (!opened) {
                                navigator.showStatus("Could not open folder: $activeDownloadDir")
                            }
                        }
                    },
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
        ) {
            DownloadsFilter.entries.forEach { filter ->
                val count = when (filter) {
                    DownloadsFilter.ALL -> items.size
                    DownloadsFilter.COMPLETED -> completedItems.size
                    DownloadsFilter.IN_PROGRESS -> inProgressItems.size
                    DownloadsFilter.FAILED -> failedItems.size
                }
                DesktopFilterChip(
                    label = filter.label,
                    count = count,
                    selected = activeFilter == filter,
                    onClick = { activeFilter = filter },
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (visibleItems.isEmpty()) {
                val emptyTitle = if (items.isEmpty()) {
                    strings.t("downloads.empty")
                } else {
                    "No ${activeFilter.label.lowercase()} downloads"
                }
                val emptyDetail = if (items.isEmpty()) {
                    "Click the Download icon on any track row or use Download All on an album or playlist to save audio files locally."
                } else {
                    "Switch back to All to inspect all ${items.size} download entries."
                }
                DesktopEmptyState(
                    title = emptyTitle,
                    detail = emptyDetail,
                    actionLabel = if (items.isEmpty()) strings.t("search.title") else "Show All",
                    onAction = {
                        if (items.isEmpty()) navigator.navigate(DesktopRoute.Search())
                        else activeFilter = DownloadsFilter.ALL
                    },
                    icon = Icons.Rounded.Download,
                )
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(end = 12.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(items = visibleItems, key = { "dl:${it.trackId}" }) { item ->
                        val isPlayingThis = playback.currentTrack?.let {
                            it.id == item.trackId || it.uri == item.uri
                        } == true && playback.isPlaying

                        DownloadItemCard(
                            item = item,
                            services = services,
                            isPlaying = isPlayingThis,
                            onPlay = {
                                val track = downloadItemToTrack(item)
                                scope.launch {
                                    services.playback.play(track, completedTracks)
                                }
                            },
                            onRetry = { altId ->
                                scope.launch {
                                    try {
                                        services.downloads.retry(item.trackId, alternateSourceId = altId)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        navigator.showStatus(e.message ?: "Retry failed")
                                    }
                                }
                            },
                            onCancel = {
                                scope.launch { services.downloads.cancel(item.trackId) }
                            },
                            onReveal = {
                                val path = item.outputPath
                                if (!path.isNullOrBlank()) {
                                    scope.launch {
                                        val ok = withContext(Dispatchers.IO) {
                                            services.os.revealInFileManager(File(path))
                                        }
                                        if (!ok) {
                                            navigator.showStatus("File not found at $path")
                                        }
                                    }
                                }
                            },
                            onRemove = { deleteFile ->
                                scope.launch {
                                    try {
                                        services.downloads.remove(item.trackId, deleteFile = deleteFile)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        navigator.showStatus(e.message ?: "Failed to remove item")
                                    }
                                }
                            },
                        )
                    }
                }
                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(listState),
                    style = desktopScrollbarStyle(palette),
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                )
            }
        }
    }
}
