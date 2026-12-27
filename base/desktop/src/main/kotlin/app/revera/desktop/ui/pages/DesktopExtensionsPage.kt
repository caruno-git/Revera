/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Icon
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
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

    fun runExtensionAction(fallbackError: String, block: suspend () -> Unit) {
        scope.launch {
            actionError = null
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                actionError = e.message ?: fallbackError
            }
        }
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
                        runExtensionAction("Could not install ${entry.name}.") {
                            val installed = services.extensionCatalog.installEntry(entry)
                            navigator.showStatus("Installed ${installed.name} v${installed.version}")
                        }
                    },
                    onUpdateAll = {
                        runExtensionAction("Could not update extensions.") {
                            val updated = services.extensionCatalog.updateAll()
                            navigator.showStatus(
                                if (updated > 0) "Updated $updated extension(s)"
                                else "All catalog extensions are up to date",
                            )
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
                        runExtensionAction("Could not update ${ext.name}.") {
                            services.extensions.setEnabled(ext.id, enabled)
                        }
                    },
                    onViewLogs = { extId ->
                        selectedLogExtId = extId
                        activeTab = ExtensionsTab.LOGS
                    },
                    onUninstall = { ext ->
                        runExtensionAction("Could not uninstall ${ext.name}.") {
                            services.extensions.uninstall(ext.id)
                            navigator.showStatus("Uninstalled ${ext.name}")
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
                runExtensionAction("Could not add repository.") {
                    services.extensionCatalog.addRepository(url)
                    activeTab = ExtensionsTab.CATALOG
                    navigator.showStatus("Added extension repository")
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
                runExtensionAction("Could not install extension from URL.") {
                    val installed = services.extensionCatalog.installFromUrl(input)
                    navigator.showStatus("Installed ${installed.name} v${installed.version}")
                }
            },
        )
    }
}
