/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.radio

import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopRadioService
import app.revera.desktop.contracts.DesktopRadioSnapshot
import app.revera.desktop.contracts.DesktopRadioStation
import app.revera.desktop.os.AtomicFileStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

@Serializable
private data class PersistedRadioFavorites(
    val version: Int = 1,
    val stations: List<DesktopRadioStation> = emptyList(),
)

/**
 * Live radio directory and local favorites service backed by [DesktopRadioBrowserClient]
 * and atomic JSON persistence under [DesktopPaths.dataDir].
 */
class DesktopRadioServiceImpl(
    private val paths: DesktopPaths,
    httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    private val client: DesktopRadioBrowserClient = DesktopRadioBrowserClient(httpClient),
) : DesktopRadioService {

    private val favoritesMutex = Mutex()
    private val requestSequence = AtomicLong(0L)

    @Volatile
    private var favoriteIds: Set<String> = emptySet()

    private val _snapshot = MutableStateFlow(DesktopRadioSnapshot())
    override val snapshot: StateFlow<DesktopRadioSnapshot> = _snapshot.asStateFlow()

    init {
        val loaded = loadFavoritesFromDisk()
        favoriteIds = loaded.mapTo(HashSet()) { it.uuid }
        if (loaded.isNotEmpty()) {
            _snapshot.value = DesktopRadioSnapshot(favorites = loaded)
        }
    }

    override suspend fun loadInitial() {
        val seq = requestSequence.incrementAndGet()
        _snapshot.update { it.copy(loading = true, error = null) }
        try {
            val (topResult, tags) = coroutineScope {
                val stationsDeferred = async { client.topStations(limit = DEFAULT_TOP_LIMIT) }
                val tagsDeferred = async {
                    try {
                        client.popularTags(limit = DEFAULT_TAG_LIMIT)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.warn(TAG, "Failed to load popular radio tags: ${e.message}", e)
                        _snapshot.value.popularTags
                    }
                }
                stationsDeferred.await() to tagsDeferred.await()
            }
            if (seq != requestSequence.get()) return
            val (stations, unplayableCount) = topResult
            _snapshot.update { current ->
                current.copy(
                    query = "",
                    selectedTag = null,
                    stations = stations,
                    popularTags = tags,
                    unplayableFilteredCount = unplayableCount,
                    loading = false,
                    error = null,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (seq != requestSequence.get()) return
            logger.warn(TAG, "Failed to load live radio directory: ${e.message}", e)
            _snapshot.update { current ->
                current.copy(
                    loading = false,
                    error = e.message ?: "Unable to reach radio directory",
                )
            }
        }
    }

    override suspend fun search(query: String, tag: String?) {
        val trimmedQuery = query.trim()
        val normalizedTag = tag?.trim()?.ifEmpty { null }
        val seq = requestSequence.incrementAndGet()
        _snapshot.update { current ->
            current.copy(
                query = trimmedQuery,
                selectedTag = normalizedTag,
                loading = true,
                error = null,
            )
        }
        try {
            val (stations, unplayableCount) = if (trimmedQuery.isEmpty() && normalizedTag == null) {
                client.topStations(limit = DEFAULT_TOP_LIMIT)
            } else {
                client.searchStations(
                    query = trimmedQuery,
                    tag = normalizedTag,
                    limit = DEFAULT_SEARCH_LIMIT,
                )
            }
            if (seq != requestSequence.get()) return
            _snapshot.update { current ->
                current.copy(
                    query = trimmedQuery,
                    selectedTag = normalizedTag,
                    stations = stations,
                    unplayableFilteredCount = unplayableCount,
                    loading = false,
                    error = null,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (seq != requestSequence.get()) return
            logger.warn(TAG, "Live radio search failed: ${e.message}", e)
            _snapshot.update { current ->
                current.copy(
                    loading = false,
                    error = e.message ?: "Radio search failed",
                )
            }
        }
    }

    override suspend fun randomStation(): DesktopRadioStation? {
        return try {
            val station = client.randomStation()
            if (station != null) {
                _snapshot.update { it.copy(error = null) }
            }
            station
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Failed to pick random radio station: ${e.message}", e)
            _snapshot.update { it.copy(error = e.message ?: "Unable to pick a random station") }
            null
        }
    }

    override suspend fun toggleFavorite(station: DesktopRadioStation): Boolean =
        favoritesMutex.withLock {
            val uuid = station.uuid.trim()
            if (uuid.isEmpty()) return@withLock false
            val currentList = _snapshot.value.favorites
            val exists = currentList.any { it.uuid == uuid }
            val updatedList: List<DesktopRadioStation>
            val nowFavorite: Boolean
            if (exists) {
                updatedList = currentList.filterNot { it.uuid == uuid }
                nowFavorite = false
            } else {
                if (!DesktopRadioBrowserClient.isPlayableUrl(station.streamUrl)) {
                    logger.warn(TAG, "Rejected non-HTTPS radio favorite '${station.name}'")
                    return@withLock false
                }
                val normalized = station.copy(
                    uuid = uuid,
                    hls = station.hls || DesktopRadioBrowserClient.looksHls(station.streamUrl),
                )
                updatedList = listOf(normalized) + currentList
                nowFavorite = true
            }
            persistFavorites(updatedList)
            favoriteIds = updatedList.mapTo(HashSet()) { it.uuid }
            _snapshot.update { it.copy(favorites = updatedList) }
            nowFavorite
        }

    override fun isFavorite(uuid: String): Boolean = uuid.trim() in favoriteIds

    private fun favoritesFile(): File = File(paths.dataDir, FAVORITES_FILE_NAME)

    private fun loadFavoritesFromDisk(): List<DesktopRadioStation> {
        val file = favoritesFile()
        val raw = try {
            AtomicFileStore.readTextOrNull(file)
        } catch (e: IOException) {
            logger.warn(TAG, "Failed to read radio favorites: ${e.message}", e)
            return emptyList()
        } ?: return emptyList()
        if (raw.isBlank()) return emptyList()

        return try {
            val persisted = json.decodeFromString(PersistedRadioFavorites.serializer(), raw)
            val seen = HashSet<String>()
            persisted.stations.mapNotNull { station ->
                val uuid = station.uuid.trim()
                if (uuid.isEmpty() || !seen.add(uuid)) return@mapNotNull null
                if (!DesktopRadioBrowserClient.isPlayableUrl(station.streamUrl)) return@mapNotNull null
                station.copy(
                    uuid = uuid,
                    hls = station.hls || DesktopRadioBrowserClient.looksHls(station.streamUrl),
                )
            }
        } catch (e: SerializationException) {
            logger.warn(TAG, "Corrupt radio favorites file, starting empty: ${e.message}", e)
            emptyList()
        } catch (e: IllegalArgumentException) {
            logger.warn(TAG, "Invalid radio favorites payload, starting empty: ${e.message}", e)
            emptyList()
        }
    }

    private suspend fun persistFavorites(stations: List<DesktopRadioStation>) {
        val payload = json.encodeToString(
            PersistedRadioFavorites.serializer(),
            PersistedRadioFavorites(version = PERSISTENCE_VERSION, stations = stations),
        )
        withContext(Dispatchers.IO) {
            try {
                AtomicFileStore.writeTextAtomically(favoritesFile(), payload)
            } catch (e: IOException) {
                logger.warn(TAG, "Failed to persist radio favorites: ${e.message}", e)
            }
        }
    }

    companion object {
        const val FAVORITES_FILE_NAME: String = "radio-favorites.json"
        private const val TAG = "DesktopRadio"
        private const val PERSISTENCE_VERSION = 1
        private const val DEFAULT_TOP_LIMIT = 40
        private const val DEFAULT_SEARCH_LIMIT = 50
        private const val DEFAULT_TAG_LIMIT = 24

        private val json = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
