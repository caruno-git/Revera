/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.LibraryFilter
import app.myspoti.api.MediaKind
import app.myspoti.api.Page
import app.myspoti.api.SavedTrack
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
import app.revera.desktop.contracts.DesktopArtistDiscographyPage
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopDownloadManager
import app.revera.desktop.contracts.DesktopHomeShelf
import app.revera.desktop.contracts.DesktopLibraryStore
import app.revera.desktop.contracts.DesktopLocalMusicScanner
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopRecapRange
import app.revera.desktop.contracts.DesktopSearchSnapshot
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackCredits
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.contracts.DesktopWhatsNewFilter
import app.revera.desktop.runtime.DesktopLibraryMappers.LIKED_SONGS_URI
import app.revera.desktop.runtime.DesktopLibraryMappers.toAudioTrack
import app.revera.desktop.runtime.DesktopLibraryMappers.toSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.Closeable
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
) : DesktopLibraryStore, Closeable {

    private data class SessionToken(
        val spotify: SpotifyApi?,
        val ytm: YtmAccount?,
        val ytmSignedIn: Boolean,
        val authState: DesktopAuthState,
    )

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val catalogChain = ProviderChain(
        listOf(
            Deezer(HttpFetch(httpClient, CATALOG_UA, 150L)),
            ITunes(HttpFetch(httpClient, CATALOG_UA, 350L)),
        ),
    )
    private val localLikesStore = DesktopLocalLikesStore(File(paths.dataDir, "local-likes.json"), json, logger)
    private val playHistoryStore = DesktopLocalPlayHistoryStore(File(paths.dataDir, "play-history.json"), json, logger)
    private val cacheScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val contextCache = TimedLruFlightCache<DesktopContextPage>(MAX_CACHED_CONTEXTS, CACHE_TTL_MS, clockMs, cacheScope)
    private val discographyCache = TimedLruFlightCache<DesktopArtistDiscographyPage>(MAX_CACHED_CONTEXTS, CACHE_TTL_MS, clockMs, cacheScope)
    private val likedCache = TimedLruFlightCache<Boolean>(MAX_CACHED_LIKES, CACHE_TTL_MS, clockMs, cacheScope)
    private val sessionLock = Any()
    private val searchGeneration = AtomicLong(0L)

    @Volatile
    private var lastSessionToken: SessionToken? = null

    private val playlistController = DesktopLibraryPlaylistController(
        settingsStore = settingsStore,
        logger = logger,
        contextCache = contextCache,
        likedCache = likedCache,
        ensureSessionCoherence = ::ensureSessionCoherence,
        readySpotify = ::readySpotify,
        normalizeContextUri = ::normalizeContextUri,
    )
    private val discoveryController = DesktopLibraryDiscoveryController(
        settingsStore = settingsStore,
        playHistoryStore = playHistoryStore,
        logger = logger,
        ensureSessionCoherence = ::ensureSessionCoherence,
        readySpotify = ::readySpotify,
        signedInYtm = ::signedInYtm,
        offlineHomeShelves = ::offlineHomeShelves,
    )

    private val _likedTracks = MutableStateFlow<List<DesktopAudioTrack>>(emptyList())
    private val likedTracksController = DesktopLikedTracksController(
        scope = cacheScope,
        likedTracksFlow = _likedTracks,
        likedCache = likedCache,
        contextCache = contextCache,
        readySpotify = ::readySpotify,
        logger = logger,
    )
    private val _savedAlbums = MutableStateFlow<List<DesktopMediaItem>>(emptyList())
    private val _savedArtists = MutableStateFlow<List<DesktopMediaItem>>(emptyList())
    private val _savedPodcasts = MutableStateFlow<List<DesktopMediaItem>>(emptyList())
    private val _libraryLoading = MutableStateFlow(false)
    private val _searchState = MutableStateFlow(DesktopSearchSnapshot())

    override val homeShelves = discoveryController.homeShelves
    override val homeFeed = discoveryController.homeFeed
    override val homeLoading = discoveryController.homeLoading
    override val homeError = discoveryController.homeError
    override val playlists = playlistController.playlists
    override val likedTracks = _likedTracks.asStateFlow()
    override val savedAlbums = _savedAlbums.asStateFlow()
    override val savedArtists = _savedArtists.asStateFlow()
    override val savedPodcasts = _savedPodcasts.asStateFlow()
    override val libraryLoading = _libraryLoading.asStateFlow()
    override val searchState = _searchState.asStateFlow()
    override val localLibrary = localMusic.snapshot
    override val recentSearchItems = discoveryController.recentSearchItems
    override val categories = discoveryController.categories
    override val whatsNew = discoveryController.whatsNew
    override val recents = discoveryController.recents
    override val friendActivity = discoveryController.friendActivity
    override val recap = discoveryController.recap

    override suspend fun refreshHome(force: Boolean) = discoveryController.refreshHome()
    override suspend fun selectHomeFacet(facet: String) = discoveryController.selectHomeFacet(facet)
    override suspend fun refreshCategories() = discoveryController.refreshCategories()
    override suspend fun loadCategory(uri: Uri, title: String): DesktopContextPage =
        discoveryController.loadCategory(uri, title)
    override suspend fun refreshWhatsNew(filter: DesktopWhatsNewFilter) = discoveryController.refreshWhatsNew(filter)
    override suspend fun refreshRecents() = discoveryController.refreshRecents()
    override suspend fun refreshFriendActivity() = discoveryController.refreshFriendActivity()
    override suspend fun refreshRecentSearches() = discoveryController.refreshRecentSearches()
    override suspend fun clearRecentSearches() = discoveryController.clearRecentSearches()
    override suspend fun refreshRecap(range: DesktopRecapRange) = discoveryController.refreshRecap(range)
    override suspend fun recordLocalPlay(track: DesktopAudioTrack) = discoveryController.recordLocalPlay(track)

    override suspend fun togglePinPlaylist(uri: Uri) = playlistController.togglePinPlaylist(uri)
    override suspend fun createPlaylist(name: String): Uri? = playlistController.createPlaylist(name)
    override suspend fun renamePlaylist(uri: Uri, name: String) = playlistController.renamePlaylist(uri, name)
    override suspend fun updatePlaylistDetails(uri: Uri, name: String, description: String) =
        playlistController.updatePlaylistDetails(uri, name, description)
    override suspend fun setPlaylistCover(uri: Uri, jpegBytes: ByteArray?) =
        playlistController.setPlaylistCover(uri, jpegBytes)
    override suspend fun setPlaylistPublic(uri: Uri, isPublic: Boolean) =
        playlistController.setPlaylistPublic(uri, isPublic)
    override suspend fun setPlaylistPublished(uri: Uri, published: Boolean) =
        playlistController.setPlaylistPublished(uri, published)
    override suspend fun createPlaylistInviteLink(uri: Uri): String? =
        playlistController.createPlaylistInviteLink(uri)
    override suspend fun deletePlaylist(uri: Uri) = playlistController.deletePlaylist(uri)
    override suspend fun addTrackToPlaylist(playlistUri: Uri, trackUri: Uri) =
        playlistController.addTrackToPlaylist(playlistUri, trackUri)
    override suspend fun removeTrackFromPlaylist(playlistUri: Uri, trackUid: String) =
        playlistController.removeTrackFromPlaylist(playlistUri, trackUid)

    override suspend fun refreshLibrary(force: Boolean) {
        ensureSessionCoherence()
        if (force) {
            contextCache.clear()
            discographyCache.clear()
            likedCache.clear()
        }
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

    override suspend fun search(query: String) {
        val trimmed = query.trim()
        val generation = searchGeneration.incrementAndGet()
        if (trimmed.isEmpty()) {
            _searchState.value = DesktopSearchSnapshot()
            return
        }
        val localMatches = DesktopLibraryMappers.filterLocalTracks(localLibrary.value, trimmed)
        // Keep previous results on screen while the next keystroke's results load.
        _searchState.value = _searchState.value.copy(
            query = trimmed,
            loading = true,
            error = null,
            localTracks = localMatches,
        )
        try {
            val result = DesktopLibraryRemoteLoaders.searchRemote(
                readySpotify(),
                signedInYtm(),
                catalogChain,
                trimmed,
                settingsStore.current().hidePodcasts,
                localMatches,
            )
            if (generation == searchGeneration.get()) _searchState.value = result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Search failed for '$trimmed': ${e.message}", e)
            if (generation == searchGeneration.get()) {
                _searchState.value = DesktopSearchSnapshot(
                    query = trimmed,
                    loading = false,
                    error = e.message ?: "Search failed",
                    localTracks = localMatches,
                )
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
                uri = LIKED_SONGS_URI,
                kind = MediaKind.COLLECTION,
                title = "Liked Songs",
                subtitle = "${_likedTracks.value.size} liked tracks",
                tracks = _likedTracks.value,
                saved = true,
            )
        }
        return contextCache.getOrLoad(key = key, shouldCache = { it.error == null }) {
            try {
                when {
                    spotify != null && key.startsWith("spotify:") ->
                        DesktopLibraryRemoteLoaders.loadSpotifyContext(spotify, key) {
                            checkSpotifySavedCached(spotify, it)
                        }.also { loaded ->
                            if (key == LIKED_SONGS_URI && loaded.error == null && readySpotify() === spotify) {
                                likedTracksController.cancelBackfill()
                                likedTracksController.publishMerged(loaded.tracks)
                            }
                        }
                    ytm != null && key.startsWith("ytmusic:") ->
                        DesktopLibraryRemoteLoaders.loadYtmContext(ytm, key)
                    catalogChain.knows(key) ->
                        DesktopLibraryRemoteLoaders.loadCatalogContext(catalogChain, key)
                    else -> DesktopContextPage(
                        uri = key,
                        kind = MediaKind.of(key),
                        title = key,
                        error = "Sign in to load remote details for this item",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(TAG, "loadContext failed for $key: ${e.message}", e)
                DesktopContextPage(key, MediaKind.of(key), key, error = e.message ?: "Failed to load details")
            }
        }
    }

    override suspend fun loadArtistDiscography(artistUri: Uri): DesktopArtistDiscographyPage {
        ensureSessionCoherence()
        DesktopArtistDiscographyLoader.loadLocalDiscography(localLibrary.value, artistUri)?.let { return it }
        val key = normalizeContextUri(artistUri)
        return discographyCache.getOrLoad(key = key, shouldCache = { it.error == null }) {
            try {
                DesktopArtistDiscographyLoader.resolveDiscography(readySpotify(), auth.ytmAccount.value, catalogChain, key)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(TAG, "loadArtistDiscography failed for $key: ${e.message}", e)
                DesktopArtistDiscographyPage(key, "", error = e.message ?: "Failed to load discography")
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
                likedCache.put(key, liked)
                contextCache.invalidate(LIKED_SONGS_URI)
                contextCache.invalidate(key)
                return liked
            }
        }
        likedCache.put(key, likedNow)
        updateLikedTracksSnapshot(track, key, likedNow)
        contextCache.invalidate(LIKED_SONGS_URI)
        contextCache.invalidate(key)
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
                likedCache.peek(key)
                    ?: ytm.actions.ratings.value[key]?.let { it == YtmActions.Rating.LIKE }
                    ?: _likedTracks.value.any { canonicalUri(it.uri) == key }
            else -> localLikesStore.isLiked(key)
        }
    }

    override suspend fun scanLocalFolders() {
        val current = settingsStore.current()
        localMusic.scan(current.localMusicDirectories, current.excludedLocalFolders)
        discoveryController.onLocalFoldersScanned()
    }

    override suspend fun addLocalFolder(path: String) {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return
        settingsStore.update { cur ->
            if (trimmed in cur.localMusicDirectories) cur
            else cur.copy(localMusicDirectories = cur.localMusicDirectories + trimmed)
        }
        scanLocalFolders()
    }

    override suspend fun removeLocalFolder(path: String) {
        settingsStore.update { cur -> cur.copy(localMusicDirectories = cur.localMusicDirectories.filterNot { it == path }) }
        scanLocalFolders()
    }

    override suspend fun toggleFollowContext(uri: Uri, kind: MediaKind): Boolean {
        ensureSessionCoherence()
        val spotify = readySpotify() ?: return false
        if (!uri.startsWith("spotify:")) return false
        val key = normalizeContextUri(uri)
        return guarded("toggleFollowContext", false) {
            val followed = DesktopLibraryExtras.toggleSpotifyFollowContext(spotify, key, kind) {
                checkSpotifySavedCached(spotify, it)
            }
            likedCache.put(key, followed)
            contextCache.invalidate(key)
            if (key.startsWith("spotify:track:")) contextCache.invalidate(LIKED_SONGS_URI)
            if (kind == MediaKind.PLAYLIST || key.contains(":playlist:")) {
                playlistController.refreshMyPlaylists(spotify)
            }
            followed
        }
    }

    override suspend fun startRadioFrom(seedUri: Uri): DesktopContextPage? =
        readySpotify()?.takeIf { seedUri.startsWith("spotify:") }?.let { sp ->
            guarded("startRadioFrom", null) { DesktopLibraryExtras.startSpotifyRadio(sp, seedUri) }
        }

    override suspend fun loadTrackCredits(trackUri: Uri): DesktopTrackCredits? =
        readySpotify()?.takeIf { trackUri.startsWith("spotify:track:") }?.let { sp ->
            guarded("loadTrackCredits", null) { DesktopLibraryExtras.fetchSpotifyTrackCredits(sp, trackUri) }
        }

    override fun close() {
        likedTracksController.cancelBackfill()
        contextCache.clear()
        discographyCache.clear()
        likedCache.clear()
        cacheScope.cancel()
    }

    private suspend fun refreshSpotifyLibrary(spotify: SpotifyApi, force: Boolean, pinned: Set<String>) = coroutineScope {
        likedTracksController.resetMutationsAndCancel()
        val gate = Semaphore(2)
        val mineD = async { gate.withPermit { guarded("Load Spotify playlists", emptyList()) { spotify.playlists.mine(force) } } }
        val coversD = async {
            gate.withPermit {
                guarded("Load playlist covers", emptyMap()) {
                    DesktopLibraryRemoteLoaders.fetchAllIndexedPages(
                        pageSize = 80,
                        maxItems = DesktopLibraryRemoteLoaders.MAX_PAGINATED_LIBRARY_ITEMS,
                    ) { offset, limit ->
                        spotify.library.items(filter = LibraryFilter.PLAYLISTS, offset = offset, limit = limit)
                    }.first.mapNotNull { item ->
                        item.images.best(640)?.url
                            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                            ?.let { canonicalUri(item.uri) to it }
                    }.toMap()
                }
            }
        }
        val likedFirstPageD = async {
            gate.withPermit {
                guarded<Page<SavedTrack>?>("Load liked tracks", null) {
                    spotify.library.likedTracks(0, DesktopLibraryRemoteLoaders.SPOTIFY_TRACK_PAGE_SIZE)
                }
            }
        }
        val albumsD = async { gate.withPermit { loadSpotifyItems(spotify, LibraryFilter.ALBUMS, MediaKind.ALBUM) } }
        val artistsD = async { gate.withPermit { loadSpotifyItems(spotify, LibraryFilter.ARTISTS, MediaKind.ARTIST) } }
        val podcastsD = async { gate.withPermit { loadSpotifyItems(spotify, LibraryFilter.PODCASTS, MediaKind.SHOW) } }
        val libraryPlaylistCovers = coversD.await()
        playlistController.setPlaylists(
            mineD.await().map { pl ->
                val summary = pl.toSummary(pl.uri in pinned)
                val cov = libraryPlaylistCovers[canonicalUri(pl.uri)]
                val hasHttp = !summary.imageUrl.isNullOrBlank() &&
                    (summary.imageUrl.startsWith("http://") || summary.imageUrl.startsWith("https://"))
                if (!cov.isNullOrBlank() && !hasHttp) summary.copy(imageUrl = cov) else summary
            },
        )
        val firstLikedPage = likedFirstPageD.await()
        val initialTracks = firstLikedPage?.items.orEmpty()
            .map { it.track.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB).copy(addedAt = it.addedAt) }
        likedTracksController.publishMerged(initialTracks)
        _savedAlbums.value = albumsD.await()
        _savedArtists.value = artistsD.await()
        _savedPodcasts.value = podcastsD.await()
        if (firstLikedPage != null) {
            likedTracksController.startSpotifyBackfill(spotify, firstLikedPage)
        }
    }

    private suspend fun loadSpotifyItems(
        spotify: SpotifyApi,
        filter: LibraryFilter,
        kind: MediaKind,
    ): List<DesktopMediaItem> = guarded("Load library $filter", emptyList()) {
        DesktopLibraryRemoteLoaders.fetchAllIndexedPages(
            pageSize = 60,
            maxItems = DesktopLibraryRemoteLoaders.MAX_PAGINATED_LIBRARY_ITEMS,
        ) { offset, limit ->
            spotify.library.items(filter = filter, offset = offset, limit = limit)
        }.first.map { item ->
            DesktopMediaItem(
                uri = item.uri,
                kind = kind,
                title = item.name,
                subtitle = item.subtitle,
                imageUrl = item.images.best(640)?.url,
                source = DesktopTrackSource.SPOTIFY_WEB,
            )
        }
    }

    private suspend fun refreshYtmLibrary(ytm: YtmAccount, pinned: Set<String>) = coroutineScope {
        likedTracksController.cancelBackfill()
        val playlistsD = async { guarded("Load YTM playlists", emptyList()) { ytm.library.playlists() } }
        val likedD = async {
            guarded("Load YTM liked tracks", emptyList()) {
                DesktopLibraryRemoteLoaders.fetchAllSequentialPages { offset, limit ->
                    ytm.library.likedTracks(offset, limit)
                }.first
            }
        }
        playlistController.setPlaylists(playlistsD.await().map { it.toSummary(it.uri in pinned) })
        val tracks = likedD.await().map { it.toAudioTrack(DesktopTrackSource.YTMUSIC) }
        _likedTracks.value = tracks
        tracks.forEach { likedCache.put(canonicalUri(it.uri), true) }
        _savedAlbums.value = emptyList()
        _savedArtists.value = emptyList()
        _savedPodcasts.value = emptyList()
    }

    private fun refreshOfflineLibrary() {
        val (albums, artists) = DesktopLibraryMappers.mapOfflineLibrary(localLibrary.value)
        playlistController.setPlaylists(emptyList())
        _savedAlbums.value = albums
        _savedArtists.value = artists
        _savedPodcasts.value = emptyList()
        _likedTracks.value = localLikesStore.snapshot()
    }

    private suspend fun checkSpotifySavedCached(spotify: SpotifyApi, uri: Uri): Boolean {
        val key = canonicalUri(uri)
        return likedCache.getOrLoadWithPolicy(key) {
            try {
                (spotify.library.contains(listOf(key)).firstOrNull() == true) to true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.debug(TAG, "library.contains failed for $key: ${e.message}")
                false to false
            }
        }
    }

    private fun updateLikedTracksSnapshot(track: DesktopAudioTrack, key: Uri, likedNow: Boolean) =
        likedTracksController.recordLocalMutation(track, key, likedNow)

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
                lastSessionToken = current
                likedTracksController.resetMutationsAndCancel()
                contextCache.clear()
                discographyCache.clear()
                likedCache.clear()
                if (prev?.spotify != null && prev.spotify !== current.spotify) {
                    DesktopLibraryMappers.clearArtistAvatarCache()
                }
            }
        }
    }

    private fun readySpotify(): SpotifyApi? = auth.spotifyApi.value?.takeIf { it.ready.value }
    private fun signedInYtm(): YtmAccount? = auth.ytmAccount.value?.takeIf { it.signedIn.value }
    private fun offlineHomeShelves(): List<DesktopHomeShelf> =
        DesktopLibraryMappers.buildOfflineHomeShelves(localLibrary.value, downloads.items.value)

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
        internal const val CACHE_TTL_MS = 90_000L
        private const val MAX_CACHED_CONTEXTS = 64
        private const val MAX_CACHED_LIKES = 25_000
        private const val TAG = "DesktopLibraryStore"
        private const val CATALOG_UA = "Revera-Desktop/1.1"
    }
}
