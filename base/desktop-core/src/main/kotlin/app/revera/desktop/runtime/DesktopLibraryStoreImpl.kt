/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.LibraryFilter
import app.myspoti.api.MediaKind
import app.myspoti.api.Uri
import app.myspoti.api.best
import app.myspoti.catalog.Deezer
import app.myspoti.catalog.HttpFetch
import app.myspoti.catalog.ITunes
import app.myspoti.catalog.ProviderChain
import app.myspoti.spotify.SpotifyApi
import app.myspoti.ytmusic.YtmAccount
import app.myspoti.ytmusic.YtmActions
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopCategoryItem
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopDownloadManager
import app.revera.desktop.contracts.DesktopFriendActivity
import app.revera.desktop.contracts.DesktopHomeFeedSnapshot
import app.revera.desktop.contracts.DesktopHomeShelf
import app.revera.desktop.contracts.DesktopLibraryStore
import app.revera.desktop.contracts.DesktopLocalLibrarySnapshot
import app.revera.desktop.contracts.DesktopLocalMusicScanner
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopPlaylistSummary
import app.revera.desktop.contracts.DesktopRecapRange
import app.revera.desktop.contracts.DesktopRecapSnapshot
import app.revera.desktop.contracts.DesktopRecentsSnapshot
import app.revera.desktop.contracts.DesktopSearchSnapshot
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackCredits
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.contracts.DesktopWhatsNewFilter
import app.revera.desktop.contracts.DesktopWhatsNewSnapshot
import app.revera.desktop.runtime.DesktopLibraryMappers.LIKED_SONGS_URI
import app.revera.desktop.runtime.DesktopLibraryMappers.toAudioTrack
import app.revera.desktop.runtime.DesktopLibraryMappers.toDesktopCategoryItem
import app.revera.desktop.runtime.DesktopLibraryMappers.toMediaItem
import app.revera.desktop.runtime.DesktopLibraryMappers.toSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File

class DesktopLibraryStoreImpl(
    paths: DesktopPaths,
    private val settingsStore: DesktopSettingsStore,
    private val auth: DesktopAuthSession,
    private val localMusic: DesktopLocalMusicScanner,
    private val downloads: DesktopDownloadManager,
    private val logger: DesktopLogger,
    httpClient: OkHttpClient,
) : DesktopLibraryStore {

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }
    private val catalogChain = ProviderChain(
        providers = listOf(
            Deezer(HttpFetch(httpClient, CATALOG_UA, paceMs = 150L)),
            ITunes(HttpFetch(httpClient, CATALOG_UA, paceMs = 350L)),
        ),
    )
    private val localLikesStore = DesktopLocalLikesStore(File(paths.dataDir, "local-likes.json"), json, logger)
    private val playHistoryStore = DesktopLocalPlayHistoryStore(File(paths.dataDir, "play-history.json"), json, logger)

    @Volatile
    private var activeHomeFacet: String = ""

    private val _homeShelves = MutableStateFlow<List<DesktopHomeShelf>>(emptyList())
    override val homeShelves: StateFlow<List<DesktopHomeShelf>> = _homeShelves.asStateFlow()
    private val _homeFeed = MutableStateFlow(DesktopHomeFeedSnapshot())
    override val homeFeed: StateFlow<DesktopHomeFeedSnapshot> = _homeFeed.asStateFlow()
    private val _homeLoading = MutableStateFlow(false)
    override val homeLoading: StateFlow<Boolean> = _homeLoading.asStateFlow()
    private val _homeError = MutableStateFlow<String?>(null)
    override val homeError: StateFlow<String?> = _homeError.asStateFlow()
    private val _playlists = MutableStateFlow<List<DesktopPlaylistSummary>>(emptyList())
    override val playlists: StateFlow<List<DesktopPlaylistSummary>> = _playlists.asStateFlow()
    private val _likedTracks = MutableStateFlow<List<DesktopAudioTrack>>(emptyList())
    override val likedTracks: StateFlow<List<DesktopAudioTrack>> = _likedTracks.asStateFlow()
    private val _savedAlbums = MutableStateFlow<List<DesktopMediaItem>>(emptyList())
    override val savedAlbums: StateFlow<List<DesktopMediaItem>> = _savedAlbums.asStateFlow()
    private val _savedArtists = MutableStateFlow<List<DesktopMediaItem>>(emptyList())
    override val savedArtists: StateFlow<List<DesktopMediaItem>> = _savedArtists.asStateFlow()
    private val _savedPodcasts = MutableStateFlow<List<DesktopMediaItem>>(emptyList())
    override val savedPodcasts: StateFlow<List<DesktopMediaItem>> = _savedPodcasts.asStateFlow()
    private val _libraryLoading = MutableStateFlow(false)
    override val libraryLoading: StateFlow<Boolean> = _libraryLoading.asStateFlow()
    private val _searchState = MutableStateFlow(DesktopSearchSnapshot())
    override val searchState: StateFlow<DesktopSearchSnapshot> = _searchState.asStateFlow()
    override val localLibrary: StateFlow<DesktopLocalLibrarySnapshot> = localMusic.snapshot
    private val _categories = MutableStateFlow<List<DesktopCategoryItem>>(emptyList())
    override val categories: StateFlow<List<DesktopCategoryItem>> = _categories.asStateFlow()
    private val _whatsNew = MutableStateFlow(DesktopWhatsNewSnapshot())
    override val whatsNew: StateFlow<DesktopWhatsNewSnapshot> = _whatsNew.asStateFlow()
    private val _recents = MutableStateFlow(DesktopRecentsSnapshot())
    override val recents: StateFlow<DesktopRecentsSnapshot> = _recents.asStateFlow()
    private val _friendActivity = MutableStateFlow<List<DesktopFriendActivity>>(emptyList())
    override val friendActivity: StateFlow<List<DesktopFriendActivity>> = _friendActivity.asStateFlow()
    private val _recap = MutableStateFlow(DesktopRecapSnapshot())
    override val recap: StateFlow<DesktopRecapSnapshot> = _recap.asStateFlow()

    override suspend fun refreshHome(force: Boolean) {
        _homeLoading.value = true
        _homeError.value = null
        _homeFeed.value = _homeFeed.value.copy(loading = true, error = null)
        try {
            val spotify = readySpotify()
            val ytm = signedInYtm()
            val nextFeed = when {
                spotify != null -> {
                    val feed = spotify.home.feed(activeHomeFacet, itemsPerShelf = 20)
                    DesktopLibraryExtras.buildSpotifyHomeFeed(feed, activeHomeFacet, settingsStore.current())
                }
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
                    DesktopHomeFeedSnapshot(greeting = DesktopLibraryExtras.timeOfDayGreeting(), shelves = offlineHomeShelves())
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
            if (_homeFeed.value.loading) _homeFeed.value = _homeFeed.value.copy(loading = false)
        }
    }

    override suspend fun selectHomeFacet(facet: String) {
        val next = DesktopLibraryExtras.resolveNextHomeFacet(activeHomeFacet, facet, _homeFeed.value.chips)
        activeHomeFacet = next
        _homeFeed.value = _homeFeed.value.copy(activeFacet = next)
        refreshHome(force = true)
    }

    override suspend fun refreshLibrary(force: Boolean) {
        _libraryLoading.value = true
        try {
            guardedAction("Library refresh") {
                val pinned = settingsStore.current().pinnedPlaylistUris.toSet()
                val spotify = readySpotify()
                val ytm = signedInYtm()
                when {
                    spotify != null -> refreshSpotifyLibrary(spotify, force, pinned)
                    ytm != null -> refreshYtmLibrary(ytm, pinned)
                    else -> refreshOfflineLibrary()
                }
            }
        } finally {
            _libraryLoading.value = false
        }
    }

    private suspend fun refreshSpotifyLibrary(spotify: SpotifyApi, force: Boolean, pinned: Set<String>) {
        val mine = guarded("Load Spotify playlists", emptyList()) { spotify.playlists.mine(force) }
        val libraryPlaylistCovers = guarded("Load playlist covers", emptyMap()) {
            spotify.library.items(filter = LibraryFilter.PLAYLISTS, limit = 80).items
                .mapNotNull { item ->
                    val url = item.images.best(640)?.url?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                    url?.let { app.myspoti.api.canonicalUri(item.uri) to it }
                }
                .toMap()
        }
        _playlists.value = mine.map { pl ->
            val summary = pl.toSummary(pl.uri in pinned)
            val canonical = app.myspoti.api.canonicalUri(pl.uri)
            val libraryCover = libraryPlaylistCovers[canonical]
            val currentUrl = summary.imageUrl
            val hasHttpUrl = !currentUrl.isNullOrBlank() && (currentUrl.startsWith("http://") || currentUrl.startsWith("https://"))
            if (!libraryCover.isNullOrBlank() && !hasHttpUrl) {
                summary.copy(imageUrl = libraryCover)
            } else {
                summary
            }
        }
        val liked = guarded("Load liked tracks", emptyList()) { spotify.library.likedTracks(0, 100).items }
        _likedTracks.value = liked.map { it.track.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB) }
        _savedAlbums.value = loadSpotifyItems(spotify, LibraryFilter.ALBUMS, MediaKind.ALBUM)
        _savedArtists.value = loadSpotifyItems(spotify, LibraryFilter.ARTISTS, MediaKind.ARTIST)
        _savedPodcasts.value = loadSpotifyItems(spotify, LibraryFilter.PODCASTS, MediaKind.SHOW)
    }

    private suspend fun loadSpotifyItems(spotify: SpotifyApi, filter: LibraryFilter, kind: MediaKind): List<DesktopMediaItem> =
        guarded("Load library $filter", emptyList()) {
            spotify.library.items(filter = filter, limit = 60).items.map { item ->
                DesktopMediaItem(
                    uri = item.uri, kind = kind, title = item.name, subtitle = item.subtitle,
                    imageUrl = item.images.best(640)?.url, source = DesktopTrackSource.SPOTIFY_WEB,
                )
            }
        }

    private suspend fun refreshYtmLibrary(ytm: YtmAccount, pinned: Set<String>) {
        _playlists.value = guarded("Load YTM playlists", emptyList()) { ytm.library.playlists() }
            .map { it.toSummary(it.uri in pinned) }
        _likedTracks.value = guarded("Load YTM liked tracks", emptyList()) { ytm.library.likedTracks(0, 100).items }
            .map { it.toAudioTrack(DesktopTrackSource.YTMUSIC) }
        _savedAlbums.value = emptyList()
        _savedArtists.value = emptyList()
        _savedPodcasts.value = emptyList()
    }

    private fun refreshOfflineLibrary() {
        val (albums, artists) = DesktopLibraryMappers.mapOfflineLibrary(localLibrary.value)
        _playlists.value = emptyList()
        _savedAlbums.value = albums
        _savedArtists.value = artists
        _savedPodcasts.value = emptyList()
        _likedTracks.value = localLikesStore.snapshot()
    }

    override suspend fun search(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            _searchState.value = DesktopSearchSnapshot()
            return
        }
        val localMatches = DesktopLibraryMappers.filterLocalTracks(localLibrary.value, trimmed)
        _searchState.value = DesktopSearchSnapshot(query = trimmed, loading = true, localTracks = localMatches)
        recordRecentSearch(trimmed)
        try {
            _searchState.value = DesktopLibraryMappers.searchRemote(
                spotify = readySpotify(), ytm = signedInYtm(), catalogChain = catalogChain,
                query = trimmed, hidePodcasts = settingsStore.current().hidePodcasts, localMatches = localMatches,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Search failed for '$trimmed': ${e.message}", e)
            _searchState.value = DesktopSearchSnapshot(
                query = trimmed, loading = false, error = e.message ?: "Search failed", localTracks = localMatches,
            )
        }
    }

    override suspend fun loadContext(uri: Uri): DesktopContextPage {
        DesktopLibraryMappers.loadLocalContext(localLibrary.value, uri)?.let { return it }
        return try {
            val spotify = readySpotify()
            val ytm = auth.ytmAccount.value
            when {
                spotify != null && uri.startsWith("spotify:") -> DesktopLibraryMappers.loadSpotifyContext(spotify, uri)
                uri == LIKED_SONGS_URI -> DesktopContextPage(
                    uri = LIKED_SONGS_URI, kind = MediaKind.COLLECTION, title = "Liked Songs",
                    subtitle = "${_likedTracks.value.size} liked tracks", tracks = _likedTracks.value, saved = true,
                )
                ytm != null && uri.startsWith("ytmusic:") -> DesktopLibraryMappers.loadYtmContext(ytm, uri)
                catalogChain.knows(uri) -> DesktopLibraryMappers.loadCatalogContext(catalogChain, uri)
                else -> DesktopContextPage(uri, MediaKind.of(uri), uri, error = "Sign in to load remote details for this item")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "loadContext failed for $uri: ${e.message}", e)
            DesktopContextPage(uri, MediaKind.of(uri), uri, error = e.message ?: "Failed to load details")
        }
    }

    override suspend fun toggleLike(track: DesktopAudioTrack): Boolean {
        val spotify = readySpotify()
        val ytm = signedInYtm()
        return when {
            spotify != null && track.uri.startsWith("spotify:track:") -> {
                val currently = DesktopLibraryMappers.isSpotifySaved(spotify, track.uri)
                if (currently) spotify.library.remove(listOf(track.uri)) else spotify.library.add(listOf(track.uri))
                !currently
            }
            ytm != null && track.uri.startsWith("ytmusic:track:") -> {
                val current = guarded("YTM rating", YtmActions.Rating.INDIFFERENT) { ytm.actions.rating(track.uri) }
                val next = if (current == YtmActions.Rating.LIKE) YtmActions.Rating.INDIFFERENT else YtmActions.Rating.LIKE
                ytm.actions.rate(track.uri, next)
                next == YtmActions.Rating.LIKE
            }
            else -> {
                val (likedNow, updated) = localLikesStore.toggle(track)
                _likedTracks.value = updated
                likedNow
            }
        }
    }

    override suspend fun isLiked(uri: Uri): Boolean {
        val spotify = readySpotify()
        val ytm = signedInYtm()
        return when {
            spotify != null && uri.startsWith("spotify:track:") -> DesktopLibraryMappers.isSpotifySaved(spotify, uri)
            ytm != null && uri.startsWith("ytmusic:track:") -> ytm.actions.ratings.value[uri] == YtmActions.Rating.LIKE
            else -> localLikesStore.isLiked(uri)
        }
    }

    override suspend fun togglePinPlaylist(uri: Uri) {
        val updated = settingsStore.update { cur ->
            val next = if (uri in cur.pinnedPlaylistUris) cur.pinnedPlaylistUris.filterNot { it == uri } else cur.pinnedPlaylistUris + uri
            cur.copy(pinnedPlaylistUris = next)
        }
        val pinnedSet = updated.pinnedPlaylistUris.toSet()
        _playlists.value = _playlists.value.map { it.copy(pinned = it.uri in pinnedSet) }
    }

    override suspend fun scanLocalFolders() {
        val current = settingsStore.current()
        localMusic.scan(current.localMusicDirectories, current.excludedLocalFolders)
        if (readySpotify() == null && signedInYtm() == null) {
            publishHomeFeed(DesktopHomeFeedSnapshot(greeting = DesktopLibraryExtras.timeOfDayGreeting(), shelves = offlineHomeShelves()))
        }
    }

    override suspend fun addLocalFolder(path: String) {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return
        settingsStore.update { cur ->
            if (trimmed in cur.localMusicDirectories) cur else cur.copy(localMusicDirectories = cur.localMusicDirectories + trimmed)
        }
        scanLocalFolders()
    }

    override suspend fun removeLocalFolder(path: String) {
        settingsStore.update { cur -> cur.copy(localMusicDirectories = cur.localMusicDirectories.filterNot { it == path }) }
        scanLocalFolders()
    }

    override suspend fun refreshCategories() {
        val spotify = readySpotify() ?: run { _categories.value = emptyList(); return }
        guardedAction("Category refresh") { _categories.value = spotify.home.categories().map { it.toDesktopCategoryItem() } }
    }

    override suspend fun loadCategory(uri: Uri, title: String): DesktopContextPage {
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

    override suspend fun refreshWhatsNew(filter: DesktopWhatsNewFilter) {
        val spotify = readySpotify() ?: run { _whatsNew.value = DesktopWhatsNewSnapshot(filter = filter); return }
        _whatsNew.value = _whatsNew.value.copy(filter = filter, loading = true, error = null)
        try {
            val (snapshot, unseenIds) = DesktopLibraryExtras.fetchSpotifyWhatsNew(spotify, filter)
            _whatsNew.value = snapshot
            if (unseenIds.isNotEmpty()) guardedAction("markWhatsNewSeen") { spotify.home.markWhatsNewSeen(unseenIds) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "What's New refresh failed: ${e.message}", e)
            _whatsNew.value = _whatsNew.value.copy(filter = filter, loading = false, error = e.message ?: "Could not load What's New")
        }
    }

    override suspend fun refreshRecents() {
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
                loading = false, error = e.message ?: "Could not load recently played",
            )
        }
    }

    override suspend fun refreshFriendActivity() {
        val spotify = readySpotify() ?: run { _friendActivity.value = emptyList(); return }
        _friendActivity.value = DesktopLibraryExtras.fetchSpotifyFriendActivity(spotify, logger)
    }

    override suspend fun refreshRecap(range: DesktopRecapRange) {
        val localStats = DesktopLibraryExtras.computeLocalRecapStats(playHistoryStore.snapshot(), range)
        val spotify = readySpotify()
        if (spotify == null) {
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

    override suspend fun recordLocalPlay(track: DesktopAudioTrack) {
        val updated = playHistoryStore.record(track)
        _recap.value = _recap.value.withLocalStats(DesktopLibraryExtras.computeLocalRecapStats(updated, _recap.value.range))
        if (readySpotify() == null) {
            _recents.value = DesktopRecentsSnapshot(entries = DesktopLibraryExtras.buildLocalRecents(updated))
        }
    }

    override suspend fun createPlaylist(name: String): Uri? {
        val trimmed = name.trim()
        val spotify = readySpotify() ?: return null
        if (trimmed.isEmpty()) return null
        return guarded("createPlaylist", null) {
            val uri = spotify.playlists.create(trimmed)
            val pinned = settingsStore.current().pinnedPlaylistUris.toSet()
            _playlists.value = spotify.playlists.mine(forceRefresh = true).map { it.toSummary(it.uri in pinned) }
            uri
        }
    }

    override suspend fun renamePlaylist(uri: Uri, name: String) {
        val trimmed = name.trim()
        val spotify = readySpotify() ?: return
        if (trimmed.isEmpty() || !uri.startsWith("spotify:")) return
        guardedAction("renamePlaylist") {
            spotify.playlists.rename(uri, trimmed)
            _playlists.value = _playlists.value.map { if (it.uri == uri) it.copy(name = trimmed) else it }
        }
    }

    override suspend fun deletePlaylist(uri: Uri) {
        val spotify = readySpotify() ?: return
        if (!uri.startsWith("spotify:")) return
        guardedAction("deletePlaylist") {
            spotify.playlists.delete(uri)
            _playlists.value = _playlists.value.filterNot { it.uri == uri }
            if (uri in settingsStore.current().pinnedPlaylistUris) {
                settingsStore.update { cur -> cur.copy(pinnedPlaylistUris = cur.pinnedPlaylistUris.filterNot { it == uri }) }
            }
        }
    }

    override suspend fun addTrackToPlaylist(playlistUri: Uri, trackUri: Uri) {
        val spotify = readySpotify() ?: return
        if (!playlistUri.startsWith("spotify:") || trackUri.isBlank()) return
        guardedAction("addTrackToPlaylist") {
            spotify.playlists.addTracks(playlistUri, listOf(trackUri))
            _playlists.value = _playlists.value.map { if (it.uri == playlistUri) it.copy(trackCount = it.trackCount + 1) else it }
        }
    }

    override suspend fun removeTrackFromPlaylist(playlistUri: Uri, trackUid: String) {
        val spotify = readySpotify() ?: return
        if (!playlistUri.startsWith("spotify:") || trackUid.isBlank()) return
        guardedAction("removeTrackFromPlaylist") {
            spotify.playlists.removeTracks(playlistUri, listOf(trackUid))
            _playlists.value = _playlists.value.map {
                if (it.uri == playlistUri) it.copy(trackCount = (it.trackCount - 1).coerceAtLeast(0)) else it
            }
        }
    }

    override suspend fun toggleFollowContext(uri: Uri, kind: MediaKind): Boolean {
        val spotify = readySpotify() ?: return false
        if (!uri.startsWith("spotify:")) return false
        return guarded("toggleFollowContext", false) {
            val followed = DesktopLibraryExtras.toggleSpotifyFollowContext(spotify, uri, kind)
            if (kind == MediaKind.PLAYLIST || uri.contains(":playlist:")) {
                val pinned = settingsStore.current().pinnedPlaylistUris.toSet()
                guarded("Refresh playlists", null) { spotify.playlists.mine(forceRefresh = true) }?.let { mine ->
                    _playlists.value = mine.map { it.toSummary(it.uri in pinned) }
                }
            }
            followed
        }
    }

    override suspend fun startRadioFrom(seedUri: Uri): DesktopContextPage? {
        val spotify = readySpotify() ?: return null
        if (!seedUri.startsWith("spotify:")) return null
        return guarded("startRadioFrom", null) { DesktopLibraryExtras.startSpotifyRadio(spotify, seedUri) }
    }

    override suspend fun loadTrackCredits(trackUri: Uri): DesktopTrackCredits? {
        val spotify = readySpotify() ?: return null
        if (!trackUri.startsWith("spotify:track:")) return null
        return guarded("loadTrackCredits", null) { DesktopLibraryExtras.fetchSpotifyTrackCredits(spotify, trackUri) }
    }

    private fun readySpotify(): SpotifyApi? = auth.spotifyApi.value?.takeIf { it.ready.value }
    private fun signedInYtm(): YtmAccount? = auth.ytmAccount.value?.takeIf { it.signedIn.value }
    private fun offlineHomeShelves(): List<DesktopHomeShelf> =
        DesktopLibraryMappers.buildOfflineHomeShelves(localLibrary.value, downloads.items.value)

    private fun publishHomeFeed(snapshot: DesktopHomeFeedSnapshot) {
        _homeFeed.value = snapshot
        _homeShelves.value = snapshot.shelves
        _homeLoading.value = snapshot.loading
        _homeError.value = snapshot.error
    }

    private suspend fun recordRecentSearch(query: String) {
        settingsStore.update { cur ->
            cur.copy(recentSearches = (listOf(query) + cur.recentSearches.filterNot { it.equals(query, ignoreCase = true) }).take(MAX_RECENT_SEARCHES))
        }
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
        private const val CATALOG_UA = "Revera-Desktop/1.1"
        private const val MAX_RECENT_SEARCHES = 12
    }
}
