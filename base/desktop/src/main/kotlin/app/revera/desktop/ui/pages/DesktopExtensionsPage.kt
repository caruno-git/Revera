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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.player.DesktopDebugConsoleContent
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ExtensionsTab {
    CATALOG,
    INSTALLED,
    SOURCE_ORDER,
    LOGS,
    DEBUG,
}

private fun extensionsTabLabel(tab: ExtensionsTab, strings: ReveraStrings): String = when (tab) {
    ExtensionsTab.CATALOG -> if (strings.isRussian) "\u041A\u0430\u0442\u0430\u043B\u043E\u0433" else "Catalog"
    ExtensionsTab.INSTALLED -> if (strings.isRussian) "\u0423\u0441\u0442\u0430\u043D\u043E\u0432\u043B\u0435\u043D\u043D\u044B\u0435" else "Installed"
    ExtensionsTab.SOURCE_ORDER -> if (strings.isRussian) "\u041F\u0440\u0438\u043E\u0440\u0438\u0442\u0435\u0442" else "Source Order"
    ExtensionsTab.LOGS -> if (strings.isRussian) "\u041B\u043E\u0433\u0438" else "Logs"
    ExtensionsTab.DEBUG -> if (strings.isRussian) "\u041E\u0442\u043B\u0430\u0434\u043A\u0430" else "Debug"
}

@Composable
fun DesktopExtensionsPage(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
    embeddedInSettings: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    val scope = rememberCoroutineScope()

    val extensions by services.extensions.extensions.collectAsState()
    val catalogSnapshot by services.extensionCatalog.snapshot.collectAsState()
    val logs by services.extensions.logs.collectAsState()
    val debugEvents by services.debug.events.collectAsState()
    val ready by services.extensions.ready.collectAsState()
    val settings by services.settings.settings.collectAsState()

    var activeTab by remember { mutableStateOf(ExtensionsTab.CATALOG) }
    var searchQuery by remember { mutableStateOf("") }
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
                actionError = e.message?.takeIf { it.isNotBlank() } ?: fallbackError
            }
        }
    }

    val installZipAction: () -> Unit = {
        scope.launch {
            actionError = null
            val chosen = withContext(Dispatchers.IO) {
                services.os.pickFile(
                    if (ru) "\u0423\u0441\u0442\u0430\u043D\u043E\u0432\u0438\u0442\u044C \u0440\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u0435 (.zip)" else "Install Extension (.zip)",
                    listOf("zip"),
                )
            }
            if (chosen != null) {
                try {
                    val installed = services.extensions.installZip(chosen, grantAll = true)
                    navigator.showStatus(
                        if (ru) "\u0423\u0441\u0442\u0430\u043D\u043E\u0432\u043B\u0435\u043D\u043E: ${installed.name} v${installed.version}"
                        else "Installed extension: ${installed.name} v${installed.version}",
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    actionError = e.message?.takeIf { it.isNotBlank() } ?: if (ru) {
                        "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0443\u0441\u0442\u0430\u043D\u043E\u0432\u0438\u0442\u044C ${chosen.name}."
                    } else {
                        "Could not install ${chosen.name}."
                    }
                }
            }
        }
    }

    val addRepoDirect: (String) -> Unit = { url ->
        runExtensionAction(
            if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0434\u043E\u0431\u0430\u0432\u0438\u0442\u044C \u0440\u0435\u043F\u043E\u0437\u0438\u0442\u043E\u0440\u0438\u0439."
            else "Could not add repository.",
        ) {
            services.extensionCatalog.addRepository(url)
            activeTab = ExtensionsTab.CATALOG
            navigator.showStatus(
                if (ru) "\u0420\u0435\u043F\u043E\u0437\u0438\u0442\u043E\u0440\u0438\u0439 \u0434\u043E\u0431\u0430\u0432\u043B\u0435\u043D"
                else "Added extension repository",
            )
        }
    }

    val installFromUrlDirect: (String) -> Unit = { input ->
        runExtensionAction(
            if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0443\u0441\u0442\u0430\u043D\u043E\u0432\u0438\u0442\u044C \u0440\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u0435 \u043F\u043E \u0441\u0441\u044B\u043B\u043A\u0435."
            else "Could not install extension from URL.",
        ) {
            val installed = services.extensionCatalog.installFromUrl(input)
            navigator.showStatus(
                if (ru) "\u0423\u0441\u0442\u0430\u043D\u043E\u0432\u043B\u0435\u043D\u043E: ${installed.name} v${installed.version}"
                else "Installed ${installed.name} v${installed.version}",
            )
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .then(
                if (embeddedInSettings) Modifier
                else Modifier
                    .background(palette.pageFill)
                    .padding(start = 26.dp, end = 20.dp, top = 22.dp),
            ),
    ) {
        if (!embeddedInSettings) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = strings.t("nav.extensions", "Extensions"),
                        color = palette.textPrimary,
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (!ready && extensions.isEmpty()) {
                            if (ru) "\u041F\u043E\u0434\u0433\u043E\u0442\u043E\u0432\u043A\u0430 \u0440\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u0439\u2026" else "Initializing extensions\u2026"
                        } else if (ru) {
                            "\u0412\u043A\u043B\u044E\u0447\u0435\u043D\u043E $enabledCount \u0438\u0437 ${extensions.size}"
                        } else {
                            "$enabledCount of ${extensions.size} enabled"
                        },
                        color = palette.textSecondary,
                        fontSize = 13.sp,
                        style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                    )
                }
                DesktopPrimaryButton(
                    label = if (ru) "\u0423\u0441\u0442\u0430\u043D\u043E\u0432\u0438\u0442\u044C .zip" else "Install .zip",
                    icon = Icons.Rounded.Add,
                    onClick = installZipAction,
                )
            }
            Spacer(Modifier.height(16.dp))
        }

        if (!actionError.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = if (embeddedInSettings) 0.dp else 12.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.destructive.copy(alpha = 0.14f))
                    .then(if (palette.isAmoled) Modifier.border(1.dp, palette.destructive.copy(alpha = 0.45f), RoundedCornerShape(10.dp)) else Modifier)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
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
                    contentDescription = strings.t("common.close", "Close"),
                    onClick = { actionError = null },
                    size = 32.dp,
                )
            }
            Spacer(Modifier.height(12.dp))
        }

        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(end = if (embeddedInSettings) 0.dp else 12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ExtensionsTab.entries.forEach { tab ->
                    val count = when (tab) {
                        ExtensionsTab.CATALOG -> visibleCatalogCount.takeIf { it > 0 }
                        ExtensionsTab.INSTALLED -> extensions.size
                        ExtensionsTab.SOURCE_ORDER -> null
                        ExtensionsTab.LOGS -> logs.size
                        ExtensionsTab.DEBUG -> debugEvents.size.takeIf { it > 0 }
                    }
                    DesktopFilterChip(
                        label = extensionsTabLabel(tab, strings),
                        count = count,
                        selected = activeTab == tab,
                        onClick = { activeTab = tab },
                    )
                }
            }
            if (embeddedInSettings) {
                DesktopPrimaryButton(
                    label = if (ru) "\u0423\u0441\u0442\u0430\u043D\u043E\u0432\u0438\u0442\u044C .zip" else "Install .zip",
                    icon = Icons.Rounded.Add,
                    onClick = installZipAction,
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (activeTab) {
                ExtensionsTab.CATALOG -> ExtensionCatalogView(
                    services = services,
                    installed = extensions,
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    onInstallEntry = { entry ->
                        runExtensionAction(
                            if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0443\u0441\u0442\u0430\u043D\u043E\u0432\u0438\u0442\u044C ${entry.name}."
                            else "Could not install ${entry.name}.",
                        ) {
                            val installed = services.extensionCatalog.installEntry(entry)
                            navigator.showStatus(
                                if (ru) "\u0423\u0441\u0442\u0430\u043D\u043E\u0432\u043B\u0435\u043D\u043E: ${installed.name} v${installed.version}"
                                else "Installed ${installed.name} v${installed.version}",
                            )
                        }
                    },
                    onUpdateAll = {
                        runExtensionAction(
                            if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043E\u0431\u043D\u043E\u0432\u0438\u0442\u044C \u0440\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u044F."
                            else "Could not update extensions.",
                        ) {
                            val updated = services.extensionCatalog.updateAll()
                            navigator.showStatus(
                                if (updated > 0) {
                                    if (ru) "\u041E\u0431\u043D\u043E\u0432\u043B\u0435\u043D\u043E \u0440\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u0439: $updated"
                                    else "Updated $updated extension(s)"
                                } else {
                                    if (ru) "\u0412\u0441\u0435 \u0440\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u044F \u0430\u043A\u0442\u0443\u0430\u043B\u044C\u043D\u044B"
                                    else "All catalog extensions are up to date"
                                },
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
                    onAddRepoDirect = addRepoDirect,
                    onRemoveRepo = { repoUrl ->
                        scope.launch {
                            actionError = null
                            services.extensionCatalog.removeRepository(repoUrl)
                            navigator.showStatus(
                                if (ru) "\u0420\u0435\u043F\u043E\u0437\u0438\u0442\u043E\u0440\u0438\u0439 \u0443\u0434\u0430\u043B\u0451\u043D"
                                else "Removed extension repository",
                            )
                        }
                    },
                    onInstallFromUrl = { showInstallUrlDialog = true },
                    onInstallFromUrlDirect = installFromUrlDirect,
                    onToggleInstalledEnabled = { ext, enabled ->
                        runExtensionAction(
                            if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0438\u0437\u043C\u0435\u043D\u0438\u0442\u044C ${ext.name}."
                            else "Could not update ${ext.name}.",
                        ) {
                            services.extensions.setEnabled(ext.id, enabled)
                        }
                    },
                    onOpenInstalledTab = { activeTab = ExtensionsTab.INSTALLED },
                )

                ExtensionsTab.INSTALLED -> InstalledExtensionsView(
                    extensions = extensions,
                    ready = ready,
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    onInstallZip = installZipAction,
                    onOpenCatalogTab = { activeTab = ExtensionsTab.CATALOG },
                    onToggleEnabled = { ext, enabled ->
                        runExtensionAction(
                            if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0438\u0437\u043C\u0435\u043D\u0438\u0442\u044C ${ext.name}."
                            else "Could not update ${ext.name}.",
                        ) {
                            services.extensions.setEnabled(ext.id, enabled)
                        }
                    },
                    onViewLogs = { extId ->
                        selectedLogExtId = extId
                        activeTab = ExtensionsTab.LOGS
                    },
                    onUninstall = { ext ->
                        runExtensionAction(
                            if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0443\u0434\u0430\u043B\u0438\u0442\u044C ${ext.name}."
                            else "Could not uninstall ${ext.name}.",
                        ) {
                            services.extensions.uninstall(ext.id)
                            navigator.showStatus(
                                if (ru) "\u0423\u0434\u0430\u043B\u0435\u043D\u043E: ${ext.name}"
                                else "Uninstalled ${ext.name}",
                            )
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
                            if (targetId == null) {
                                if (ru) "\u0412\u0441\u0435 \u043B\u043E\u0433\u0438 \u0440\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u0439 \u043E\u0447\u0438\u0449\u0435\u043D\u044B"
                                else "Cleared all extension logs"
                            } else {
                                val targetName = nameById[targetId] ?: targetId
                                if (ru) "\u041B\u043E\u0433\u0438 $targetName \u043E\u0447\u0438\u0449\u0435\u043D\u044B"
                                else "Cleared logs for $targetName"
                            },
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
            title = if (ru) "\u0414\u043E\u0431\u0430\u0432\u0438\u0442\u044C \u0440\u0435\u043F\u043E\u0437\u0438\u0442\u043E\u0440\u0438\u0439" else "Add Extension Repository",
            description = if (ru) {
                "\u0412\u0432\u0435\u0434\u0438\u0442\u0435 HTTPS-\u0441\u0441\u044B\u043B\u043A\u0443 \u043D\u0430 index.json \u0440\u0435\u043F\u043E\u0437\u0438\u0442\u043E\u0440\u0438\u044F Revera/Myspoti. \u0421\u0442\u043E\u0440\u043E\u043D\u043D\u0438\u0435 \u0440\u0435\u043F\u043E\u0437\u0438\u0442\u043E\u0440\u0438\u0438 \u0434\u043E\u0431\u0430\u0432\u043B\u044F\u044E\u0442\u0441\u044F \u043D\u0430 \u0432\u0430\u0448 \u0440\u0438\u0441\u043A."
            } else {
                "Enter an HTTPS URL to a Revera/Myspoti repository index.json file. Third-party repositories are added at your own risk."
            },
            placeholder = "https://example.com/extensions/index.json",
            confirmLabel = if (ru) "\u0414\u043E\u0431\u0430\u0432\u0438\u0442\u044C" else "Add Repository",
            onDismiss = { showAddRepoDialog = false },
            onConfirm = { url ->
                showAddRepoDialog = false
                addRepoDirect(url)
            },
        )
    }

    if (showInstallUrlDialog) {
        CatalogUrlInputDialog(
            title = if (ru) "\u0423\u0441\u0442\u0430\u043D\u043E\u0432\u0438\u0442\u044C \u043F\u043E \u0441\u0441\u044B\u043B\u043A\u0435 \u0438\u043B\u0438 \u0438\u0437 \u0440\u0435\u043F\u043E\u0437\u0438\u0442\u043E\u0440\u0438\u044F" else "Install Extension from URL or Repository",
            description = if (ru) {
                "\u0412\u0441\u0442\u0430\u0432\u044C\u0442\u0435 HTTPS-\u0441\u0441\u044B\u043B\u043A\u0443 \u043D\u0430 .zip \u0438\u043B\u0438 \u0440\u0435\u043F\u043E\u0437\u0438\u0442\u043E\u0440\u0438\u0439 GitHub / GitLab / Codeberg (\u043D\u0430\u043F\u0440\u0438\u043C\u0435\u0440, owner/repo)."
            } else {
                "Paste an HTTPS .zip URL or a GitHub / GitLab / Codeberg repository (e.g. owner/repo or https://github.com/owner/repo)."
            },
            placeholder = "https://github.com/owner/extension-repo",
            confirmLabel = if (ru) "\u0423\u0441\u0442\u0430\u043D\u043E\u0432\u0438\u0442\u044C" else "Install",
            onDismiss = { showInstallUrlDialog = false },
            onConfirm = { input ->
                showInstallUrlDialog = false
                installFromUrlDirect(input)
            },
        )
    }
}
