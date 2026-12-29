package com.music.spotui.extensions

import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.Page
import app.myspoti.catalog.Hit
import app.myspoti.catalog.MetadataProvider
import org.json.JSONObject

/**
 * Generic [MetadataProvider] backed by any installed provider extension's `provider-call` hook.
 */
internal class ProviderExtensionMetadata(
    val info: ProviderExtensions.ProviderInfo,
) : MetadataProvider {
    override val id: String = info.spec.key

    private fun qualifyUri(kind: String, rawId: String): String =
        if (rawId.contains(':')) rawId else "${info.spec.key}:$kind:$rawId"

    override suspend fun searchTracks(query: String, offset: Int, limit: Int): Page<Hit> {
        val raw = ProviderExtensions.call(info, "search", JSONObject().put("query", query).put("limit", limit).put("type", "tracks"))
            ?: return Page(emptyList(), offset, 0, null)
        val p = ProviderModels.trackPage(raw, offset)
        return Page(p.items.map(::Hit), p.offset, p.total, p.nextOffset)
    }

    override suspend fun searchAlbums(query: String, offset: Int, limit: Int): Page<Album> {
        val raw = ProviderExtensions.call(info, "search", JSONObject().put("query", query).put("limit", limit))
            ?: return Page(emptyList(), offset, 0, null)
        return ProviderModels.searchResults(raw).albums
    }

    override suspend fun searchArtists(query: String, offset: Int, limit: Int): Page<Artist> {
        val raw = ProviderExtensions.call(info, "search", JSONObject().put("query", query).put("limit", limit))
            ?: return Page(emptyList(), offset, 0, null)
        return ProviderModels.searchResults(raw).artists
    }

    override suspend fun find(title: String, artist: String, limit: Int): List<Hit> =
        searchTracks("$title $artist", 0, limit).items

    override suspend fun byIsrc(isrc: String): List<Hit> = emptyList()

    override suspend fun track(id: String): Hit {
        val raw = ProviderExtensions.call(info, "track", JSONObject().put("uri", qualifyUri("track", id)))
            ?: error("${info.name}: track not found")
        return Hit(ProviderModels.track(JSONObject(raw)))
    }

    override suspend fun album(id: String): Album {
        val raw = ProviderExtensions.call(info, "album", JSONObject().put("uri", qualifyUri("album", id)))
            ?: error("${info.name}: album not found")
        return ProviderModels.album(JSONObject(raw))
    }

    override suspend fun albumTracks(id: String, offset: Int, limit: Int): Page<Hit> {
        val raw = ProviderExtensions.call(info, "album", JSONObject().put("uri", qualifyUri("album", id)))
            ?: return Page(emptyList(), offset, 0, null)
        val items = ProviderModels.trackPage(raw, offset).items.map(::Hit)
        return Page(items, offset, items.size, null)
    }

    override suspend fun artist(id: String): Artist {
        val raw = ProviderExtensions.call(info, "artist", JSONObject().put("uri", qualifyUri("artist", id)))
            ?: error("${info.name}: artist not found")
        return ProviderModels.artist(JSONObject(raw))
    }

    override suspend fun topTracks(id: String): List<Hit> {
        val raw = ProviderExtensions.call(info, "artist", JSONObject().put("uri", qualifyUri("artist", id)))
            ?: return emptyList()
        val arr = JSONObject(raw).optJSONArray("topTracks") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { t -> Hit(ProviderModels.track(t)) } }
    }

    override suspend fun discography(id: String, offset: Int, limit: Int): Page<Album> =
        Page(emptyList(), offset, 0, null)

    override suspend fun related(id: String): List<Artist> = emptyList()
}
