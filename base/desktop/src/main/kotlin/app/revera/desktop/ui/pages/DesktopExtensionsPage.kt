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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.player.DesktopDebugConsoleContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ExtensionsTab(val label: String) {
    CATALOG("Catalog"),
    INSTALLED("Installed"),
    SOURCE_ORDER("Source Order"),
    LOGS("Logs"),
    DEBUG("Debug"),
}

@Composable
fun DesktopExtensionsPage(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()

    val extensions by services.extensions.extensions.collectAsState()
    val catalogSnapshot by services.extensionCatalog.snapshot.collectAsState()
    val logs by services.extensions.logs.collectAsState()
    val debugEvents by services.debug.events.collectAsState()
    val ready by services.extensions.ready.collectAsState()
    val settings by services.settings.settings.collectAsState()

    var activeTab by remember { mutableStateOf(ExtensionsTab.CATALOG) }
    var selectedLogExtId by remember { mutableStateOf<String?>(null) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var showAddRepoDialog by remember { mutableStateOf(false) }
    var showInstallUrlDialog by remember { mutableStateOf(false) }

    val enabledCount = remember(extensions) { extensions.count { it.enabled } }
    val nameById = remember(extensions) { extensions.associate { it.id to it.name } }
    val visibleCatalogCount = remember(catalogSnapshot.entries) {
        catalogSnapshot.entries.count { it.hiddenReason == null }
    }

    val installZipAction: () -> Unit = {
        scope.launch {
            actionError = null
            val chosen = withContext(Dispatchers.IO) {
                services.os.pickFile("Install Extension (.zip)", listOf("zip"))
            }
            if (chosen != null) {
                try {
                    val installed = services.extensions.installZip(chosen, grantAll = true)
                    navigator.showStatus("Installed extension: ${installed.name} v${installed.version}")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    actionError = e.message ?: "Could not install ${chosen.name}."
                }
            }
        }
    }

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
                    text = "Extensions",
                    color = palette.textPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (!ready && extensions.isEmpty()) {
                        "Initializing extension host..."
                    } else {
                        "$enabledCount of ${extensions.size} enabled"
                    },
                    color = palette.textSecondary,
                    fontSize = 13.sp,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DesktopSecondaryButton(
                    label = "Install URL...",
                    icon = Icons.Rounded.Download,
                    onClick = { showInstallUrlDialog = true },
                )
                DesktopPrimaryButton(
                    label = "Install .zip...",
                    icon = Icons.Rounded.Add,
                    onClick = installZipAction,
                )
            }
        }

        if (!actionError.isNullOrBlank()) {
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 12.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(palette.destructive.copy(alpha = 0.14f))
                    .border(1.dp, palette.destructive.copy(alpha = 0.45f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = palette.destructive,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = actionError.orEmpty(),
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f),
                )
                DesktopIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "Dismiss error",
                    onClick = { actionError = null },
                    size = 26.dp,
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
        ) {
            ExtensionsTab.entries.forEach { tab ->
                val count = when (tab) {
                    ExtensionsTab.CATALOG -> visibleCatalogCount.takeIf { it > 0 }
                    ExtensionsTab.INSTALLED -> extensions.size
                    ExtensionsTab.SOURCE_ORDER -> null
                    ExtensionsTab.LOGS -> logs.size
                    ExtensionsTab.DEBUG -> debugEvents.size.takeIf { it > 0 }
                }
                DesktopFilterChip(
                    label = tab.label,
                    count = count,
                    selected = activeTab == tab,
                    onClick = { activeTab = tab },
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (activeTab) {
                ExtensionsTab.CATALOG -> ExtensionCatalogView(
                    services = services,
                    installed = extensions,
                    onInstallEntry = { entry ->
                        scope.launch {
                            actionError = null
                            try {
                                val installed = services.extensionCatalog.installEntry(entry)
                                navigator.showStatus("Installed ${installed.name} v${installed.version}")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                actionError = e.message ?: "Could not install ${entry.name}."
                            }
                        }
                    },
                    onUpdateAll = {
                        scope.launch {
                            actionError = null
                            try {
                                val updated = services.extensionCatalog.updateAll()
                                navigator.showStatus(
                                    if (updated > 0) "Updated $updated extension(s)"
                                    else "All catalog extensions are up to date",
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                actionError = e.message ?: "Could not update extensions."
                            }
                        }
                    },
                    onRefresh = {
                        scope.launch {
                            actionError = null
                            services.extensionCatalog.refresh(force = true)
                        }
                    },
                    onAddRepo = { showAddRepoDialog = true },
                    onRemoveRepo = { repoUrl ->
                        scope.launch {
                            actionError = null
                            services.extensionCatalog.removeRepository(repoUrl)
                            navigator.showStatus("Removed extension repository")
                        }
                    },
                    onInstallFromUrl = { showInstallUrlDialog = true },
                )

                ExtensionsTab.INSTALLED -> InstalledExtensionsView(
                    extensions = extensions,
                    ready = ready,
                    onInstallZip = installZipAction,
                    onToggleEnabled = { ext, enabled ->
                        scope.launch {
                            actionError = null
                            try {
                                services.extensions.setEnabled(ext.id, enabled)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                actionError = e.message ?: "Could not update ${ext.name}."
                            }
                        }
                    },
                    onViewLogs = { extId ->
                        selectedLogExtId = extId
                        activeTab = ExtensionsTab.LOGS
                    },
                    onUninstall = { ext ->
                        scope.launch {
                            actionError = null
                            try {
                                services.extensions.uninstall(ext.id)
                                navigator.showStatus("Uninstalled ${ext.name}")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                actionError = e.message ?: "Could not uninstall ${ext.name}."
                            }
                        }
                    },
                )

                ExtensionsTab.SOURCE_ORDER -> SourceOrderView(
                    settings = settings,
                    audioIds = services.extensions.audioSourceIds(),
                    downloadIds = services.extensions.downloadSourceIds(),
                    lyricsIds = (services.lyrics.availableProviders() + services.extensions.lyricsSourceIds()).distinct(),
                    nameById = nameById,
                    onUpdateAudioOrder = { ordered ->
                        scope.launch { services.settings.update { it.copy(audioSourceOrder = ordered) } }
                    },
                    onUpdateDownloadOrder = { ordered ->
                        scope.launch { services.settings.update { it.copy(downloadSourceOrder = ordered) } }
                    },
                    onUpdateLyricsOrder = { ordered ->
                        scope.launch { services.settings.update { it.copy(lyricsOrder = ordered) } }
                    },
                )

                ExtensionsTab.LOGS -> ExtensionLogsView(
                    logs = logs,
                    extensions = extensions,
                    selectedExtId = selectedLogExtId,
                    onSelectExtId = { selectedLogExtId = it },
                    onClearLogs = { targetId ->
                        services.extensions.clearLogs(targetId)
                        navigator.showStatus(
                            if (targetId == null) "Cleared all extension logs"
                            else "Cleared logs for ${nameById[targetId] ?: targetId}",
                        )
                    },
                )

                ExtensionsTab.DEBUG -> DesktopDebugConsoleContent(
                    services = services,
                    navigator = navigator,
                    compact = false,
                    modifier = Modifier.fillMaxSize().padding(end = 12.dp, bottom = 16.dp),
                )
            }
        }
    }

    if (showAddRepoDialog) {
        CatalogUrlInputDialog(
            title = "Add Extension Repository",
            description = "Enter an HTTPS URL to a Revera/Myspoti repository index.json file. Third-party repositories are added at your own risk.",
            placeholder = "https://example.com/extensions/index.json",
            confirmLabel = "Add Repository",
            onDismiss = { showAddRepoDialog = false },
            onConfirm = { url ->
                showAddRepoDialog = false
                scope.launch {
                    actionError = null
                    try {
                        services.extensionCatalog.addRepository(url)
                        activeTab = ExtensionsTab.CATALOG
                        navigator.showStatus("Added extension repository")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        actionError = e.message ?: "Could not add repository."
                    }
                }
            },
        )
    }

    if (showInstallUrlDialog) {
        CatalogUrlInputDialog(
            title = "Install Extension from URL or Repository",
            description = "Paste an HTTPS .zip URL or a GitHub / GitLab / Codeberg repository (e.g. owner/repo or https://github.com/owner/repo).",
            placeholder = "https://github.com/owner/extension-repo",
            confirmLabel = "Install",
            onDismiss = { showInstallUrlDialog = false },
            onConfirm = { input ->
                showInstallUrlDialog = false
                scope.launch {
                    actionError = null
                    try {
                        val installed = services.extensionCatalog.installFromUrl(input)
                        navigator.showStatus("Installed ${installed.name} v${installed.version}")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        actionError = e.message ?: "Could not install extension from URL."
                    }
                }
            },
        )
    }
}

@Composable
private fun InstalledExtensionsView(
    extensions: List<DesktopExtensionRecord>,
    ready: Boolean,
    onInstallZip: () -> Unit,
    onToggleEnabled: (DesktopExtensionRecord, Boolean) -> Unit,
    onViewLogs: (String) -> Unit,
    onUninstall: (DesktopExtensionRecord) -> Unit,
) {
    val palette = LocalReveraPalette.current
    if (!ready && extensions.isEmpty()) {
        DesktopLoadingState(
            label = "Loading extensions...",
            detail = "Verifying built-in and installed packages",
        )
        return
    }
    if (extensions.isEmpty()) {
        DesktopEmptyState(
            title = "No extensions installed",
            detail = "Install a signed .zip extension package to add audio sources, download resolvers, or lyrics providers.",
            actionLabel = "Install .zip...",
            onAction = onInstallZip,
            icon = Icons.Rounded.Extension,
        )
        return
    }

    val listState = rememberLazyListState()
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(end = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(items = extensions, key = { "ext:${it.id}" }) { ext ->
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

@Composable
private fun ExtensionRecordCard(
    record: DesktopExtensionRecord,
    onToggleEnabled: (Boolean) -> Unit,
    onViewLogs: () -> Unit,
    onUninstall: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(palette.surface)
            .border(
                width = 1.dp,
                color = if (record.lastError != null) palette.destructive.copy(alpha = 0.45f) else palette.border,
                shape = RoundedCornerShape(6.dp),
            )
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
                    )
                    DesktopStatusTag(
                        label = if (record.builtin) "Built-in" else "Installed",
                        color = if (record.builtin) palette.accent else palette.textSecondary,
                    )
                }
                if (record.author.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "By ${record.author} · ${record.id}",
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
                    .clip(RoundedCornerShape(4.dp))
                    .background(palette.destructive.copy(alpha = 0.12f))
                    .border(1.dp, palette.destructive.copy(alpha = 0.35f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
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
                    label = if (record.logsCount > 0) "View Logs (${record.logsCount})" else "View Logs",
                    icon = Icons.Rounded.Description,
                    onClick = onViewLogs,
                )
                if (!record.builtin) {
                    DesktopSecondaryButton(
                        label = "Uninstall",
                        icon = Icons.Rounded.DeleteOutline,
                        destructive = true,
                        onClick = onUninstall,
                    )
                }
            }
        }
    }
}
