/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.LibraryFilter
import app.myspoti.api.MediaKind
import app.myspoti.api.Uri
import app.myspoti.api.best
import app.myspoti.api.canonicalUri
import app.myspoti.catalog.Deezer
import app.myspoti.catalog.HttpFetch
import app.myspoti.catalog.ITunes
import app.myspoti.catalog.ProviderChain
import app.myspoti.spotify.SpotifyApi
import app.myspoti.ytmusic.YtmAccount
import app.myspoti.ytmusic.YtmActions
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopAuthState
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class DesktopLibraryStoreImpl(
    paths: DesktopPaths,
    private val settingsStore: DesktopSettingsStore,
    private val auth: DesktopAuthSession,
    private val localMusic: DesktopLocalMusicScanner,
    private val downloads: DesktopDownloadManager,
    private val logger: DesktopLogger,
    httpClient: OkHttpClient,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : DesktopLibraryStore {

    private data class SessionToken(val spotify: SpotifyApi?, val ytm: YtmAccount?, val ytmSignedIn: Boolean, val authState: DesktopAuthState)

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }
    private val catalogChain = ProviderChain(
        listOf(Deezer(HttpFetch(httpClient, CATALOG_UA, 150L)), ITunes(HttpFetch(httpClient, CATALOG_UA, 350L))),
    )
    private val localLikesStore = DesktopLocalLikesStore(File(paths.dataDir, "local-likes.json"), json, logger)
    private val playHistoryStore = DesktopLocalPlayHistoryStore(File(paths.dataDir, "play-history.json"), json, logger)
    private val cacheScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val contextCache = TimedLruFlightCache<DesktopContextPage>(MAX_CACHED_CONTEXTS, CACHE_TTL_MS, clockMs, cacheScope)
    private val likedCache = TimedLruFlightCache<Boolean>(MAX_CACHED_LIKES, CACHE_TTL_MS, clockMs, cacheScope)
    private val sessionLock = Any()

    @Volatile private var lastSessionToken: SessionToken? = null
    @Volatile private var activeHomeFacet: String = ""

    private val _homeShelves = MutableStateFlow<List<DesktopHomeShelf>>(emptyList())
    private val _homeFeed = MutableStateFlow(DesktopHomeFeedSnapshot())
    private val _homeLoading = MutableStateFlow(false)
    private val _homeError = MutableStateFlow<String?>(null)
    private val _playlists = MutableStateFlow<List<DesktopPlaylistSummary>>(emptyList())
    private val _likedTracks = MutableStateFlow<List<DesktopAudioTrack>>(emptyList())
    private val _savedAlbums = MutableStateFlow<List<DesktopMediaItem>>(emptyList())
    private val _savedArtists = MutableStateFlow<List<DesktopMediaItem>>(emptyList())
    private val _savedPodcasts = MutableStateFlow<List<DesktopMediaItem>>(emptyList())
    private val _libraryLoading = MutableStateFlow(false)
    private val _searchState = MutableStateFlow(DesktopSearchSnapshot())
    private val searchGeneration = AtomicLong(0L)
    private val _recentSearchItems = MutableStateFlow<List<DesktopMediaItem>>(emptyList())
    private val _categories = MutableStateFlow<List<DesktopCategoryItem>>(emptyList())
    private val _whatsNew = MutableStateFlow(DesktopWhatsNewSnapshot())
    private val _recents = MutableStateFlow(DesktopRecentsSnapshot())
    private val _friendActivity = MutableStateFlow<List<DesktopFriendActivity>>(emptyList())
    private val _recap = MutableStateFlow(DesktopRecapSnapshot())
    override val homeShelves = _homeShelves.asStateFlow(); override val homeFeed = _homeFeed.asStateFlow()
    override val homeLoading = _homeLoading.asStateFlow(); override val homeError = _homeError.asStateFlow()
    override val playlists = _playlists.asStateFlow(); override val likedTracks = _likedTracks.asStateFlow()
    override val savedAlbums = _savedAlbums.asStateFlow(); override val savedArtists = _savedArtists.asStateFlow()
    override val savedPodcasts = _savedPodcasts.asStateFlow(); override val libraryLoading = _libraryLoading.asStateFlow()
    override val searchState = _searchState.asStateFlow(); override val localLibrary = localMusic.snapshot
    override val recentSearchItems = _recentSearchItems.asStateFlow(); override val categories = _categories.asStateFlow()
    override val whatsNew = _whatsNew.asStateFlow(); override val recents = _recents.asStateFlow()
    override val friendActivity = _friendActivity.asStateFlow(); override val recap = _recap.asStateFlow()

    override suspend fun refreshHome(force: Boolean) {
        ensureSessionCoherence()
        _homeLoading.value = true; _homeError.value = null
        _homeFeed.value = _homeFeed.value.copy(loading = true, error = null)
        try {
            val spotify = readySpotify()
            val ytm = signedInYtm()
            val nextFeed = when {
                spotify != null -> DesktopLibraryExtras.buildSpotifyHomeFeed(
                    spotify.home.feed(activeHomeFacet, itemsPerShelf = 20), activeHomeFacet, settingsStore.current(),
                )
                ytm != null -> {
                    val page = try { ytm.home.page(filter = activeHomeFacet) } catch (_: IllegalArgumentException) {
                        activeHomeFacet = ""; ytm.home.page(filter = "")
                    }
                    DesktopLibraryExtras.buildYtmHomeFeed(page, activeHomeFacet)
                }
                else -> {
                    activeHomeFacet = ""
                    DesktopHomeFeedSnapshot(greeting = DesktopLibraryExtras.timeOfDayGreeting(), shelves = offlineHomeShelves())
                }
            }
            publishHomeFeed(nextFeed)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            logger.warn(TAG, "Home refresh failed: ${e.message}", e)
            publishHomeFeed(_homeFeed.value.copy(shelves = _homeShelves.value.ifEmpty { offlineHomeShelves() }, loading = false, error = e.message ?: "Could not load home feed"))
        } finally {
            _homeLoading.value = false
            if (_homeFeed.value.loading) _homeFeed.value = _homeFeed.value.copy(loading = false)
        }
    }

    override suspend fun selectHomeFacet(facet: String) {
        activeHomeFacet = DesktopLibraryExtras.resolveNextHomeFacet(activeHomeFacet, facet, _homeFeed.value.chips)
        _homeFeed.value = _homeFeed.value.copy(activeFacet = activeHomeFacet); refreshHome(force = true)
    }

    override suspend fun refreshLibrary(force: Boolean) {
        ensureSessionCoherence()
        if (force) { contextCache.clear(); likedCache.clear() }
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

    private suspend fun refreshSpotifyLibrary(spotify: SpotifyApi, force: Boolean, pinned: Set<String>) = coroutineScope {
        val gate = Semaphore(2)
        val mineD = async { gate.withPermit { guarded("Load Spotify playlists", emptyList()) { spotify.playlists.mine(force) } } }
        val coversD = async {
            gate.withPermit {
                guarded("Load playlist covers", emptyMap()) {
                    spotify.library.items(filter = LibraryFilter.PLAYLISTS, limit = 80).items.mapNotNull { item ->
                        item.images.best(640)?.url?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                            ?.let { canonicalUri(item.uri) to it }
                    }.toMap()
                }
            }
        }
        val likedD = async { gate.withPermit { guarded("Load liked tracks", emptyList()) { spotify.library.likedTracks(0, 100).items } } }
        val albumsD = async { gate.withPermit { loadSpotifyItems(spotify, LibraryFilter.ALBUMS, MediaKind.ALBUM) } }
        val artistsD = async { gate.withPermit { loadSpotifyItems(spotify, LibraryFilter.ARTISTS, MediaKind.ARTIST) } }
        val podcastsD = async { gate.withPermit { loadSpotifyItems(spotify, LibraryFilter.PODCASTS, MediaKind.SHOW) } }
        val libraryPlaylistCovers = coversD.await()
        _playlists.value = mineD.await().map { pl ->
            val s = pl.toSummary(pl.uri in pinned); val cov = libraryPlaylistCovers[canonicalUri(pl.uri)]
            val hasHttp = !s.imageUrl.isNullOrBlank() && (s.imageUrl.startsWith("http://") || s.imageUrl.startsWith("https://"))
            if (!cov.isNullOrBlank() && !hasHttp) s.copy(imageUrl = cov) else s
        }
        val tracks = likedD.await().map { it.track.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB).copy(addedAt = it.addedAt) }
        _likedTracks.value = tracks; tracks.forEach { likedCache.put(canonicalUri(it.uri), true) }
        _savedAlbums.value = albumsD.await(); _savedArtists.value = artistsD.await(); _savedPodcasts.value = podcastsD.await()
    }

    private suspend fun loadSpotifyItems(spotify: SpotifyApi, filter: LibraryFilter, kind: MediaKind): List<DesktopMediaItem> =
        guarded("Load library $filter", emptyList()) {
            spotify.library.items(filter = filter, limit = 60).items.map { item ->
                DesktopMediaItem(item.uri, kind, item.name, item.subtitle, item.images.best(640)?.url, source = DesktopTrackSource.SPOTIFY_WEB)
            }
        }

    private suspend fun refreshYtmLibrary(ytm: YtmAccount, pinned: Set<String>) = coroutineScope {
        val playlistsD = async { guarded("Load YTM playlists", emptyList()) { ytm.library.playlists() } }
        val likedD = async { guarded("Load YTM liked tracks", emptyList()) { ytm.library.likedTracks(0, 100).items } }
        _playlists.value = playlistsD.await().map { it.toSummary(it.uri in pinned) }
        val tracks = likedD.await().map { it.toAudioTrack(DesktopTrackSource.YTMUSIC) }
        _likedTracks.value = tracks; tracks.forEach { likedCache.put(canonicalUri(it.uri), true) }
        _savedAlbums.value = emptyList(); _savedArtists.value = emptyList(); _savedPodcasts.value = emptyList()
    }

    private fun refreshOfflineLibrary() {
        val (albums, artists) = DesktopLibraryMappers.mapOfflineLibrary(localLibrary.value)
        _playlists.value = emptyList(); _savedAlbums.value = albums; _savedArtists.value = artists
        _savedPodcasts.value = emptyList(); _likedTracks.value = localLikesStore.snapshot()
    }

    override suspend fun search(query: String) {
        val trimmed = query.trim()
        val generation = searchGeneration.incrementAndGet()
        if (trimmed.isEmpty()) { _searchState.value = DesktopSearchSnapshot(); return }
        val localMatches = DesktopLibraryMappers.filterLocalTracks(localLibrary.value, trimmed)
        // Keep previous results on screen while the next keystroke's results load.
        _searchState.value = _searchState.value.copy(query = trimmed, loading = true, error = null, localTracks = localMatches)
        try {
            val result = DesktopLibraryMappers.searchRemote(
                readySpotify(), signedInYtm(), catalogChain, trimmed, settingsStore.current().hidePodcasts, localMatches,
            )
            if (generation == searchGeneration.get()) _searchState.value = result
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            logger.warn(TAG, "Search failed for '$trimmed': ${e.message}", e)
            if (generation == searchGeneration.get()) {
                _searchState.value = DesktopSearchSnapshot(trimmed, loading = false, error = e.message ?: "Search failed", localTracks = localMatches)
            }
        }
    }

    override suspend fun loadContext(uri: Uri): DesktopContextPage {
        ensureSessionCoherence()
        DesktopLibraryMappers.loadLocalContext(localLibrary.value, uri)?.let { return it }
        val key = normalizeContextUri(uri)
        val spotify = readySpotify()
        val ytm = auth.ytmAccount.value
        if (spotify == null && key == LIKED_SONGS_URI) {
            return DesktopContextPage(
                uri = LIKED_SONGS_URI, kind = MediaKind.COLLECTION, title = "Liked Songs",
                subtitle = "${_likedTracks.value.size} liked tracks", tracks = _likedTracks.value, saved = true,
            )
        }
        return contextCache.getOrLoad(key = key, shouldCache = { it.error == null }) {
            try {
                when {
                    spotify != null && key.startsWith("spotify:") ->
                        DesktopLibraryMappers.loadSpotifyContext(spotify, key) { checkSpotifySavedCached(spotify, it) }
                    ytm != null && key.startsWith("ytmusic:") -> DesktopLibraryMappers.loadYtmContext(ytm, key)
                    catalogChain.knows(key) -> DesktopLibraryMappers.loadCatalogContext(catalogChain, key)
                    else -> DesktopContextPage(key, MediaKind.of(key), key, error = "Sign in to load remote details for this item")
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                logger.warn(TAG, "loadContext failed for $key: ${e.message}", e)
                DesktopContextPage(key, MediaKind.of(key), key, error = e.message ?: "Failed to load details")
            }
        }
    }

    override suspend fun toggleLike(track: DesktopAudioTrack): Boolean {
        ensureSessionCoherence()
        val key = canonicalUri(track.uri)
        val spotify = readySpotify()
        val ytm = signedInYtm()
        val likedNow = when {
            spotify != null && key.startsWith("spotify:track:") -> {
                val currently = checkSpotifySavedCached(spotify, key)
                if (currently) spotify.library.remove(listOf(key)) else spotify.library.add(listOf(key))
                !currently
            }
            ytm != null && key.startsWith("ytmusic:track:") -> {
                val current = guarded("YTM rating", YtmActions.Rating.INDIFFERENT) { ytm.actions.rating(key) }
                val next = if (current == YtmActions.Rating.LIKE) YtmActions.Rating.INDIFFERENT else YtmActions.Rating.LIKE
                ytm.actions.rate(key, next)
                next == YtmActions.Rating.LIKE
            }
            else -> {
                val (liked, updated) = localLikesStore.toggle(track)
                _likedTracks.value = updated
                likedCache.put(key, liked); contextCache.invalidate(LIKED_SONGS_URI); contextCache.invalidate(key)
                return liked
            }
        }
        likedCache.put(key, likedNow); updateLikedTracksSnapshot(track, key, likedNow)
        contextCache.invalidate(LIKED_SONGS_URI); contextCache.invalidate(key)
        return likedNow
    }

    override suspend fun isLiked(uri: Uri): Boolean {
        ensureSessionCoherence()
        val key = canonicalUri(uri)
        val spotify = readySpotify()
        val ytm = signedInYtm()
        return when {
            spotify != null && key.startsWith("spotify:track:") -> checkSpotifySavedCached(spotify, key)
            ytm != null && key.startsWith("ytmusic:track:") ->
                likedCache.peek(key) ?: ytm.actions.ratings.value[key]?.let { it == YtmActions.Rating.LIKE }
                    ?: _likedTracks.value.any { canonicalUri(it.uri) == key }
            else -> localLikesStore.isLiked(key)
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
        val trimmed = path.trim(); if (trimmed.isEmpty()) return
        settingsStore.update { cur -> if (trimmed in cur.localMusicDirectories) cur else cur.copy(localMusicDirectories = cur.localMusicDirectories + trimmed) }
        scanLocalFolders()
    }

    override suspend fun removeLocalFolder(path: String) {
        settingsStore.update { cur -> cur.copy(localMusicDirectories = cur.localMusicDirectories.filterNot { it == path }) }; scanLocalFolders()
    }

    override suspend fun refreshCategories() {
        val spotify = readySpotify() ?: run { _categories.value = emptyList(); return }
        guardedAction("Category refresh") { _categories.value = spotify.home.categories().map { it.toDesktopCategoryItem() } }
    }

    override suspend fun loadCategory(uri: Uri, title: String): DesktopContextPage {
        val spotify = readySpotify() ?: return DesktopContextPage(uri, MediaKind.PLAYLIST, title, error = "Sign in to Spotify to browse categories")
        return try { DesktopLibraryMappers.mapCategoryPage(spotify.home.category(uri), title, settingsStore.current()) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { logger.warn(TAG, "Category load failed for $uri: ${e.message}", e); DesktopContextPage(uri, MediaKind.PLAYLIST, title, error = e.message ?: "Could not load category") }
    }

    override suspend fun refreshWhatsNew(filter: DesktopWhatsNewFilter) {
        val spotify = readySpotify() ?: run { _whatsNew.value = DesktopWhatsNewSnapshot(filter = filter); return }
        _whatsNew.value = _whatsNew.value.copy(filter = filter, loading = true, error = null)
        try {
            val (snapshot, unseenIds) = DesktopLibraryExtras.fetchSpotifyWhatsNew(spotify, filter)
            _whatsNew.value = snapshot
            if (unseenIds.isNotEmpty()) guardedAction("markWhatsNewSeen") { spotify.home.markWhatsNewSeen(unseenIds) }
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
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
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            logger.warn(TAG, "Recents refresh failed: ${e.message}", e)
            _recents.value = DesktopRecentsSnapshot(
                DesktopLibraryExtras.buildLocalRecents(playHistoryStore.snapshot()),
                loading = false, error = e.message ?: "Could not load recently played",
            )
        }
    }

    override suspend fun refreshFriendActivity() {
        val spotify = readySpotify() ?: run { _friendActivity.value = emptyList(); return }
        _friendActivity.value = DesktopLibraryExtras.fetchSpotifyFriendActivity(spotify, logger)
    }

    override suspend fun refreshRecentSearches() {
        val spotify = readySpotify() ?: run { _recentSearchItems.value = emptyList(); return }
        _recentSearchItems.value = guarded("Load recent searches", _recentSearchItems.value) { spotify.search.recent().map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) } }
    }

    override suspend fun clearRecentSearches() {
        settingsStore.update { it.copy(recentSearches = emptyList()) }; _recentSearchItems.value = emptyList()
        readySpotify()?.let { sp -> guardedAction("Clear recent searches") { sp.search.clearRecent() } }
    }

    override suspend fun refreshRecap(range: DesktopRecapRange) {
        val localStats = DesktopLibraryExtras.computeLocalRecapStats(playHistoryStore.snapshot(), range)
        val spotify = readySpotify() ?: run { _recap.value = DesktopRecapSnapshot(range = range).withLocalStats(localStats); return }
        _recap.value = _recap.value.copy(range = range, loading = true, error = null).withLocalStats(localStats)
        try {
            val top = spotify.users.top(DesktopLibraryExtras.toApiTimeRange(range), limit = 20)
            _recap.value = DesktopRecapSnapshot(
                range = range,
                topTracks = top.tracks.map { it.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB) },
                topArtists = top.artists.map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) },
            ).withLocalStats(localStats)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            logger.warn(TAG, "Recap refresh failed: ${e.message}", e)
            _recap.value = _recap.value.copy(loading = false, error = e.message ?: "Could not load listening recap")
        }
    }

    override suspend fun recordLocalPlay(track: DesktopAudioTrack) {
        val updated = playHistoryStore.record(track)
        _recap.value = _recap.value.withLocalStats(DesktopLibraryExtras.computeLocalRecapStats(updated, _recap.value.range))
        if (readySpotify() == null) _recents.value = DesktopRecentsSnapshot(entries = DesktopLibraryExtras.buildLocalRecents(updated))
    }

    override suspend fun createPlaylist(name: String): Uri? {
        ensureSessionCoherence()
        val trimmed = name.trim(); val spotify = readySpotify() ?: return null
        if (trimmed.isEmpty()) return null
        return guarded("createPlaylist", null) {
            val uri = spotify.playlists.create(trimmed)
            val createdKey = normalizeContextUri(uri)
            likedCache.put(createdKey, true); contextCache.invalidate(createdKey)
            refreshMyPlaylists(spotify)
            uri
        }
    }

    override suspend fun renamePlaylist(uri: Uri, name: String) {
        val trimmed = name.trim(); if (trimmed.isEmpty()) return
        mutateSpotifyPlaylist("renamePlaylist", uri) { sp, key ->
            sp.playlists.rename(key, trimmed)
            updateCachedPlaylist(uri, key) { it.copy(name = trimmed) }
        }
    }

    override suspend fun updatePlaylistDetails(uri: Uri, name: String, description: String) {
        val cleanName = name.trim(); val cleanDesc = description.trim()
        mutateSpotifyPlaylist("updatePlaylistDetails", uri) { sp, key ->
            DesktopPlaylistMutations.updateDetails(sp, key, cleanName, cleanDesc)
            updateCachedPlaylist(uri, key) { it.copy(name = cleanName.ifEmpty { it.name }, description = cleanDesc.ifBlank { null }) }
        }
    }

    override suspend fun setPlaylistCover(uri: Uri, jpegBytes: ByteArray?) = mutateSpotifyPlaylist("setPlaylistCover", uri) { sp, key ->
        DesktopPlaylistMutations.setCover(sp, key, jpegBytes); refreshMyPlaylists(sp)
    }

    override suspend fun setPlaylistPublic(uri: Uri, isPublic: Boolean) =
        mutateSpotifyPlaylist("setPlaylistPublic", uri) { sp, key -> DesktopPlaylistMutations.setPublic(sp, key, isPublic) }

    override suspend fun setPlaylistPublished(uri: Uri, published: Boolean) =
        mutateSpotifyPlaylist("setPlaylistPublished", uri) { sp, key -> DesktopPlaylistMutations.setPublished(sp, key, published) }

    override suspend fun createPlaylistInviteLink(uri: Uri): String? {
        ensureSessionCoherence(); val sp = readySpotify() ?: return null
        return if (uri.startsWith("spotify:")) guarded("createPlaylistInviteLink", null) {
            DesktopPlaylistMutations.createInviteLink(sp, normalizeContextUri(uri))
        } else null
    }

    override suspend fun deletePlaylist(uri: Uri) = mutateSpotifyPlaylist("deletePlaylist", uri) { sp, key ->
        sp.playlists.delete(key)
        _playlists.value = _playlists.value.filterNot { matchesPlaylist(it.uri, uri, key) }
        if (settingsStore.current().pinnedPlaylistUris.any { matchesPlaylist(it, uri, key) }) {
            settingsStore.update { cur -> cur.copy(pinnedPlaylistUris = cur.pinnedPlaylistUris.filterNot { matchesPlaylist(it, uri, key) }) }
        }
        likedCache.invalidate(key)
    }

    override suspend fun addTrackToPlaylist(playlistUri: Uri, trackUri: Uri) {
        if (trackUri.isBlank()) return
        mutateSpotifyPlaylist("addTrackToPlaylist", playlistUri) { sp, key ->
            sp.playlists.addTracks(key, listOf(trackUri))
            updateCachedPlaylist(playlistUri, key) { it.copy(trackCount = it.trackCount + 1) }
        }
    }

    override suspend fun removeTrackFromPlaylist(playlistUri: Uri, trackUid: String) {
        if (trackUid.isBlank()) return
        mutateSpotifyPlaylist("removeTrackFromPlaylist", playlistUri) { sp, key ->
            sp.playlists.removeTracks(key, listOf(trackUid))
            updateCachedPlaylist(playlistUri, key) { it.copy(trackCount = (it.trackCount - 1).coerceAtLeast(0)) }
        }
    }

    private suspend fun mutateSpotifyPlaylist(op: String, uri: Uri, block: suspend (SpotifyApi, Uri) -> Unit) {
        ensureSessionCoherence(); val sp = readySpotify() ?: return
        if (!uri.startsWith("spotify:")) return
        val key = normalizeContextUri(uri)
        guardedAction(op) { block(sp, key); contextCache.invalidate(key) }
    }

    private fun updateCachedPlaylist(uri: Uri, key: Uri, transform: (DesktopPlaylistSummary) -> DesktopPlaylistSummary) {
        _playlists.value = _playlists.value.map { if (matchesPlaylist(it.uri, uri, key)) transform(it) else it }
    }

    private suspend fun refreshMyPlaylists(spotify: SpotifyApi) {
        val pinned = settingsStore.current().pinnedPlaylistUris.toSet()
        guarded("Refresh playlists", null) { spotify.playlists.mine(forceRefresh = true) }?.let { mine ->
            _playlists.value = mine.map { it.toSummary(it.uri in pinned) }
        }
    }

    override suspend fun toggleFollowContext(uri: Uri, kind: MediaKind): Boolean {
        ensureSessionCoherence(); val spotify = readySpotify() ?: return false
        if (!uri.startsWith("spotify:")) return false
        val key = normalizeContextUri(uri)
        return guarded("toggleFollowContext", false) {
            val followed = DesktopLibraryExtras.toggleSpotifyFollowContext(spotify, key, kind) { checkSpotifySavedCached(spotify, it) }
            likedCache.put(key, followed); contextCache.invalidate(key)
            if (key.startsWith("spotify:track:")) contextCache.invalidate(LIKED_SONGS_URI)
            if (kind == MediaKind.PLAYLIST || key.contains(":playlist:")) refreshMyPlaylists(spotify)
            followed
        }
    }

    override suspend fun startRadioFrom(seedUri: Uri): DesktopContextPage? =
        readySpotify()?.takeIf { seedUri.startsWith("spotify:") }?.let { sp -> guarded("startRadioFrom", null) { DesktopLibraryExtras.startSpotifyRadio(sp, seedUri) } }

    override suspend fun loadTrackCredits(trackUri: Uri): DesktopTrackCredits? =
        readySpotify()?.takeIf { trackUri.startsWith("spotify:track:") }?.let { sp -> guarded("loadTrackCredits", null) { DesktopLibraryExtras.fetchSpotifyTrackCredits(sp, trackUri) } }

    private suspend fun checkSpotifySavedCached(spotify: SpotifyApi, uri: Uri): Boolean {
        val key = canonicalUri(uri)
        return likedCache.getOrLoadWithPolicy(key) {
            try {
                (spotify.library.contains(listOf(key)).firstOrNull() == true) to true
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                logger.debug(TAG, "library.contains failed for $key: ${e.message}"); false to false
            }
        }
    }

    private fun updateLikedTracksSnapshot(track: DesktopAudioTrack, key: Uri, likedNow: Boolean) {
        val cur = _likedTracks.value
        _likedTracks.value = if (likedNow) { if (cur.any { canonicalUri(it.uri) == key }) cur else listOf(track) + cur }
        else cur.filterNot { canonicalUri(it.uri) == key }
    }

    private fun matchesPlaylist(candidate: Uri, raw: Uri, canonical: Uri): Boolean =
        candidate == raw || canonicalUri(candidate) == canonical

    private fun normalizeContextUri(uri: Uri): Uri {
        val resolved = canonicalUri(uri)
        return if (resolved.startsWith("spotify:user:") && resolved.endsWith(":collection")) LIKED_SONGS_URI else resolved
    }

    private fun ensureSessionCoherence() {
        val ytmRaw = auth.ytmAccount.value
        val current = SessionToken(readySpotify(), ytmRaw, ytmRaw?.signedIn?.value == true, auth.state.value)
        if (lastSessionToken == current) return
        synchronized(sessionLock) {
            val prev = lastSessionToken
            if (prev != current) {
                lastSessionToken = current; contextCache.clear(); likedCache.clear()
                if (prev?.spotify != null && prev.spotify !== current.spotify) DesktopLibraryMappers.clearArtistAvatarCache()
            }
        }
    }

    private fun readySpotify(): SpotifyApi? = auth.spotifyApi.value?.takeIf { it.ready.value }
    private fun signedInYtm(): YtmAccount? = auth.ytmAccount.value?.takeIf { it.signedIn.value }
    private fun offlineHomeShelves(): List<DesktopHomeShelf> =
        DesktopLibraryMappers.buildOfflineHomeShelves(localLibrary.value, downloads.items.value)

    private fun publishHomeFeed(snapshot: DesktopHomeFeedSnapshot) {
        _homeFeed.value = snapshot; _homeShelves.value = snapshot.shelves
        _homeLoading.value = snapshot.loading; _homeError.value = snapshot.error
    }

    private inline fun <T> guarded(op: String, fallback: T, block: () -> T): T = try { block() }
    catch (e: CancellationException) { throw e }
    catch (e: Exception) { logger.warn(TAG, "$op failed: ${e.message}", e); fallback }

    private inline fun guardedAction(op: String, block: () -> Unit) {
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { logger.warn(TAG, "$op failed: ${e.message}", e) }
    }

    companion object {
        internal const val CACHE_TTL_MS = 90_000L
        private const val MAX_CACHED_CONTEXTS = 64
        private const val MAX_CACHED_LIKES = 512
        private const val TAG = "DesktopLibraryStore"
        private const val CATALOG_UA = "Revera-Desktop/1.1"
    }
}
