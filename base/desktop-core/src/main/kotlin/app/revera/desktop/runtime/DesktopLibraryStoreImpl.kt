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
import app.myspoti.ytmusic.YtmActions
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopDownloadManager
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.contracts.DesktopHomeShelf
import app.revera.desktop.contracts.DesktopLibraryStore
import app.revera.desktop.contracts.DesktopLocalLibrarySnapshot
import app.revera.desktop.contracts.DesktopLocalMusicScanner
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopPlaylistSummary
import app.revera.desktop.contracts.DesktopSearchSnapshot
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.os.AtomicFileStore
import app.revera.desktop.runtime.DesktopLibraryMappers.toAudioTrack
import app.revera.desktop.runtime.DesktopLibraryMappers.toMediaItem
import app.revera.desktop.runtime.DesktopLibraryMappers.toSummary
import app.revera.desktop.runtime.DesktopLibraryMappers.toYtmMediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.util.Locale

class DesktopLibraryStoreImpl(
    paths: DesktopPaths,
    private val settingsStore: DesktopSettingsStore,
    private val auth: DesktopAuthSession,
    private val localMusic: DesktopLocalMusicScanner,
    private val downloads: DesktopDownloadManager,
    private val logger: DesktopLogger,
    httpClient: OkHttpClient,
) : DesktopLibraryStore {

    @Serializable
    private data class StoredLikedTrack(
        val id: String,
        val uri: String,
        val title: String,
        val artist: String,
        val album: String = "",
        val durationMs: Long = 0L,
        val coverUrl: String? = null,
        val localPath: String? = null,
    )

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val catalogChain = ProviderChain(
        providers = listOf(
            Deezer(HttpFetch(httpClient, CATALOG_UA, paceMs = 150L)),
            ITunes(HttpFetch(httpClient, CATALOG_UA, paceMs = 350L)),
        ),
    )

    private val localLikesFile = File(paths.dataDir, "local-likes.json")
    private val localLikesLock = Any()
    private val localLikedTracks = loadLocalLikes().toMutableMap()

    private val _homeShelves = MutableStateFlow<List<DesktopHomeShelf>>(emptyList())
    override val homeShelves: StateFlow<List<DesktopHomeShelf>> = _homeShelves.asStateFlow()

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

    override suspend fun refreshHome(force: Boolean) {
        _homeLoading.value = true
        _homeError.value = null
        try {
            val spotify = auth.spotifyApi.value
            val ytm = auth.ytmAccount.value
            when {
                spotify != null && spotify.ready.value -> {
                    val feed = spotify.home.feed()
                    _homeShelves.value = feed.shelves.mapIndexedNotNull { idx, shelf ->
                        val items = shelf.items.map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) }
                        if (items.isEmpty()) null
                        else DesktopHomeShelf(
                            id = shelf.uri ?: "spotify-shelf-$idx",
                            title = shelf.title?.ifBlank { null } ?: "Recommended",
                            items = items,
                        )
                    }
                }
                ytm != null && ytm.signedIn.value -> {
                    val page = ytm.home.page()
                    _homeShelves.value = page.shelves.mapIndexedNotNull { idx, shelf ->
                        val items = shelf.items.map { it.toYtmMediaItem() }
                        if (items.isEmpty()) null
                        else DesktopHomeShelf(
                            id = "ytm-shelf-$idx",
                            title = shelf.title.ifBlank { "Listen Again" },
                            items = items,
                        )
                    }
                }
                else -> _homeShelves.value = buildOfflineHomeShelves()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Home refresh failed: ${e.message}", e)
            _homeError.value = e.message ?: "Could not load home feed"
            if (_homeShelves.value.isEmpty()) {
                _homeShelves.value = buildOfflineHomeShelves()
            }
        } finally {
            _homeLoading.value = false
        }
    }

    override suspend fun refreshLibrary(force: Boolean) {
        _libraryLoading.value = true
        try {
            val pinnedSet = settingsStore.current().pinnedPlaylistUris.toSet()
            val spotify = auth.spotifyApi.value
            val ytm = auth.ytmAccount.value
            when {
                spotify != null && spotify.ready.value -> refreshSpotifyLibrary(spotify, force, pinnedSet)
                ytm != null && ytm.signedIn.value -> refreshYtmLibrary(ytm, pinnedSet)
                else -> refreshOfflineLibrary()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Library refresh failed: ${e.message}", e)
        } finally {
            _libraryLoading.value = false
        }
    }

    private suspend fun refreshSpotifyLibrary(
        spotify: app.myspoti.spotify.SpotifyApi,
        force: Boolean,
        pinnedSet: Set<String>,
    ) {
        val mine = runCatching { spotify.playlists.mine(force) }.getOrDefault(emptyList())
        _playlists.value = mine.map { pl -> pl.toSummary(pl.uri in pinnedSet) }
        val liked = runCatching { spotify.library.likedTracks(0, 100).items }.getOrDefault(emptyList())
        _likedTracks.value = liked.map { it.track.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB) }
        _savedAlbums.value = loadSpotifyItems(spotify, LibraryFilter.ALBUMS, MediaKind.ALBUM)
        _savedArtists.value = loadSpotifyItems(spotify, LibraryFilter.ARTISTS, MediaKind.ARTIST)
        _savedPodcasts.value = loadSpotifyItems(spotify, LibraryFilter.PODCASTS, MediaKind.SHOW)
    }

    private suspend fun loadSpotifyItems(
        spotify: app.myspoti.spotify.SpotifyApi,
        filter: LibraryFilter,
        kind: MediaKind,
    ): List<DesktopMediaItem> = runCatching {
        spotify.library.items(filter = filter, limit = 60).items.map { item ->
            DesktopMediaItem(
                uri = item.uri,
                kind = kind,
                title = item.name,
                subtitle = item.subtitle,
                imageUrl = item.images.best(300)?.url,
                source = DesktopTrackSource.SPOTIFY_WEB,
            )
        }
    }.getOrDefault(emptyList())

    private suspend fun refreshYtmLibrary(
        ytm: app.myspoti.ytmusic.YtmAccount,
        pinnedSet: Set<String>,
    ) {
        val mine = runCatching { ytm.library.playlists() }.getOrDefault(emptyList())
        _playlists.value = mine.map { pl -> pl.toSummary(pl.uri in pinnedSet) }
        val liked = runCatching { ytm.library.likedTracks(0, 100).items }.getOrDefault(emptyList())
        _likedTracks.value = liked.map { it.toAudioTrack(DesktopTrackSource.YTMUSIC) }
        _savedAlbums.value = emptyList()
        _savedArtists.value = emptyList()
        _savedPodcasts.value = emptyList()
    }

    private fun refreshOfflineLibrary() {
        _playlists.value = emptyList()
        _savedAlbums.value = localLibrary.value.albums.map { album ->
            DesktopMediaItem(
                uri = "local:album:${album.id}",
                kind = MediaKind.ALBUM,
                title = album.name,
                subtitle = album.artist,
                imageUrl = album.coverTrackPath,
                source = DesktopTrackSource.LOCAL_FILE,
            )
        }
        _savedArtists.value = localLibrary.value.artists.map { artist ->
            DesktopMediaItem(
                uri = "local:artist:${artist.name}",
                kind = MediaKind.ARTIST,
                title = artist.name,
                subtitle = "${artist.trackCount} tracks",
                source = DesktopTrackSource.LOCAL_FILE,
            )
        }
        _savedPodcasts.value = emptyList()
        _likedTracks.value = snapshotLocalLikes()
    }

    override suspend fun search(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            _searchState.value = DesktopSearchSnapshot()
            return
        }
        val localMatches = filterLocalTracks(trimmed)
        _searchState.value = DesktopSearchSnapshot(
            query = trimmed,
            loading = true,
            localTracks = localMatches,
        )
        recordRecentSearch(trimmed)
        try {
            val spotify = auth.spotifyApi.value
            val ytm = auth.ytmAccount.value
            when {
                spotify != null && spotify.ready.value -> {
                    val results = spotify.search.all(trimmed, limit = 20)
                    _searchState.value = DesktopSearchSnapshot(
                        query = trimmed,
                        loading = false,
                        tracks = results.tracks.items.map { it.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB) },
                        albums = results.albums.items.map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) },
                        artists = results.artists.items.map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) },
                        playlists = results.playlists.items.map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) },
                        localTracks = localMatches,
                    )
                }
                ytm != null && ytm.signedIn.value -> {
                    val results = ytm.metadata.all(trimmed, limit = 20)
                    _searchState.value = DesktopSearchSnapshot(
                        query = trimmed,
                        loading = false,
                        tracks = results.tracks.items.map { it.toAudioTrack(DesktopTrackSource.YTMUSIC) },
                        albums = results.albums.items.map { it.toMediaItem(DesktopTrackSource.YTMUSIC) },
                        artists = results.artists.items.map { it.toMediaItem(DesktopTrackSource.YTMUSIC) },
                        playlists = results.playlists.items.map { it.toMediaItem(DesktopTrackSource.YTMUSIC) },
                        localTracks = localMatches,
                    )
                }
                else -> {
                    val results = withContext(Dispatchers.IO) { catalogChain.all(trimmed, limit = 20) }
                    _searchState.value = DesktopSearchSnapshot(
                        query = trimmed,
                        loading = false,
                        tracks = results.tracks.items.map { it.toAudioTrack(DesktopTrackSource.EXTENSION) },
                        albums = results.albums.items.map { it.toMediaItem(DesktopTrackSource.EXTENSION) },
                        artists = results.artists.items.map { it.toMediaItem(DesktopTrackSource.EXTENSION) },
                        playlists = emptyList(),
                        localTracks = localMatches,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "Search failed for '$trimmed': ${e.message}", e)
            _searchState.value = DesktopSearchSnapshot(
                query = trimmed,
                loading = false,
                error = e.message ?: "Search failed",
                localTracks = localMatches,
            )
        }
    }

    override suspend fun loadContext(uri: Uri): DesktopContextPage {
        if (uri.startsWith("local:album:")) {
            val albumId = uri.removePrefix("local:album:")
            val album = localLibrary.value.albums.firstOrNull { it.id == albumId }
                ?: return DesktopContextPage(uri, MediaKind.ALBUM, "Album", error = "Local album not found")
            return DesktopContextPage(
                uri = uri,
                kind = MediaKind.ALBUM,
                title = album.name,
                subtitle = album.artist,
                imageUrl = album.coverTrackPath,
                tracks = album.tracks.map { it.toAudioTrack() },
            )
        }
        if (uri.startsWith("local:artist:")) {
            val artistName = uri.removePrefix("local:artist:")
            val artist = localLibrary.value.artists.firstOrNull { it.name == artistName }
                ?: return DesktopContextPage(uri, MediaKind.ARTIST, artistName, error = "Local artist not found")
            return DesktopContextPage(
                uri = uri,
                kind = MediaKind.ARTIST,
                title = artist.name,
                subtitle = "${artist.albums.size} albums, ${artist.trackCount} tracks",
                tracks = artist.albums.flatMap { it.tracks }.map { it.toAudioTrack() },
                relatedItems = artist.albums.map { al ->
                    DesktopMediaItem(
                        uri = "local:album:${al.id}",
                        kind = MediaKind.ALBUM,
                        title = al.name,
                        subtitle = al.year?.toString() ?: al.artist,
                        imageUrl = al.coverTrackPath,
                        source = DesktopTrackSource.LOCAL_FILE,
                    )
                },
            )
        }

        return try {
            val spotify = auth.spotifyApi.value
            val ytm = auth.ytmAccount.value
            when {
                spotify != null && spotify.ready.value && uri.startsWith("spotify:") ->
                    DesktopLibraryMappers.loadSpotifyContext(spotify, uri)
                ytm != null && uri.startsWith("ytmusic:") ->
                    DesktopLibraryMappers.loadYtmContext(ytm, uri)
                catalogChain.knows(uri) ->
                    DesktopLibraryMappers.loadCatalogContext(catalogChain, uri)
                else -> DesktopContextPage(
                    uri = uri,
                    kind = MediaKind.of(uri),
                    title = uri,
                    error = "Sign in to load remote details for this item",
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(TAG, "loadContext failed for $uri: ${e.message}", e)
            DesktopContextPage(
                uri = uri,
                kind = MediaKind.of(uri),
                title = uri,
                error = e.message ?: "Failed to load details",
            )
        }
    }

    override suspend fun toggleLike(track: DesktopAudioTrack): Boolean {
        val spotify = auth.spotifyApi.value
        val ytm = auth.ytmAccount.value
        return when {
            spotify != null && spotify.ready.value && track.uri.startsWith("spotify:track:") -> {
                val currently = runCatching { spotify.library.contains(listOf(track.uri)).firstOrNull() == true }
                    .getOrDefault(false)
                if (currently) spotify.library.remove(listOf(track.uri))
                else spotify.library.add(listOf(track.uri))
                !currently
            }
            ytm != null && ytm.signedIn.value && track.uri.startsWith("ytmusic:track:") -> {
                val current = runCatching { ytm.actions.rating(track.uri) }.getOrDefault(YtmActions.Rating.INDIFFERENT)
                val next = if (current == YtmActions.Rating.LIKE) YtmActions.Rating.INDIFFERENT else YtmActions.Rating.LIKE
                ytm.actions.rate(track.uri, next)
                next == YtmActions.Rating.LIKE
            }
            else -> toggleLocalLike(track)
        }
    }

    private suspend fun toggleLocalLike(track: DesktopAudioTrack): Boolean {
        val likedNow = synchronized(localLikesLock) {
            if (localLikedTracks.containsKey(track.uri)) {
                localLikedTracks.remove(track.uri)
                false
            } else {
                localLikedTracks[track.uri] = StoredLikedTrack(
                    id = track.id,
                    uri = track.uri,
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    durationMs = track.durationMs,
                    coverUrl = track.coverUrl,
                    localPath = track.localPath,
                )
                true
            }
        }
        persistLocalLikes()
        _likedTracks.value = snapshotLocalLikes()
        return likedNow
    }

    override suspend fun isLiked(uri: Uri): Boolean {
        val spotify = auth.spotifyApi.value
        val ytm = auth.ytmAccount.value
        return when {
            spotify != null && spotify.ready.value && uri.startsWith("spotify:track:") ->
                runCatching { spotify.library.contains(listOf(uri)).firstOrNull() == true }.getOrDefault(false)
            ytm != null && ytm.signedIn.value && uri.startsWith("ytmusic:track:") ->
                runCatching { ytm.actions.ratings.value[uri] == YtmActions.Rating.LIKE }.getOrDefault(false)
            else -> synchronized(localLikesLock) { localLikedTracks.containsKey(uri) }
        }
    }

    override suspend fun togglePinPlaylist(uri: Uri) {
        val updated = settingsStore.update { current ->
            val next = if (uri in current.pinnedPlaylistUris) {
                current.pinnedPlaylistUris.filterNot { it == uri }
            } else {
                current.pinnedPlaylistUris + uri
            }
            current.copy(pinnedPlaylistUris = next)
        }
        val pinnedSet = updated.pinnedPlaylistUris.toSet()
        _playlists.value = _playlists.value.map { it.copy(pinned = it.uri in pinnedSet) }
    }

    override suspend fun scanLocalFolders() {
        val current = settingsStore.current()
        localMusic.scan(current.localMusicDirectories, current.excludedLocalFolders)
        if (auth.spotifyApi.value == null && auth.ytmAccount.value == null) {
            _homeShelves.value = buildOfflineHomeShelves()
        }
    }

    override suspend fun addLocalFolder(path: String) {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return
        settingsStore.update { current ->
            if (trimmed in current.localMusicDirectories) current
            else current.copy(localMusicDirectories = current.localMusicDirectories + trimmed)
        }
        scanLocalFolders()
    }

    override suspend fun removeLocalFolder(path: String) {
        settingsStore.update { current ->
            current.copy(localMusicDirectories = current.localMusicDirectories.filterNot { it == path })
        }
        scanLocalFolders()
    }

    private fun buildOfflineHomeShelves(): List<DesktopHomeShelf> {
        val shelves = ArrayList<DesktopHomeShelf>()
        val albums = localLibrary.value.albums.take(12)
        if (albums.isNotEmpty()) {
            shelves += DesktopHomeShelf(
                id = "local-albums",
                title = "Local Albums",
                items = albums.map { al ->
                    DesktopMediaItem(
                        uri = "local:album:${al.id}",
                        kind = MediaKind.ALBUM,
                        title = al.name,
                        subtitle = al.artist,
                        imageUrl = al.coverTrackPath,
                        source = DesktopTrackSource.LOCAL_FILE,
                    )
                },
            )
        }
        val completed = downloads.items.value
            .filter { it.state == DesktopDownloadState.COMPLETED && !it.outputPath.isNullOrBlank() }
            .take(12)
        if (completed.isNotEmpty()) {
            shelves += DesktopHomeShelf(
                id = "offline-downloads",
                title = "Downloaded Tracks",
                items = completed.map { item ->
                    DesktopMediaItem(
                        uri = item.uri,
                        kind = MediaKind.TRACK,
                        title = item.title,
                        subtitle = item.artist,
                        imageUrl = item.coverUrl,
                        durationMs = item.durationMs,
                        source = DesktopTrackSource.DOWNLOAD,
                    )
                },
            )
        }
        return shelves
    }

    private fun filterLocalTracks(query: String) =
        localLibrary.value.tracks.filter { track ->
            val q = query.lowercase(Locale.ROOT)
            track.title.lowercase(Locale.ROOT).contains(q) ||
                track.artist.lowercase(Locale.ROOT).contains(q) ||
                track.album.lowercase(Locale.ROOT).contains(q)
        }

    private suspend fun recordRecentSearch(query: String) {
        settingsStore.update { current ->
            val updated = (listOf(query) + current.recentSearches.filterNot { it.equals(query, ignoreCase = true) })
                .take(MAX_RECENT_SEARCHES)
            current.copy(recentSearches = updated)
        }
    }

    private fun loadLocalLikes(): Map<String, StoredLikedTrack> {
        if (!localLikesFile.isFile) return emptyMap()
        return runCatching {
            json.decodeFromString<List<StoredLikedTrack>>(localLikesFile.readText(Charsets.UTF_8))
                .associateBy { it.uri }
        }.getOrDefault(emptyMap())
    }

    private suspend fun persistLocalLikes() {
        val snapshot = synchronized(localLikesLock) { localLikedTracks.values.toList() }
        withContext(Dispatchers.IO) {
            runCatching { AtomicFileStore.writeTextAtomically(localLikesFile, json.encodeToString(snapshot)) }
        }
    }

    private fun snapshotLocalLikes(): List<DesktopAudioTrack> = synchronized(localLikesLock) {
        localLikedTracks.values.map { s ->
            DesktopAudioTrack(
                id = s.id,
                uri = s.uri,
                title = s.title,
                artist = s.artist,
                album = s.album,
                durationMs = s.durationMs,
                coverUrl = s.coverUrl,
                source = if (s.localPath != null) DesktopTrackSource.LOCAL_FILE else DesktopTrackSource.EXTENSION,
                localPath = s.localPath,
            )
        }
    }

    companion object {
        private const val TAG = "DesktopLibraryStore"
        private const val CATALOG_UA = "Revera-Desktop/1.1"
        private const val MAX_RECENT_SEARCHES = 12
    }
}
