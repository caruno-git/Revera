/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddLink
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopCatalogEntryAction
import app.revera.desktop.contracts.DesktopExtensionCatalogEntry
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.extensions.DesktopExtensionCategoryFilter
import app.revera.desktop.extensions.DesktopExtensionSearch
import app.revera.desktop.host.DesktopBrowserSessionHelper
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.look.DesktopListSkeleton
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.Locale

private fun catalogFilterLabel(filter: DesktopExtensionCategoryFilter, strings: ReveraStrings): String = when (filter) {
    DesktopExtensionCategoryFilter.ALL -> strings.t("sidebar.all_items", "All")
    DesktopExtensionCategoryFilter.AUDIO -> if (strings.isRussian) "\u0418\u0441\u0442\u043E\u0447\u043D\u0438\u043A\u0438 \u0430\u0443\u0434\u0438\u043E" else "Audio Sources"
    DesktopExtensionCategoryFilter.DOWNLOADS -> strings.t("downloads.title", "Downloads")
    DesktopExtensionCategoryFilter.LYRICS -> if (strings.isRussian) "\u0422\u0435\u043A\u0441\u0442\u044B" else "Lyrics"
    DesktopExtensionCategoryFilter.DISCOVERY -> if (strings.isRussian) "\u0413\u043B\u0430\u0432\u043D\u0430\u044F \u0438 \u043F\u043E\u0438\u0441\u043A" else "Discovery"
    DesktopExtensionCategoryFilter.TOOLS -> if (strings.isRussian) "\u0418\u043D\u0441\u0442\u0440\u0443\u043C\u0435\u043D\u0442\u044B" else "Tools"
}

@Composable
internal fun ExtensionCatalogView(
    services: DesktopAppServices,
    installed: List<DesktopExtensionRecord>,
    query: String,
    onQueryChange: (String) -> Unit,
    onInstallEntry: (DesktopExtensionCatalogEntry) -> Unit,
    onUpdateAll: () -> Unit,
    onRefresh: () -> Unit,
    onAddRepo: () -> Unit,
    onAddRepoDirect: (String) -> Unit,
    onRemoveRepo: (String) -> Unit,
    onInstallFromUrl: () -> Unit,
    onInstallFromUrlDirect: (String) -> Unit,
    onToggleInstalledEnabled: (DesktopExtensionRecord, Boolean) -> Unit,
    onOpenInstalledTab: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    val snapshot by services.extensionCatalog.snapshot.collectAsState()

    var filter by remember { mutableStateOf(DesktopExtensionCategoryFilter.ALL) }
    var showHidden by remember { mutableStateOf(false) }
    var remoteLoading by remember { mutableStateOf(false) }
    var remoteForQuery by remember { mutableStateOf("") }
    var remoteEntries by remember { mutableStateOf<List<DesktopExtensionCatalogEntry>>(emptyList()) }
    var remoteError by remember { mutableStateOf<String?>(null) }
    var manualRemoteTrigger by remember { mutableStateOf(0) }
    var lastTriggeredToken by remember { mutableStateOf(0) }
    var autoAttemptedKey by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        services.extensionCatalog.refresh(force = false)
    }

    val trimmedQuery = query.trim()
    val queryKey = trimmedQuery.lowercase(Locale.ROOT)
    val directRepoRef = remember(trimmedQuery) { DesktopExtensionSearch.extractDirectRepoReference(trimmedQuery) }
    val isDirectZip = remember(trimmedQuery) { DesktopExtensionSearch.isDirectZipUrl(trimmedQuery) }
    val isDirectIndex = remember(trimmedQuery) { DesktopExtensionSearch.isDirectIndexUrl(trimmedQuery) }

    val installedById = remember(installed) { installed.associateBy { it.id } }
    val hiddenCount = remember(snapshot.entries) { snapshot.entries.count { it.hiddenReason != null } }
    val localMatchesAll = remember(snapshot.entries, trimmedQuery, showHidden) {
        DesktopExtensionSearch.searchCatalog(
            entries = snapshot.entries,
            query = trimmedQuery,
            filter = DesktopExtensionCategoryFilter.ALL,
            includeHiddenWhenEmpty = showHidden,
        )
    }
    val installedMatchesRaw = remember(installed, trimmedQuery) {
        if (trimmedQuery.isEmpty()) emptyList()
        else DesktopExtensionSearch.searchInstalled(installed, trimmedQuery)
    }

    LaunchedEffect(queryKey, manualRemoteTrigger, snapshot.loading, snapshot.entries.size) {
        val isManual = manualRemoteTrigger > lastTriggeredToken
        if (trimmedQuery.length < 2 || isDirectZip || isDirectIndex) {
            remoteLoading = false
            remoteForQuery = ""
            remoteEntries = emptyList()
            remoteError = null
            if (isManual) lastTriggeredToken = manualRemoteTrigger
            return@LaunchedEffect
        }
        if (remoteForQuery != queryKey) {
            remoteEntries = emptyList()
            remoteError = null
        }
        val shouldAutoResolveRepo = directRepoRef != null && localMatchesAll.isEmpty() && autoAttemptedKey != queryKey
        val shouldAutoFallback = !snapshot.loading &&
            trimmedQuery.length >= 3 &&
            localMatchesAll.isEmpty() &&
            installedMatchesRaw.isEmpty() &&
            autoAttemptedKey != queryKey

        if (!isManual && !shouldAutoResolveRepo && !shouldAutoFallback) {
            return@LaunchedEffect
        }
        if (isManual) {
            lastTriggeredToken = manualRemoteTrigger
        } else {
            delay(if (shouldAutoResolveRepo) 450L else 850L)
            autoAttemptedKey = queryKey
        }
        remoteLoading = true
        remoteError = null
        try {
            val found = services.extensionCatalog.searchRemote(trimmedQuery)
            remoteForQuery = queryKey
            remoteEntries = found
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            remoteForQuery = queryKey
            remoteEntries = emptyList()
            remoteError = e.message?.takeIf { it.isNotBlank() }
                ?: if (ru) "\u041F\u043E\u0438\u0441\u043A GitHub \u0432\u0440\u0435\u043C\u0435\u043D\u043D\u043E \u043D\u0435\u0434\u043E\u0441\u0442\u0443\u043F\u0435\u043D." else "GitHub search is temporarily unavailable."
        } finally {
            remoteLoading = false
        }
    }

    val snapshotIds = remember(snapshot.entries) { snapshot.entries.map { it.id }.toSet() }
    val activeRemoteEntries = remember(remoteEntries, remoteForQuery, queryKey, snapshotIds) {
        if (remoteForQuery != queryKey) emptyList()
        else remoteEntries.filter { it.id !in snapshotIds }
    }
    val rankedAllMatched = remember(localMatchesAll, activeRemoteEntries, trimmedQuery) {
        if (activeRemoteEntries.isEmpty()) {
            localMatchesAll
        } else {
            val rankedRemote = DesktopExtensionSearch.searchCatalog(
                entries = activeRemoteEntries,
                query = trimmedQuery,
                filter = DesktopExtensionCategoryFilter.ALL,
                includeHiddenWhenEmpty = true,
            )
            val rankedRemoteIds = rankedRemote.map { it.id }.toSet()
            val readmeOnlyRemote = activeRemoteEntries.filter { it.id !in rankedRemoteIds }
            localMatchesAll + rankedRemote + readmeOnlyRemote
        }
    }
    val categoryCounts = remember(rankedAllMatched) {
        DesktopExtensionCategoryFilter.entries.associateWith { item ->
            if (item == DesktopExtensionCategoryFilter.ALL) rankedAllMatched.size
            else rankedAllMatched.count { DesktopExtensionSearch.matchesCategory(it, item) }
        }
    }
    val filteredEntries = remember(rankedAllMatched, filter) {
        if (filter == DesktopExtensionCategoryFilter.ALL) rankedAllMatched
        else rankedAllMatched.filter { DesktopExtensionSearch.matchesCategory(it, filter) }
    }
    val totalMatchesAll = categoryCounts[DesktopExtensionCategoryFilter.ALL] ?: 0
    val shownCatalogIds = remember(filteredEntries) { filteredEntries.map { it.id }.toSet() }
    val installedMatches = remember(installedMatchesRaw, shownCatalogIds) {
        installedMatchesRaw.filter { it.id !in shownCatalogIds }
    }
    val updateCount = remember(snapshot.entries, installed) {
        snapshot.entries.count {
            it.hiddenReason == null && services.extensionCatalog.actionFor(it, installed) == DesktopCatalogEntryAction.UPDATE
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Tier 1: Generous full-width search input + refresh + primary Update All
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DesktopSearchInput(
                value = query,
                onValueChange = onQueryChange,
                placeholder = if (ru) {
                    "\u041F\u043E\u0438\u0441\u043A \u0440\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u0439, \u0438\u0441\u0442\u043E\u0447\u043D\u0438\u043A\u043E\u0432, \u0442\u0435\u043A\u0441\u0442\u043E\u0432 \u0438\u043B\u0438 owner/repo\u2026"
                } else {
                    "Search extensions, sources, lyrics, or owner/repo\u2026"
                },
                onSubmit = {
                    if (trimmedQuery.length >= 2 && !isDirectZip && !isDirectIndex) {
                        manualRemoteTrigger++
                    }
                },
                modifier = Modifier.weight(1f),
            )
            if (updateCount > 0) {
                DesktopPrimaryButton(
                    label = if (ru) "\u041E\u0431\u043D\u043E\u0432\u0438\u0442\u044C \u0432\u0441\u0435 ($updateCount)" else "Update All ($updateCount)",
                    icon = Icons.Rounded.SystemUpdateAlt,
                    enabled = snapshot.installingIds.isEmpty(),
                    onClick = onUpdateAll,
                )
            }
            DesktopIconButton(
                icon = Icons.Rounded.Refresh,
                contentDescription = strings.t("common.refresh", "Refresh"),
                enabled = !snapshot.loading,
                onClick = onRefresh,
                size = 38.dp,
            )
        }

        // Tier 2: Dynamic category filter chips + compact repository/URL actions
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DesktopExtensionCategoryFilter.entries.forEach { item ->
                    val count = categoryCounts[item] ?: 0
                    if (item == DesktopExtensionCategoryFilter.ALL || count > 0 || filter == item) {
                        DesktopFilterChip(
                            label = catalogFilterLabel(item, strings),
                            count = count,
                            selected = filter == item,
                            onClick = { filter = item },
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.padding(start = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DesktopSecondaryButton(
                    label = if (ru) "\u0420\u0435\u043F\u043E\u0437\u0438\u0442\u043E\u0440\u0438\u0439" else "Add Repo",
                    icon = Icons.Rounded.AddLink,
                    onClick = onAddRepo,
                )
                DesktopSecondaryButton(
                    label = if (ru) "\u041F\u043E \u0441\u0441\u044B\u043B\u043A\u0435" else "From URL",
                    icon = Icons.Rounded.Download,
                    onClick = onInstallFromUrl,
                )
            }
        }

        if (trimmedQuery.isEmpty() && snapshot.repos.isNotEmpty()) {
            CatalogSourcesStrip(
                repos = snapshot.repos,
                onRemoveRepo = onRemoveRepo,
                modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            )
        }

        if (isDirectZip) {
            CatalogDirectActionBanner(
                title = if (ru) "\u041E\u0431\u043D\u0430\u0440\u0443\u0436\u0435\u043D\u0430 \u043F\u0440\u044F\u043C\u0430\u044F \u0441\u0441\u044B\u043B\u043A\u0430 \u043D\u0430 .zip \u043F\u0430\u043A\u0435\u0442" else "Direct .zip package URL detected",
                detail = trimmedQuery,
                actionLabel = if (ru) "\u0423\u0441\u0442\u0430\u043D\u043E\u0432\u0438\u0442\u044C" else "Install .zip",
                onAction = { onInstallFromUrlDirect(trimmedQuery) },
                modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            )
        } else if (isDirectIndex) {
            CatalogDirectActionBanner(
                title = if (ru) "\u041E\u0431\u043D\u0430\u0440\u0443\u0436\u0435\u043D\u0430 \u0441\u0441\u044B\u043B\u043A\u0430 \u043D\u0430 \u0438\u043D\u0434\u0435\u043A\u0441 \u0440\u0435\u043F\u043E\u0437\u0438\u0442\u043E\u0440\u0438\u044F" else "Repository index URL detected",
                detail = trimmedQuery,
                actionLabel = if (ru) "\u0414\u043E\u0431\u0430\u0432\u0438\u0442\u044C \u0440\u0435\u043F\u043E\u0437\u0438\u0442\u043E\u0440\u0438\u0439" else "Add Repo",
                onAction = { onAddRepoDirect(trimmedQuery) },
                modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            )
        }

        if (trimmedQuery.isNotEmpty() && !isDirectZip && !isDirectIndex) {
            CatalogSearchStatusBar(
                catalogCount = filteredEntries.size,
                installedCount = installedMatches.size,
                remoteLoading = remoteLoading,
                remoteError = remoteError,
                canSearchRemote = trimmedQuery.length >= 2,
                onSearchRemote = { manualRemoteTrigger++ },
                modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            )
        }

        if (!snapshot.error.isNullOrBlank() && snapshot.entries.isEmpty() && filteredEntries.isEmpty() && installedMatches.isEmpty()) {
            DesktopErrorState(
                title = if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0437\u0430\u0433\u0440\u0443\u0437\u0438\u0442\u044C \u043A\u0430\u0442\u0430\u043B\u043E\u0433 \u0440\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u0439" else "Could not load extension catalog",
                message = snapshot.error.orEmpty(),
                onRetry = onRefresh,
                secondaryLabel = if (ru) "\u0420\u0435\u043F\u043E\u0437\u0438\u0442\u043E\u0440\u0438\u0439" else "Add Repo",
                onSecondary = onAddRepo,
            )
            return
        }

        if (snapshot.loading && snapshot.entries.isEmpty() && filteredEntries.isEmpty() && installedMatches.isEmpty()) {
            DesktopListSkeleton(rowCount = 6, modifier = Modifier.padding(end = 12.dp))
            return
        }

        if (filteredEntries.isEmpty() && installedMatches.isEmpty()) {
            if (remoteLoading) {
                DesktopListSkeleton(rowCount = 3, modifier = Modifier.padding(end = 12.dp))
                return
            }
            if (filter != DesktopExtensionCategoryFilter.ALL && totalMatchesAll > 0) {
                val categoryName = catalogFilterLabel(filter, strings)
                DesktopEmptyState(
                    title = if (ru) "\u041D\u0435\u0442 \u0441\u043E\u0432\u043F\u0430\u0434\u0435\u043D\u0438\u0439 \u0432 \u0440\u0430\u0437\u0434\u0435\u043B\u0435 \u00AB$categoryName\u00BB" else "No matches in $categoryName",
                    detail = if (ru) {
                        "\u041D\u0430\u0439\u0434\u0435\u043D\u043E $totalMatchesAll \u0432 \u0434\u0440\u0443\u0433\u0438\u0445 \u043A\u0430\u0442\u0435\u0433\u043E\u0440\u0438\u044F\u0445."
                    } else {
                        "$totalMatchesAll match(es) found across all categories."
                    },
                    actionLabel = if (ru) "\u041F\u043E\u043A\u0430\u0437\u0430\u0442\u044C \u0432\u0441\u0435 ($totalMatchesAll)" else "Show All ($totalMatchesAll)",
                    onAction = { filter = DesktopExtensionCategoryFilter.ALL },
                    secondaryActionLabel = if (trimmedQuery.isNotEmpty()) {
                        if (ru) "\u0421\u0431\u0440\u043E\u0441\u0438\u0442\u044C \u043F\u043E\u0438\u0441\u043A" else "Clear Search"
                    } else null,
                    onSecondaryAction = if (trimmedQuery.isNotEmpty()) {
                        {
                            onQueryChange("")
                            filter = DesktopExtensionCategoryFilter.ALL
                        }
                    } else null,
                    icon = Icons.Rounded.Extension,
                )
                return
            }
            val hasFilters = trimmedQuery.isNotEmpty() || filter != DesktopExtensionCategoryFilter.ALL
            DesktopEmptyState(
                title = if (ru) "\u0420\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u044F \u043D\u0435 \u043D\u0430\u0439\u0434\u0435\u043D\u044B" else "No matching extensions",
                detail = if (hasFilters) {
                    if (ru) {
                        "\u041F\u043E\u043F\u0440\u043E\u0431\u0443\u0439\u0442\u0435 \u0434\u0440\u0443\u0433\u043E\u0439 \u0437\u0430\u043F\u0440\u043E\u0441, \u0432\u0441\u0442\u0430\u0432\u044C\u0442\u0435 owner/repo \u0438\u043B\u0438 \u043F\u043E\u0438\u0449\u0438\u0442\u0435 \u043D\u0430 GitHub."
                    } else {
                        "Try another keyword, paste an owner/repo slug, or run a GitHub search."
                    }
                } else {
                    if (ru) {
                        "\u0412 \u043F\u043E\u0434\u043A\u043B\u044E\u0447\u0451\u043D\u043D\u044B\u0445 \u0440\u0435\u043F\u043E\u0437\u0438\u0442\u043E\u0440\u0438\u044F\u0445 \u043F\u043E\u043A\u0430 \u043D\u0435\u0442 \u0440\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u0439. \u041E\u0431\u043D\u043E\u0432\u0438\u0442\u0435 \u043A\u0430\u0442\u0430\u043B\u043E\u0433 \u0438\u043B\u0438 \u0434\u043E\u0431\u0430\u0432\u044C\u0442\u0435 \u0440\u0435\u043F\u043E\u0437\u0438\u0442\u043E\u0440\u0438\u0439."
                    } else {
                        "No extensions were found from configured repositories. Refresh the catalog or add a repository URL."
                    }
                },
                actionLabel = if (hasFilters) {
                    if (ru) "\u0421\u0431\u0440\u043E\u0441\u0438\u0442\u044C \u0444\u0438\u043B\u044C\u0442\u0440\u044B" else "Reset Filters"
                } else {
                    if (ru) "\u041E\u0431\u043D\u043E\u0432\u0438\u0442\u044C \u043A\u0430\u0442\u0430\u043B\u043E\u0433" else "Refresh Catalog"
                },
                onAction = {
                    if (hasFilters) {
                        onQueryChange("")
                        filter = DesktopExtensionCategoryFilter.ALL
                    } else {
                        onRefresh()
                    }
                },
                secondaryActionLabel = if (trimmedQuery.length >= 2 && !isDirectZip && !isDirectIndex) {
                    if (ru) "\u0418\u0441\u043A\u0430\u0442\u044C \u043D\u0430 GitHub" else "Search GitHub"
                } else null,
                onSecondaryAction = if (trimmedQuery.length >= 2 && !isDirectZip && !isDirectIndex) {
                    { manualRemoteTrigger++ }
                } else null,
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
                items(items = filteredEntries, key = { "cat:${it.id}" }) { entry ->
                    val action = services.extensionCatalog.actionFor(entry, installed)
                    val installing = entry.id in snapshot.installingIds
                    val installedRecord = installedById[entry.id]
                    CatalogExtensionCard(
                        entry = entry,
                        action = action,
                        installing = installing,
                        installedVersion = installedRecord?.version,
                        services = services,
                        onInstall = { onInstallEntry(entry) },
                        onOpenHomepage = { url ->
                            if (url.startsWith("https://")) {
                                DesktopBrowserSessionHelper.openSystemBrowser(url, services.logger)
                            }
                        },
                    )
                }

                if (installedMatches.isNotEmpty()) {
                    item(key = "cat:installed-header") {
                        Text(
                            text = if (ru) {
                                "\u0423\u0441\u0442\u0430\u043D\u043E\u0432\u043B\u0435\u043D\u043D\u044B\u0435 \u0438 \u0432\u0441\u0442\u0440\u043E\u0435\u043D\u043D\u044B\u0435 (${installedMatches.size})"
                            } else {
                                "Installed & Built-in (${installedMatches.size})"
                            },
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                        )
                    }
                    items(items = installedMatches, key = { "inst:${it.id}" }) { record ->
                        InstalledSearchMatchCard(
                            record = record,
                            onToggleEnabled = { onToggleInstalledEnabled(record, it) },
                            onManage = onOpenInstalledTab,
                        )
                    }
                }

                if (trimmedQuery.isEmpty() && hiddenCount > 0) {
                    item(key = "cat:hidden-toggle") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            DesktopSecondaryButton(
                                label = if (showHidden) {
                                    if (ru) "\u0421\u043A\u0440\u044B\u0442\u044C \u043E\u0442\u0444\u0438\u043B\u044C\u0442\u0440\u043E\u0432\u0430\u043D\u043D\u044B\u0435 ($hiddenCount)" else "Hide filtered ($hiddenCount)"
                                } else {
                                    if (ru) "\u041F\u043E\u043A\u0430\u0437\u0430\u0442\u044C \u0432\u0441\u0435 (+$hiddenCount \u0441\u043A\u0440\u044B\u0442\u043E)" else "Show all extensions (+$hiddenCount hidden)"
                                },
                                onClick = { showHidden = !showHidden },
                            )
                        }
                    }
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
private fun CatalogSearchStatusBar(
    catalogCount: Int,
    installedCount: Int,
    remoteLoading: Boolean,
    remoteError: String?,
    canSearchRemote: Boolean,
    onSearchRemote: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    val total = catalogCount + installedCount
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (remoteLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 2.dp,
                    color = palette.accent,
                )
            }
            val summary = when {
                remoteLoading -> if (ru) "\u041F\u043E\u0438\u0441\u043A \u043D\u0430 GitHub\u2026" else "Searching GitHub\u2026"
                !remoteError.isNullOrBlank() -> remoteError
                ru -> "\u041D\u0430\u0439\u0434\u0435\u043D\u043E: $total"
                else -> "$total match(es)"
            }
            Text(
                text = summary,
                color = if (!remoteError.isNullOrBlank() && !remoteLoading) palette.destructive else palette.textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
            )
        }
        if (canSearchRemote && !remoteLoading) {
            DesktopSecondaryButton(
                label = if (ru) "\u0418\u0441\u043A\u0430\u0442\u044C \u043D\u0430 GitHub" else "Search GitHub",
                icon = Icons.Rounded.Public,
                onClick = onSearchRemote,
            )
        }
    }
}
