/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.ui.LocalReveraPalette
import kotlin.math.roundToInt

@Composable
internal fun DownloadItemCard(
    item: DesktopDownloadItem,
    services: DesktopAppServices,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onRetry: (String?) -> Unit,
    onCancel: () -> Unit,
    onReveal: () -> Unit,
    onRemove: (Boolean) -> Unit,
) {
    val palette = LocalReveraPalette.current
    var removeMenuOpen by remember { mutableStateOf(false) }

    val active = isDownloadActive(item)
    val failed = item.state == DesktopDownloadState.FAILED || item.state == DesktopDownloadState.UNAVAILABLE
    val canRetry = failed || item.state == DesktopDownloadState.CANCELLED
    val hasOutputFile = !item.outputPath.isNullOrBlank()
    val stateColor = when (item.state) {
        DesktopDownloadState.COMPLETED -> palette.accent
        DesktopDownloadState.FAILED, DesktopDownloadState.UNAVAILABLE -> palette.destructive
        DesktopDownloadState.CANCELLED -> palette.warning
        else -> palette.textSecondary
    }
    val stateLabel = when (item.state) {
        DesktopDownloadState.QUEUED -> "Queued"
        DesktopDownloadState.RESOLVING -> "Resolving source..."
        DesktopDownloadState.DOWNLOADING -> {
            val pct = (item.progress.coerceIn(0f, 1f) * 100f).roundToInt()
            if (pct > 0) "Downloading $pct%" else "Downloading..."
        }
        DesktopDownloadState.TAGGING -> "Embedding tags..."
        DesktopDownloadState.COMPLETED -> "Completed"
        DesktopDownloadState.FAILED -> "Failed"
        DesktopDownloadState.UNAVAILABLE -> "Unavailable"
        DesktopDownloadState.CANCELLED -> "Cancelled"
    }

    val contextItems = remember(item.trackId, item.state, item.outputPath, item.alternateSourceId) {
        buildList {
            if (item.state == DesktopDownloadState.COMPLETED && hasOutputFile) {
                add(ContextMenuItem("Play Offline File") { onPlay() })
                add(ContextMenuItem("Reveal in File Manager") { onReveal() })
            }
            if (active) {
                add(ContextMenuItem("Cancel Download") { onCancel() })
            }
            if (canRetry) {
                add(ContextMenuItem("Retry") { onRetry(null) })
                val altId = item.alternateSourceId
                if (altId != null) {
                    val altName = item.alternateSourceName?.takeIf { it.isNotBlank() } ?: altId
                    add(ContextMenuItem("Switch to $altName") { onRetry(altId) })
                }
            }
            add(ContextMenuItem("Remove from List") { onRemove(false) })
            if (hasOutputFile) {
                add(ContextMenuItem("Remove and Delete File") { onRemove(true) })
            }
        }
    }

    ContextMenuArea(items = { contextItems }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(palette.surface)
                .border(
                    width = 1.dp,
                    color = if (failed) palette.destructive.copy(alpha = 0.45f) else palette.border,
                    shape = RoundedCornerShape(10.dp),
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DesktopArtworkBox(
                    coverUrl = item.coverUrl,
                    localPath = item.outputPath,
                    services = services,
                    fallbackLabel = item.title,
                    shape = RoundedCornerShape(7.dp),
                    modifier = Modifier.size(48.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        color = if (isPlaying) palette.accent else palette.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    val meta = buildList {
                        if (item.artist.isNotBlank()) add(item.artist)
                        if (item.album.isNotBlank()) add(item.album)
                    }.joinToString(" · ")
                    if (meta.isNotEmpty()) {
                        Text(
                            text = meta,
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(5.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        DesktopStatusTag(label = stateLabel, color = stateColor)
                        item.qualityLabel?.takeIf { it.isNotBlank() }?.let { quality ->
                            DesktopStatusTag(label = quality, color = palette.textSecondary)
                        }
                        item.sourceName?.takeIf { it.isNotBlank() }?.let { src ->
                            DesktopStatusTag(label = src, color = palette.textSecondary)
                        }
                        if (item.totalBytes > 0L) {
                            val bytesLabel = if (item.state == DesktopDownloadState.COMPLETED) {
                                formatBytes(item.totalBytes)
                            } else {
                                "${formatBytes(item.bytesDownloaded)} / ${formatBytes(item.totalBytes)}"
                            }
                            Text(
                                text = bytesLabel,
                                color = palette.textSecondary,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                }

                Spacer(Modifier.width(12.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (item.state == DesktopDownloadState.COMPLETED && hasOutputFile) {
                        DesktopPrimaryButton(
                            label = "Play",
                            icon = Icons.Rounded.PlayArrow,
                            onClick = onPlay,
                        )
                        DesktopSecondaryButton(
                            label = "Reveal",
                            icon = Icons.Rounded.FolderOpen,
                            onClick = onReveal,
                        )
                    }
                    if (active) {
                        DesktopSecondaryButton(
                            label = "Cancel",
                            icon = Icons.Rounded.Close,
                            onClick = onCancel,
                        )
                    }
                    if (canRetry) {
                        DesktopPrimaryButton(
                            label = "Retry",
                            icon = Icons.Rounded.Replay,
                            onClick = { onRetry(null) },
                        )
                        val altId = item.alternateSourceId
                        if (altId != null) {
                            val altName = item.alternateSourceName?.takeIf { it.isNotBlank() } ?: altId
                            DesktopSecondaryButton(
                                label = "Switch to $altName",
                                icon = Icons.Rounded.SwapHoriz,
                                onClick = { onRetry(altId) },
                            )
                        }
                    }
                    Box {
                        DesktopIconButton(
                            icon = Icons.Rounded.DeleteOutline,
                            contentDescription = "Remove download",
                            onClick = {
                                if (hasOutputFile) removeMenuOpen = true else onRemove(false)
                            },
                            size = 34.dp,
                            iconSize = 18.dp,
                        )
                        DropdownMenu(
                            expanded = removeMenuOpen,
                            onDismissRequest = { removeMenuOpen = false },
                            containerColor = palette.surfaceRaised,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, palette.border),
                        ) {
                            val menuColors = MenuDefaults.itemColors(textColor = palette.textPrimary)
                            DropdownMenuItem(
                                text = { Text("Remove from List (Keep File)", fontSize = 13.sp) },
                                colors = menuColors,
                                onClick = {
                                    removeMenuOpen = false
                                    onRemove(false)
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "Remove and Delete File",
                                        fontSize = 13.sp,
                                        color = palette.destructive,
                                    )
                                },
                                colors = menuColors,
                                onClick = {
                                    removeMenuOpen = false
                                    onRemove(true)
                                },
                            )
                        }
                    }
                }
            }

            if (active) {
                if (item.state == DesktopDownloadState.DOWNLOADING && item.progress > 0f) {
                    LinearProgressIndicator(
                        progress = { item.progress.coerceIn(0f, 1f) },
                        color = palette.accent,
                        trackColor = palette.surfaceRaised,
                        gapSize = 0.dp,
                        drawStopIndicator = {},
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                    )
                } else {
                    LinearProgressIndicator(
                        color = palette.accent,
                        trackColor = palette.surfaceRaised,
                        gapSize = 0.dp,
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                    )
                }
            }

            if (failed) {
                val reason = item.failureReason?.takeIf { it.isNotBlank() }
                    ?: "Download did not succeed from the configured sources."
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(7.dp))
                        .background(palette.destructive.copy(alpha = 0.12f))
                        .border(1.dp, palette.destructive.copy(alpha = 0.35f), RoundedCornerShape(7.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = palette.destructive,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = reason,
                        color = palette.textPrimary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                }
            }
        }
    }
}

internal fun isDownloadActive(item: DesktopDownloadItem): Boolean =
    item.state == DesktopDownloadState.QUEUED ||
        item.state == DesktopDownloadState.RESOLVING ||
        item.state == DesktopDownloadState.DOWNLOADING ||
        item.state == DesktopDownloadState.TAGGING
