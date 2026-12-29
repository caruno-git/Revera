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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlin.math.roundToInt

private val DownloadCardShape = RoundedCornerShape(12.dp)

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
    val strings = LocalReveraStrings.current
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
        DesktopDownloadState.QUEUED -> if (strings.isRussian) "\u0412 \u043E\u0447\u0435\u0440\u0435\u0434\u0438" else "Queued"
        DesktopDownloadState.RESOLVING -> if (strings.isRussian) "\u041F\u043E\u0438\u0441\u043A \u0430\u0443\u0434\u0438\u043E\u2026" else "Finding audio\u2026"
        DesktopDownloadState.DOWNLOADING -> {
            val pct = (item.progress.coerceIn(0f, 1f) * 100f).roundToInt()
            if (strings.isRussian) {
                if (pct > 0) "\u0417\u0430\u0433\u0440\u0443\u0437\u043A\u0430 $pct%" else "\u0417\u0430\u0433\u0440\u0443\u0437\u043A\u0430\u2026"
            } else {
                if (pct > 0) "Downloading $pct%" else "Downloading\u2026"
            }
        }
        DesktopDownloadState.TAGGING -> if (strings.isRussian) "\u0417\u0430\u0432\u0435\u0440\u0448\u0435\u043D\u0438\u0435\u2026" else "Finishing up\u2026"
        DesktopDownloadState.COMPLETED -> if (strings.isRussian) "\u0417\u0430\u0433\u0440\u0443\u0436\u0435\u043D\u043E" else "Completed"
        DesktopDownloadState.FAILED -> if (strings.isRussian) "\u041E\u0448\u0438\u0431\u043A\u0430" else "Failed"
        DesktopDownloadState.UNAVAILABLE -> if (strings.isRussian) "\u041D\u0435\u0434\u043E\u0441\u0442\u0443\u043F\u043D\u043E" else "Unavailable"
        DesktopDownloadState.CANCELLED -> if (strings.isRussian) "\u041E\u0442\u043C\u0435\u043D\u0435\u043D\u043E" else "Cancelled"
    }

    val contextItems = remember(item.trackId, item.state, item.outputPath, item.alternateSourceId, strings) {
        buildList {
            if (item.state == DesktopDownloadState.COMPLETED && hasOutputFile) {
                add(ContextMenuItem(if (strings.isRussian) "\u0412\u043E\u0441\u043F\u0440\u043E\u0438\u0437\u0432\u0435\u0441\u0442\u0438 \u0444\u0430\u0439\u043B" else "Play Offline File") { onPlay() })
                add(ContextMenuItem(strings.t("row.reveal_file", "Reveal in File Manager")) { onReveal() })
            }
            if (active) {
                add(ContextMenuItem(if (strings.isRussian) "\u041E\u0442\u043C\u0435\u043D\u0438\u0442\u044C \u0437\u0430\u0433\u0440\u0443\u0437\u043A\u0443" else "Cancel Download") { onCancel() })
            }
            if (canRetry) {
                add(ContextMenuItem(strings.t("common.retry", "Retry")) { onRetry(null) })
                val altId = item.alternateSourceId
                if (altId != null) {
                    val altName = item.alternateSourceName?.takeIf { it.isNotBlank() } ?: altId
                    add(ContextMenuItem(if (strings.isRussian) "\u0418\u0441\u0442\u043E\u0447\u043D\u0438\u043A: $altName" else "Switch to $altName") { onRetry(altId) })
                }
            }
            add(ContextMenuItem(if (strings.isRussian) "\u0423\u0431\u0440\u0430\u0442\u044C \u0438\u0437 \u0441\u043F\u0438\u0441\u043A\u0430" else "Remove from List") { onRemove(false) })
            if (hasOutputFile) {
                add(ContextMenuItem(if (strings.isRussian) "\u0423\u0434\u0430\u043B\u0438\u0442\u044C \u0437\u0430\u043F\u0438\u0441\u044C \u0438 \u0444\u0430\u0439\u043B" else "Remove and Delete File") { onRemove(true) })
            }
        }
    }

    val cardBorder = when {
        failed -> Modifier.border(1.dp, palette.destructive.copy(alpha = 0.45f), DownloadCardShape)
        palette.isAmoled -> Modifier.border(1.dp, palette.border, DownloadCardShape)
        else -> Modifier
    }

    ContextMenuArea(items = { contextItems }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(DownloadCardShape)
                .background(palette.surface)
                .then(cardBorder)
                .padding(horizontal = 16.dp, vertical = 14.dp),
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
                    shape = RoundedCornerShape(8.dp),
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
                                style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                                modifier = Modifier.padding(top = 3.dp),
                            )
                        }
                    }
                }

                Spacer(Modifier.width(12.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (item.state == DesktopDownloadState.COMPLETED && hasOutputFile) {
                        DesktopPrimaryButton(
                            label = strings.t("hero.play", "Play"),
                            icon = Icons.Rounded.PlayArrow,
                            onClick = onPlay,
                        )
                        DesktopSecondaryButton(
                            label = if (strings.isRussian) "\u041F\u043E\u043A\u0430\u0437\u0430\u0442\u044C" else "Reveal",
                            icon = Icons.Rounded.FolderOpen,
                            onClick = onReveal,
                        )
                    }
                    if (active) {
                        DesktopSecondaryButton(
                            label = strings.t("common.cancel", "Cancel"),
                            icon = Icons.Rounded.Close,
                            onClick = onCancel,
                        )
                    }
                    if (canRetry) {
                        DesktopPrimaryButton(
                            label = strings.t("common.retry", "Retry"),
                            icon = Icons.Rounded.Replay,
                            onClick = { onRetry(null) },
                        )
                        val altId = item.alternateSourceId
                        if (altId != null) {
                            val altName = item.alternateSourceName?.takeIf { it.isNotBlank() } ?: altId
                            DesktopSecondaryButton(
                                label = if (strings.isRussian) "\u0418\u0441\u0442\u043E\u0447\u043D\u0438\u043A: $altName" else "Switch to $altName",
                                icon = Icons.Rounded.SwapHoriz,
                                onClick = { onRetry(altId) },
                            )
                        }
                    }
                    Box {
                        DesktopIconButton(
                            icon = Icons.Rounded.DeleteOutline,
                            contentDescription = if (strings.isRussian) "\u0423\u0434\u0430\u043B\u0438\u0442\u044C \u0437\u0430\u0433\u0440\u0443\u0437\u043A\u0443" else "Remove download",
                            onClick = {
                                if (hasOutputFile) removeMenuOpen = true else onRemove(false)
                            },
                            size = 36.dp,
                            iconSize = 18.dp,
                        )
                        DropdownMenu(
                            expanded = removeMenuOpen,
                            onDismissRequest = { removeMenuOpen = false },
                            containerColor = palette.surfaceRaised,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, palette.border),
                        ) {
                            val menuColors = MenuDefaults.itemColors(textColor = palette.textPrimary)
                            DropdownMenuItem(
                                text = { Text(if (strings.isRussian) "\u0423\u0431\u0440\u0430\u0442\u044C \u0438\u0437 \u0441\u043F\u0438\u0441\u043A\u0430 (\u043E\u0441\u0442\u0430\u0432\u0438\u0442\u044C \u0444\u0430\u0439\u043B)" else "Remove from List (Keep File)", fontSize = 13.sp) },
                                colors = menuColors,
                                onClick = {
                                    removeMenuOpen = false
                                    onRemove(false)
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (strings.isRussian) "\u0423\u0434\u0430\u043B\u0438\u0442\u044C \u0437\u0430\u043F\u0438\u0441\u044C \u0438 \u0444\u0430\u0439\u043B" else "Remove and Delete File",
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
                    ?: if (strings.isRussian) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0441\u043A\u0430\u0447\u0430\u0442\u044C \u0442\u0440\u0435\u043A \u0438\u0437 \u0434\u043E\u0441\u0442\u0443\u043F\u043D\u044B\u0445 \u0438\u0441\u0442\u043E\u0447\u043D\u0438\u043A\u043E\u0432." else "Download did not succeed from the configured sources."
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(palette.destructive.copy(alpha = 0.12f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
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

internal fun isDownloadActive(item: DesktopDownloadItem): Boolean = item.state.isActiveDownload()
