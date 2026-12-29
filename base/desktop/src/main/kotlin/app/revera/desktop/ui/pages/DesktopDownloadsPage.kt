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
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class DownloadsFilter {
    ALL,
    COMPLETED,
    IN_PROGRESS,
    FAILED,
}

private fun downloadsFilterLabel(filter: DownloadsFilter, strings: ReveraStrings): String = when (filter) {
    DownloadsFilter.ALL -> strings.t("sidebar.all_items", "All")
    DownloadsFilter.COMPLETED -> if (strings.isRussian) "\u0417\u0430\u0433\u0440\u0443\u0436\u0435\u043D\u043E" else "Completed"
    DownloadsFilter.IN_PROGRESS -> if (strings.isRussian) "\u0412 \u043F\u0440\u043E\u0446\u0435\u0441\u0441\u0435" else "In Progress"
    DownloadsFilter.FAILED -> if (strings.isRussian) "\u041E\u0448\u0438\u0431\u043A\u0438" else "Failed"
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

    val folderDisplayName = remember(activeDownloadDir) {
        File(activeDownloadDir).name.ifBlank { activeDownloadDir }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.pageFill)
            .padding(start = 26.dp, end = 20.dp, top = 22.dp),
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
                    fontSize = 32.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp,
                )
                Spacer(Modifier.height(3.dp))
                HeroTooltip(text = activeDownloadDir) {
                    Text(
                        text = if (strings.isRussian) "\u041F\u0430\u043F\u043A\u0430: $folderDisplayName" else "Folder: $folderDisplayName",
                        color = palette.textSecondary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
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
                                    navigator.showStatus(
                                        if (strings.isRussian) "\u041F\u043E\u0432\u0442\u043E\u0440\u043D\u0430\u044F \u0437\u0430\u0433\u0440\u0443\u0437\u043A\u0430: $count" else "Retrying $count failed download(s)",
                                    )
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    navigator.showStatus(if (strings.isRussian) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043F\u043E\u0432\u0442\u043E\u0440\u0438\u0442\u044C \u0437\u0430\u0433\u0440\u0443\u0437\u043A\u0443" else "Retry failed")
                                }
                            }
                        },
                    )
                }
                DesktopSecondaryButton(
                    label = if (strings.isRussian) "\u0418\u0437\u043C\u0435\u043D\u0438\u0442\u044C \u043F\u0430\u043F\u043A\u0443" else "Change Folder",
                    icon = Icons.Rounded.Folder,
                    onClick = {
                        scope.launch {
                            val chosen = withContext(Dispatchers.IO) {
                                services.os.pickDirectory(
                                    if (strings.isRussian) "\u0412\u044B\u0431\u0435\u0440\u0438\u0442\u0435 \u043F\u0430\u043F\u043A\u0443 \u0437\u0430\u0433\u0440\u0443\u0437\u043E\u043A" else "Choose Download Folder",
                                    File(activeDownloadDir),
                                )
                            }
                            if (chosen != null) {
                                services.settings.update { it.copy(downloadDirectory = chosen.absolutePath) }
                                navigator.showStatus(
                                    if (strings.isRussian) "\u041F\u0430\u043F\u043A\u0430 \u0437\u0430\u0433\u0440\u0443\u0437\u043E\u043A \u043E\u0431\u043D\u043E\u0432\u043B\u0435\u043D\u0430: ${chosen.name}" else "Download folder updated: ${chosen.name}",
                                )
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
                                navigator.showStatus(if (strings.isRussian) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043E\u0442\u043A\u0440\u044B\u0442\u044C \u043F\u0430\u043F\u043A\u0443 \u0437\u0430\u0433\u0440\u0443\u0437\u043E\u043A" else "Could not open download folder")
                            }
                        }
                    },
                )
            }
        }

        Spacer(Modifier.height(16.dp))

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
                    label = downloadsFilterLabel(filter, strings),
                    count = count,
                    selected = activeFilter == filter,
                    onClick = { activeFilter = filter },
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (visibleItems.isEmpty()) {
                val filterLabel = downloadsFilterLabel(activeFilter, strings)
                val emptyTitle = if (items.isEmpty()) {
                    strings.t("downloads.empty")
                } else if (strings.isRussian) {
                    "\u041D\u0435\u0442 \u0437\u0430\u043F\u0438\u0441\u0435\u0439 \u0432 \u043A\u0430\u0442\u0435\u0433\u043E\u0440\u0438\u0438 «$filterLabel»"
                } else {
                    "No ${filterLabel.lowercase()} downloads"
                }
                val emptyDetail = if (items.isEmpty()) {
                    if (strings.isRussian) {
                        "\u0421\u043A\u0430\u0447\u0438\u0432\u0430\u0439\u0442\u0435 \u043E\u0442\u0434\u0435\u043B\u044C\u043D\u044B\u0435 \u0442\u0440\u0435\u043A\u0438 \u0447\u0435\u0440\u0435\u0437 \u043C\u0435\u043D\u044E \u0442\u0440\u0435\u043A\u0430 \u0438\u043B\u0438 \u043D\u0430\u0436\u043C\u0438\u0442\u0435 «\u0421\u043A\u0430\u0447\u0430\u0442\u044C \u0432\u0441\u0451» \u0432 \u0430\u043B\u044C\u0431\u043E\u043C\u0435 \u0438\u043B\u0438 \u043F\u043B\u0435\u0439\u043B\u0438\u0441\u0442\u0435."
                    } else {
                        "Download any song from its menu or use Download All on an album or playlist to listen offline."
                    }
                } else if (strings.isRussian) {
                    "\u041F\u0435\u0440\u0435\u043A\u043B\u044E\u0447\u0438\u0442\u0435\u0441\u044C \u043D\u0430 «\u0412\u0441\u0435», \u0447\u0442\u043E\u0431\u044B \u043F\u043E\u0441\u043C\u043E\u0442\u0440\u0435\u0442\u044C \u0432\u0441\u0435 ${items.size} \u0437\u0430\u0433\u0440\u0443\u0437\u043E\u043A."
                } else {
                    "Switch back to All to inspect all ${items.size} download entries."
                }
                DesktopEmptyState(
                    title = emptyTitle,
                    detail = emptyDetail,
                    actionLabel = if (items.isEmpty()) strings.t("search.title") else if (strings.isRussian) "\u041F\u043E\u043A\u0430\u0437\u0430\u0442\u044C \u0432\u0441\u0435" else "Show All",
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
                                    } catch (_: Exception) {
                                        navigator.showStatus(if (strings.isRussian) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043F\u043E\u0432\u0442\u043E\u0440\u0438\u0442\u044C \u0437\u0430\u0433\u0440\u0443\u0437\u043A\u0443" else "Retry failed")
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
                                            navigator.showStatus(if (strings.isRussian) "\u0424\u0430\u0439\u043B \u043D\u0435 \u043D\u0430\u0439\u0434\u0435\u043D" else "File could not be found")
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
                                    } catch (_: Exception) {
                                        navigator.showStatus(if (strings.isRussian) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0443\u0434\u0430\u043B\u0438\u0442\u044C \u0437\u0430\u043F\u0438\u0441\u044C" else "Failed to remove item")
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
