package com.music.spotui.data.api

import android.util.Log
import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.Releases
import app.myspoti.engine.R
import com.music.spotui.data.catalog.CatalogRuntime
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.ArtistTrackUi
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmRuntime
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.concurrent.ConcurrentHashMap

/** Artist pages shown lately, by artist uri, with when they were loaded. */
internal object ApiArtistCache {
    const val FRESH_MS = 5 * 60_000L
    val map = ConcurrentHashMap<String, Pair<Long, ArtistOverviewModel>>()
}

/**
 * Artist lookup, overview pages, and full discography paging.
 */
internal class ApiArtist(
    private val common: ApiCommon,
) {
    private suspend fun findArtist(name: String): Artist? {
        val hits = common.api.search.artists(name, limit = 5).items
        return hits.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: hits.firstOrNull()
    }

    /** The full artist page; [knownArtistId] avoids the fuzzy name lookup. */
    fun getArtistOverview(artistName: String, knownArtistId: String = ""): Flow<Response<ArtistOverviewModel>> = flow {
        emit(Response.Loading())
        if (artistName.isBlank() && knownArtistId.isBlank()) {
            emit(Response.Success(ArtistOverviewModel(name = artistName)))
            return@flow
        }
        if (!common.catalogReady(knownArtistId)) {
            emit(Response.Error(common.notSignedIn()))
            return@flow
        }
        val uri = when {
            knownArtistId.startsWith("ytmusic:") -> knownArtistId
            // An artist of another provider: its Spotify page when Spotify has the same name, else its own.
            knownArtistId.contains(':') ->
                apiCatching { CatalogRuntime.spotifyArtistFor(knownArtistId) }.getOrNull()
                    ?.let { "spotify:artist:$it" } ?: knownArtistId
            knownArtistId.isNotBlank() -> "spotify:artist:$knownArtistId"
            else -> apiCatching { findArtist(artistName) }.getOrNull()?.uri
        }
        if (uri == null) {
            emit(Response.Error(common.context.getString(R.string.artist_not_found)))
            return@flow
        }
        val catalog = if (uri.startsWith("ytmusic:")) YtmRuntime.account.metadata else common.api.catalog
        // Shown again within a few minutes (back, the releases page, another tap): from memory,
        // without asking Spotify for the page and the whole discography once more.
        ApiArtistCache.map[uri]?.let { (at, cached) ->
            emit(Response.Success(cached))
            if (System.currentTimeMillis() - at < ApiArtistCache.FRESH_MS) return@flow
        }
        val firstReleases = coroutineScope {
            // The discography's first page goes out with the page itself, not after it.
            val releases = async { apiCatching { catalog.discography(uri, 0, 50) }.getOrNull() }
            val page = apiCatching { catalog.artistPage(uri) }.getOrElse {
                releases.cancel()
                Log.e("Api", "getArtistOverview failed", it)
                return@coroutineScope null
            }
            page to releases
        } ?: run {
            if (ApiArtistCache.map[uri] == null) {
                emit(Response.Error(common.context.getString(R.string.page_load_failed)))
            }
            return@flow
        }
        val page = firstReleases.first
        val avatar = common.big(page.artist.images)
        val top = page.topTracks.map { t ->
            common.songOf(t.track).let { if (it.coverUri.isBlank()) it.copy(coverUri = avatar) else it } to t.playcount
        }
        SongPlayer.registerContext(top.map { it.first.url }, uri)
        val model = ArtistOverviewModel(
            id = common.idOf(uri),
            name = page.artist.name.ifBlank { artistName },
            verified = page.artist.verified,
            monthlyListeners = page.artist.monthlyListeners,
            biography = page.biography,
            headerImage = common.big(page.headerImages).ifBlank { avatar },
            avatarImage = avatar,
            topTracks = top.map { (song, plays) -> ArtistTrackUi(song, plays) },
            // Newest first, by year at this point (a popular release may carry its year alone).
            popularReleases = Releases.newestFirst(page.popularReleases, emptyList()).map(common::albumOf),
            appearsOn = page.appearsOn.map(common::albumOf),
            relatedArtists = page.related.map(common::artistOf),
        )
        emit(Response.Success(model))
        ApiArtistCache.map[uri] = System.currentTimeMillis() to model
        // The overview carries only part of the discography: the whole list follows.
        // Every page of it (big artists have hundreds of singles), up to a sane cap.
        val all = apiCatching {
            val out = ArrayList<Album>()
            val first = firstReleases.second.await()
            var offset: Int? = if (first != null) {
                out += first.items
                first.nextOffset.takeIf { first.items.isNotEmpty() }
            } else {
                0
            }
            while (offset != null && out.size < Api.DISCOGRAPHY_MAX) {
                val next = catalog.discography(uri, offset, 50)
                if (next.items.isEmpty()) break
                out += next.items
                offset = next.nextOffset
            }
            out
        }.getOrNull().orEmpty()
        // Shown again when the discography adds releases or puts them in their real order (its dates are full ones).
        val merged = Releases.newestFirst(page.popularReleases, all).map(common::albumOf)
        if (merged != model.popularReleases) {
            val full = model.copy(popularReleases = merged)
            ApiArtistCache.map[uri] = System.currentTimeMillis() to full
            emit(Response.Success(full))
        }
    }
}
