/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopExtensionLogEntry
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature

private val ExtensionCardShape = RoundedCornerShape(12.dp)
private val ExtensionRowShape = RoundedCornerShape(10.dp)

@Composable
internal fun SourceOrderView(
    settings: DesktopSettings,
    audioIds: List<String>,
    downloadIds: List<String>,
    lyricsIds: List<String>,
    nameById: Map<String, String>,
    onUpdateAudioOrder: (List<String>) -> Unit,
    onUpdateDownloadOrder: (List<String>) -> Unit,
    onUpdateLyricsOrder: (List<String>) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val scrollState = rememberScrollState()
    val mergedAudio = remember(settings.audioSourceOrder, audioIds) {
        mergeSourceOrder(settings.audioSourceOrder, audioIds)
    }
    val mergedDownload = remember(settings.downloadSourceOrder, downloadIds) {
        mergeSourceOrder(settings.downloadSourceOrder, downloadIds)
    }
    val mergedLyrics = remember(settings.lyricsOrder, lyricsIds) {
        mergeSourceOrder(settings.lyricsOrder, lyricsIds)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(end = 14.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            ReorderableSourceCard(
                title = "Audio Playback Source Priority",
                subtitle = "Order used when resolving streams through audio extensions.",
                items = mergedAudio,
                nameById = nameById,
                emptyMessage = "No enabled audio source extensions installed. Install one from the Catalog tab or a .zip package to configure playback priority.",
                onReorder = onUpdateAudioOrder,
                onReset = if (settings.audioSourceOrder.isNotEmpty()) {
                    { onUpdateAudioOrder(emptyList()) }
                } else {
                    null
                },
            )

            ReorderableSourceCard(
                title = "Download Source Priority",
                subtitle = "Order tried when downloading tracks for offline playback.",
                items = mergedDownload,
                nameById = nameById,
                emptyMessage = "No enabled download source extensions installed. Install one from the Catalog tab or a .zip package to configure download priority.",
                onReorder = onUpdateDownloadOrder,
                onReset = if (settings.downloadSourceOrder.isNotEmpty()) {
                    { onUpdateDownloadOrder(emptyList()) }
                } else {
                    null
                },
            )

            ReorderableSourceCard(
                title = "Lyrics Provider Priority",
                subtitle = "Higher providers are checked first when resolving synced and plain lyrics.",
                items = mergedLyrics,
                nameById = nameById,
                emptyMessage = "No lyrics providers enabled.",
                onReorder = onUpdateLyricsOrder,
                onReset = { onUpdateLyricsOrder(DesktopSettings().lyricsOrder) },
            )
        }
        VerticalScrollbar(
            adapter = rememberScrollbarAdapter(scrollState),
            style = desktopScrollbarStyle(palette),
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
        )
    }
}

@Composable
private fun ReorderableSourceCard(
    title: String,
    subtitle: String,
    items: List<String>,
    nameById: Map<String, String>,
    emptyMessage: String,
    onReorder: (List<String>) -> Unit,
    onReset: (() -> Unit)?,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ExtensionCardShape)
            .background(palette.surface)
            .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, ExtensionCardShape) else Modifier)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DesktopSectionHeader(
            title = title,
            subtitle = subtitle,
            trailing = if (onReset != null) {
                { DesktopSecondaryButton(label = if (strings.isRussian) "\u0421\u0431\u0440\u043E\u0441\u0438\u0442\u044C \u043F\u043E\u0440\u044F\u0434\u043E\u043A" else "Reset Order", onClick = onReset) }
            } else {
                null
            },
        )
        if (items.isEmpty()) {
            Text(
                text = emptyMessage,
                color = palette.textSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items.forEachIndexed { index, id ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ExtensionRowShape)
                            .background(palette.surfaceRaised)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${index + 1}.",
                            color = palette.accent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                            modifier = Modifier.width(28.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            val displayName = nameById[id] ?: formatProviderName(id)
                            Text(
                                text = displayName,
                                color = palette.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!displayName.equals(id, ignoreCase = true)) {
                                Text(
                                    text = id,
                                    color = palette.textSecondary,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        DesktopIconButton(
                            icon = Icons.Rounded.ArrowUpward,
                            contentDescription = if (strings.isRussian) "\u0412\u044B\u0448\u0435" else "Move up",
                            enabled = index > 0,
                            onClick = { onReorder(swapItems(items, index, index - 1)) },
                            size = 36.dp,
                            iconSize = 17.dp,
                        )
                        DesktopIconButton(
                            icon = Icons.Rounded.ArrowDownward,
                            contentDescription = if (strings.isRussian) "\u041D\u0438\u0436\u0435" else "Move down",
                            enabled = index < items.lastIndex,
                            onClick = { onReorder(swapItems(items, index, index + 1)) },
                            size = 36.dp,
                            iconSize = 17.dp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ExtensionLogsView(
    logs: List<DesktopExtensionLogEntry>,
    extensions: List<DesktopExtensionRecord>,
    selectedExtId: String?,
    onSelectExtId: (String?) -> Unit,
    onClearLogs: (String?) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val nameById = remember(extensions) { extensions.associate { it.id to it.name } }
    val filterIds = remember(extensions, logs) {
        (extensions.map { it.id } + logs.map { it.extensionId }).distinct()
    }
    val filteredLogs = remember(logs, selectedExtId) {
        val base = if (selectedExtId == null) logs else logs.filter { it.extensionId == selectedExtId }
        base.asReversed()
    }
    val listState = rememberLazyListState()

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                DesktopFilterChip(
                    label = "All Extensions",
                    count = logs.size,
                    selected = selectedExtId == null,
                    onClick = { onSelectExtId(null) },
                )
                filterIds.forEach { extId ->
                    val extCount = logs.count { it.extensionId == extId }
                    if (extCount > 0 || extId == selectedExtId) {
                        DesktopFilterChip(
                            label = nameById[extId] ?: extId,
                            count = extCount,
                            selected = selectedExtId == extId,
                            onClick = { onSelectExtId(extId) },
                        )
                    }
                }
            }
            Spacer(Modifier.width(10.dp))
            DesktopSecondaryButton(
                label = "Clear Logs",
                icon = Icons.Rounded.DeleteOutline,
                enabled = filteredLogs.isNotEmpty(),
                onClick = { onClearLogs(selectedExtId) },
            )
        }

        if (filteredLogs.isEmpty()) {
            DesktopEmptyState(
                title = "No extension log entries yet",
                detail = if (selectedExtId == null) {
                    "Extension runtime output will appear here when audio, download, or lyrics resolvers run."
                } else {
                    "No logs recorded yet for ${nameById[selectedExtId] ?: selectedExtId}."
                },
                icon = Icons.Rounded.Terminal,
            )
        } else {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(end = 12.dp, bottom = 16.dp)
                    .clip(ExtensionCardShape)
                    .background(palette.surface)
                    .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, ExtensionCardShape) else Modifier),
            ) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                ) {
                    items(
                        items = filteredLogs,
                        key = { "${it.timestampMs}:${it.extensionId}:${it.message.hashCode()}" },
                    ) { entry ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = formatLogTimestamp(entry.timestampMs),
                                color = palette.textSecondary,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                            Text(
                                text = "[${nameById[entry.extensionId] ?: entry.extensionId}]",
                                color = palette.accent,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = entry.message,
                                color = palette.textPrimary,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(listState),
                    style = desktopScrollbarStyle(palette),
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp),
                )
            }
        }
    }
}

private fun mergeSourceOrder(configured: List<String>, available: List<String>): List<String> {
    if (available.isEmpty()) return emptyList()
    val availSet = available.toSet()
    val kept = configured.filter { it in availSet }.distinct()
    val remaining = available.filterNot { it in kept }
    return kept + remaining
}

private fun swapItems(list: List<String>, from: Int, to: Int): List<String> {
    if (from !in list.indices || to !in list.indices) return list
    val mutable = list.toMutableList()
    val tmp = mutable[from]
    mutable[from] = mutable[to]
    mutable[to] = tmp
    return mutable
}

private fun formatProviderName(id: String): String = when (id) {
    "spotify" -> "Spotify Lyrics"
    "amll" -> "AMLL TTML DB"
    "betterlyrics" -> "BetterLyrics"
    "lyricsplus" -> "LyricsPlus"
    "lrcred" -> "LRCRed"
    "kugou" -> "KuGou"
    "lrclib" -> "LRCLIB"
    "netease" -> "NetEase"
    "genius" -> "Genius"
    else -> id
}
