/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.MediaKind
import app.myspoti.api.Uri
import app.myspoti.spotify.SpotifyApi
import app.myspoti.ytmusic.YtmAccount
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopCategoryItem
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopFriendActivity
import app.revera.desktop.contracts.DesktopHomeFeedSnapshot
import app.revera.desktop.contracts.DesktopHomeShelf
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopRecapRange
import app.revera.desktop.contracts.DesktopRecapSnapshot
import app.revera.desktop.contracts.DesktopRecentsSnapshot
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.contracts.DesktopWhatsNewFilter
import app.revera.desktop.contracts.DesktopWhatsNewSnapshot
import app.revera.desktop.runtime.DesktopLibraryMappers.toAudioTrack
import app.revera.desktop.runtime.DesktopLibraryMappers.toDesktopCategoryItem
import app.revera.desktop.runtime.DesktopLibraryMappers.toMediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Owns home feed, browse categories, What's New, listening recents, friend activity,
 * recent searches, and listening recap state for [DesktopLibraryStoreImpl].
 */
internal class DesktopLibraryDiscoveryController(
    private val settingsStore: DesktopSettingsStore,
    private val playHistoryStore: DesktopLocalPlayHistoryStore,
    private val logger: DesktopLogger,
    private val ensureSessionCoherence: () -> Unit,
    private val readySpotify: () -> SpotifyApi?,
    private val signedInYtm: () -> YtmAccount?,
    private val offlineHomeShelves: () -> List<DesktopHomeShelf>,
) {
    @Volatile
    private var activeHomeFacet: String = ""

    private val _homeShelves = MutableStateFlow<List<DesktopHomeShelf>>(emptyList())
    val homeShelves: StateFlow<List<DesktopHomeShelf>> = _homeShelves.asStateFlow()

    private val _homeFeed = MutableStateFlow(DesktopHomeFeedSnapshot())
    val homeFeed: StateFlow<DesktopHomeFeedSnapshot> = _homeFeed.asStateFlow()

    private val _homeLoading = MutableStateFlow(false)
    val homeLoading: StateFlow<Boolean> = _homeLoading.asStateFlow()

    private val _homeError = MutableStateFlow<String?>(null)
    val homeError: StateFlow<String?> = _homeError.asStateFlow()

    private val _recentSearchItems = MutableStateFlow<List<DesktopMediaItem>>(emptyList())
    val recentSearchItems: StateFlow<List<DesktopMediaItem>> = _recentSearchItems.asStateFlow()

    private val _categories = MutableStateFlow<List<DesktopCategoryItem>>(emptyList())
    val categories: StateFlow<List<DesktopCategoryItem>> = _categories.asStateFlow()

    private val _whatsNew = MutableStateFlow(DesktopWhatsNewSnapshot())
    val whatsNew: StateFlow<DesktopWhatsNewSnapshot> = _whatsNew.asStateFlow()

    private val _recents = MutableStateFlow(DesktopRecentsSnapshot())
    val recents: StateFlow<DesktopRecentsSnapshot> = _recents.asStateFlow()

    private val _friendActivity = MutableStateFlow<List<DesktopFriendActivity>>(emptyList())
    val friendActivity: StateFlow<List<DesktopFriendActivity>> = _friendActivity.asStateFlow()

    private val _recap = MutableStateFlow(DesktopRecapSnapshot())
    val recap: StateFlow<DesktopRecapSnapshot> = _recap.asStateFlow()

    suspend fun refreshHome() {
        ensureSessionCoherence()
        _homeLoading.value = true
        _homeError.value = null
        _homeFeed.value = _homeFeed.value.copy(loading = true, error = null)
        try {
            val spotify = readySpotify()
            val ytm = signedInYtm()
            val nextFeed = when {
                spotify != null -> DesktopLibraryExtras.buildSpotifyHomeFeed(
                    spotify.home.feed(activeHomeFacet, itemsPerShelf = 20),
                    activeHomeFacet,
                    settingsStore.current(),
                )
                ytm != null -> {
                    val page = try {
                        ytm.home.page(filter = activeHomeFacet)
                    } catch (_: IllegalArgumentException) {
                        activeHomeFacet = ""
                        ytm.home.page(filter = "")
                    }
                    DesktopLibraryExtras.buildYtmHomeFeed(page, activeHomeFacet)
                }
                else -> {
                    activeHomeFacet = ""
                    DesktopHomeFeedSnapshot(
                        greeting = DesktopLibraryExtras.timeOfDayGreeting(),
                        shelves = offlineHomeShelves(),
                    )
                }
            }
            publishHomeFeed(nextFeed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Home refresh failed: ${e.message}", e)
            publishHomeFeed(
                _homeFeed.value.copy(
                    shelves = _homeShelves.value.ifEmpty { offlineHomeShelves() },
                    loading = false,
                    error = e.message ?: "Could not load home feed",
                ),
            )
        } finally {
            _homeLoading.value = false
            if (_homeFeed.value.loading) {
                _homeFeed.value = _homeFeed.value.copy(loading = false)
            }
        }
    }

    suspend fun selectHomeFacet(facet: String) {
        activeHomeFacet = DesktopLibraryExtras.resolveNextHomeFacet(activeHomeFacet, facet, _homeFeed.value.chips)
        _homeFeed.value = _homeFeed.value.copy(activeFacet = activeHomeFacet)
        refreshHome()
    }

    fun onLocalFoldersScanned() {
        if (readySpotify() == null && signedInYtm() == null) {
            publishHomeFeed(
                DesktopHomeFeedSnapshot(
                    greeting = DesktopLibraryExtras.timeOfDayGreeting(),
                    shelves = offlineHomeShelves(),
                ),
            )
        }
    }

    suspend fun refreshCategories() {
        val spotify = readySpotify() ?: run {
            _categories.value = emptyList()
            return
        }
        guardedAction("Category refresh") {
            _categories.value = spotify.home.categories().map { it.toDesktopCategoryItem() }
        }
    }

    suspend fun loadCategory(uri: Uri, title: String): DesktopContextPage {
        val spotify = readySpotify()
            ?: return DesktopContextPage(uri, MediaKind.PLAYLIST, title, error = "Sign in to Spotify to browse categories")
        return try {
            DesktopLibraryMappers.mapCategoryPage(spotify.home.category(uri), title, settingsStore.current())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Category load failed for $uri: ${e.message}", e)
            DesktopContextPage(uri, MediaKind.PLAYLIST, title, error = e.message ?: "Could not load category")
        }
    }

    suspend fun refreshWhatsNew(filter: DesktopWhatsNewFilter) {
        val spotify = readySpotify() ?: run {
            _whatsNew.value = DesktopWhatsNewSnapshot(filter = filter)
            return
        }
        _whatsNew.value = _whatsNew.value.copy(filter = filter, loading = true, error = null)
        try {
            val (snapshot, unseenIds) = DesktopLibraryExtras.fetchSpotifyWhatsNew(spotify, filter)
            _whatsNew.value = snapshot
            if (unseenIds.isNotEmpty()) {
                guardedAction("markWhatsNewSeen") { spotify.home.markWhatsNewSeen(unseenIds) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "What's New refresh failed: ${e.message}", e)
            _whatsNew.value = _whatsNew.value.copy(
                filter = filter,
                loading = false,
                error = e.message ?: "Could not load What's New",
            )
        }
    }

    suspend fun refreshRecents() {
        _recents.value = _recents.value.copy(loading = true, error = null)
        try {
            val localRecords = playHistoryStore.snapshot()
            val spotify = readySpotify()
            val ytm = signedInYtm()
            val entries = when {
                spotify != null -> DesktopLibraryExtras.fetchSpotifyRecents(spotify, localRecords, logger)
                ytm != null -> DesktopLibraryExtras.fetchYtmRecents(ytm, localRecords)
                else -> DesktopLibraryExtras.buildLocalRecents(localRecords)
            }
            _recents.value = DesktopRecentsSnapshot(entries = entries, loading = false, error = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Recents refresh failed: ${e.message}", e)
            _recents.value = DesktopRecentsSnapshot(
                entries = DesktopLibraryExtras.buildLocalRecents(playHistoryStore.snapshot()),
                loading = false,
                error = e.message ?: "Could not load recently played",
            )
        }
    }

    suspend fun refreshFriendActivity() {
        val spotify = readySpotify() ?: run {
            _friendActivity.value = emptyList()
            return
        }
        _friendActivity.value = DesktopLibraryExtras.fetchSpotifyFriendActivity(spotify, logger)
    }

    suspend fun refreshRecentSearches() {
        val spotify = readySpotify() ?: run {
            _recentSearchItems.value = emptyList()
            return
        }
        _recentSearchItems.value = guarded("Load recent searches", _recentSearchItems.value) {
            spotify.search.recent().map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) }
        }
    }

    suspend fun clearRecentSearches() {
        settingsStore.update { it.copy(recentSearches = emptyList()) }
        _recentSearchItems.value = emptyList()
        readySpotify()?.let { sp ->
            guardedAction("Clear recent searches") { sp.search.clearRecent() }
        }
    }

    suspend fun refreshRecap(range: DesktopRecapRange) {
        val localStats = DesktopLibraryExtras.computeLocalRecapStats(playHistoryStore.snapshot(), range)
        val spotify = readySpotify() ?: run {
            _recap.value = DesktopRecapSnapshot(range = range).withLocalStats(localStats)
            return
        }
        _recap.value = _recap.value.copy(range = range, loading = true, error = null).withLocalStats(localStats)
        try {
            val top = spotify.users.top(DesktopLibraryExtras.toApiTimeRange(range), limit = 20)
            _recap.value = DesktopRecapSnapshot(
                range = range,
                topTracks = top.tracks.map { it.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB) },
                topArtists = top.artists.map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) },
            ).withLocalStats(localStats)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Recap refresh failed: ${e.message}", e)
            _recap.value = _recap.value.copy(loading = false, error = e.message ?: "Could not load listening recap")
        }
    }

    suspend fun recordLocalPlay(track: DesktopAudioTrack) {
        val updated = playHistoryStore.record(track)
        _recap.value = _recap.value.withLocalStats(
            DesktopLibraryExtras.computeLocalRecapStats(updated, _recap.value.range),
        )
        if (readySpotify() == null) {
            _recents.value = DesktopRecentsSnapshot(entries = DesktopLibraryExtras.buildLocalRecents(updated))
        }
    }

    private fun publishHomeFeed(snapshot: DesktopHomeFeedSnapshot) {
        _homeFeed.value = snapshot
        _homeShelves.value = snapshot.shelves
        _homeLoading.value = snapshot.loading
        _homeError.value = snapshot.error
    }

    private inline fun <T> guarded(op: String, fallback: T, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.warn(TAG, "$op failed: ${e.message}", e)
        fallback
    }

    private inline fun guardedAction(op: String, block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "$op failed: ${e.message}", e)
        }
    }

    companion object {
        private const val TAG = "DesktopLibraryStore"
    }
}
