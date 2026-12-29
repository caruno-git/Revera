/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import app.myspoti.api.AlbumRef
import app.myspoti.api.ArtistRef
import app.myspoti.api.Playlist
import app.myspoti.api.Track
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Narrow account operations for the additive library backup. No player or UGC fallback. */
class YtmLibrarySync(private val api: InnerTube) {
    data class Slice(val tracks: List<Track>, val next: String?)

    /** Fail closed when YTM does not identify the active channel. Display names are not identities. */
    suspend fun accountId(): String {
        val answer = api.request("account/account_menu", buildJsonObject {})
        val found = YtmParse.deepMulti(answer, ACCOUNT_KEYS)
        val header = found["activeAccountHeaderRenderer"]?.singleOrNull()
            ?: error("YTM account identity unavailable")
        val channels = (YtmParse.deep(header, "browseEndpoint") +
            found["compactLinkRenderer"].orEmpty().flatMap { YtmParse.deep(it, "browseEndpoint") })
            .mapNotNull { it.str("browseId") }
            .filter { it.startsWith("UC") && it.length == 24 }.distinct()
        if (channels.size == 1) return "ytmusic:${channels.single()}"
        val handle = YtmParse.text(header.obj("channelHandle"))?.trim()
            ?.takeIf { it.startsWith("@") && it.length > 1 }
            ?: error("YTM channel handle unavailable")
        return "ytmusic:$handle"
    }

    suspend fun page(playlist: String?, cursor: String?): Slice {
        val answer = if (cursor == null) api.browse(if (playlist == null) YtmLibrary.LIKED_MUSIC else "VL" + YtmLibrary.idOf(playlist, "playlist"))
            else api.browseMore(cursor)
        // Missing expected content must not turn a refused/sign-in response into an empty library.
        check(answer["continuationContents"] != null || answer["onResponseReceivedActions"] != null ||
            YtmParse.deepAnyKey(answer, PAGE_CHECK_KEYS)) { "YTM library response unavailable" }
        val slice = YtmParse.playlistSlice(answer)
        return Slice(slice.tracks, slice.continuation)
    }

    /** Every playlist shelf, including continuation pages (not the UI's first-page-only list). */
    suspend fun playlists(): List<Playlist> {
        var answer = api.browse(YtmLibrary.LIKED_PLAYLISTS)
        val result = linkedMapOf<String, Playlist>()
        val seen = mutableSetOf<String>()
        while (true) {
            YtmParse.cards(answer).filterIsInstance<YtmParse.Item.PlaylistItem>().forEach { result[it.playlist.uri] = it.playlist }
            val token = YtmParse.continuation(answer) ?: return result.values.toList()
            check(seen.add(token)) { "YTM repeated a playlist page" }
            answer = api.browseMore(token)
        }
    }

    /** Only art-track recordings from an album response; OMV/UGC/unknown types never enter backup matching. */
    suspend fun catalogAlbum(uri: String): List<Track> {
        val id = YtmLibrary.idOf(uri, "album")
        if (!id.startsWith("MPRE") && !id.startsWith("OLAK")) return emptyList()
        val answer = try { api.browse(id) } catch (e: YtmHttpFailure) {
            if (e.status == 404 || e.status == 410) return emptyList()
            throw e
        }
        check(YtmParse.deepAnyKey(answer, ALBUM_HEADER_KEYS)) { "YTM album response unavailable" }
        val header = YtmParse.header(answer)
        val albumRef = AlbumRef("${Ytm.PROVIDER}:album:$id", header?.title.orEmpty())
        val albumArtists = header?.artists.orEmpty()
        var current = answer
        val tracks = mutableListOf<Track>()
        val seen = mutableSetOf<String>()
        while (true) {
            val shelf = catalogShelf(current)
            tracks += catalogTracksFromShelf(shelf, albumRef, albumArtists)
            val next = YtmParse.continuation(shelf) ?: return tracks.distinctBy { it.uri }
            check(seen.add(next)) { "YTM repeated an album page" }
            delay(350)
            current = api.browseMore(next)
        }
    }

    companion object {
        private val ACCOUNT_KEYS = setOf("activeAccountHeaderRenderer", "compactLinkRenderer")
        private val PAGE_CHECK_KEYS = setOf("musicPlaylistShelfRenderer", "musicPlaylistShelfContinuation", "musicShelfRenderer")
        private val ALBUM_HEADER_KEYS = setOf("musicDetailHeaderRenderer", "musicResponsiveHeaderRenderer")
        private val CATALOG_SHELF_ORDER = listOf(
            "musicPlaylistShelfRenderer", "musicPlaylistShelfContinuation",
            "musicShelfRenderer", "musicShelfContinuation", "appendContinuationItemsAction",
        )
        private val CATALOG_SHELF_KEYS = CATALOG_SHELF_ORDER.toSet()

        private fun catalogShelf(answer: JsonObject): JsonObject {
            val found = YtmParse.deepMulti(answer, CATALOG_SHELF_KEYS)
            for (key in CATALOG_SHELF_ORDER) {
                val list = found[key] ?: continue
                if (key == "appendContinuationItemsAction") {
                    val match = list.firstOrNull {
                        val target = it.str("targetId").orEmpty().lowercase()
                        "suggest" !in target && "recommend" !in target
                    }
                    if (match != null) return match
                } else if (list.isNotEmpty()) {
                    return list[0]
                }
            }
            error("YTM album tracks unavailable")
        }

        private fun catalogTracksFromShelf(shelf: JsonObject, albumRef: AlbumRef, albumArtists: List<ArtistRef>): List<Track> {
            val entries = (shelf["contents"] ?: shelf["continuationItems"]) as? JsonArray ?: error("YTM album entries unavailable")
            return entries.mapNotNull { entry ->
                val row = entry.asObj()?.obj("musicResponsiveListItemRenderer") ?: return@mapNotNull null
                val song = (YtmParse.row(row) as? YtmParse.Item.Song)?.track ?: return@mapNotNull null
                val videoId = song.uri.substringAfterLast(':')
                val official = YtmParse.deepAny(row, "watchEndpoint") {
                    it.str("videoId") == videoId && YtmJsonNav.videoType(it) == "MUSIC_VIDEO_TYPE_ATV"
                }
                if (!official) null else song.copy(album = albumRef, artists = song.artists.ifEmpty { albumArtists })
            }
        }

        /** Kept pure so catalog provenance is tested independently from account/network state. */
        internal fun catalogTracks(id: String, answer: JsonObject): List<Track> {
            val shelf = catalogShelf(answer)
            val header = YtmParse.header(answer)
            val albumRef = AlbumRef("${Ytm.PROVIDER}:album:$id", header?.title.orEmpty())
            return catalogTracksFromShelf(shelf, albumRef, header?.artists.orEmpty())
        }
    }

    /** Batch append, preserving order and duplicate occurrences. Caller reconciles target prefix after a lost response. */
    suspend fun appendBatch(playlist: String, tracks: List<String>) {
        if (tracks.isEmpty()) return
        val playlistId = YtmLibrary.idOf(playlist, "playlist")
        val videoIds = tracks.map { YtmLibrary.idOf(it, "track").also { id -> require(Ytm.isVideoId(id)) } }
        api.execute(buildJsonObject { putJsonObject("playlistEditEndpoint") {
            put("playlistId", playlistId)
            putJsonArray("actions") {
                videoIds.forEach { videoId ->
                    add(buildJsonObject { put("action", "ACTION_ADD_VIDEO"); put("addedVideoId", videoId); put("dedupeOption", "DEDUPE_OPTION_SKIP") })
                }
            }
        } })
    }

    /** A single append, preserving duplicate occurrences. Caller reconciles the complete target prefix after a lost response. */
    suspend fun append(playlist: String, track: String) = appendBatch(playlist, listOf(track))
}
