package app.myspoti.spotify

import app.myspoti.api.AlbumRef
import app.myspoti.api.ArtistRef
import app.myspoti.api.Image
import app.myspoti.api.Page
import app.myspoti.api.Playlist
import app.myspoti.api.PlaylistAccess
import app.myspoti.api.PlaylistMember
import app.myspoti.api.PlaylistMerge
import app.myspoti.api.PlaylistSort
import app.myspoti.api.Playlists
import app.myspoti.api.RowAdder
import app.myspoti.api.Track
import app.myspoti.api.Uri
import app.myspoti.api.canonicalUri
import app.myspoti.api.sortedFor
import app.myspoti.spotify.bridge.Bridge
import app.myspoti.spotify.bridge.service
import app.myspoti.spotify.gql.Gql
import app.myspoti.spotify.gql.GqlException
import app.myspoti.spotify.gql.HttpException
import app.myspoti.spotify.gql.SpotifyHttp
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import java.util.Base64

private const val ADDED_BY_PAGE = 300

class SpotifyPlaylists(private val gql: Gql, private val bridge: Bridge, private val http: SpotifyHttp) : Playlists {
    private val libraryCache = PlaylistLibraryCache<List<Playlist>>()
    fun invalidateLibraryCache() = libraryCache.invalidate()
    private suspend fun <T> rootlistWrite(write: suspend () -> T): T = libraryCache.mutate(write)

    override suspend fun playlist(uri: Uri): Playlist =
        playlist(gql.query("fetchPlaylist", vars(
            "uri" to uri,
            "offset" to 0,
            "limit" to 1,
            "enableWatchFeedEntrypoint" to false,
            "includeEpisodeContentRatingsV2" to true,
        )).entity("data.playlistV2", "fetchPlaylist")) ?: throw GqlException("fetchPlaylist", "bad playlist")

    override suspend fun tracks(uri: Uri, offset: Int, limit: Int): Page<Track> {
        val p = gql.query("fetchPlaylistContents", vars(
            "uri" to uri,
            "offset" to offset,
            "limit" to limit,
            "includeEpisodeContentRatingsV2" to true,
        )).entity("data.playlistV2", "fetchPlaylistContents")
        val content = p.at("content")
        val items = content.list("items").mapNotNull { playlistItem(it.at("itemV2.data"), it.str("uid"))?.copy(addedAt = it.str("addedAt.isoString")) }
        val total = content.int("totalCount") ?: items.size
        return Page(items, offset, total, (offset + limit).takeIf { it < total })
    }

    private fun rootPlaylists(root: JsonElement): List<Playlist> {
        val out = mutableListOf<Playlist>()
        fun walk(items: List<JsonElement>) {
            for (item in items) when (item.str("type")) {
                "folder" -> walk(item.list("items"))
                else -> item.str("uri")?.let(::canonicalUri)?.takeIf { it.startsWith("spotify:playlist:") }?.let { uri ->
                    out += Playlist(
                        uri = uri,
                        name = item.str("name") ?: "",
                        description = item.str("description")?.ifBlank { null },
                        owner = item.str("owner.displayName") ?: item.str("owner.name"),
                        images = item.list("images").mapNotNull { i -> i.str("url")?.let { Image(it, i.int("width"), i.int("height")) } },
                        trackCount = item.int("totalLength") ?: 0,
                        editable = item.bool("isOwnedBySelf") == true || item.bool("canAdd") == true,
                    )
                }
            }
        }
        walk(root.list("items"))
        return out
    }

    override suspend fun mine(): List<Playlist> = mine(forceRefresh = false)

    /** Explicit refresh for callers that need a network read rather than a warm library. */
    override suspend fun mine(forceRefresh: Boolean): List<Playlist> {
        bridge.awaitReadyOrThrow("playlist library")
        return libraryCache.read(page = { bridge.pagesGone }, ready = { bridge.ready.value }, force = forceRefresh) {
            val root = bridge.service("RootlistAPI", "getContents")
            check((root as? JsonObject)?.get("items") is JsonArray) { "invalid rootlist response" }
            rootPlaylists(root)
        }
    }

    override suspend fun editable(): List<Playlist> {
        val me = bridge.service("UserAPI", "getUser").str("username")
        return mine().filter { it.editable || (me != null && it.owner == me) }
    }

    override suspend fun create(name: String, folderUri: Uri?): Uri = rootlistWrite {
        val where = if (folderUri != null) json(mapOf("after" to mapOf("uri" to folderUri))) else json(mapOf("before" to "start"))
        val r = bridge.service("RootlistAPI", "createPlaylist", JsonPrimitive(name), where)
        return@rootlistWrite r.str("uri") ?: (r as? JsonPrimitive)?.content ?: throw GqlException("createPlaylist", "no uri")
    }

    override suspend fun rename(uri: Uri, name: String) = updateDetails(uri, "name", JsonPrimitive(name))

    override suspend fun setDescription(uri: Uri, description: String) = updateDetails(uri, "description", JsonPrimitive(description))

    /** The base permission the page's "Make private" and "Invite collaborators" set. */
    override suspend fun access(uri: Uri): PlaylistAccess =
        PlaylistAccess.of((bridge.service("PlaylistPermissionsAPI", "getBasePermission", JsonPrimitive(uri)) as? JsonPrimitive)?.content)

    override suspend fun setAccess(uri: Uri, access: PlaylistAccess): Unit = rootlistWrite {
        if (access == PlaylistAccess.PRIVATE && published(uri)) setPublished(uri, false)
        bridge.service("PlaylistPermissionsAPI", "setBasePermission", JsonPrimitive(uri), JsonPrimitive(access.permission))
    }

    /** The library's own "public" flag on the playlist: listed on the profile. */
    override suspend fun published(uri: Uri): Boolean =
        (bridge.service("RootlistAPI", "getPublishedState", JsonPrimitive(uri)) as? JsonPrimitive)?.content == "true"

    override suspend fun setPublished(uri: Uri, published: Boolean): Unit = rootlistWrite {
        bridge.service("RootlistAPI", "setPublishedState", JsonPrimitive(uri), JsonPrimitive(published))
    }

    override suspend fun setCover(uri: Uri, jpeg: ByteArray?): Unit = rootlistWrite {
        bridge.call(
            "playlist.setCover",
            vars("uri" to uri, "jpeg" to jpeg?.let { Base64.getEncoder().encodeToString(it) }),
            timeoutMs = 60_000,
        )
    }

    /** Two updates sent back to back can lose the second one: check it landed, and resend once. */
    private suspend fun updateDetails(uri: Uri, field: String, value: JsonElement): Unit = rootlistWrite {
        repeat(2) {
            bridge.service("PlaylistAPI", "updateDetails", JsonPrimitive(uri), json(mapOf(field to value)))
            repeat(10) {
                if (bridge.service("PlaylistAPI", "getMetadata", JsonPrimitive(uri)).at(field) == value) return@rootlistWrite
                delay(300)
            }
        }
        throw GqlException("updateDetails", "$field not applied")
    }

    override suspend fun delete(uri: Uri) = unfollow(uri)

    override suspend fun follow(uri: Uri): Unit = rootlistWrite {
        bridge.service("RootlistAPI", "add", json(listOf(uri)), json(mapOf("before" to "start")))
    }

    override suspend fun unfollow(uri: Uri): Unit = rootlistWrite {
        bridge.service("RootlistAPI", "remove", json(listOf(mapOf("uri" to uri))))
    }

    override suspend fun join(uri: Uri, invitationToken: String): PlaylistAccess = rootlistWrite {
        val claimed = bridge.service("PlaylistPermissionsAPI", "claimPermissions", JsonPrimitive(uri), JsonPrimitive(invitationToken))
        val inLibrary = (bridge.service("RootlistAPI", "contains", JsonArray(listOf(JsonPrimitive(uri)))) as? JsonArray)
            ?.firstOrNull()?.jsonPrimitive?.boolean == true
        if (!inLibrary) follow(uri)
        return@rootlistWrite PlaylistAccess.of(claimed.str("userPermission.permissionLevel"))
    }

    override suspend fun collaboratorInvite(uri: Uri): String {
        val grant = bridge.service("PlaylistPermissionsAPI", "getPermissionGrant", JsonPrimitive(uri), JsonPrimitive("CONTRIBUTOR"))
        val token = grant.str("token")?.takeIf { it.isNotBlank() } ?: error("no invitation token")
        return "https://open.spotify.com/playlist/${uri.substringAfterLast(':')}?pt=$token"
    }

    override suspend fun members(uri: Uri): List<PlaylistMember> =
        bridge.service("PlaylistPermissionsAPI", "getMembers", JsonPrimitive(uri)).list("members").mapNotNull { m ->
            val username = m.str("user.username") ?: return@mapNotNull null
            PlaylistMember(
                username,
                m.str("user.displayName") ?: username,
                m.list("user.images").firstNotNullOfOrNull { it.str("url") },
                m.bool("isOwner") == true,
                isCollaborator = m.str("permissionLevel") == "CONTRIBUTOR",
            )
        }.sortedByDescending { it.isOwner }

    override suspend fun setMemberCollaborator(uri: Uri, username: String, collaborator: Boolean): Unit = rootlistWrite {
        bridge.service(
            "PlaylistPermissionsAPI",
            "setMemberPermission",
            JsonPrimitive(uri),
            JsonPrimitive(username),
            JsonPrimitive(if (collaborator) "CONTRIBUTOR" else "VIEWER"),
        )
    }

    override suspend fun removeMember(uri: Uri, username: String): Unit = rootlistWrite {
        bridge.service("PlaylistPermissionsAPI", "removeMember", JsonPrimitive(uri), JsonPrimitive(username))
    }

    override suspend fun stopCollaboration(uri: Uri): Unit = rootlistWrite {
        val public = published(uri)
        members(uri).filter { it.isCollaborator && !it.isOwner }.forEach {
            if (public) removeMember(uri, it.username) else setMemberCollaborator(uri, it.username, false)
        }
        setAccess(uri, if (public) PlaylistAccess.PUBLIC else PlaylistAccess.PRIVATE)
    }

    override suspend fun leave(uri: Uri): Unit = rootlistWrite {
        val me = bridge.service("UserAPI", "getUser").str("username")?.takeIf { it.isNotBlank() } ?: error("no signed-in user")
        if (access(uri) == PlaylistAccess.PRIVATE) unfollow(uri)
        bridge.service("PlaylistPermissionsAPI", "removeMember", JsonPrimitive(uri), JsonPrimitive(me))
    }

    override suspend fun addedBy(uri: Uri): List<RowAdder> {
        val out = ArrayList<RowAdder>()
        var offset = 0
        while (offset < 10_000) {
            val page = bridge.service(
                "PlaylistAPI",
                "getContents",
                JsonPrimitive(uri),
                json(mapOf("offset" to offset, "limit" to ADDED_BY_PAGE)),
            )
            val items = page.list("items")
            items.forEach { r ->
                val who = r.str("addedBy.username") ?: return@forEach
                out += RowAdder(r.str("uid").orEmpty(), r.str("uri").orEmpty(), who)
            }
            if (items.size < ADDED_BY_PAGE) break
            offset += items.size
        }
        return out
    }

    /** Pages through the whole playlist (100 rows a request), then sorts it on the client. */
    override suspend fun sortedTracks(uri: Uri, sort: PlaylistSort, descending: Boolean): List<Track> {
        val all = mutableListOf<Track>()
        var offset: Int? = 0
        while (offset != null) {
            val page = tracks(uri, offset, 100)
            if (page.items.isEmpty()) break
            all += page.items
            offset = page.nextOffset
        }
        return all.sortedFor(sort, descending)
    }

    override suspend fun addTracks(uri: Uri, trackUris: List<Uri>): Unit = rootlistWrite {
        for (chunk in trackUris.chunked(PlaylistMerge.CHUNK)) {
            gql.query("addToPlaylist", vars(
                "playlistItemUris" to chunk,
                "playlistUri" to uri,
                "newPosition" to mapOf("moveType" to "BOTTOM_OF_PLAYLIST", "fromUid" to null),
            ))
        }
    }

    override suspend fun removeTracks(uri: Uri, uids: List<String>): Unit = rootlistWrite {
        gql.query("removeFromPlaylist", vars("playlistUri" to uri, "uids" to uids))
    }

    override suspend fun moveTracks(uri: Uri, uids: List<String>, beforeUid: String?): Unit = rootlistWrite {
        val position = if (beforeUid == null) mapOf("moveType" to "BOTTOM_OF_PLAYLIST", "fromUid" to null)
        else mapOf("moveType" to "BEFORE_UID", "fromUid" to beforeUid)
        gql.query("moveItemsInPlaylist", vars("playlistUri" to uri, "uids" to uids, "newPosition" to position))
    }

    override suspend fun recommended(uri: Uri, limit: Int, skip: List<Uri>): List<Track> {
        val body = json(mapOf("playlistURI" to uri, "trackSkipIDs" to skip.map { it.substringAfterLast(':') }, "numResults" to limit)).toString()
        val (code, text) = http.send("POST", "https://spclient.wg.spotify.com/playlistextender/extendp/", body, contentType = "application/json")
        if (code != 200) throw HttpException(code, text.take(200))
        return Bridge.json.parseToJsonElement(text).list("recommendedTracks").mapNotNull { t ->
            val trackUri = t.str("originalId") ?: t.str("id")?.let { "spotify:track:$it" } ?: return@mapNotNull null
            Track(
                uri = trackUri,
                name = t.str("name") ?: "",
                durationMs = t.long("duration") ?: 0,
                artists = t.list("artists").mapNotNull { a -> a.str("id")?.let { ArtistRef("spotify:artist:$it", a.str("name") ?: "") } },
                album = t.obj("album")?.let { a ->
                    AlbumRef(
                        "spotify:album:" + (a.str("id") ?: ""),
                        a.str("name") ?: "",
                        listOfNotNull(
                            a.str("largeImageUrl")?.let { Image(it, 640, 640) },
                            a.str("imageUrl")?.let { Image(it, 300, 300) },
                        ),
                    )
                },
                explicit = t.bool("explicit") ?: false,
            )
        }
    }
}
