/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import app.myspoti.api.Album
import app.myspoti.api.AlbumRef
import app.myspoti.api.Artist
import app.myspoti.api.ArtistRef
import app.myspoti.api.Image
import app.myspoti.api.Track
import app.myspoti.ytmusic.YtmParse.ArtistPage
import app.myspoti.ytmusic.YtmParse.Item
import app.myspoti.ytmusic.YtmParse.PlaylistSlice
import app.myspoti.ytmusic.YtmParse.RecommendationShelf
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.util.IdentityHashMap

/** Parses shelf, playlist, search, home, album, and artist page responses from InnerTube JSON. */
internal object YtmShelfParser {
    private val ROW_CONTAINERS = listOf(
        "musicPlaylistShelfRenderer", "musicShelfRenderer", "musicPlaylistShelfContinuation", "musicShelfContinuation",
        "appendContinuationItemsAction",
    )
    private val ROW_CONTAINER_SET = ROW_CONTAINERS.toSet()
    private val PLAYLIST_SLICE_KEYS = setOf("musicPlaylistShelfRenderer", "musicPlaylistShelfContinuation", "appendContinuationItemsAction")
    private val SEARCH_KEYS = setOf("musicCardShelfRenderer", "musicShelfRenderer", "musicTwoRowItemRenderer")
    private val ARTIST_KEYS = setOf("musicShelfRenderer", "musicTwoRowItemRenderer")

    /** The rows of an answer's lists (not those of its carousels of suggestions), in order, once each. */
    fun rows(answer: JsonElement): List<Item> {
        val byContainer = YtmJsonNav.deepMulti(answer, ROW_CONTAINER_SET)
        val found = ArrayList<JsonObject>()
        // Nested containers hold the same rows: identity keeps each row once.
        val seen = IdentityHashMap<JsonObject, Boolean>()
        for (key in ROW_CONTAINERS) {
            val containers = byContainer[key] ?: continue
            for (c in containers) for (r in YtmJsonNav.deep(c, "musicResponsiveListItemRenderer")) {
                if (seen.put(r, true) == null) found.add(r)
            }
        }
        return found.mapNotNull { YtmEntityParser.rowWithImages(it, null) }
    }

    fun playlistSlice(answer: JsonElement): PlaylistSlice {
        val found = YtmJsonNav.deepMulti(answer, PLAYLIST_SLICE_KEYS)
        val shelves = ArrayList<JsonObject>().apply {
            found["musicPlaylistShelfRenderer"]?.let(::addAll)
            found["musicPlaylistShelfContinuation"]?.let(::addAll)
        }
        val lists = if (shelves.isNotEmpty()) shelves.mapNotNull { it.arr("contents") } else
            found["appendContinuationItemsAction"].orEmpty().filterNot {
                val target = it.str("targetId").orEmpty().lowercase()
                "suggest" in target || "recommend" in target
            }.mapNotNull { it.arr("continuationItems") }
        // Read direct playlist items only: nested menus and alternative renderers are not entries.
        val tracks = ArrayList<Track>()
        val seenKeys = HashSet<String>()
        for (entries in lists) {
            for (entry in entries) {
                val song = entry.asObj()?.obj("musicResponsiveListItemRenderer")?.let { YtmEntityParser.rowWithImages(it, null) } as? Item.Song ?: continue
                val track = song.track
                if (seenKeys.add(track.uid?.takeIf(String::isNotBlank) ?: track.uri)) tracks.add(track)
            }
        }
        val next = shelves.firstNotNullOfOrNull { shelf ->
            shelf.arr("continuations")?.let { YtmJsonNav.deepFirst(it, "nextContinuationData") { c -> c.str("continuation") != null }?.str("continuation") }
        } ?: lists.firstNotNullOfOrNull { entries ->
            entries.firstNotNullOfOrNull { entry ->
                entry.asObj()?.obj("continuationItemRenderer")?.let { renderer ->
                    YtmJsonNav.deepFirst(renderer, "continuationCommand") { it.str("token") != null }?.str("token")
                        ?: YtmJsonNav.deepFirst(renderer, "nextContinuationData") { it.str("continuation") != null }?.str("continuation")
                }
            }
        }
        return PlaylistSlice(tracks, next)
    }

    fun home(answer: JsonElement): List<RecommendationShelf> =
        homeFromCarousels(YtmJsonNav.deep(answer, "musicCarouselShelfRenderer"))

    fun homeFromCarousels(carousels: List<JsonObject>): List<RecommendationShelf> =
        carousels.mapNotNull { shelf ->
            val header = shelf.obj("header")?.obj("musicCarouselShelfBasicHeaderRenderer")
            val title = YtmJsonNav.text(header?.obj("title")) ?: return@mapNotNull null
            // This shelf is the web counterpart of the mobile app's Speed dial. Match its
            // endpoint, not a translated title or a particular pinned playlist.
            val speedDial = YtmJsonNav.deepAny(header, "browseEndpoint") { it.str("browseId") == "FEmusic_listen_again" }
            val more = header?.obj("moreContentButton")?.obj("buttonRenderer")?.obj("navigationEndpoint")?.obj("browseEndpoint")
                ?: YtmJsonNav.runs(header?.obj("title")).firstOrNull()?.obj("navigationEndpoint")?.obj("browseEndpoint")
            val pinned = mutableSetOf<String>()
            val artwork = mutableMapOf<String, List<Image>>()
            val parsed = shelf.arr("contents").orEmpty().mapNotNull { entry ->
                val entryObj = entry.asObj() ?: return@mapNotNull null
                val rowRenderer = entryObj.obj("musicResponsiveListItemRenderer")
                val renderer = rowRenderer ?: entryObj.obj("musicTwoRowItemRenderer") ?: return@mapNotNull null
                val imgs = YtmJsonNav.images(renderer.obj("thumbnailRenderer") ?: renderer.obj("thumbnail"))
                val item = (if (rowRenderer != null) YtmEntityParser.rowWithImages(rowRenderer, imgs) else YtmEntityParser.twoRowWithImages(renderer, imgs))
                    ?: return@mapNotNull null
                val itemKey = YtmEntityParser.itemKey(item)
                // The default action describes the current state: KEEP_OFF removes an
                // existing pin; toggledIcon is the opposite action, not the current pin.
                if (YtmJsonNav.deepAny(renderer, "toggleMenuServiceItemRenderer") { it.obj("defaultIcon")?.str("iconType") == "KEEP_OFF" })
                    pinned += itemKey
                if (imgs.isNotEmpty()) artwork[itemKey] = imgs
                item
            }
            val items = if (speedDial) parsed else parsed.distinctBy(YtmEntityParser::itemKey)
            // Repeated items in different shelves are intentional, including pinned cards.
            if (items.isEmpty()) null else RecommendationShelf(
                title, items, speedDial, pinned, artwork,
                more?.str("browseId"), more?.str("params"),
                YtmJsonNav.text(header?.obj("strapline")).orEmpty(),
                YtmJsonNav.images(header?.obj("thumbnail")),
            )
        }

    fun cards(answer: JsonElement): List<Item> =
        YtmJsonNav.deep(answer, "musicTwoRowItemRenderer").mapNotNull { YtmEntityParser.twoRowWithImages(it, null) }

    /** The token of the answer's next page, when there is one. */
    fun continuation(answer: JsonElement): String? =
        YtmJsonNav.deepFirst(answer, "nextContinuationData") { it.str("continuation") != null }?.str("continuation")
            ?: YtmJsonNav.deepFirst(answer, "continuationCommand") { it.str("token") != null }?.str("token")

    /** The top result card of a search (`musicCardShelfRenderer`), as an item. */
    private fun topResultFrom(renderers: List<JsonObject>): List<Item> = renderers.mapNotNull { c ->
        val t = YtmJsonNav.runs(c.obj("title")).firstOrNull() ?: return@mapNotNull null
        val title = t.str("text") ?: return@mapNotNull null
        val sub = YtmJsonNav.runs(c.obj("subtitle"))
        val imgs = YtmJsonNav.images(c.obj("thumbnail"))
        val browse = YtmJsonNav.browseOf(t)
        if (browse != null) YtmEntityParser.card(title, browse.first, browse.second, sub, imgs)
        else YtmJsonNav.watchOf(t)?.str("videoId")?.let {
            Item.Song(Track(
                YtmEntityParser.uri("track", it), title,
                sub.firstNotNullOfOrNull { r -> YtmJsonNav.lengthMs(r.str("text")) } ?: 0,
                YtmEntityParser.artistsIn(sub), YtmEntityParser.albumIn(sub, imgs),
            ))
        }
    }

    /** A search answer: its top result, then its shelves' rows and cards, each item once. */
    fun search(answer: JsonElement): List<Item> {
        val found = YtmJsonNav.deepMulti(answer, SEARCH_KEYS)
        val out = ArrayList<Item>()
        val seen = HashSet<String>()
        for (item in topResultFrom(found["musicCardShelfRenderer"].orEmpty())) {
            if (seen.add(YtmEntityParser.itemKey(item))) out.add(item)
        }
        for (s in found["musicShelfRenderer"].orEmpty()) {
            for (r in YtmJsonNav.deep(s, "musicResponsiveListItemRenderer")) {
                val item = YtmEntityParser.rowWithImages(r, null) ?: continue
                if (seen.add(YtmEntityParser.itemKey(item))) out.add(item)
            }
        }
        for (c in found["musicTwoRowItemRenderer"].orEmpty()) {
            val item = YtmEntityParser.twoRowWithImages(c, null) ?: continue
            if (seen.add(YtmEntityParser.itemKey(item))) out.add(item)
        }
        return out
    }

    /** An album page: the album and its songs (their album and cover are the page's). */
    fun album(browseId: String, answer: JsonElement): Pair<Album, List<Track>> {
        val h = YtmEntityParser.header(answer)
        val name = h?.title.orEmpty()
        val images = h?.images.orEmpty()
        val ref = AlbumRef(YtmEntityParser.uri("album", browseId), name, images)
        val artists = h?.artists.orEmpty()
        val songs = rows(answer).filterIsInstance<Item.Song>().map { s ->
            val t = s.track
            t.copy(album = t.album ?: ref, artists = t.artists.filter { it.uri.isNotEmpty() }.ifEmpty { artists.ifEmpty { t.artists } })
        }
        val words = h?.subtitle.orEmpty()
        val album = Album(
            ref.uri, name, artists, images,
            type = words.firstOrNull()?.lowercase()?.takeIf { it in YtmEntityParser.ALBUM_KINDS } ?: "album",
            releaseDate = words.firstOrNull { YtmEntityParser.YEAR.matches(it) }, trackCount = songs.size,
        )
        return album to songs
    }

    fun artist(channelId: String, answer: JsonElement): ArtistPage {
        val h = YtmEntityParser.header(answer)
        val artist = Artist(YtmEntityParser.uri("artist", channelId), h?.title.orEmpty(), h?.images.orEmpty())
        val found = YtmJsonNav.deepMulti(answer, ARTIST_KEYS)
        val songs = found["musicShelfRenderer"]?.firstOrNull()?.let { s ->
            YtmJsonNav.deep(s, "musicResponsiveListItemRenderer").mapNotNull { YtmEntityParser.rowWithImages(it, null) }
        }.orEmpty().filterIsInstance<Item.Song>().map { it.track }
        val cards = found["musicTwoRowItemRenderer"].orEmpty().mapNotNull { YtmEntityParser.twoRowWithImages(it, null) }
        val albums = ArrayList<Album>()
        val related = ArrayList<Artist>()
        val artistRef by lazy(LazyThreadSafetyMode.NONE) { listOf(ArtistRef(artist.uri, artist.name)) }
        for (c in cards) {
            when (c) {
                is Item.AlbumItem -> albums.add(c.album.copy(artists = c.album.artists.ifEmpty { artistRef }))
                is Item.ArtistItem -> if (c.artist.uri != artist.uri) related.add(c.artist)
                else -> {}
            }
        }
        return ArtistPage(artist, songs, albums, related, h?.description)
    }
}
