/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import app.myspoti.api.Image
import app.myspoti.api.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Account mutations use the signed-in YTM account and its own item identities. */
class YtmActions(private val api: InnerTube, private val changed: () -> Unit = {}) {
    enum class Rating { LIKE, DISLIKE, INDIFFERENT }
    data class PlaylistOption(
        val id: String, val title: String, val images: List<Image>, val selected: Boolean,
        internal val add: JsonObject?, internal val remove: JsonObject?,
    ) {
        val canAdd: Boolean get() = add != null
        val canRemove: Boolean get() = remove != null
    }

    private val lock = Mutex()
    private val memberships = YtmTtlCache<String, Boolean>(MEMBERSHIP_TTL_MS, MEMBERSHIP_CACHE_MAX)
    private val _ratings = MutableStateFlow<Map<String, Rating>>(emptyMap())
    val ratings: StateFlow<Map<String, Rating>> = _ratings

    private fun membershipKey(uri: String, playlist: String) = "${key(uri)}|$playlist"
    private fun video(uri: String): String = YtmLibrary.idOf(uri.removePrefix("catalog:"), "track").also { require(Ytm.isVideoId(it)) }
    private fun key(uri: String) = "ytmusic:track:${video(uri)}"

    suspend fun contains(uri: String, playlist: PlaylistOption): Boolean {
        if (playlist.id == "LM") return (ratings.value[key(uri)] ?: rating(uri)) == Rating.LIKE
        if (!playlist.canRemove) return false
        val cacheKey = membershipKey(uri, playlist.id)
        val previous = memberships.getEntry(cacheKey)
        if (previous != null && System.currentTimeMillis() - previous.atMs < MEMBERSHIP_TTL_MS) return previous.value
        val wanted = key(uri)
        var answer = api.browse("VL${playlist.id}")
        val seen = mutableSetOf<String>()
        var found: Boolean
        while (true) {
            found = YtmParse.rows(answer).filterIsInstance<YtmParse.Item.Song>().any { it.track.uri == wanted }
            if (found) break
            val next = YtmParse.continuation(answer) ?: break
            check(seen.add(next)) { "YouTube Music repeated a playlist page" }
            answer = api.browseMore(next)
        }
        // A mutation that completed while the read was in flight wins over the older read.
        val current = memberships.getEntry(cacheKey)
        if (current !== previous && current != null) return current.value
        memberships.put(cacheKey, found)
        return found
    }

    private suspend fun readRating(uri: String): Rating {
        val id = video(uri)
        val button = YtmParse.deepFirst(api.next(id), "likeButtonRenderer") {
            it.obj("target")?.str("videoId") == id
        } ?: error("YouTube Music did not return this track's rating")
        val rawStatus = button.str("likeStatus") ?: error("YouTube Music did not return a rating status")
        val rating = Rating.entries.firstOrNull { it.name == rawStatus }
            ?: error("YouTube Music returned an unsupported rating status: $rawStatus")
        _ratings.value = _ratings.value + (key(uri) to rating)
        return rating
    }

    suspend fun rating(uri: String): Rating = lock.withLock { readRating(uri) }
    suspend fun rate(uri: String, rating: Rating) = lock.withLock {
        api.execute(buildJsonObject { putJsonObject("likeEndpoint") { put("status", rating.name); putJsonObject("target") { put("videoId", video(uri)) } } })
        // Publish only what the account actually confirms, not an optimistic green heart.
        val confirmed = readRating(uri)
        changed()
        check(confirmed == rating) { "YouTube Music has not confirmed the rating" }
    }
    suspend fun editablePlaylist(uri: String): Boolean {
        val id = YtmLibrary.idOf(uri, "playlist")
        return id.startsWith("PL") && YtmParse.deepAny(api.browse("VL$id"), "musicEditablePlaylistDetailHeaderRenderer") { it.str("playlistId") == id }
    }
    suspend fun playlists(uri: String): List<PlaylistOption> {
        val answer = api.request("playlist/get_add_to_playlist", buildJsonObject { put("videoIds", buildJsonArray { add(video(uri)) }) })
        return YtmParse.deep(answer, "playlistAddToOptionRenderer").mapNotNull { row ->
            val id = row.str("playlistId") ?: return@mapNotNull null
            val add = row.obj("addToPlaylistServiceEndpoint")
            val remove = row.obj("removeFromPlaylistServiceEndpoint")
            if (add == null && remove == null) return@mapNotNull null
            val selected = row.str("containsSelectedVideos") in CONTAINS_SELECTED || row.bool("isSelected") == true
            PlaylistOption(id, YtmParse.text(row.obj("title")).orEmpty(), YtmParse.images(row.obj("thumbnailRenderer")), selected, add, remove)
        }
    }
    suspend fun inPlaylist(uri: String, playlist: PlaylistOption, add: Boolean) = lock.withLock {
        val command = if (add) playlist.add else playlist.remove
        api.execute(command ?: error("YouTube Music did not offer this playlist action"))
        if (playlist.id == "LM") readRating(uri)
        memberships.put(membershipKey(uri, playlist.id), add)
        changed()
    }
    suspend fun createPlaylist(title: String, track: String? = null): String = createPlaylist(title, listOfNotNull(track))
    suspend fun createPlaylist(title: String, tracks: List<String>): String = lock.withLock {
        require(title.isNotBlank())
        val answer = api.request("playlist/create", buildJsonObject {
            put("title", title.trim()); put("privacyStatus", "PRIVATE")
            if (tracks.isNotEmpty()) put("videoIds", buildJsonArray { tracks.forEach { add(video(it)) } })
        })
        val id = answer.str("playlistId") ?: error("YouTube Music did not create the playlist")
        tracks.forEach { memberships.put(membershipKey(it, id), true) }
        changed()
        "ytmusic:playlist:$id"
    }
    suspend fun renamePlaylist(uri: String, title: String) = lock.withLock {
        require(title.isNotBlank())
        api.execute(buildJsonObject { putJsonObject("playlistEditEndpoint") {
            put("playlistId", YtmLibrary.idOf(uri, "playlist"))
            put("actions", buildJsonArray { add(buildJsonObject { put("action", "ACTION_SET_PLAYLIST_NAME"); put("playlistName", title.trim()) }) })
        } })
        changed()
    }
    suspend fun deletePlaylist(uri: String) = lock.withLock {
        val id = YtmLibrary.idOf(uri, "playlist")
        require(id.startsWith("PL"))
        api.request("playlist/delete", buildJsonObject { put("playlistId", id) })
        changed()
    }
    suspend fun radio(uri: String): List<Track> {
        val id = video(uri)
        val answer = api.request("next", buildJsonObject { put("videoId", id); put("playlistId", "RDAMVM$id"); put("isAudioOnly", true) })
        return YtmParse.deep(answer, "playlistPanelVideoRenderer").mapNotNull { row -> row.str("videoId")?.let { YtmParse.watchNextTrackFromRenderer(it, row) } }
    }
    fun clear() { _ratings.value = emptyMap(); memberships.clear() }

    private companion object {
        const val MEMBERSHIP_TTL_MS = 60_000L
        const val MEMBERSHIP_CACHE_MAX = 512
        val CONTAINS_SELECTED = setOf("ALL", "SOME", "true")
    }
}
