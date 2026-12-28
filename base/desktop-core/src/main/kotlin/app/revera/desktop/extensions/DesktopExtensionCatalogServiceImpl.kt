/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.myspoti.extensions.AppVersion
import app.myspoti.extensions.BlockList
import app.myspoti.extensions.Catalog
import app.myspoti.extensions.Discovery
import app.myspoti.extensions.ExtensionException
import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.GitHubRepo
import app.myspoti.extensions.Ranking
import app.myspoti.extensions.Rating
import app.revera.desktop.contracts.DesktopCatalogEntryAction
import app.revera.desktop.contracts.DesktopExtensionCatalogEntry
import app.revera.desktop.contracts.DesktopExtensionCatalogService
import app.revera.desktop.contracts.DesktopExtensionCatalogSnapshot
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.contracts.DesktopExtensionRepoStatus
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Desktop implementation of [DesktopExtensionCatalogService].
 * Aggregates the official Revera/Myspoti extension index, user-added custom `index.json`
 * repositories, and live GitHub/GitLab/Codeberg community discovery (`topic:myspoti-extension`),
 * supporting 1-click installation, SHA-256 verification, blocklist enforcement, and batch updates.
 */
class DesktopExtensionCatalogServiceImpl internal constructor(
    private val settingsStore: DesktopSettingsStore,
    private val extensions: DesktopExtensionHost,
    private val fetcher: DesktopExtensionCatalogFetcher,
    private val logger: DesktopLogger? = null,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val officialRepoUrl: String = OFFICIAL_REPO,
    private val includeCommunityDiscovery: Boolean = true,
) : DesktopExtensionCatalogService {

    constructor(
        paths: DesktopPaths,
        settingsStore: DesktopSettingsStore,
        extensions: DesktopExtensionHost,
        logger: DesktopLogger? = null,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(
        settingsStore = settingsStore,
        extensions = extensions,
        fetcher = DesktopExtensionCatalogFetcher(paths = paths, dispatcher = dispatcher),
        logger = logger,
        dispatcher = dispatcher,
    )

    private val refreshMutex = Mutex()
    private val remoteSearchCache = ConcurrentHashMap<String, CachedRemoteSearch>()

    private data class CachedRemoteSearch(
        val fetchedAtMs: Long,
        val entries: List<DesktopExtensionCatalogEntry>,
    )

    @Volatile
    private var lastBlocks: BlockList = BlockList.EMPTY

    private val _snapshot = MutableStateFlow(
        DesktopExtensionCatalogSnapshot(
            customRepoUrls = settingsStore.current().extensionRepositories,
        ),
    )
    override val snapshot: StateFlow<DesktopExtensionCatalogSnapshot> = _snapshot.asStateFlow()

    override suspend fun refresh(force: Boolean) {
        val customUrls = settingsStore.current().extensionRepositories
            .map { it.trim() }
            .filter { it.isNotBlank() && it != officialRepoUrl }
            .distinct()
        val current = _snapshot.value
        if (!force && current.entries.isNotEmpty() && current.customRepoUrls == customUrls && current.lastRefreshedMs > 0L) {
            return
        }

        refreshMutex.withLock {
            _snapshot.update { it.copy(loading = true, error = null, customRepoUrls = customUrls) }
            try {
                val result = withContext(dispatcher) {
                    coroutineScope {
                        val blocksDeferred = async { fetcher.fetchBlockList(force) }
                        val repoUrls = (listOf(officialRepoUrl) + customUrls).distinct()
                        val indexDeferreds = repoUrls.map { url ->
                            async { fetchIndexRepo(url, isOfficial = url == officialRepoUrl, force = force) }
                        }
                        val discoveryDeferred = if (includeCommunityDiscovery) {
                            async { fetchDiscoveryRepo(force = force, blocksDeferred = blocksDeferred) }
                        } else {
                            null
                        }

                        val blocks = blocksDeferred.await()
                        lastBlocks = blocks
                        val indexResults = indexDeferreds.awaitAll()
                        val discoveryResult = discoveryDeferred?.await()
                        buildMergedSnapshot(
                            indexResults = indexResults,
                            discoveryResult = discoveryResult,
                            blocks = blocks,
                            customUrls = customUrls,
                        )
                    }
                }
                _snapshot.update { prev ->
                    result.copy(installingIds = prev.installingIds)
                }
            } catch (e: CancellationException) {
                _snapshot.update { it.copy(loading = false) }
                throw e
            } catch (e: Exception) {
                val msg = e.message ?: "Could not load extension catalog"
                logger?.warn(TAG, "Catalog refresh failed: $msg", e)
                _snapshot.update { it.copy(loading = false, error = msg) }
            }
        }
    }

    override suspend fun searchRemote(query: String): List<DesktopExtensionCatalogEntry> {
        val trimmed = query.trim()
        if (trimmed.length < 2) return emptyList()
        val cacheKey = trimmed.lowercase(Locale.ROOT)
        val now = System.currentTimeMillis()
        remoteSearchCache[cacheKey]?.let { cached ->
            if (now - cached.fetchedAtMs < REMOTE_MEMORY_CACHE_MS) {
                return cached.entries
            }
        }
        val lang = Locale.getDefault().language.ifBlank { "en" }
        val rawEntries = fetcher.searchRemoteRepositories(trimmed, languageTag = lang)
        val existingById = _snapshot.value.entries.associateBy { it.id }
        val blocks = lastBlocks
        val mapped = rawEntries.map { entry ->
            existingById[entry.id] ?: run {
                val ranked = Ranking.Ranked(
                    item = entry,
                    id = entry.id,
                    sha256 = entry.sha256.ifBlank { null },
                    rating = null,
                    updatedMs = Ranking.time(entry.updatedAt),
                )
                val hidden = Ranking.hidden(ranked, blocks, now)?.name?.lowercase(Locale.ROOT)
                toCatalogEntry(
                    entry = entry,
                    sourceUrl = Discovery.SOURCE,
                    sourceName = "GitHub Search",
                    official = false,
                    community = true,
                    rating = null,
                    hiddenReason = hidden,
                )
            }
        }
        remoteSearchCache[cacheKey] = CachedRemoteSearch(fetchedAtMs = now, entries = mapped)
        return mapped
    }

    override suspend fun installEntry(entry: DesktopExtensionCatalogEntry): DesktopExtensionRecord {
        if (!_snapshot.value.installingIds.contains(entry.id)) {
            _snapshot.update { it.copy(installingIds = it.installingIds + entry.id) }
        }
        try {
            lastBlocks.blocks(entry.id, null)?.let { block ->
                throw ExtensionException("Blocked by Revera: ${block.reason.ifBlank { "unsafe extension" }}")
            }
            val zipBytes = withContext(dispatcher) {
                val expectedSha = entry.sha256.ifBlank { null }
                val repoSlug = entry.repo?.takeIf { it.isNotBlank() }
                if (repoSlug != null) {
                    val parsedRepo = GitHubRepo.parse(repoSlug)
                        ?: throw ExtensionException("Invalid repository reference: $repoSlug")
                    fetcher.downloadFromGitHub(parsedRepo, expectedSha)
                } else {
                    if (entry.downloadUrl.isBlank()) {
                        throw ExtensionException("Catalog entry has no download URL")
                    }
                    fetcher.downloadDirectZip(entry.downloadUrl, expectedSha)
                }
            }
            val pkg = ExtensionPackage.read(zipBytes)
            lastBlocks.blocks(pkg.manifest.id, pkg.sha256)?.let { block ->
                throw ExtensionException("Blocked by Revera: ${block.reason.ifBlank { "unsafe extension" }}")
            }
            val sourceLabel = entry.repo?.takeIf { it.isNotBlank() } ?: entry.sourceUrl.ifBlank { "catalog" }
            val record = extensions.installBytes(zipBytes, source = sourceLabel, grantAll = true)
            logger?.info(TAG, "Installed catalog extension ${record.id} v${record.version} from $sourceLabel")
            return record
        } finally {
            _snapshot.update { it.copy(installingIds = it.installingIds - entry.id) }
        }
    }

    override suspend fun installFromUrl(urlOrRepo: String): DesktopExtensionRecord {
        val trimmed = urlOrRepo.trim()
        if (trimmed.isEmpty()) {
            throw ExtensionException("Enter an HTTPS .zip URL or GitHub/GitLab/Codeberg repository")
        }
        val parsedRepo = GitHubRepo.parse(trimmed)?.takeIf { !trimmed.lowercase(Locale.ROOT).endsWith(".zip") }
        val zipBytes = withContext(dispatcher) {
            if (parsedRepo != null) {
                fetcher.downloadFromGitHub(parsedRepo, expectSha = null)
            } else {
                fetcher.downloadDirectZip(trimmed, expectSha = null)
            }
        }
        val pkg = ExtensionPackage.read(zipBytes)
        lastBlocks.blocks(pkg.manifest.id, pkg.sha256)?.let { block ->
            throw ExtensionException("Blocked by Revera: ${block.reason.ifBlank { "unsafe extension" }}")
        }
        val sourceLabel = parsedRepo?.slug ?: trimmed
        val record = extensions.installBytes(zipBytes, source = sourceLabel, grantAll = true)
        logger?.info(TAG, "Installed extension ${record.id} v${record.version} from $sourceLabel")
        return record
    }

    override suspend fun updateAll(): Int {
        val installed = extensions.extensions.value
        val pending = _snapshot.value.entries.filter { entry ->
            entry.hiddenReason == null && actionFor(entry, installed) == DesktopCatalogEntryAction.UPDATE
        }
        var updatedCount = 0
        for (entry in pending) {
            try {
                installEntry(entry)
                updatedCount++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger?.warn(TAG, "Failed updating ${entry.id}: ${e.message}", e)
            }
        }
        return updatedCount
    }

    override suspend fun addRepository(indexUrl: String) {
        val normalized = fetcher.validateEndpointUrl(indexUrl).toString()
        if (normalized == officialRepoUrl) {
            refresh(force = true)
            return
        }
        // Validate the remote index parses cleanly before saving it to settings.
        fetcher.fetchCatalogIndex(normalized, force = true)
        settingsStore.update { current ->
            val next = (current.extensionRepositories + normalized).distinct()
            current.copy(extensionRepositories = next)
        }
        refresh(force = true)
    }

    override suspend fun removeRepository(indexUrl: String) {
        val trimmed = indexUrl.trim()
        if (trimmed == officialRepoUrl) return
        settingsStore.update { current ->
            current.copy(extensionRepositories = current.extensionRepositories.filterNot { it == trimmed })
        }
        refresh(force = true)
    }

    override fun close() = Unit

    private data class IndexRepoFetch(
        val status: DesktopExtensionRepoStatus,
        val entries: List<DesktopExtensionCatalogEntry>,
    )

    private data class DiscoveryRepoFetch(
        val status: DesktopExtensionRepoStatus,
        val entries: List<DesktopExtensionCatalogEntry>,
    )

    private suspend fun fetchIndexRepo(
        url: String,
        isOfficial: Boolean,
        force: Boolean,
    ): IndexRepoFetch {
        val fallbackName = if (isOfficial) {
            "Official Repository"
        } else {
            runCatching { URI(url).host }.getOrNull().orEmpty().ifBlank { url }
        }
        return try {
            val catalog = fetcher.fetchCatalogIndex(url, force)
            val entries = catalog.extensions.map { entry ->
                toCatalogEntry(
                    entry = entry,
                    sourceUrl = url,
                    sourceName = catalog.name.ifBlank { fallbackName },
                    official = isOfficial,
                    community = false,
                    rating = null,
                    hiddenReason = null,
                )
            }
            IndexRepoFetch(
                status = DesktopExtensionRepoStatus(
                    url = url,
                    name = catalog.name.ifBlank { fallbackName },
                    official = isOfficial,
                    community = false,
                    loading = false,
                    entryCount = entries.size,
                    error = null,
                ),
                entries = entries,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            IndexRepoFetch(
                status = DesktopExtensionRepoStatus(
                    url = url,
                    name = fallbackName,
                    official = isOfficial,
                    community = false,
                    loading = false,
                    entryCount = 0,
                    error = e.message ?: "Failed to load repository",
                ),
                entries = emptyList(),
            )
        }
    }

    private suspend fun fetchDiscoveryRepo(
        force: Boolean,
        blocksDeferred: Deferred<BlockList>,
    ): DiscoveryRepoFetch {
        val lang = Locale.getDefault().language.ifBlank { "en" }
        return try {
            val result = fetcher.fetchCommunityDiscovery(force = force, languageTag = lang)
            val blocks = blocksDeferred.await()
            val now = System.currentTimeMillis()
            val ranked = Ranking.order(
                result.entries.map { entry ->
                    Ranking.Ranked(
                        item = entry,
                        id = entry.id,
                        sha256 = entry.sha256.ifBlank { null },
                        rating = entry.repo?.let { result.ratings[it] },
                        updatedMs = Ranking.time(entry.updatedAt),
                    )
                },
            )
            val mapped = ranked.map { item ->
                val hidden = Ranking.hidden(item, blocks, now)?.name?.lowercase(Locale.ROOT)
                toCatalogEntry(
                    entry = item.item,
                    sourceUrl = Discovery.SOURCE,
                    sourceName = "Community (GitHub / GitLab / Codeberg)",
                    official = false,
                    community = true,
                    rating = item.rating,
                    hiddenReason = hidden,
                )
            }
            if (!result.partialError.isNullOrBlank()) {
                logger?.debug(TAG, "Community discovery partial host notice: ${result.partialError}")
            }
            DiscoveryRepoFetch(
                status = DesktopExtensionRepoStatus(
                    url = Discovery.SOURCE,
                    name = "Community Discovery",
                    official = false,
                    community = true,
                    loading = false,
                    entryCount = mapped.size,
                    error = if (mapped.isEmpty()) result.partialError else null,
                ),
                entries = mapped,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiscoveryRepoFetch(
                status = DesktopExtensionRepoStatus(
                    url = Discovery.SOURCE,
                    name = "Community Discovery",
                    official = false,
                    community = true,
                    loading = false,
                    entryCount = 0,
                    error = e.message ?: "Community discovery unavailable",
                ),
                entries = emptyList(),
            )
        }
    }

    private fun buildMergedSnapshot(
        indexResults: List<IndexRepoFetch>,
        discoveryResult: DiscoveryRepoFetch?,
        blocks: BlockList,
        customUrls: List<String>,
    ): DesktopExtensionCatalogSnapshot {
        val repos = buildList {
            indexResults.forEach { add(it.status) }
            if (discoveryResult != null) add(discoveryResult.status)
        }
        val mergedById = LinkedHashMap<String, DesktopExtensionCatalogEntry>()
        val orderedEntries = indexResults.flatMap { it.entries } + discoveryResult?.entries.orEmpty()
        for (raw in orderedEntries) {
            val blocked = blocks.blocks(raw.id, raw.sha256.ifBlank { null }) != null
            val entry = if (blocked && raw.hiddenReason == null) {
                raw.copy(hiddenReason = "blocked")
            } else {
                raw
            }
            val existing = mergedById[entry.id]
            if (existing == null || entry.versionCode > existing.versionCode) {
                mergedById[entry.id] = entry
            }
        }
        val allFailed = repos.isNotEmpty() && repos.all { it.entryCount == 0 && !it.error.isNullOrBlank() }
        val topError = if (allFailed) repos.firstNotNullOfOrNull { it.error } else null
        return DesktopExtensionCatalogSnapshot(
            loading = false,
            entries = mergedById.values.toList(),
            repos = repos,
            customRepoUrls = customUrls,
            lastRefreshedMs = System.currentTimeMillis(),
            error = topError,
        )
    }

    private fun toCatalogEntry(
        entry: Catalog.Entry,
        sourceUrl: String,
        sourceName: String,
        official: Boolean,
        community: Boolean,
        rating: Rating?,
        hiddenReason: String?,
    ): DesktopExtensionCatalogEntry {
        val resolvedDownload = if (entry.url.isNotBlank() && !community) {
            runCatching { Catalog.resolve(sourceUrl, entry.url) }.getOrDefault(entry.url)
        } else {
            entry.url
        }
        val resolvedIcon = entry.iconAddress()?.let { rawIcon ->
            if (!community) runCatching { Catalog.resolve(sourceUrl, rawIcon) }.getOrDefault(rawIcon) else rawIcon
        }
        val preview = entry.preview()
        val actions = preview.declared().map { it.name }.distinct()
        val stars = rating?.takeIf { it.votes > 0 }?.let { Ranking.stars(it) }
        return DesktopExtensionCatalogEntry(
            id = entry.id,
            name = entry.name,
            version = entry.version,
            versionCode = entry.versionCode,
            author = entry.author,
            description = entry.description,
            repo = entry.repo,
            downloadUrl = resolvedDownload,
            sha256 = entry.sha256,
            iconUrl = resolvedIcon,
            homepage = entry.homepage,
            categoryKey = entry.category().key,
            tags = entry.tags,
            actionNames = actions,
            updatedAt = entry.updatedAt,
            changelog = entry.changelog,
            sourceUrl = sourceUrl,
            sourceName = sourceName,
            official = official,
            community = community,
            ratingStars = stars,
            ratingVotes = rating?.votes ?: 0,
            hiddenReason = hiddenReason,
            compatible = entry.compatible(DESKTOP_COMPAT_VERSION),
            minAppVersion = entry.minAppVersion,
        )
    }

    companion object {
        private const val TAG = "DesktopExtCatalog"
        const val OFFICIAL_REPO = "https://raw.githubusercontent.com/kota-zo/myspoti-extensions/main/index.json"
        private const val DESKTOP_COMPAT_VERSION = AppVersion.MYSPOTI_LAST
        private const val REMOTE_MEMORY_CACHE_MS = 10L * 60L * 1000L
    }
}
