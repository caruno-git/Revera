/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.catalog

import app.myspoti.api.Album
import app.myspoti.api.AlbumRef
import app.myspoti.api.Artist
import app.myspoti.api.ArtistRef
import app.myspoti.api.Image
import app.myspoti.api.Track
import kotlinx.serialization.json.JsonObject

/** Maps uniform JSON responses produced by metadata scripts into [app.myspoti.api] models. */
internal class CatalogScriptMapper(private val id: String) {
    fun kindOf(o: JsonObject, kind: String): Boolean = o.str("item_type")?.let { it == kind } ?: true

    fun albumInfo(o: JsonObject): JsonObject = o.obj("album_info") ?: o.obj("album") ?: o

    fun trackList(o: JsonObject): List<JsonObject> = o.objects("track_list").ifEmpty { o.objects("tracks") }

    fun artistInfo(o: JsonObject): JsonObject = o.obj("artist_info") ?: o.obj("artist") ?: o

    fun hit(o: JsonObject): Hit? {
        val raw = o.str("id") ?: return null
        val album = o.str("album_id")?.let { AlbumRef(uri("album", it), o.str("album_name").orEmpty(), images(o)) }
            ?: o.str("album_name")?.let { AlbumRef(uri("album", "~$it"), it, images(o)) }
        return Hit(
            Track(
                uri = uri("track", raw),
                name = o.str("name").orEmpty(),
                durationMs = o.long("duration_ms") ?: 0,
                artists = credits(o),
                album = album,
                explicit = o.bool("explicit") ?: false,
            ),
            Match.isrc(o.str("isrc")),
        )
    }

    fun album(o: JsonObject): Album? {
        val raw = o.str("id") ?: return null
        return Album(
            uri = uri("album", raw),
            name = o.str("name").orEmpty(),
            artists = credits(o),
            images = images(o),
            type = o.str("album_type") ?: "album",
            releaseDate = o.str("release_date"),
            trackCount = o.int("total_tracks") ?: 0,
            label = o.str("label"),
        )
    }

    fun artist(o: JsonObject): Artist? {
        val raw = o.str("id") ?: return null
        return Artist(uri("artist", raw), o.str("name").orEmpty(), images(o))
    }

    /** A script's ids may already carry its name. */
    private fun plainId(raw: String): String = raw.removePrefix("$id:")

    private fun uri(kind: String, raw: String): String = ItemUri(id, kind, plainId(raw)).toString()

    private fun images(o: JsonObject): List<Image> =
        (o.str("cover_url") ?: o.str("image_url") ?: o.str("images"))?.let { listOf(Image(it)) }.orEmpty()

    private fun credits(o: JsonObject): List<ArtistRef> {
        val names = o.str("artists")?.split(", ")?.filter { it.isNotBlank() } ?: return emptyList()
        val first = o.str("artist_id")
        return names.mapIndexed { i, n ->
            ArtistRef(
                if (i == 0 && first != null) uri("artist", first) else ItemUri(id, "artist", "~$n").toString(),
                n,
            )
        }
    }
}
