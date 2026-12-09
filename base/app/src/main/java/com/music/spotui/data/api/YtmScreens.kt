package com.music.spotui.data.api

import app.myspoti.api.Page
import app.myspoti.api.Track
import app.myspoti.api.account.SignedOut
import app.myspoti.api.best
import app.myspoti.engine.R
import app.myspoti.ytmusic.YtmParse
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.di.Graph
import com.music.spotui.di.YtmRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Account reads for the YTM screens. Never uses Spotify's session or its screen caches. */
internal object YtmScreens {
    private val account get() = YtmRuntime.account
    private fun image(images: List<app.myspoti.api.Image>) = app.myspoti.web.ThumbnailUrls.google(images.best(640)?.url.orEmpty(), 1000)

    private fun <T> read(block: suspend () -> T): Flow<Response<T>> = flow {
        emit(Response.Loading())
        val result = try {
            com.music.spotui.data.NetworkStatus.read {
                if (!account.refreshSignIn()) throw SignedOut("ytmusic")
                block()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emit(Response.Error(e.message ?: "YouTube Music"))
            return@flow
        }
        emit(Response.Success(result))
    }

    private fun <T> cachedRead(entry: ScreenCache.Entry<T>, block: suspend () -> T): Flow<Response<T>> = flow {
        val cached = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { entry.read() }
        cached?.let { emit(Response.Success(it)) }
        read(block).collect { result ->
            when (result) {
                is Response.Success -> { entry.write(result.data); emit(result) }
                else -> if (cached == null) emit(result)
            }
        }
    }

    fun home(facet: String = "", continuation: String? = null): Flow<Response<HomeFeedModel>> =
        if (facet.isEmpty() && continuation == null) cachedRead(ScreenCache.ytmHome) { homePage(facet, continuation) }
        else read { homePage(facet, continuation) }

    private suspend fun homePage(facet: String, continuation: String?): HomeFeedModel {
        val page = account.home.page(facet, continuation)
        return homeFeed(page.shelves, Graph.api::songOf).copy(
            facets = page.chips.map { com.music.spotui.data.entity.HomeFacet(it.browse.key, it.title, it.selected) },
            continuation = page.continuation,
        )
    }

    fun browse(browseId: String, params: String?, continuation: String? = null): Flow<Response<HomeFeedModel>> = read {
        val page = account.home.page(continuation = continuation, browse = app.myspoti.ytmusic.YtmHomeParse.Browse(browseId, params))
        homeFeed(page.shelves, Graph.api::songOf).copy(continuation = page.continuation)
    }

    internal fun homeFeed(
        shelves: List<YtmParse.RecommendationShelf>,
        songOf: (Track) -> com.music.spotui.data.entity.SongsModel,
    ): HomeFeedModel {
        val profile = shelves.firstOrNull { it.speedDial }
        return HomeFeedModel(provider = "ytmusic", accountName = profile?.subtitle.orEmpty(),
            accountImage = image(profile?.profileImages.orEmpty()), sections = shelves.map { shelf ->
            HomeSection(shelf.title, shelf.items.map { item ->
                when (item) {
                    is YtmParse.Item.Song -> {
                        val song = songOf(item.track)
                        HomeItem.Song(song.copy(coverUri = image(shelf.artwork[item.track.uri].orEmpty()).ifBlank { song.coverUri }))
                    }
                    is YtmParse.Item.AlbumItem -> item.album.let {
                        HomeItem.Album(it.uri, it.name, image(it.images), "", it.artists.joinToString(", ") { a -> a.name })
                    }
                    is YtmParse.Item.ArtistItem -> item.artist.let { HomeItem.Artist(it.name, image(it.images), it.uri) }
                    is YtmParse.Item.PlaylistItem -> item.playlist.let { HomeItem.Playlist(it.name, image(it.images), it.owner.orEmpty(), it.uri) }
                }
            }, speedDial = shelf.speedDial, pinnedUris = shelf.pinnedUris,
                browseId = shelf.browseId, browseParams = shelf.browseParams, subtitle = shelf.subtitle)
        })
    }

    internal fun libraryEntries(playlists: List<app.myspoti.api.Playlist>, pinned: (String) -> Boolean = { false }): List<LibraryEntry> =
        playlists.map { playlist ->
            LibraryEntry(playlist.uri, playlist.name, playlist.owner.orEmpty(), image(playlist.images), true,
                uri = playlist.uri, pinned = pinned(playlist.uri))
        }

    fun library(): Flow<Response<List<LibraryEntry>>> = cachedRead(ScreenCache.ytmLibrary) {
        libraryEntries(account.library.playlists()) { account.home.cachedActions(it)?.pinned == true }
    }

    internal suspend fun songs(fetch: suspend (Int) -> Page<Track>): List<Track> {
        val out = ArrayList<Track>()
        var offset = 0
        while (true) {
            val page = fetch(offset)
            out += page.items
            val next = page.nextOffset ?: break
            // Empty/capped responses must not repeatedly request the same offset.
            if (next <= offset) break
            offset = next
        }
        return out
    }

    fun liked(): Flow<Response<ContextPageModel>> = playlist(LIKED_MUSIC_URI)

    const val LIKED_MUSIC_URI = "ytmusic:playlist:LM"

    fun playlist(uri: String): Flow<Response<ContextPageModel>> = flow {
        emit(Response.Loading())
        var shown = false
        try {
            if (!com.music.spotui.data.NetworkStatus.awaitOnline()) throw com.music.spotui.data.NoInternetConnection()
            if (!account.refreshSignIn()) throw SignedOut("ytmusic")
            account.library.playlistPages(uri) { first, tracks, complete ->
                val header = YtmParse.header(first)
                emit(Response.Success(ContextPageModel(uri, "playlist", header?.title.orEmpty(), image(header?.images.orEmpty()),
                    tracks = tracks.map(Graph.api::songOf), complete = complete)))
                shown = true
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            // A continuation failure must not discard the songs already shown.
            if (!shown) emit(Response.Error(e.message ?: "YouTube Music"))
        }
    }
}
