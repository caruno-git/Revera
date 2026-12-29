package com.music.spotui.data.api

import android.content.Context
import app.myspoti.api.MyspotiApi
import app.myspoti.api.Track
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SearchResults
import com.music.spotui.data.entity.ShowPage
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Graph
import com.music.spotui.di.YtmRuntime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import java.util.concurrent.ConcurrentHashMap

/**
 * The UI's data source, over [MyspotiApi]. Keeps the `Flow<Response<...>>` contract the
 * ViewModels use; every call maps the API's models to the UI's ones.
 */
class Api constructor(
    context: Context = Graph.app,
) {
    private val common = ApiCommon(context)
    private val homeApi = ApiHome(common)
    private val libraryApi = ApiLibrary(common)
    private val searchApi = ApiSearch(common)
    private val artistApi = ApiArtist(common)
    private val playlistApi = ApiPlaylist(common)
    private val showApi = ApiShow(common)

    /** Process-level caches: screens show the last result at once, then refresh. */
    companion object HomeCache {
        /** Releases loaded for an artist page, at most. */
        const val DISCOGRAPHY_MAX = 300

        /** Sentinel id for the pinned "Liked Songs" library entry. */
        const val LIKED_SONGS_ID = "liked-songs"

        /** The Liked Songs artwork, as the library and the home shortcuts draw it. */
        const val LIKED_COVER = "https://misc.scdn.co/liked-songs/liked-songs-640.png"

        /** The "Local Files" folder pinned under Liked Songs in the library (not a Spotify item). */
        const val LOCAL_FILES_ID = "local-files"

        /** "Downloaded" (songs kept for offline listening), pinned under Local Files. */
        const val DOWNLOADS_ID = "downloads"

        /** "Your Episodes" (saved podcast episodes). */
        const val EPISODES_ID = "your-episodes"

        /** Prefix of the library id of a followed show in the Podcasts chip (a plain show id otherwise). */
        const val SHOW_PREFIX = "show:"

        /** "New episodes" (unplayed episodes of the followed shows), first of the Podcasts chip's shows. */
        const val NEW_EPISODES_ID = "new-episodes"

        @Volatile var newEpisodes: Pair<Long, List<SongsModel>>? = null

        /** Pages of 50 asked for a show's episodes / chapters, at most (500 rows). */
        const val MAX_EPISODE_PAGES = 10

        @Volatile var albums: List<AlbumsModel>? = null
        @Volatile var artists: List<ArtistsModel>? = null
        @Volatile var home: HomeFeedModel? = null
        val facets = ConcurrentHashMap<String, HomeFeedModel>()
        @Volatile var library: List<LibraryEntry>? = null

        /** Library as shown by the Library screen (root level, folders closed). */
        @Volatile var libraryRoot: List<LibraryEntry>? = null

        /** Contents of the library folders opened so far, by folder uri. */
        val folders = ConcurrentHashMap<String, List<LibraryEntry>>()

        /** A playlist's songs were changed from the app: the next page of it reads them again. */
        fun invalidatePlaylist(playlistId: String) = ApiPlaylistFresh.drop("spotify:playlist:$playlistId")

        /** Drop all cached feeds (e.g. on logout / account switch). */
        fun clear() {
            ApiPlaylistFresh.drop(null)
            albums = null
            artists = null
            home = null
            library = null
            libraryRoot = null
            folders.clear()
            newEpisodes = null
            facets.clear()
            LikedCache.tracks = null
            ApiArtistCache.map.clear()
            ScreenCache.clear()
        }
    }

    object LikedCache {
        @Volatile var tracks: List<SongsModel>? = null
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        @Volatile private var loading: Deferred<List<SongsModel>?>? = null

        /**
         * All liked songs, loaded once for the whole app (not again by every screen that needs
         * them, nor started over when that screen closes before the end).
         */
        @Synchronized
        fun loadOnce(): Deferred<List<SongsModel>?> {
            if (YtmRuntime.chosen) return CompletableDeferred(value = null)
            tracks?.let { return CompletableDeferred(it) }
            loading?.takeIf { it.isActive }?.let { return it }
            return scope.async {
                apiCatching {
                    Graph.api.getLikedPage().first { it is Response.Success && it.data.complete || it is Response.Error }
                        .let { (it as? Response.Success)?.data?.tracks }
                }.getOrNull()?.also { if (tracks == null) tracks = it }
            }.also { loading = it }
        }

        /** True when [head] ends inside [known] (or is the whole list), so [merge] loses nothing. */
        fun reaches(head: List<SongsModel>, known: List<SongsModel>): Boolean {
            if (head.size < 50) return true
            val last = head.last().spotifyTrackId
            return known.any { it.spotifyTrackId == last }
        }

        /**
         * [head] (the newest liked songs, from Spotify) then the rest of [known] after them.
         * A song unliked inside the head's span is gone from it, so it goes from the list too.
         */
        fun merge(head: List<SongsModel>, known: List<SongsModel>): List<SongsModel> {
            val ids = head.mapTo(HashSet()) { it.spotifyTrackId }
            val lastHead = head.lastOrNull()?.spotifyTrackId
            // What came after the head's last song in the old list is older: kept as it was.
            val tailStart = known.indexOfFirst { it.spotifyTrackId == lastHead }.let { if (it < 0) known.size else it + 1 }
            val tail = if (head.size < 50) emptyList() else known.drop(tailStart).filterNot { it.spotifyTrackId in ids }
            return head + tail
        }
    }

    // ── Mapping ──

    fun songOf(t: Track): SongsModel = common.songOf(t)

    // ── Home, radio, categories, account, and Canvas ──

    suspend fun newReleases(): List<AlbumsModel> = homeApi.newReleases()

    suspend fun getHomeFeed(facet: String = ""): Flow<Response<HomeFeedModel>> = homeApi.getHomeFeed(facet)

    suspend fun getMoreHome(token: String): Flow<Response<HomeFeedModel>> = homeApi.getMoreHome(token)

    suspend fun getRecommendations(seedTrackIds: List<String>): List<SongsModel> =
        homeApi.getRecommendations(seedTrackIds)

    suspend fun radioPlaylistId(seedUri: String): String? = homeApi.radioPlaylistId(seedUri)

    suspend fun getCategoryPlaylists(genre: String): Flow<Response<List<LibraryEntry>>> =
        homeApi.getCategoryPlaylists(genre)

    suspend fun getCanvasUrl(trackId: String): String? = homeApi.getCanvasUrl(trackId)

    fun knownCanvas(trackId: String): Result<String?>? = homeApi.knownCanvas(trackId)

    suspend fun getAccount(): Flow<Response<AccountModel>> = homeApi.getAccount()

    // ── Search ──

    suspend fun searchTracks(query: String): Flow<Response<List<SongsModel>>> = searchApi.searchTracks(query)

    suspend fun searchEverything(query: String): Flow<Response<SearchResults>> = searchApi.searchEverything(query)

    suspend fun resolveAlbumId(albumName: String, artist: String = ""): String? =
        searchApi.resolveAlbumId(albumName, artist)

    // ── Podcasts and audiobooks ──

    suspend fun getFollowedShows(): List<LibraryEntry> = showApi.getFollowedShows()

    suspend fun followedShows(): Result<List<LibraryEntry>> = showApi.followedShows()

    suspend fun getNewEpisodes(): List<SongsModel> = showApi.getNewEpisodes()

    suspend fun getShowEpisodes(showId: String): Flow<Response<List<SongsModel>>> = showApi.getShowEpisodes(showId)

    suspend fun getShowPage(showId: String): Flow<Response<ShowPage>> = showApi.getShowPage(showId)

    suspend fun getEpisode(episodeId: String): SongsModel? = showApi.getEpisode(episodeId)

    suspend fun setEpisodePlayed(episodeUri: String, played: Boolean) = showApi.setEpisodePlayed(episodeUri, played)

    suspend fun finishedEpisodes(): Set<String> = showApi.finishedEpisodes()

    suspend fun getSavedEpisodes(): List<SongsModel> = showApi.getSavedEpisodes()

    suspend fun latestEpisodeDate(showId: String): String = showApi.latestEpisodeDate(showId)

    // ── Artists ──

    suspend fun getArtistOverview(artistName: String, knownArtistId: String = ""): Flow<Response<ArtistOverviewModel>> =
        artistApi.getArtistOverview(artistName, knownArtistId)

    // ── Albums and playlists ──

    suspend fun getAlbumPage(asked: String, stored: Boolean = true): Flow<Response<ContextPageModel>> =
        playlistApi.getAlbumPage(asked, stored)

    suspend fun getPlaylistPage(playlistId: String, force: Boolean = false): Flow<Response<ContextPageModel>> =
        playlistApi.getPlaylistPage(playlistId, force)

    // ── Library and Liked Songs ──

    suspend fun getFollowedArtists(): List<ArtistsModel> = libraryApi.getFollowedArtists()

    suspend fun getLikedByArtistPage(artistId: String, artistName: String): Flow<Response<ContextPageModel>> =
        libraryApi.getLikedByArtistPage(artistId, artistName)

    suspend fun getLikedPage(full: Boolean = false): Flow<Response<ContextPageModel>> =
        libraryApi.getLikedPage(full)

    suspend fun mergeLikedHead(): List<SongsModel>? = libraryApi.mergeLikedHead()

    suspend fun getLibrary(): Flow<Response<List<LibraryEntry>>> = libraryApi.getLibrary()

    suspend fun getLibraryRoot(): Flow<Response<List<LibraryEntry>>> = libraryApi.getLibraryRoot()

    suspend fun getLibraryFolder(folderUri: String): Flow<Response<List<LibraryEntry>>> =
        libraryApi.getLibraryFolder(folderUri)
}
