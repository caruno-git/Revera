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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.extensions.DesktopExtensionSearch
import app.revera.desktop.extensions.DesktopInstalledExtensionFilter
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.look.DesktopListSkeleton
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature

private val InstalledExtCardShape = RoundedCornerShape(12.dp)

private fun installedFilterLabel(filter: DesktopInstalledExtensionFilter, strings: ReveraStrings): String = when (filter) {
    DesktopInstalledExtensionFilter.ALL -> strings.t("sidebar.all_items", "All")
    DesktopInstalledExtensionFilter.ENABLED -> if (strings.isRussian) "\u0412\u043A\u043B\u044E\u0447\u0435\u043D\u043D\u044B\u0435" else "Enabled"
    DesktopInstalledExtensionFilter.BUILTIN -> if (strings.isRussian) "\u0412\u0441\u0442\u0440\u043E\u0435\u043D\u043D\u044B\u0435" else "Built-in"
    DesktopInstalledExtensionFilter.CUSTOM -> if (strings.isRussian) "\u041F\u043E\u043B\u044C\u0437\u043E\u0432\u0430\u0442\u0435\u043B\u044C\u0441\u043A\u0438\u0435" else "Custom"
    DesktopInstalledExtensionFilter.AUDIO -> if (strings.isRussian) "\u0410\u0443\u0434\u0438\u043E" else "Audio"
    DesktopInstalledExtensionFilter.LYRICS -> if (strings.isRussian) "\u0422\u0435\u043A\u0441\u0442\u044B" else "Lyrics"
}

@Composable
internal fun InstalledExtensionsView(
    extensions: List<DesktopExtensionRecord>,
    ready: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onInstallZip: () -> Unit,
    onOpenCatalogTab: () -> Unit,
    onToggleEnabled: (DesktopExtensionRecord, Boolean) -> Unit,
    onViewLogs: (String) -> Unit,
    onUninstall: (DesktopExtensionRecord) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    var filter by remember { mutableStateOf(DesktopInstalledExtensionFilter.ALL) }

    if (!ready && extensions.isEmpty()) {
        DesktopListSkeleton(rowCount = 5, showLeadingArtwork = false, modifier = Modifier.padding(end = 12.dp))
        return
    }
    if (extensions.isEmpty()) {
        DesktopEmptyState(
            title = if (ru) "\u0420\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u044F \u043D\u0435 \u0443\u0441\u0442\u0430\u043D\u043E\u0432\u043B\u0435\u043D\u044B" else "No extensions installed",
            detail = if (ru) {
                "\u0423\u0441\u0442\u0430\u043D\u043E\u0432\u0438\u0442\u0435 .zip \u043F\u0430\u043A\u0435\u0442 \u0438\u043B\u0438 \u0432\u044B\u0431\u0435\u0440\u0438\u0442\u0435 \u0440\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u0435 \u0438\u0437 \u043A\u0430\u0442\u0430\u043B\u043E\u0433\u0430, \u0447\u0442\u043E\u0431\u044B \u0434\u043E\u0431\u0430\u0432\u0438\u0442\u044C \u0438\u0441\u0442\u043E\u0447\u043D\u0438\u043A\u0438 \u0430\u0443\u0434\u0438\u043E, \u0437\u0430\u0433\u0440\u0443\u0437\u043E\u043A \u0438 \u0442\u0435\u043A\u0441\u0442\u043E\u0432."
            } else {
                "Install a signed .zip extension package or pick one from the Catalog to add audio sources, downloads, or lyrics providers."
            },
            actionLabel = if (ru) "\u041E\u0442\u043A\u0440\u044B\u0442\u044C \u043A\u0430\u0442\u0430\u043B\u043E\u0433" else "Browse Catalog",
            onAction = onOpenCatalogTab,
            secondaryActionLabel = if (ru) "\u0423\u0441\u0442\u0430\u043D\u043E\u0432\u0438\u0442\u044C .zip" else "Install .zip",
            onSecondaryAction = onInstallZip,
            icon = Icons.Rounded.Extension,
        )
        return
    }

    val counts = remember(extensions, query) {
        DesktopExtensionSearch.countInstalledByFilter(extensions, query)
    }
    val filteredExtensions = remember(extensions, query, filter) {
        DesktopExtensionSearch.searchInstalled(extensions, query, filter)
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DesktopSearchInput(
            value = query,
            onValueChange = onQueryChange,
            placeholder = if (ru) {
                "\u041F\u043E\u0438\u0441\u043A \u0441\u0440\u0435\u0434\u0438 \u0443\u0441\u0442\u0430\u043D\u043E\u0432\u043B\u0435\u043D\u043D\u044B\u0445 \u0440\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u0439\u2026"
            } else {
                "Search installed extensions\u2026"
            },
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
        )

        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DesktopInstalledExtensionFilter.entries.forEach { item ->
                val count = counts[item] ?: 0
                if (item == DesktopInstalledExtensionFilter.ALL || count > 0 || filter == item) {
                    DesktopFilterChip(
                        label = installedFilterLabel(item, strings),
                        count = count,
                        selected = filter == item,
                        onClick = { filter = item },
                    )
                }
            }
        }

        if (filteredExtensions.isEmpty()) {
            DesktopEmptyState(
                title = if (ru) "\u0421\u043E\u0432\u043F\u0430\u0434\u0435\u043D\u0438\u0439 \u043D\u0435 \u043D\u0430\u0439\u0434\u0435\u043D\u043E" else "No matching installed extensions",
                detail = if (ru) {
                    "\u0421\u0431\u0440\u043E\u0441\u044C\u0442\u0435 \u0444\u0438\u043B\u044C\u0442\u0440 \u0438\u043B\u0438 \u043F\u043E\u0438\u0449\u0438\u0442\u0435 \u044D\u0442\u043E \u0440\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u0435 \u0432 \u043A\u0430\u0442\u0430\u043B\u043E\u0433\u0435."
                } else {
                    "Reset your filter or search for this extension in the Catalog."
                },
                actionLabel = if (ru) "\u0421\u0431\u0440\u043E\u0441\u0438\u0442\u044C \u0444\u0438\u043B\u044C\u0442\u0440\u044B" else "Reset Filters",
                onAction = {
                    onQueryChange("")
                    filter = DesktopInstalledExtensionFilter.ALL
                },
                secondaryActionLabel = if (ru) "\u0418\u0441\u043A\u0430\u0442\u044C \u0432 \u043A\u0430\u0442\u0430\u043B\u043E\u0433\u0435" else "Search Catalog",
                onSecondaryAction = onOpenCatalogTab,
                icon = Icons.Rounded.Extension,
            )
            return
        }

        val listState = rememberLazyListState()
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(end = 12.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(items = filteredExtensions, key = { "ext:${it.id}" }) { ext ->
                    ExtensionRecordCard(
                        record = ext,
                        onToggleEnabled = { onToggleEnabled(ext, it) },
                        onViewLogs = { onViewLogs(ext.id) },
                        onUninstall = { onUninstall(ext) },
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

@Composable
private fun ExtensionRecordCard(
    record: DesktopExtensionRecord,
    onToggleEnabled: (Boolean) -> Unit,
    onViewLogs: () -> Unit,
    onUninstall: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    val cardBorder = when {
        record.lastError != null -> Modifier.border(1.dp, palette.destructive.copy(alpha = 0.45f), InstalledExtCardShape)
        palette.isAmoled -> Modifier.border(1.dp, palette.border, InstalledExtCardShape)
        else -> Modifier
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(InstalledExtCardShape)
            .background(palette.surface)
            .then(cardBorder)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = record.name,
                        color = palette.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "v${record.version}",
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                    )
                    DesktopStatusTag(
                        label = if (record.builtin) {
                            if (ru) "\u0412\u0441\u0442\u0440\u043E\u0435\u043D\u043D\u043E\u0435" else "Built-in"
                        } else {
                            if (ru) "\u0423\u0441\u0442\u0430\u043D\u043E\u0432\u043B\u0435\u043D\u043E" else "Installed"
                        },
                        color = if (record.builtin) palette.accent else palette.textSecondary,
                    )
                }
                if (record.author.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${record.author} \u00B7 ${record.id}",
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = record.enabled,
                onCheckedChange = onToggleEnabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = palette.onAccent,
                    checkedTrackColor = palette.accent,
                    checkedBorderColor = palette.accent,
                    uncheckedThumbColor = palette.textSecondary,
                    uncheckedTrackColor = palette.surfaceRaised,
                    uncheckedBorderColor = palette.border,
                ),
            )
        }

        if (record.description.isNotBlank()) {
            Text(
                text = record.description,
                color = palette.textSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
        }

        val lastError = record.lastError
        if (!lastError.isNullOrBlank()) {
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
                    text = lastError,
                    color = palette.textPrimary,
                    fontSize = 12.sp,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                record.actions.forEach { action ->
                    DesktopStatusTag(label = action, color = palette.textSecondary)
                }
            }
            Spacer(Modifier.width(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DesktopSecondaryButton(
                    label = if (record.logsCount > 0) {
                        if (ru) "\u041B\u043E\u0433\u0438 (${record.logsCount})" else "View Logs (${record.logsCount})"
                    } else {
                        if (ru) "\u041B\u043E\u0433\u0438" else "View Logs"
                    },
                    icon = Icons.Rounded.Description,
                    onClick = onViewLogs,
                )
                if (!record.builtin) {
                    DesktopSecondaryButton(
                        label = if (ru) "\u0423\u0434\u0430\u043B\u0438\u0442\u044C" else "Uninstall",
                        icon = Icons.Rounded.DeleteOutline,
                        destructive = true,
                        onClick = onUninstall,
                    )
                }
            }
        }
    }
}
