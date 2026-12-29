package com.music.spotui.data.api

import android.util.Log
import app.myspoti.api.LibraryFilter
import app.myspoti.api.LibraryItem
import app.myspoti.api.MediaKind
import app.myspoti.api.Page
import app.myspoti.api.SavedTrack
import app.myspoti.engine.R
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.extensions.ProviderExtensions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/**
 * Library root, library folders, followed artists, and Liked Songs paging and incremental merging.
 */
internal class ApiLibrary(
    private val common: ApiCommon,
) {
    private val likedPageSize = 50

    /** Artists the user follows (library "Artists" filter). */
    suspend fun getFollowedArtists(): List<ArtistsModel> {
        if (common.ytmChosen) return emptyList()
        if (!common.ready()) return emptyList()
        val out = ArrayList<ArtistsModel>()
        var offset = 0
        while (true) {
            val page = apiCatching {
                common.api.library.items(filter = LibraryFilter.ARTISTS, offset = offset, limit = 50)
            }.getOrNull() ?: break
            page.items.filter { it.kind == MediaKind.ARTIST }.forEach {
                out += ArtistsModel(it.name, common.cover(it.images), it.uri.substringAfterLast(':'), it.addedAt.orEmpty())
            }
            offset = page.nextOffset ?: break
        }
        return out
    }

    /**
     * The user's liked songs by one artist, as their own page (Spotify's "Liked Songs" row on an
     * artist page). They play inside Liked Songs, in this list's order, so only they play.
     */
    fun getLikedByArtistPage(artistId: String, artistName: String): Flow<Response<ContextPageModel>> = flow {
        emit(Response.Loading())
        val all = Api.LikedCache.tracks ?: Api.LikedCache.loadOnce().await()
            ?: run {
                emit(Response.Error(common.context.getString(R.string.page_load_failed)))
                return@flow
            }
        val songs = all.filter { s ->
            if (s.artistIds.isNotEmpty()) artistId in s.artistIds
            else artistName.isNotBlank() && s.singer.split(", ").any { it.equals(artistName, ignoreCase = true) }
        }
        emit(
            Response.Success(
                ContextPageModel(
                    uri = "spotify:collection:tracks",
                    type = "liked-artist",
                    name = common.context.getString(R.string.artist_liked_songs),
                    coverUri = "",
                    ownerName = ProfileCache.name.orEmpty(),
                    ownerAvatar = ProfileCache.imageUrl.orEmpty(),
                    metaLine = common.context.resources.getQuantityString(
                        R.plurals.artist_liked_songs_count,
                        songs.size,
                        songs.size,
                        artistName,
                    ),
                    tracks = songs,
                    complete = true,
                ),
            ),
        )
    }

    /**
     * Liked Songs as a page: cached list shown instantly, then refreshed. A list read in full less
     * than [API_LIKED_FULL_MS] ago only has its newest page read again (the hearts of this account
     * and a like or unlike anywhere else land there); after that, with no list on storage, or
     * with [full] (a pull-to-refresh), every page is read.
     */
    fun getLikedPage(full: Boolean = false): Flow<Response<ContextPageModel>> = flow {
        ProviderExtensions.active()?.let { info ->
            ProviderExtensions.contextFlow(info, "liked", "${info.spec.key}:playlist:liked", "liked").collect { emit(it) }
            return@flow
        }
        if (common.ytmChosen) {
            YtmScreens.liked().collect { emit(it) }
            return@flow
        }
        fun page(tracks: List<SongsModel>, complete: Boolean) = ContextPageModel(
            uri = "spotify:collection:tracks",
            type = "liked",
            name = common.context.getString(R.string.collection_liked_songs_title),
            coverUri = "",
            ownerName = ProfileCache.name.orEmpty(),
            ownerAvatar = ProfileCache.imageUrl.orEmpty(),
            metaLine = common.context.resources.getQuantityString(
                R.plurals.liked_songs_header_metadata_text,
                tracks.size,
                tracks.size,
            ),
            tracks = tracks,
            complete = complete,
        )
        if (Api.LikedCache.tracks == null) {
            Api.LikedCache.tracks = withContext(Dispatchers.IO) { ScreenCache.liked.read() }
        }
        Api.LikedCache.tracks?.let { emit(Response.Success(page(it, true))) } ?: emit(Response.Loading())
        if (!common.ready()) {
            if (Api.LikedCache.tracks == null) emit(Response.Error(common.notSignedIn()))
            return@flow
        }
        val known = Api.LikedCache.tracks
        if (!full && known != null) {
            val at = withContext(Dispatchers.IO) { ScreenCache.likedFullAt() }
            if (at != null && System.currentTimeMillis() - at < API_LIKED_FULL_MS) {
                val head = apiCatching { likedHead() }.getOrNull()
                // The list shown stays when Spotify cannot be reached.
                if (head == null) return@flow
                // A head that does not reach the list known (more than a page of new likes) cannot be merged.
                if (Api.LikedCache.reaches(head, known)) {
                    val merged = Api.LikedCache.merge(head, known)
                    Api.LikedCache.tracks = merged
                    ScreenCache.liked.write(merged)
                    SongPlayer.registerLikedSongs(merged.map { it.url })
                    emit(Response.Success(page(merged, true)))
                    return@flow
                }
            }
        }
        val first = Api.LikedCache.tracks == null
        // Cancellation must escape: emit() throws AbortFlowException (a CancellationException)
        // when the collector stops early (first { ... }); catching it and emitting again
        // violates flow exception transparency and breaks Android Auto's firstResult.
        val tracks = apiCatching { allLiked { if (first) emit(Response.Success(page(it, false))) } }.getOrElse {
            Log.e("Api", "getLikedPage failed", it)
            if (Api.LikedCache.tracks == null) {
                emit(
                    Response.Error(
                        common.context.getString(
                            R.string.couldnt_load,
                            common.context.getString(R.string.collection_liked_songs_title),
                        ),
                    ),
                )
            }
            return@flow
        }
        Api.LikedCache.tracks = tracks
        ScreenCache.liked.write(tracks)
        ScreenCache.markLikedFull()
        SongPlayer.registerLikedSongs(tracks.map { it.url })
        emit(Response.Success(page(tracks, true)))
    }

    /**
     * After a like / unlike: the newest Liked Songs (one page) put on top of what is
     * known, so the list is right at once without loading every page again.
     */
    suspend fun mergeLikedHead(): List<SongsModel>? = apiCatching {
        if (!common.ready()) return null
        val head = likedHead()
        val merged = Api.LikedCache.merge(head, Api.LikedCache.tracks.orEmpty())
        Api.LikedCache.tracks = merged
        withContext(Dispatchers.IO) { ScreenCache.liked.write(merged) }
        SongPlayer.registerLikedSongs(merged.map { it.url })
        merged
    }.getOrNull()

    /** The newest Liked Songs: one page of 50. */
    private suspend fun likedHead(): List<SongsModel> =
        common.api.library.likedTracks(0, likedPageSize).items.map {
            common.songOf(it.track).copy(addedAt = it.addedAt.orEmpty())
        }

    private suspend fun allLiked(onPage: suspend (List<SongsModel>) -> Unit): List<SongsModel> {
        fun songs(p: Page<SavedTrack>) = Page(
            p.items.map { common.songOf(it.track).copy(addedAt = it.addedAt.orEmpty()) },
            p.offset,
            p.total,
            p.nextOffset,
        )
        val first = common.api.library.likedTracks(0, likedPageSize)
        return PagedFetch.inOrder(
            songs(first),
            first.total,
            likedPageSize,
            fetch = { o -> songs(common.api.library.likedTracks(o, likedPageSize)) },
            onBatch = onPage,
        )
    }

    private suspend fun libraryLevel(
        folderUri: String?,
        filter: LibraryFilter = LibraryFilter.ALL,
    ): List<LibraryItem> {
        val first = common.api.library.items(filter = filter, folderUri = folderUri, offset = 0, limit = 50)
        // 40 pages at most, as before (2,000 items); the rest four at a time instead of one by one.
        return PagedFetch.inOrder(
            first,
            minOf(first.total, 40 * 50),
            50,
            fetch = { o -> common.api.library.items(filter = filter, folderUri = folderUri, offset = o, limit = 50) },
        )
    }

    /** Flat library (Android Auto, pickers): Liked Songs, playlists, then albums. */
    fun getLibrary(): Flow<Response<List<LibraryEntry>>> = flow {
        ProviderExtensions.active()?.let { info ->
            ProviderExtensions.libraryFlow(info).collect { emit(it) }
            return@flow
        }
        if (common.ytmChosen) {
            YtmScreens.library().collect { emit(it) }
            return@flow
        }
        Api.HomeCache.library?.let { emit(Response.Success(it)) } ?: emit(Response.Loading())
        if (!common.ready()) {
            if (Api.HomeCache.library == null) emit(Response.Error(common.notSignedIn()))
            return@flow
        }
        apiCatching {
            val playlists = common.api.playlists.mine().map(common::playlistEntry)
            val albums = libraryLevel(null, LibraryFilter.ALBUMS).mapNotNull(common::entryOf).filter { !it.isPlaylist }
            listOf(common.likedEntry()) + playlists + albums
        }.fold(
            onSuccess = {
                Api.HomeCache.library = it
                emit(Response.Success(it))
            },
            onFailure = {
                Log.e("Api", "getLibrary failed", it)
                if (Api.HomeCache.library == null) emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    /** "Your Library" as Spotify shows it: Liked Songs, then folders, playlists and albums in the user's order. */
    fun getLibraryRoot(): Flow<Response<List<LibraryEntry>>> = flow {
        ProviderExtensions.active()?.let { info ->
            ProviderExtensions.libraryFlow(info).collect { emit(it) }
            return@flow
        }
        if (common.ytmChosen) {
            YtmScreens.library().collect { emit(it) }
            return@flow
        }
        if (Api.HomeCache.libraryRoot == null) {
            Api.HomeCache.libraryRoot = withContext(Dispatchers.IO) { ScreenCache.libraryRoot.read() }
        }
        Api.HomeCache.libraryRoot?.let { emit(Response.Success(it)) } ?: emit(Response.Loading())
        if (!common.ready()) {
            if (Api.HomeCache.libraryRoot == null) emit(Response.Error(common.notSignedIn()))
            return@flow
        }
        apiCatching { listOf(common.likedEntry()) + libraryLevel(null).mapNotNull(common::entryOf) }.fold(
            onSuccess = {
                Api.HomeCache.libraryRoot = it
                ScreenCache.libraryRoot.write(it)
                PagePrefetch.schedule(it)
                emit(Response.Success(it))
            },
            onFailure = {
                Log.e("Api", "getLibraryRoot failed", it)
                if (Api.HomeCache.libraryRoot == null) emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    /** The folders and playlists inside one library folder. */
    fun getLibraryFolder(folderUri: String): Flow<Response<List<LibraryEntry>>> = flow {
        Api.HomeCache.folders[folderUri]?.let { emit(Response.Success(it)) } ?: emit(Response.Loading())
        if (!common.ready()) {
            if (Api.HomeCache.folders[folderUri] == null) emit(Response.Error(common.notSignedIn()))
            return@flow
        }
        apiCatching { libraryLevel(folderUri).mapNotNull(common::entryOf) }.fold(
            onSuccess = {
                Api.HomeCache.folders[folderUri] = it
                emit(Response.Success(it))
            },
            onFailure = {
                Log.e("Api", "getLibraryFolder failed", it)
                if (Api.HomeCache.folders[folderUri] == null) emit(Response.Error(it.message ?: "error"))
            },
        )
    }
}
