/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import app.myspoti.api.Track
import kotlinx.serialization.json.*

/** Narrow account operations for the additive library backup. No player or UGC fallback. */
class YtmLibrarySync(private val api: InnerTube) {
    data class Slice(val tracks: List<Track>, val next: String?)

    /** Fail closed when YTM does not identify the active channel. Display names are not identities. */
    suspend fun accountId(): String {
        val answer = api.request("account/account_menu", buildJsonObject {})
        val header = YtmParse.deep(answer, "activeAccountHeaderRenderer").singleOrNull()
            ?: error("YTM account identity unavailable")
        val channels = (YtmParse.deep(header, "browseEndpoint") +
            YtmParse.deep(answer, "compactLinkRenderer").flatMap { YtmParse.deep(it, "browseEndpoint") })
            .mapNotNull { it["browseId"]?.jsonPrimitive?.contentOrNull }
            .filter { it.startsWith("UC") && it.length == 24 }.distinct()
        if (channels.size == 1) return "ytmusic:${channels.single()}"
        val handle = YtmParse.text(header["channelHandle"] as? JsonObject)?.trim()
            ?.takeIf { it.startsWith("@") && it.length > 1 }
            ?: error("YTM channel handle unavailable")
        return "ytmusic:$handle"
    }

    suspend fun page(playlist: String?, cursor: String?): Slice {
        val answer = if (cursor == null) api.browse(if (playlist == null) YtmLibrary.LIKED_MUSIC else "VL" + YtmLibrary.idOf(playlist, "playlist"))
            else api.browseMore(cursor)
        // Missing expected content must not turn a refused/sign-in response into an empty library.
        check(YtmParse.deep(answer, "musicPlaylistShelfRenderer").isNotEmpty() ||
            YtmParse.deep(answer, "musicPlaylistShelfContinuation").isNotEmpty() ||
            YtmParse.deep(answer, "musicShelfRenderer").isNotEmpty() ||
            answer["continuationContents"] != null || answer["onResponseReceivedActions"] != null) { "YTM library response unavailable" }
        val slice = YtmParse.playlistSlice(answer)
        return Slice(slice.tracks, slice.continuation)
    }

    /** Every playlist shelf, including continuation pages (not the UI's first-page-only list). */
    suspend fun playlists(): List<app.myspoti.api.Playlist> {
        var answer = api.browse(YtmLibrary.LIKED_PLAYLISTS)
        val result = linkedMapOf<String, app.myspoti.api.Playlist>()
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
        check(YtmParse.deep(answer, "musicDetailHeaderRenderer").isNotEmpty() ||
            YtmParse.deep(answer, "musicResponsiveHeaderRenderer").isNotEmpty()) { "YTM album response unavailable" }
        val album = YtmParse.album(id, answer).first
        var current = answer
        val tracks = mutableListOf<Track>()
        val seen = mutableSetOf<String>()
        while (true) {
            tracks += catalogTracks(id, current).map { it.copy(album = app.myspoti.api.AlbumRef(album.uri, album.name),
                artists = it.artists.ifEmpty { album.artists }) }
            val next = YtmParse.continuation(catalogShelf(current)) ?: return tracks.distinctBy { it.uri }
            check(seen.add(next)) { "YTM repeated an album page" }
            kotlinx.coroutines.delay(1_200)
            current = api.browseMore(next)
        }
    }

    companion object {
        private fun catalogShelf(answer: JsonObject): JsonObject =
            (YtmParse.deep(answer, "musicPlaylistShelfRenderer") + YtmParse.deep(answer, "musicPlaylistShelfContinuation") +
                YtmParse.deep(answer, "musicShelfRenderer") + YtmParse.deep(answer, "musicShelfContinuation") +
                YtmParse.deep(answer, "appendContinuationItemsAction").filterNot {
                    it["targetId"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase().let { id -> "suggest" in id || "recommend" in id }
                }).firstOrNull() ?: error("YTM album tracks unavailable")

        /** Kept pure so catalog provenance is tested independently from account/network state. */
        internal fun catalogTracks(id: String, answer: JsonObject): List<Track> {
            val shelf = catalogShelf(answer)
            val entries = (shelf["contents"] ?: shelf["continuationItems"]) as? JsonArray ?: error("YTM album entries unavailable")
            val album = YtmParse.album(id, answer).first
            return entries.mapNotNull { entry ->
                val row = (entry as? JsonObject)?.get("musicResponsiveListItemRenderer") as? JsonObject ?: return@mapNotNull null
                val song = (YtmParse.row(row) as? YtmParse.Item.Song)?.track ?: return@mapNotNull null
                val official = YtmParse.deep(row, "watchEndpoint").any {
                    val configs = it["watchEndpointMusicSupportedConfigs"] as? JsonObject
                    val config = configs?.get("watchEndpointMusicConfig") as? JsonObject
                    it["videoId"]?.jsonPrimitive?.contentOrNull == song.uri.substringAfterLast(':') &&
                        config?.get("musicVideoType")?.jsonPrimitive?.contentOrNull == "MUSIC_VIDEO_TYPE_ATV"
                }
                if (!official) null else song.copy(album = app.myspoti.api.AlbumRef(album.uri, album.name),
                    artists = song.artists.ifEmpty { album.artists })
            }
        }
    }

    /** A single append, preserving duplicate occurrences. Caller reconciles the complete target prefix after a lost response. */
    suspend fun append(playlist: String, track: String) {
        api.execute(buildJsonObject { putJsonObject("playlistEditEndpoint") {
            put("playlistId", YtmLibrary.idOf(playlist, "playlist"))
            putJsonArray("actions") { add(buildJsonObject {
                put("action", "ACTION_ADD_VIDEO"); put("addedVideoId", YtmLibrary.idOf(track, "track").also { require(Ytm.isVideoId(it)) })
                put("dedupeOption", "DEDUPE_OPTION_SKIP")
            }) }
        } })
    }
}
