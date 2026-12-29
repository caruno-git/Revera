/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.ArtistPage
import app.myspoti.api.Catalog
import app.myspoti.api.Episode
import app.myspoti.api.MediaCard
import app.myspoti.api.Page
import app.myspoti.api.Playlist
import app.myspoti.api.Search
import app.myspoti.api.SearchResults
import app.myspoti.api.TopTrack
import app.myspoti.api.Track
import app.myspoti.api.Uri
import app.myspoti.ytmusic.YtmParse.Item

/**
 * YouTube Music's metadata on the user's session, through the app's contract (the catalog's
 * [app.myspoti.catalog.ApiProvider] wraps it): searches, songs, albums and artists. YouTube Music
 * gives no ISRC; kinds it does not have (shows, audiobooks, users, genres) answer empty. One page per
 * search: a later page is empty.
 */
class YtmMetadata(private val api: InnerTube) : Search, Catalog {
    private val albumCache = YtmTtlCache<String, Pair<Album, List<Track>>>(METADATA_CACHE_TTL_MS, METADATA_CACHE_MAX)
    private val artistCache = YtmTtlCache<String, YtmParse.ArtistPage>(METADATA_CACHE_TTL_MS, METADATA_CACHE_MAX)

    private fun <T> one(items: List<T>, offset: Int, limit: Int) =
        if (offset > 0) Page(emptyList<T>(), offset, items.size, null) else Page(items.take(limit), 0, items.size, null)

    private fun <T> slicePage(items: List<T>, offset: Int, limit: Int): Page<T> {
        val from = offset.coerceIn(0, items.size)
        val to = (from + limit.coerceAtLeast(0)).coerceAtMost(items.size)
        val pageItems = if (from < to) items.subList(from, to) else emptyList()
        return Page(pageItems, offset, items.size, (offset + limit).takeIf { it < items.size })
    }

    private suspend fun found(query: String) = YtmParse.search(api.search(query))

    override suspend fun all(query: String, limit: Int): SearchResults {
        val items = found(query)
        val tracks = ArrayList<Track>()
        val artists = ArrayList<Artist>()
        val albums = ArrayList<Album>()
        val playlists = ArrayList<Playlist>()
        for (item in items) {
            when (item) {
                is Item.Song -> tracks.add(item.track)
                is Item.ArtistItem -> artists.add(item.artist)
                is Item.AlbumItem -> albums.add(item.album)
                is Item.PlaylistItem -> playlists.add(item.playlist)
            }
        }
        return SearchResults(
            one(tracks, 0, limit),
            one(artists, 0, limit),
            one(albums, 0, limit),
            one(playlists, 0, limit),
        )
    }

    override suspend fun tracks(query: String, offset: Int, limit: Int) =
        one(if (offset > 0) emptyList() else found(query).filterIsInstance<Item.Song>().map { it.track }, offset, limit)

    override suspend fun artists(query: String, offset: Int, limit: Int) =
        one(if (offset > 0) emptyList() else found(query).filterIsInstance<Item.ArtistItem>().map { it.artist }, offset, limit)

    override suspend fun albums(query: String, offset: Int, limit: Int) =
        one(if (offset > 0) emptyList() else found(query).filterIsInstance<Item.AlbumItem>().map { it.album }, offset, limit)

    override suspend fun playlists(query: String, offset: Int, limit: Int) =
        one(if (offset > 0) emptyList() else found(query).filterIsInstance<Item.PlaylistItem>().map { it.playlist }, offset, limit)

    override suspend fun shows(query: String, offset: Int, limit: Int) = Page(emptyList<MediaCard>(), offset, 0, null)
    override suspend fun episodes(query: String, offset: Int, limit: Int) = Page(emptyList<Episode>(), offset, 0, null)
    override suspend fun audiobooks(query: String, offset: Int, limit: Int) = Page(emptyList<MediaCard>(), offset, 0, null)
    override suspend fun users(query: String, offset: Int, limit: Int) = Page(emptyList<MediaCard>(), offset, 0, null)
    override suspend fun genres(query: String, offset: Int, limit: Int) = Page(emptyList<MediaCard>(), offset, 0, null)
    override suspend fun suggestions(query: String, limit: Int): List<String> = emptyList()
    override suspend fun recent(): List<MediaCard> = emptyList()
    override suspend fun clearRecent() {}

    override suspend fun track(uri: Uri): Track {
        val id = YtmLibrary.idOf(uri, "track")
        return YtmParse.watchNextTrack(id, api.next(id)) ?: throw NoSuchElementException("${Ytm.PROVIDER} has no track $id")
    }

    private suspend fun albumPage(uri: Uri): Pair<Album, List<Track>> {
        val id = YtmLibrary.idOf(uri, "album")
        albumCache.getFresh(id)?.let { return it }
        val parsed = YtmParse.album(id, api.browse(id))
        albumCache.put(id, parsed)
        return parsed
    }

    private suspend fun artistOf(uri: Uri): YtmParse.ArtistPage {
        val id = YtmLibrary.idOf(uri, "artist")
        artistCache.getFresh(id)?.let { return it }
        val parsed = YtmParse.artist(id, api.browse(id))
        artistCache.put(id, parsed)
        return parsed
    }

    override suspend fun album(uri: Uri): Album = albumPage(uri).first

    override suspend fun albumTracks(uri: Uri, offset: Int, limit: Int): Page<Track> =
        slicePage(albumPage(uri).second, offset, limit)

    override suspend fun artist(uri: Uri): Artist = artistOf(uri).artist

    override suspend fun artistTopTracks(uri: Uri): List<Track> = artistOf(uri).songs

    override suspend fun artistPage(uri: Uri): ArtistPage {
        val p = artistOf(uri)
        return ArtistPage(p.artist, p.about, p.artist.images, p.songs.map { TopTrack(it, null) }, p.albums, emptyList(), p.related)
    }

    override suspend fun isrc(trackUri: Uri): String? = null

    override suspend fun discography(uri: Uri, offset: Int, limit: Int): Page<Album> =
        slicePage(artistOf(uri).albums, offset, limit)

    override suspend fun relatedArtists(uri: Uri): List<Artist> = artistOf(uri).related

    override suspend fun appearsOn(uri: Uri): List<Album> = emptyList()

    override suspend fun similarAlbums(trackUri: Uri, limit: Int): List<Album> = emptyList()

    private companion object {
        const val METADATA_CACHE_TTL_MS = 30_000L
        const val METADATA_CACHE_MAX = 16
    }
}
