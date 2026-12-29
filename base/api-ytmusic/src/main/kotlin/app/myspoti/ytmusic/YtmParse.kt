/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.ArtistRef
import app.myspoti.api.Image
import app.myspoti.api.Playlist
import app.myspoti.api.Track
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Reads the web app's answers (browse, search, watch-next) into the app's models, leniently: the
 * answers are walked for the renderers that carry items (`musicResponsiveListItemRenderer` rows,
 * `musicTwoRowItemRenderer` cards, `playlistPanelVideoRenderer` queue rows), so a moved shelf or a new
 * wrapper does not break the read. Uris are the catalog's: `ytmusic:track:{videoId}`,
 * `ytmusic:album:{MPREb_…}`, `ytmusic:artist:{UC…}`, `ytmusic:playlist:{id}`.
 */
object YtmParse {
    sealed interface Item {
        data class Song(val track: Track) : Item
        data class AlbumItem(val album: Album) : Item
        data class ArtistItem(val artist: Artist) : Item
        data class PlaylistItem(val playlist: Playlist) : Item
    }

    /** A playlist's own rows and token. Section-list continuations can load suggestions instead. */
    data class PlaylistSlice(val tracks: List<Track>, val continuation: String?)

    /** Every card of an answer (grids and carousels), in order. */
    data class RecommendationShelf(
        val title: String,
        val items: List<Item>,
        val speedDial: Boolean = false,
        val pinnedUris: Set<String> = emptySet(),
        val artwork: Map<String, List<Image>> = emptyMap(),
        val browseId: String? = null,
        val browseParams: String? = null,
        val subtitle: String = "",
        val profileImages: List<Image> = emptyList(),
    )

    /** A page's header (album, artist, playlist): its title, its subtitle and strapline runs, its images. */
    class Header(val title: String?, val subtitle: List<String>, val artists: List<ArtistRef>, val images: List<Image>, val description: String?)

    /** An artist page: the artist, its top songs, its releases and the artists like it. */
    class ArtistPage(val artist: Artist, val songs: List<Track>, val albums: List<Album>, val related: List<Artist>, val about: String?)

    // ── JSON navigation ──

    /** Every object found under [key], anywhere in [e], in document order. */
    fun deep(e: JsonElement?, key: String): List<JsonObject> = YtmJsonNav.deep(e, key)

    /** First object under [key] matching [predicate], stopping traversal immediately when found. */
    internal fun deepFirst(e: JsonElement?, key: String, predicate: (JsonObject) -> Boolean = { true }): JsonObject? =
        YtmJsonNav.deepFirst(e, key, predicate)

    internal fun deepAny(e: JsonElement?, key: String, predicate: (JsonObject) -> Boolean = { true }): Boolean =
        YtmJsonNav.deepAny(e, key, predicate)

    internal fun deepAnyKey(e: JsonElement?, keys: Set<String>): Boolean = YtmJsonNav.deepAnyKey(e, keys)

    /** Collects objects for all [keys] in a single tree traversal, preserving document order per key. */
    internal fun deepMulti(e: JsonElement?, keys: Set<String>): Map<String, MutableList<JsonObject>> =
        YtmJsonNav.deepMulti(e, keys)

    /** The text of a `{runs: [...]}` or `{simpleText}` field. */
    fun text(o: JsonObject?): String? = YtmJsonNav.text(o)

    fun images(o: JsonObject?): List<Image> = YtmJsonNav.images(o)

    /** "3:45" or "1:02:03" in ms; null when it is not a length. */
    fun lengthMs(s: String?): Long? = YtmJsonNav.lengthMs(s)

    fun playlistUri(browseId: String): String = YtmEntityParser.playlistUri(browseId)

    // ── Entity renderers ──

    /** One `musicResponsiveListItemRenderer`: a song, or an album, artist or playlist row (search, library). */
    fun row(r: JsonObject): Item? = YtmEntityParser.rowWithImages(r, null)

    internal fun rowWithImages(r: JsonObject, precomputedImages: List<Image>?): Item? =
        YtmEntityParser.rowWithImages(r, precomputedImages)

    /** One `musicTwoRowItemRenderer`: an album, artist, playlist or song card (carousels, grids). */
    fun twoRow(c: JsonObject): Item? = YtmEntityParser.twoRowWithImages(c, null)

    internal fun twoRowWithImages(c: JsonObject, precomputedImages: List<Image>?): Item? =
        YtmEntityParser.twoRowWithImages(c, precomputedImages)

    fun header(answer: JsonElement): Header? = YtmEntityParser.header(answer)

    /** A song's own row in its watch-next list (`playlistPanelVideoRenderer`), or null. */
    fun watchNextTrack(videoId: String, answer: JsonElement): Track? = YtmEntityParser.watchNextTrack(videoId, answer)

    internal fun watchNextTrackFromRenderer(videoId: String, r: JsonObject): Track =
        YtmEntityParser.watchNextTrackFromRenderer(videoId, r)

    // ── Shelves, feeds, and pages ──

    /** The rows of an answer's lists (not those of its carousels of suggestions), in order, once each. */
    fun rows(answer: JsonElement): List<Item> = YtmShelfParser.rows(answer)

    fun playlistSlice(answer: JsonElement): PlaylistSlice = YtmShelfParser.playlistSlice(answer)

    fun home(answer: JsonElement): List<RecommendationShelf> = YtmShelfParser.home(answer)

    internal fun homeFromCarousels(carousels: List<JsonObject>): List<RecommendationShelf> =
        YtmShelfParser.homeFromCarousels(carousels)

    fun cards(answer: JsonElement): List<Item> = YtmShelfParser.cards(answer)

    /** The token of the answer's next page, when there is one. */
    fun continuation(answer: JsonElement): String? = YtmShelfParser.continuation(answer)

    /** A search answer: its top result, then its shelves' rows and cards, each item once. */
    fun search(answer: JsonElement): List<Item> = YtmShelfParser.search(answer)

    /** An album page: the album and its songs (their album and cover are the page's). */
    fun album(browseId: String, answer: JsonElement): Pair<Album, List<Track>> = YtmShelfParser.album(browseId, answer)

    fun artist(channelId: String, answer: JsonElement): ArtistPage = YtmShelfParser.artist(channelId, answer)
}
