package com.music.spotui.data.api

import android.util.Log
import app.myspoti.api.Album
import com.music.spotui.data.entity.PodcastModel
import com.music.spotui.data.entity.SearchResults
import com.music.spotui.data.entity.SongsModel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Search queries across tracks, albums, artists, playlists, podcasts, episodes, and album lookup.
 */
internal class ApiSearch(
    private val common: ApiCommon,
) {
    fun searchTracks(query: String): Flow<Response<List<SongsModel>>> = flow {
        emit(Response.Loading())
        if (query.isBlank()) {
            emit(Response.Success(emptyList()))
            return@flow
        }
        if (!common.ready()) {
            emit(Response.Error(common.notSignedIn()))
            return@flow
        }
        searchRequest { common.api.search.tracks(query, limit = 30).items.map(common::songOf) }.fold(
            onSuccess = { emit(Response.Success(it)) },
            onFailure = {
                Log.e("Api", "searchTracks failed", it)
                emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    /** Tracks, albums, artists and playlists in parallel, then podcasts and episodes. */
    fun searchEverything(query: String): Flow<Response<SearchResults>> = flow {
        emit(Response.Loading())
        if (query.isBlank()) {
            emit(Response.Success(SearchResults()))
            return@flow
        }
        if (!common.readyToRead()) {
            emit(Response.Error(common.notSignedIn()))
            return@flow
        }
        val music = searchRequest { common.api.search.all(query, limit = 20) }.getOrElse {
            Log.e("Api", "searchEverything failed", it)
            emit(Response.Error(it.message ?: "error"))
            return@flow
        }
        val base = SearchResults(
            songs = music.tracks.items.map(common::songOf),
            albums = music.albums.items.map(common::albumOf),
            artists = music.artists.items.map(common::artistOf),
            playlists = music.playlists.items.map(common::playlistEntry),
        )
        emit(Response.Success(base))
        val (shows, episodes) = coroutineScope {
            val s = async { searchRequest { common.api.search.shows(query, limit = 12).items }.getOrDefault(emptyList()) }
            val e = async { searchRequest { common.api.search.episodes(query, limit = 12).items }.getOrDefault(emptyList()) }
            s.await() to e.await()
        }
        if (shows.isNotEmpty() || episodes.isNotEmpty()) {
            emit(
                Response.Success(
                    base.copy(
                        shows = shows.map {
                            PodcastModel(it.uri.substringAfterLast(':'), it.title, it.subtitle.orEmpty(), common.cover(it.images))
                        },
                        episodes = episodes.map(common::episodeSong),
                    ),
                ),
            )
        }
    }

    /** Album id for a name (+ artist) when the caller only knows the name. */
    suspend fun resolveAlbumId(albumName: String, artist: String = ""): String? {
        if (albumName.isBlank() || !common.ready()) return null
        val q = if (artist.isBlank()) albumName else "$albumName $artist"
        val hits = searchRequest { common.api.search.albums(q, limit = 10).items }.getOrNull().orEmpty()
        return pickAlbum(hits, albumName, artist)?.uri?.let(common::idOf)
    }

    /** Among same-named albums, prefer the exact name by the requested artist. */
    private fun pickAlbum(candidates: List<Album>, albumName: String, artist: String): Album? {
        if (candidates.isEmpty()) return null
        if (artist.isBlank()) {
            return candidates.firstOrNull { it.name.equals(albumName, ignoreCase = true) } ?: candidates.first()
        }
        val want = artist.split(",").map { it.trim().lowercase() }.filter { it.isNotBlank() }
        fun artistMatches(a: Album) =
            a.artists.joinToString(" ") { it.name }.lowercase().let { names -> want.any { names.contains(it) } }
        val nameMatches = candidates.filter { it.name.equals(albumName, ignoreCase = true) }
        return nameMatches.firstOrNull(::artistMatches)
            ?: candidates.firstOrNull(::artistMatches)
            ?: nameMatches.firstOrNull()
            ?: candidates.first()
    }
}
