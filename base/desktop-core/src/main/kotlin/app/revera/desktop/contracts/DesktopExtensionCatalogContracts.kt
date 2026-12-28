/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.contracts

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable

enum class DesktopCatalogEntryAction {
    INSTALL,
    UPDATE,
    INSTALLED,
    INCOMPATIBLE,
}

data class DesktopExtensionCatalogEntry(
    val id: String,
    val name: String,
    val version: String,
    val versionCode: Int,
    val author: String,
    val description: String = "",
    val repo: String? = null,
    val downloadUrl: String = "",
    val sha256: String = "",
    val iconUrl: String? = null,
    val homepage: String? = null,
    val categoryKey: String = "other",
    val tags: List<String> = emptyList(),
    val actionNames: List<String> = emptyList(),
    val updatedAt: String? = null,
    val changelog: String = "",
    val sourceUrl: String = "",
    val sourceName: String = "",
    val official: Boolean = false,
    val community: Boolean = false,
    val ratingStars: Double? = null,
    val ratingVotes: Int = 0,
    val hiddenReason: String? = null,
    val compatible: Boolean = true,
    val minAppVersion: String? = null,
) {
    val providesAudio: Boolean
        get() = "audio.source" in actionNames || "provider.api" in actionNames

    val providesDownloads: Boolean
        get() = "download.source" in actionNames

    val providesLyrics: Boolean
        get() = "lyrics.provide" in actionNames || "lyrics.romanize" in actionNames || categoryKey == "lyrics"

    val providesDiscovery: Boolean
        get() = "home.sections" in actionNames || "search.provide" in actionNames || categoryKey == "discovery"
}

data class DesktopExtensionRepoStatus(
    val url: String,
    val name: String,
    val official: Boolean = false,
    val community: Boolean = false,
    val loading: Boolean = false,
    val entryCount: Int = 0,
    val error: String? = null,
)

data class DesktopExtensionCatalogSnapshot(
    val loading: Boolean = false,
    val entries: List<DesktopExtensionCatalogEntry> = emptyList(),
    val repos: List<DesktopExtensionRepoStatus> = emptyList(),
    val installingIds: Set<String> = emptySet(),
    val customRepoUrls: List<String> = emptyList(),
    val lastRefreshedMs: Long = 0L,
    val error: String? = null,
)

interface DesktopExtensionCatalogService : Closeable {
    val snapshot: StateFlow<DesktopExtensionCatalogSnapshot>

    suspend fun refresh(force: Boolean = false)

    suspend fun searchRemote(query: String): List<DesktopExtensionCatalogEntry> = emptyList()

    suspend fun installEntry(entry: DesktopExtensionCatalogEntry): DesktopExtensionRecord

    suspend fun installFromUrl(urlOrRepo: String): DesktopExtensionRecord

    suspend fun updateAll(): Int

    suspend fun addRepository(indexUrl: String)

    suspend fun removeRepository(indexUrl: String)

    fun actionFor(
        entry: DesktopExtensionCatalogEntry,
        installed: List<DesktopExtensionRecord>,
    ): DesktopCatalogEntryAction {
        val current = installed.firstOrNull { it.id == entry.id }
        return when {
            current != null && entry.versionCode <= current.versionCode -> DesktopCatalogEntryAction.INSTALLED
            !entry.compatible -> DesktopCatalogEntryAction.INCOMPATIBLE
            current != null -> DesktopCatalogEntryAction.UPDATE
            else -> DesktopCatalogEntryAction.INSTALL
        }
    }
}

object NoopDesktopExtensionCatalogService : DesktopExtensionCatalogService {
    override val snapshot: StateFlow<DesktopExtensionCatalogSnapshot> =
        MutableStateFlow(DesktopExtensionCatalogSnapshot())

    override suspend fun refresh(force: Boolean) = Unit

    override suspend fun installEntry(entry: DesktopExtensionCatalogEntry): DesktopExtensionRecord {
        throw UnsupportedOperationException("Extension catalog service is not configured")
    }

    override suspend fun installFromUrl(urlOrRepo: String): DesktopExtensionRecord {
        throw UnsupportedOperationException("Extension catalog service is not configured")
    }

    override suspend fun updateAll(): Int = 0

    override suspend fun addRepository(indexUrl: String) = Unit

    override suspend fun removeRepository(indexUrl: String) = Unit

    override fun close() = Unit
}
