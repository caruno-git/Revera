/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.spotify.bridge.BridgeException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.URLEncoder

/**
 * Direct-HTTP handler for Spotify `RootlistAPI`, `PlaylistAPI`, `PlaylistPermissionsAPI`, and
 * `playlist.setCover`.
 */
internal class DirectSpotifyPlaylistService(
    private val ctx: DirectSpotifyRpcContext,
) {
    suspend fun handlePlaylistSetCover(args: JsonObject): JsonElement {
        val uri = args.spotifyStr("uri") ?: throw BridgeException("playlist.setCover: missing uri")
        val id = spotifyUriId(uri)
        val jpegBase64 = args.spotifyStr("jpeg")
        val http = ctx.requireHttp()
        if (jpegBase64.isNullOrBlank()) {
            val (code, text) = http.send("DELETE", "$SPOTIFY_WEB_API_URL/playlists/$id/images")
            if (code !in 200..299 && code != 404) {
                throw BridgeException("playlist.setCover remove HTTP $code: ${text.take(160)}")
            }
            return JsonPrimitive(true)
        }
        val (code, text) = http.send(
            method = "PUT",
            url = "$SPOTIFY_WEB_API_URL/playlists/$id/images",
            body = jpegBase64,
            contentType = "image/jpeg",
        )
        if (code !in 200..299) {
            throw BridgeException("playlist.setCover HTTP $code: ${text.take(180)}")
        }
        return JsonPrimitive(true)
    }

    suspend fun handleRootlistApi(method: String, args: List<JsonElement>): JsonElement = when (method) {
        "getContents" -> fetchRootlistPlaylists()
        "contains" -> {
            val requested = (args.firstOrNull() as? JsonArray).orEmpty().mapNotNull { it.spotifyPrim?.contentOrNull }
            val ownedSet = fetchRootlistPlaylists().spotifyAt("items").let { it as? JsonArray }.orEmpty()
                .mapNotNull { (it as? JsonObject)?.spotifyStr("uri") }.toSet()
            JsonArray(requested.map { JsonPrimitive(it in ownedSet) })
        }
        "createPlaylist" -> {
            val name = args.firstOrNull()?.spotifyPrim?.contentOrNull?.ifBlank { "New Playlist" } ?: "New Playlist"
            val username = ctx.resolveUsername().takeIf { it.isNotBlank() }
                ?: throw BridgeException("RootlistAPI.createPlaylist: no signed-in user")
            val encodedUser = URLEncoder.encode(username, Charsets.UTF_8)
            val payload = buildJsonObject { put("name", name); put("public", true) }.toString()
            val (code, body) = ctx.requireHttp().send(
                "POST",
                "$SPOTIFY_WEB_API_URL/users/$encodedUser/playlists",
                payload,
                contentType = "application/json",
            )
            if (code !in 200..299) throw BridgeException("createPlaylist HTTP $code: ${body.take(180)}")
            val created = parseSpotifyJson(body) as? JsonObject
            val uri = created?.spotifyStr("uri") ?: created?.spotifyStr("id")?.let { "spotify:playlist:$it" }
                ?: throw BridgeException("createPlaylist: missing uri")
            buildJsonObject { put("uri", uri) }
        }
        "add" -> {
            val uris = (args.firstOrNull() as? JsonArray).orEmpty().mapNotNull { it.spotifyPrim?.contentOrNull }
            for (u in uris) {
                ctx.sendWebApi("PUT", "$SPOTIFY_WEB_API_URL/playlists/${spotifyUriId(u)}/followers", """{"public":true}""")
            }
            JsonPrimitive(true)
        }
        "remove" -> {
            val items = (args.firstOrNull() as? JsonArray).orEmpty()
            for (item in items) {
                val u = (item as? JsonObject)?.spotifyStr("uri") ?: item.spotifyPrim?.contentOrNull ?: continue
                ctx.sendWebApi("DELETE", "$SPOTIFY_WEB_API_URL/playlists/${spotifyUriId(u)}/followers")
            }
            JsonPrimitive(true)
        }
        "getPublishedState" -> {
            val id = spotifyUriId(args.firstOrNull()?.spotifyPrim?.contentOrNull.orEmpty())
            val obj = try {
                ctx.requireHttp().getJson("$SPOTIFY_WEB_API_URL/playlists/$id?fields=public") as? JsonObject
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            JsonPrimitive(obj?.get("public")?.spotifyPrim?.booleanOrNull ?: true)
        }
        "setPublishedState" -> {
            val id = spotifyUriId(args.firstOrNull()?.spotifyPrim?.contentOrNull.orEmpty())
            val pub = args.getOrNull(1)?.spotifyPrim?.booleanOrNull == true
            ctx.sendWebApi("PUT", "$SPOTIFY_WEB_API_URL/playlists/$id", buildJsonObject { put("public", pub) }.toString())
            JsonPrimitive(true)
        }
        else -> throw BridgeException("RootlistAPI.$method unsupported")
    }

    suspend fun handlePlaylistApi(method: String, args: List<JsonElement>): JsonElement = when (method) {
        "updateDetails" -> {
            val id = spotifyUriId(args.firstOrNull()?.spotifyPrim?.contentOrNull.orEmpty())
            val patch = args.getOrNull(1) as? JsonObject ?: EMPTY_SPOTIFY_OBJECT
            val body = buildJsonObject {
                patch.spotifyStr("name")?.let { put("name", it) }
                patch.spotifyStr("description")?.let { put("description", it) }
            }
            if (body.isNotEmpty()) ctx.sendWebApi("PUT", "$SPOTIFY_WEB_API_URL/playlists/$id", body.toString())
            JsonPrimitive(true)
        }
        "getMetadata" -> {
            val id = spotifyUriId(args.firstOrNull()?.spotifyPrim?.contentOrNull.orEmpty())
            ctx.requireHttp().getJson("$SPOTIFY_WEB_API_URL/playlists/$id?fields=name,description,public")
                ?: EMPTY_SPOTIFY_OBJECT
        }
        "getContents" -> {
            val id = spotifyUriId(args.firstOrNull()?.spotifyPrim?.contentOrNull.orEmpty())
            val opts = args.getOrNull(1) as? JsonObject ?: EMPTY_SPOTIFY_OBJECT
            val offset = opts["offset"]?.spotifyPrim?.intOrNull ?: 0
            val limit = (opts["limit"]?.spotifyPrim?.intOrNull ?: 100).coerceIn(1, 100)
            val resp = ctx.requireHttp().getJson("$SPOTIFY_WEB_API_URL/playlists/$id/tracks?offset=$offset&limit=$limit") as? JsonObject
            val rows = (resp?.get("items") as? JsonArray).orEmpty()
            buildJsonObject {
                putJsonArray("items") {
                    rows.forEach { row ->
                        val obj = row as? JsonObject ?: return@forEach
                        val trackUri = obj.spotifyAt("track.uri")?.spotifyPrim?.contentOrNull ?: return@forEach
                        val addedById = obj.spotifyAt("added_by.id")?.spotifyPrim?.contentOrNull.orEmpty()
                        add(buildJsonObject {
                            put("uid", "")
                            put("uri", trackUri)
                            putJsonObject("addedBy") { put("username", addedById) }
                        })
                    }
                }
            }
        }
        else -> throw BridgeException("PlaylistAPI.$method unsupported")
    }

    suspend fun handlePlaylistPermissionsApi(method: String, args: List<JsonElement>): JsonElement {
        val id = spotifyUriId(args.firstOrNull()?.spotifyPrim?.contentOrNull.orEmpty())
        val baseUrl = "$SPOTIFY_SPCLIENT_URL/playlist-permission/v1/playlist/$id"
        return when (method) {
            "getBasePermission" -> fetchBasePermission(id, baseUrl)
            "setBasePermission" -> {
                val level = args.getOrNull(1)?.spotifyPrim?.contentOrNull ?: "VIEWER"
                val body = buildJsonObject { put("permissionLevel", level) }.toString()
                val (code, _) = ctx.requireHttp().send("PUT", "$baseUrl/permission/base", body, contentType = "application/json")
                if (code !in 200..299) {
                    val webBody = buildJsonObject {
                        put("public", level != "BLOCKED")
                        put("collaborative", level == "CONTRIBUTOR")
                    }.toString()
                    ctx.sendWebApi("PUT", "$SPOTIFY_WEB_API_URL/playlists/$id", webBody)
                }
                JsonPrimitive(true)
            }
            "getPermissionGrant" -> {
                val level = args.getOrNull(1)?.spotifyPrim?.contentOrNull ?: "CONTRIBUTOR"
                val body = buildJsonObject {
                    putJsonObject("permission") { put("permissionLevel", level) }
                    put("ttlMs", PERMISSION_GRANT_TTL_MS)
                }.toString()
                val (code, text) = ctx.requireHttp().send("POST", "$baseUrl/permission-grant", body, contentType = "application/json")
                if (code !in 200..299) throw BridgeException("getPermissionGrant HTTP $code: ${text.take(180)}")
                parseSpotifyJson(text) ?: EMPTY_SPOTIFY_OBJECT
            }
            "claimPermissions" -> {
                val token = args.getOrNull(1)?.spotifyPrim?.contentOrNull.orEmpty()
                val (code, text) = ctx.requireHttp().send("POST", "$baseUrl/permission-grant/token/$token/claim")
                if (code !in 200..299) throw BridgeException("claimPermissions HTTP $code: ${text.take(180)}")
                parseSpotifyJson(text) ?: EMPTY_SPOTIFY_OBJECT
            }
            "getMembers" -> {
                val (code, text) = ctx.requireHttp().send("GET", "$baseUrl/permission/members")
                if (code == 200) {
                    parseSpotifyJson(text) ?: buildJsonObject { putJsonArray("members") {} }
                } else {
                    buildJsonObject { putJsonArray("members") {} }
                }
            }
            "setMemberPermission" -> {
                val user = URLEncoder.encode(args.getOrNull(1)?.spotifyPrim?.contentOrNull.orEmpty(), Charsets.UTF_8)
                val level = args.getOrNull(2)?.spotifyPrim?.contentOrNull ?: "VIEWER"
                val body = buildJsonObject { put("permissionLevel", level) }.toString()
                val (code, text) = ctx.requireHttp().send("POST", "$baseUrl/permission/member/user/$user", body, contentType = "application/json")
                if (code !in 200..299) throw BridgeException("setMemberPermission HTTP $code: ${text.take(180)}")
                JsonPrimitive(true)
            }
            "removeMember" -> {
                val user = URLEncoder.encode(args.getOrNull(1)?.spotifyPrim?.contentOrNull.orEmpty(), Charsets.UTF_8)
                val (code, text) = ctx.requireHttp().send("DELETE", "$baseUrl/permission/member/user/$user")
                if (code !in 200..299) throw BridgeException("removeMember HTTP $code: ${text.take(180)}")
                JsonPrimitive(true)
            }
            else -> throw BridgeException("PlaylistPermissionsAPI.$method unsupported")
        }
    }

    private suspend fun fetchBasePermission(id: String, baseUrl: String): JsonElement {
        val (code, text) = ctx.requireHttp().send("GET", "$baseUrl/permission")
        if (code == 200) {
            val parsed = parseSpotifyJson(text) as? JsonObject
            val level = parsed?.spotifyStr("basePermission.permissionLevel")
                ?: parsed?.spotifyAt("basePermission.permissionLevel")?.spotifyPrim?.contentOrNull
                ?: parsed?.spotifyStr("permissionLevel")
            if (!level.isNullOrBlank()) return JsonPrimitive(level)
        }
        val meta = try {
            ctx.requireHttp().getJson("$SPOTIFY_WEB_API_URL/playlists/$id?fields=public,collaborative") as? JsonObject
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val collab = meta?.get("collaborative")?.spotifyPrim?.booleanOrNull == true
        val pub = meta?.get("public")?.spotifyPrim?.booleanOrNull ?: true
        return JsonPrimitive(
            when {
                collab -> "CONTRIBUTOR"
                pub -> "VIEWER"
                else -> "BLOCKED"
            },
        )
    }

    private suspend fun fetchRootlistPlaylists(): JsonObject {
        val meUsername = try {
            ctx.resolveUsername()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ""
        }
        val hash = ctx.currentOps().hash("libraryV3")
        val resp = ctx.pathfinderQuery("libraryV3", hash, buildJsonObject {
            putJsonArray("filters") { add(JsonPrimitive("Playlists")) }
            put("order", "Recents")
            put("textFilter", "")
            putJsonArray("features") {
                LIBRARY_V3_FEATURES.forEach { add(JsonPrimitive(it)) }
            }
            put("limit", 200)
            put("offset", 0)
            put("flatten", true)
            putJsonArray("expandedFolders") {}
            put("folderUri", JsonNull)
            put("includeFoldersWhenFlattening", false)
        })
        val rows = (resp.spotifyAt("data.me.libraryV3.items") as? JsonArray).orEmpty()
        val items = buildJsonArray {
            for (row in rows) {
                val itemObj = row.spotifyAt("item") as? JsonObject ?: continue
                val data = itemObj.spotifyAt("data") as? JsonObject ?: continue
                val uri = itemObj.spotifyStr("_uri") ?: data.spotifyStr("uri") ?: continue
                if (!uri.contains(":playlist:")) continue
                val ownerData = data.spotifyAt("ownerV2.data") as? JsonObject
                val ownerUsername = ownerData?.spotifyStr("username").orEmpty()
                val ownerName = ownerData?.spotifyStr("name") ?: ownerUsername
                val isSelf = meUsername.isNotBlank() && ownerUsername.equals(meUsername, ignoreCase = true)
                val sources = (data.spotifyAt("images.items") as? JsonArray).orEmpty()
                    .flatMap { (it.spotifyAt("sources") as? JsonArray).orEmpty() }
                add(buildJsonObject {
                    put("type", "playlist")
                    put("uri", uri)
                    put("name", data.spotifyStr("name").orEmpty())
                    data.spotifyStr("description")?.let { put("description", it) }
                    putJsonObject("owner") {
                        put("name", ownerUsername.ifBlank { ownerName })
                        put("displayName", ownerName.ifBlank { ownerUsername })
                    }
                    putJsonArray("images") {
                        sources.forEach { src ->
                            val url = (src as? JsonObject)?.spotifyStr("url") ?: return@forEach
                            add(buildJsonObject {
                                put("url", url)
                                src["width"]?.spotifyPrim?.intOrNull?.let { put("width", it) }
                                src["height"]?.spotifyPrim?.intOrNull?.let { put("height", it) }
                            })
                        }
                    }
                    val total = data.spotifyAt("content.totalCount")?.spotifyPrim?.intOrNull ?: 0
                    put("totalLength", total)
                    put("isOwnedBySelf", isSelf)
                    put("canAdd", isSelf)
                })
            }
        }
        return buildJsonObject {
            put("type", "folder")
            put("items", items)
        }
    }

    companion object {
        private const val PERMISSION_GRANT_TTL_MS = 604_800_000L
        private val LIBRARY_V3_FEATURES = listOf(
            "LIKED_SONGS",
            "YOUR_EPISODES_V2",
            "PRERELEASES",
            "PRERELEASES_V2",
            "CLIPS",
            "EVENTS",
        )
    }
}
