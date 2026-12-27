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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddLink
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopCatalogEntryAction
import app.revera.desktop.contracts.DesktopExtensionCatalogEntry
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.ui.LocalReveraPalette
import java.awt.Desktop
import java.net.URI
import java.util.Locale

private enum class CatalogFilter(val label: String) {
    ALL("All"),
    AUDIO("Audio Sources"),
    DOWNLOADS("Downloads"),
    LYRICS("Lyrics"),
    OTHER("Other"),
}

@Composable
internal fun ExtensionCatalogView(
    services: DesktopAppServices,
    installed: List<DesktopExtensionRecord>,
    onInstallEntry: (DesktopExtensionCatalogEntry) -> Unit,
    onUpdateAll: () -> Unit,
    onRefresh: () -> Unit,
    onAddRepo: () -> Unit,
    onRemoveRepo: (String) -> Unit,
    onInstallFromUrl: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val snapshot by services.extensionCatalog.snapshot.collectAsState()
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(CatalogFilter.ALL) }
    var showHidden by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        services.extensionCatalog.refresh(force = false)
    }

    val installedById = remember(installed) { installed.associateBy { it.id } }
    val visibleEntries = remember(snapshot.entries, showHidden) {
        if (showHidden) snapshot.entries else snapshot.entries.filter { it.hiddenReason == null }
    }
    val hiddenCount = remember(snapshot.entries) { snapshot.entries.count { it.hiddenReason != null } }
    val filteredEntries = remember(visibleEntries, query, filter) {
        visibleEntries.filter { entry ->
            matchesCatalogFilter(entry, filter) && matchesCatalogQuery(entry, query)
        }
    }
    val updateCount = remember(visibleEntries, installed) {
        visibleEntries.count { services.extensionCatalog.actionFor(it, installed) == DesktopCatalogEntryAction.UPDATE }
    }
    val audioCount = remember(visibleEntries) { visibleEntries.count { it.providesAudio } }
    val downloadCount = remember(visibleEntries) { visibleEntries.count { it.providesDownloads } }
    val lyricsCount = remember(visibleEntries) { visibleEntries.count { it.providesLyrics } }
    val otherCount = remember(visibleEntries) {
        visibleEntries.count { !it.providesAudio && !it.providesDownloads && !it.providesLyrics }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DesktopSearchInput(
                value = query,
                onValueChange = { query = it },
                placeholder = "Search audio sources, lyrics, authors...",
                modifier = Modifier.weight(1f),
            )
            if (updateCount > 0) {
                DesktopPrimaryButton(
                    label = "Update All ($updateCount)",
                    icon = Icons.Rounded.SystemUpdateAlt,
                    enabled = snapshot.installingIds.isEmpty(),
                    onClick = onUpdateAll,
                )
            }
            DesktopSecondaryButton(
                label = "Add Repo",
                icon = Icons.Rounded.AddLink,
                onClick = onAddRepo,
            )
            DesktopSecondaryButton(
                label = "From URL",
                icon = Icons.Rounded.Download,
                onClick = onInstallFromUrl,
            )
            DesktopIconButton(
                icon = Icons.Rounded.Refresh,
                contentDescription = "Refresh catalog",
                enabled = !snapshot.loading,
                onClick = onRefresh,
                size = 38.dp,
            )
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CatalogFilter.entries.forEach { item ->
                val count = when (item) {
                    CatalogFilter.ALL -> visibleEntries.size
                    CatalogFilter.AUDIO -> audioCount
                    CatalogFilter.DOWNLOADS -> downloadCount
                    CatalogFilter.LYRICS -> lyricsCount
                    CatalogFilter.OTHER -> otherCount
                }
                DesktopFilterChip(
                    label = item.label,
                    count = count,
                    selected = filter == item,
                    onClick = { filter = item },
                )
            }
        }

        if (snapshot.repos.isNotEmpty()) {
            CatalogSourcesStrip(
                repos = snapshot.repos,
                onRemoveRepo = onRemoveRepo,
                modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            )
        }

        if (!snapshot.error.isNullOrBlank() && snapshot.entries.isEmpty()) {
            DesktopEmptyState(
                title = "Could not load extension catalog",
                detail = snapshot.error.orEmpty(),
                actionLabel = "Retry",
                onAction = onRefresh,
                icon = Icons.Rounded.ErrorOutline,
            )
            return
        }

        if (snapshot.loading && snapshot.entries.isEmpty()) {
            DesktopLoadingState(
                label = "Loading extension catalog...",
                detail = "Fetching official index and community extensions",
            )
            return
        }

        if (filteredEntries.isEmpty()) {
            val detail = if (query.isNotBlank() || filter != CatalogFilter.ALL) {
                "No extensions match the current filter. Clear your search or switch categories."
            } else {
                "No extensions were found from configured repositories. Add a repository index URL or install from GitHub / .zip."
            }
            DesktopEmptyState(
                title = "No matching extensions",
                detail = detail,
                actionLabel = if (query.isNotBlank() || filter != CatalogFilter.ALL) "Reset Filters" else "Refresh Catalog",
                onAction = {
                    if (query.isNotBlank() || filter != CatalogFilter.ALL) {
                        query = ""
                        filter = CatalogFilter.ALL
                    } else {
                        onRefresh()
                    }
                },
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
                        onOpenHomepage = ::openCatalogHomepageUrl,
                    )
                }
                if (hiddenCount > 0) {
                    item(key = "cat:hidden-toggle") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            DesktopSecondaryButton(
                                label = if (showHidden) "Hide filtered ($hiddenCount)" else "Show all extensions (+$hiddenCount hidden)",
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

private fun matchesCatalogFilter(entry: DesktopExtensionCatalogEntry, filter: CatalogFilter): Boolean = when (filter) {
    CatalogFilter.ALL -> true
    CatalogFilter.AUDIO -> entry.providesAudio
    CatalogFilter.DOWNLOADS -> entry.providesDownloads
    CatalogFilter.LYRICS -> entry.providesLyrics
    CatalogFilter.OTHER -> !entry.providesAudio && !entry.providesDownloads && !entry.providesLyrics
}

private fun matchesCatalogQuery(entry: DesktopExtensionCatalogEntry, rawQuery: String): Boolean {
    val terms = rawQuery.trim().lowercase(Locale.ROOT).split(' ').filter { it.isNotBlank() }
    if (terms.isEmpty()) return true
    val haystack = buildString {
        append(entry.name).append(' ')
        append(entry.author).append(' ')
        append(entry.description).append(' ')
        append(entry.id).append(' ')
        append(entry.repo.orEmpty()).append(' ')
        append(entry.tags.joinToString(" ")).append(' ')
        append(entry.actionNames.joinToString(" "))
    }.lowercase(Locale.ROOT)
    return terms.all { it in haystack }
}

private fun openCatalogHomepageUrl(url: String) {
    if (!url.startsWith("https://")) return
    runCatching {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            Desktop.getDesktop().browse(URI(url))
            return
        }
    }
    val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
    val cmd = when {
        osName.contains("linux") -> arrayOf("xdg-open", url)
        osName.contains("mac") -> arrayOf("open", url)
        else -> null
    }
    if (cmd != null) {
        runCatching { ProcessBuilder(*cmd).start() }
    }
}
