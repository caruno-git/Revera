package com.music.spotui.extensions

import app.myspoti.api.Album
import app.myspoti.api.AlbumRef
import app.myspoti.api.Artist
import app.myspoti.api.ArtistRef
import app.myspoti.api.Image
import app.myspoti.api.Page
import app.myspoti.api.Playlist
import app.myspoti.api.SearchResults
import app.myspoti.api.Track
import com.music.spotui.data.catalog.CatalogRuntime
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.HomeFacet
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure JSON <-> app-model parsers for the generic `provider-call` contract.
 * Any music-service extension (built-in or third-party) returns these standard shapes.
 */
internal object ProviderModels {
    fun song(o: JSONObject): SongsModel {
        val uri = o.optString("uri")
        val title = o.firstNonBlank("title", "name")
        val cover = o.firstNonBlank("cover", "coverUri")
        val dur = o.optLong("durationMs", 0L).toInt()
        val url = o.optString("url").ifBlank { if (uri.isNotBlank()) "${CatalogRuntime.PLAY_PREFIX}$uri" else "" }
        return SongsModel(
            id = uri.hashCode(),
            title = title,
            album = o.optString("album"),
            singer = o.optString("artist"),
            coverUri = cover,
            url = url,
            explicit = o.optBoolean("explicit", false),
            durationMs = dur,
            albumId = o.optString("albumUri"),
        )
    }

    fun track(o: JSONObject): Track {
        val uri = o.optString("uri")
        val title = o.firstNonBlank("title", "name")
        val artist = o.optString("artist")
        val artists = o.optJSONArray("artists")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                when (val e = arr.opt(i)) {
                    is JSONObject -> ArtistRef(e.optString("uri"), e.optString("name"))
                    is String -> if (e.isNotBlank()) ArtistRef("", e) else null
                    else -> null
                }
            }
        } ?: if (artist.isNotBlank()) artist.split(",").map { ArtistRef("", it.trim()) } else emptyList()
        val albumName = o.optString("album")
        val albumUri = o.optString("albumUri")
        val cover = o.firstNonBlank("cover", "coverUri")
        return Track(
            uri = uri,
            name = title,
            durationMs = o.optLong("durationMs", 0L),
            artists = artists,
            album = AlbumRef(
                if (albumName.isNotBlank() || albumUri.isNotBlank()) albumUri else "",
                if (albumName.isNotBlank() || albumUri.isNotBlank()) albumName else "",
                images(cover),
            ),
            explicit = o.optBoolean("explicit", false),
        )
    }

    fun album(o: JSONObject): Album {
        val artist = o.optString("artist")
        return Album(
            uri = o.optString("uri"),
            name = o.firstNonBlank("name", "title"),
            artists = if (artist.isNotBlank()) listOf(ArtistRef("", artist)) else emptyList(),
            images = images(o.firstNonBlank("cover", "coverUri")),
            type = o.optString("type").ifBlank { "album" },
            releaseDate = o.optString("releaseDate").ifBlank { null },
            trackCount = o.optInt("trackCount", 0),
        )
    }

    fun artist(o: JSONObject): Artist = Artist(
        uri = o.optString("uri"),
        name = o.firstNonBlank("name", "title"),
        images = images(o.firstNonBlank("cover", "coverUri")),
    )

    fun playlist(o: JSONObject): Playlist = Playlist(
        uri = o.optString("uri"),
        name = o.firstNonBlank("name", "title"),
        description = o.optString("description").ifBlank { null },
        owner = o.firstNonBlank("owner", "subtitle").ifBlank { null },
        images = images(o.firstNonBlank("cover", "coverUri")),
        trackCount = o.optInt("trackCount", 0),
    )

    fun homeFeed(providerKey: String, json: String): HomeFeedModel {
        val o = JSONObject(json)
        val facets = o.mapObjects("facets") { f ->
            HomeFacet(f.optString("id"), f.optString("label"), f.optBoolean("selected", false))
        }
        val sections = o.mapObjects("sections") { s ->
            val items = s.mapObjects("items", ::homeItem)
            if (items.isEmpty()) null else HomeSection(
                title = s.optString("title"),
                items = items,
                speedDial = s.optBoolean("speedDial", false),
                browseId = s.optString("browseId").ifBlank { null },
                browseParams = s.optString("browseParams").ifBlank { null },
                subtitle = s.optString("subtitle"),
            )
        }
        return HomeFeedModel(
            greeting = o.optString("greeting"),
            sections = sections,
            provider = providerKey,
            facets = facets,
            continuation = o.optString("continuation").ifBlank { null },
            accountName = o.optString("accountName"),
            accountImage = o.optString("accountImage"),
        )
    }

    private fun homeItem(o: JSONObject): HomeItem? = when (o.optString("kind")) {
        "song", "track" -> HomeItem.Song(song(o))
        "album" -> HomeItem.Album(
            id = o.optString("uri"),
            name = o.firstNonBlank("name", "title"),
            imageUrl = o.firstNonBlank("cover", "coverUri"),
            subtitle = o.firstNonBlank("subtitle", "artist"),
            artists = o.optString("artist"),
        )
        "artist" -> HomeItem.Artist(
            name = o.firstNonBlank("name", "title"),
            imageUrl = o.firstNonBlank("cover", "coverUri"),
            id = o.optString("uri"),
        )
        "playlist" -> HomeItem.Playlist(
            name = o.firstNonBlank("name", "title"),
            imageUrl = o.firstNonBlank("cover", "coverUri"),
            subtitle = o.firstNonBlank("owner", "subtitle"),
            id = o.optString("uri"),
        )
        else -> null
    }

    fun library(json: String): List<LibraryEntry> = JSONObject(json).mapObjects("entries") { e ->
        val uri = e.optString("uri")
        LibraryEntry(
            spotifyId = e.optString("id").ifBlank { uri },
            name = e.firstNonBlank("name", "title"),
            subtitle = e.firstNonBlank("subtitle", "owner"),
            coverUri = e.firstNonBlank("cover", "coverUri"),
            isPlaylist = e.optBoolean("isPlaylist", true),
            artists = e.optString("artists"),
            uri = uri,
            pinned = e.optBoolean("pinned", false),
        )
    }

    fun continuationOf(json: String): String? =
        JSONObject(json).optString("continuation").ifBlank { null }

    fun contextPage(json: String, fallbackUri: String, defaultType: String, complete: Boolean = true): ContextPageModel {
        val o = JSONObject(json)
        val tracks = o.optJSONArray("tracks")?.let(::songs) ?: emptyList()
        return ContextPageModel(
            uri = o.optString("uri").ifBlank { fallbackUri },
            type = o.optString("type").ifBlank { defaultType },
            name = o.firstNonBlank("name", "title"),
            coverUri = o.firstNonBlank("cover", "coverUri"),
            description = o.optString("description"),
            ownerName = o.firstNonBlank("owner", "artist"),
            metaLine = o.firstNonBlank("subtitle", "metaLine"),
            tracks = tracks,
            complete = complete,
        )
    }

    fun searchResults(json: String): SearchResults {
        val o = JSONObject(json)
        val tracks = o.mapObjects("tracks", ::track)
        val albums = o.mapObjects("albums", ::album)
        val artists = o.mapObjects("artists", ::artist)
        val playlists = o.mapObjects("playlists", ::playlist)
        return SearchResults(
            tracks = Page(tracks, 0, tracks.size, null),
            albums = Page(albums, 0, albums.size, null),
            artists = Page(artists, 0, artists.size, null),
            playlists = Page(playlists, 0, playlists.size, null),
        )
    }

    fun trackPage(json: String, offset: Int): Page<Track> {
        val o = JSONObject(json)
        val arr = o.optJSONArray("tracks") ?: o.optJSONArray("items") ?: JSONArray()
        val items = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::track) }
        return Page(items, offset, items.size, null)
    }

    fun songs(arr: JSONArray): List<SongsModel> =
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::song) }

    private fun images(url: String): List<Image> = if (url.isBlank()) emptyList() else listOf(Image(url))

    private fun JSONObject.firstNonBlank(first: String, second: String): String =
        optString(first).ifBlank { optString(second) }

    private inline fun <T : Any> JSONObject.mapObjects(key: String, transform: (JSONObject) -> T?): List<T> {
        val arr = optJSONArray(key) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(transform) }
    }
}
