/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.spotify.bridge.BridgeException
import app.myspoti.spotify.gql.GqlOps
import app.myspoti.spotify.gql.SpotifyHttp
import kotlinx.serialization.json.Json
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
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.URLEncoder

/**
 * Pure-HTTP implementations of the Spotify Web Player bridge commands (`library.*`, `service.call`,
 * `playlist.setCover`, `gql.query`) using Pathfinder GraphQL, `spclient`, and Web API endpoints.
 */
internal class DirectSpotifyServiceRouter(
    private val httpProvider: () -> SpotifyHttp?,
    private val opsProvider: () -> GqlOps = { GqlOps.bundled() },
) {
    @Volatile private var cachedUser: JsonObject? = null

    fun forgetUser() {
        cachedUser = null
    }

    suspend fun handleGqlQuery(args: JsonObject): JsonElement {
        val name = args.str("name") ?: throw BridgeException("gql.query: missing name")
        val hash = args.str("hash") ?: opsProvider().hash(name)
        val variables = args["variables"] as? JsonObject ?: EMPTY_OBJECT
        return pathfinderQuery(name, hash, variables)
    }

    suspend fun handleLibraryContains(args: JsonObject): JsonElement {
        val uris = args.stringList("uris")
        if (uris.isEmpty()) return JsonArray(emptyList())
        val gqlResult = runCatching {
            val hash = opsProvider().hash("areEntitiesInLibrary")
            val resp = pathfinderQuery("areEntitiesInLibrary", hash, buildJsonObject {
                putJsonArray("uris") { uris.forEach { add(JsonPrimitive(it)) } }
            })
            val items = resp.at("data.lookup") as? JsonArray
            if (items != null && items.size == uris.size) {
                return@runCatching JsonArray(items.map { item ->
                    val saved = item.at("data.saved")?.prim?.booleanOrNull
                        ?: item.at("saved")?.prim?.booleanOrNull
                        ?: false
                    JsonPrimitive(saved)
                })
            }
            null
        }.getOrNull()
        if (gqlResult != null) return gqlResult

        val out = BooleanArray(uris.size)
        val grouped = uris.withIndex().groupBy { uriType(it.value) }
        for ((kind, entries) in grouped) {
            val ids = entries.map { uriId(it.value) }
            val endpoint = when (kind) {
                "track" -> "$WEB_API/me/tracks/contains?ids=${ids.joinToString(",")}"
                "album" -> "$WEB_API/me/albums/contains?ids=${ids.joinToString(",")}"
                "show" -> "$WEB_API/me/shows/contains?ids=${ids.joinToString(",")}"
                "episode" -> "$WEB_API/me/episodes/contains?ids=${ids.joinToString(",")}"
                "artist" -> "$WEB_API/me/following/contains?type=artist&ids=${ids.joinToString(",")}"
                else -> null
            } ?: continue
            val (code, body) = requireHttp().send("GET", endpoint)
            if (code == 200) {
                val arr = parseJson(body) as? JsonArray
                if (arr != null && arr.size == entries.size) {
                    entries.forEachIndexed { i, indexed ->
                        out[indexed.index] = arr[i].prim?.booleanOrNull == true
                    }
                }
            }
        }
        return JsonArray(out.map { JsonPrimitive(it) })
    }

    suspend fun handleLibraryMutate(args: JsonObject, add: Boolean): JsonElement {
        val uris = args.stringList("uris")
        if (uris.isEmpty()) return JsonNull
        val opName = if (add) "addToLibrary" else "removeFromLibrary"
        val gqlOk = runCatching {
            val hash = opsProvider().hash(opName)
            val resp = pathfinderQuery(opName, hash, buildJsonObject {
                putJsonArray("uris") { uris.forEach { add(JsonPrimitive(it)) } }
            })
            resp.at("errors") == null
        }.getOrDefault(false)
        if (gqlOk) return JsonPrimitive(true)

        val method = if (add) "PUT" else "DELETE"
        val grouped = uris.groupBy(::uriType)
        for ((kind, list) in grouped) {
            val ids = list.map(::uriId)
            when (kind) {
                "track" -> sendWebApi(method, "$WEB_API/me/tracks?ids=${ids.joinToString(",")}")
                "album" -> sendWebApi(method, "$WEB_API/me/albums?ids=${ids.joinToString(",")}")
                "show" -> sendWebApi(method, "$WEB_API/me/shows?ids=${ids.joinToString(",")}")
                "episode" -> sendWebApi(method, "$WEB_API/me/episodes?ids=${ids.joinToString(",")}")
                "artist" -> sendWebApi(method, "$WEB_API/me/following?type=artist&ids=${ids.joinToString(",")}")
                "playlist" -> ids.forEach { id ->
                    if (add) sendWebApi("PUT", "$WEB_API/playlists/$id/followers", """{"public":true}""")
                    else sendWebApi("DELETE", "$WEB_API/playlists/$id/followers")
                }
            }
        }
        return JsonPrimitive(true)
    }

    suspend fun handlePlaylistSetCover(args: JsonObject): JsonElement {
        val uri = args.str("uri") ?: throw BridgeException("playlist.setCover: missing uri")
        val id = uriId(uri)
        val jpegBase64 = args.str("jpeg")
        val http = requireHttp()
        if (jpegBase64.isNullOrBlank()) {
            val (code, text) = http.send("DELETE", "$WEB_API/playlists/$id/images")
            if (code !in 200..299 && code != 404) throw BridgeException("playlist.setCover remove HTTP $code: ${text.take(160)}")
            return JsonPrimitive(true)
        }
        val (code, text) = http.send(
            method = "PUT",
            url = "$WEB_API/playlists/$id/images",
            body = jpegBase64,
            contentType = "image/jpeg",
        )
        if (code !in 200..299) throw BridgeException("playlist.setCover HTTP $code: ${text.take(180)}")
        return JsonPrimitive(true)
    }

    suspend fun handleServiceCall(args: JsonObject): JsonElement {
        val service = args.str("service") ?: throw BridgeException("service.call: missing service")
        val method = args.str("method") ?: throw BridgeException("service.call: missing method")
        val callArgs = (args["args"] as? JsonArray).orEmpty()
        return when (service) {
            "UserAPI" -> handleUserApi(method)
            "RootlistAPI" -> handleRootlistApi(method, callArgs)
            "PlaylistAPI" -> handlePlaylistApi(method, callArgs)
            "PlaylistPermissionsAPI" -> handlePlaylistPermissionsApi(method, callArgs)
            "CollectionPlatformAPI" -> handleCollectionApi(method, callArgs)
            "RecentlyPlayedAPI" -> handleRecentlyPlayedApi(method)
            "ConnectDevicesAPI" -> handleConnectDevicesApi(method)
            "ConnectTransferAPI" -> handleConnectTransferApi(method, callArgs)
            "SocialConnectAPI" -> handleSocialConnectApi(method, callArgs)
            "PrivateSessionAPI" -> buildJsonObject { put("isSupported", false) }
            else -> throw BridgeException("service $service.$method not supported in direct HTTP mode")
        }
    }

    private suspend fun handleUserApi(method: String): JsonElement {
        if (method != "getUser") throw BridgeException("UserAPI.$method unsupported")
        cachedUser?.let { return it }
        val hash = opsProvider().hash("profileAttributes")
        val resp = pathfinderQuery("profileAttributes", hash, EMPTY_OBJECT)
        val profile = resp.at("data.me.profile") as? JsonObject ?: EMPTY_OBJECT
        val user = buildJsonObject {
            put("username", profile.str("username").orEmpty())
            put("displayName", profile.str("name") ?: profile.str("username").orEmpty())
            put("uri", profile.str("uri").orEmpty())
        }
        if (user.str("username").orEmpty().isNotBlank()) cachedUser = user
        return user
    }

    private suspend fun handleRootlistApi(method: String, args: List<JsonElement>): JsonElement = when (method) {
        "getContents" -> fetchRootlistPlaylists()
        "contains" -> {
            val requested = (args.firstOrNull() as? JsonArray).orEmpty().mapNotNull { it.prim?.contentOrNull }
            val ownedSet = fetchRootlistPlaylists().at("items").let { it as? JsonArray }.orEmpty()
                .mapNotNull { (it as? JsonObject)?.str("uri") }.toSet()
            JsonArray(requested.map { JsonPrimitive(it in ownedSet) })
        }
        "createPlaylist" -> {
            val name = args.firstOrNull()?.prim?.contentOrNull?.ifBlank { "New Playlist" } ?: "New Playlist"
            val username = handleUserApi("getUser").jsonObject.str("username")?.takeIf { it.isNotBlank() }
                ?: throw BridgeException("RootlistAPI.createPlaylist: no signed-in user")
            val encodedUser = URLEncoder.encode(username, "UTF-8")
            val payload = buildJsonObject { put("name", name); put("public", true) }.toString()
            val (code, body) = requireHttp().send("POST", "$WEB_API/users/$encodedUser/playlists", payload, contentType = "application/json")
            if (code !in 200..299) throw BridgeException("createPlaylist HTTP $code: ${body.take(180)}")
            val created = parseJson(body) as? JsonObject
            val uri = created?.str("uri") ?: created?.str("id")?.let { "spotify:playlist:$it" }
                ?: throw BridgeException("createPlaylist: missing uri")
            buildJsonObject { put("uri", uri) }
        }
        "add" -> {
            val uris = (args.firstOrNull() as? JsonArray).orEmpty().mapNotNull { it.prim?.contentOrNull }
            for (u in uris) sendWebApi("PUT", "$WEB_API/playlists/${uriId(u)}/followers", """{"public":true}""")
            JsonPrimitive(true)
        }
        "remove" -> {
            val items = (args.firstOrNull() as? JsonArray).orEmpty()
            for (item in items) {
                val u = (item as? JsonObject)?.str("uri") ?: item.prim?.contentOrNull ?: continue
                sendWebApi("DELETE", "$WEB_API/playlists/${uriId(u)}/followers")
            }
            JsonPrimitive(true)
        }
        "getPublishedState" -> {
            val id = uriId(args.firstOrNull()?.prim?.contentOrNull.orEmpty())
            val obj = runCatching { requireHttp().getJson("$WEB_API/playlists/$id?fields=public") as? JsonObject }.getOrNull()
            JsonPrimitive(obj?.get("public")?.prim?.booleanOrNull ?: true)
        }
        "setPublishedState" -> {
            val id = uriId(args.firstOrNull()?.prim?.contentOrNull.orEmpty())
            val pub = args.getOrNull(1)?.prim?.booleanOrNull == true
            sendWebApi("PUT", "$WEB_API/playlists/$id", buildJsonObject { put("public", pub) }.toString())
            JsonPrimitive(true)
        }
        else -> throw BridgeException("RootlistAPI.$method unsupported")
    }

    private suspend fun fetchRootlistPlaylists(): JsonObject {
        val meUsername = runCatching { handleUserApi("getUser").jsonObject.str("username").orEmpty() }.getOrDefault("")
        val hash = opsProvider().hash("libraryV3")
        val resp = pathfinderQuery("libraryV3", hash, buildJsonObject {
            putJsonArray("filters") { add(JsonPrimitive("Playlists")) }
            put("order", "Recents")
            put("textFilter", "")
            putJsonArray("features") {
                listOf("LIKED_SONGS", "YOUR_EPISODES_V2", "PRERELEASES", "PRERELEASES_V2", "CLIPS", "EVENTS").forEach { add(JsonPrimitive(it)) }
            }
            put("limit", 200)
            put("offset", 0)
            put("flatten", true)
            putJsonArray("expandedFolders") {}
            put("folderUri", JsonNull)
            put("includeFoldersWhenFlattening", false)
        })
        val rows = (resp.at("data.me.libraryV3.items") as? JsonArray).orEmpty()
        val items = buildJsonArray {
            for (row in rows) {
                val itemObj = row.at("item") as? JsonObject ?: continue
                val data = itemObj.at("data") as? JsonObject ?: continue
                val uri = itemObj.str("_uri") ?: data.str("uri") ?: continue
                if (!uri.contains(":playlist:")) continue
                val ownerData = data.at("ownerV2.data") as? JsonObject
                val ownerUsername = ownerData?.str("username").orEmpty()
                val ownerName = ownerData?.str("name") ?: ownerUsername
                val isSelf = meUsername.isNotBlank() && ownerUsername.equals(meUsername, ignoreCase = true)
                val collaborative = data.at("attributes")?.let { false } ?: false
                val sources = (data.at("images.items") as? JsonArray).orEmpty()
                    .flatMap { (it.at("sources") as? JsonArray).orEmpty() }
                add(buildJsonObject {
                    put("type", "playlist")
                    put("uri", uri)
                    put("name", data.str("name").orEmpty())
                    data.str("description")?.let { put("description", it) }
                    putJsonObject("owner") {
                        put("name", ownerUsername.ifBlank { ownerName })
                        put("displayName", ownerName.ifBlank { ownerUsername })
                    }
                    putJsonArray("images") {
                        sources.forEach { src ->
                            val url = (src as? JsonObject)?.str("url") ?: return@forEach
                            add(buildJsonObject {
                                put("url", url)
                                src["width"]?.prim?.intOrNull?.let { put("width", it) }
                                src["height"]?.prim?.intOrNull?.let { put("height", it) }
                            })
                        }
                    }
                    val total = data.at("content.totalCount")?.prim?.intOrNull ?: 0
                    put("totalLength", total)
                    put("isOwnedBySelf", isSelf)
                    put("canAdd", isSelf || collaborative)
                })
            }
        }
        return buildJsonObject {
            put("type", "folder")
            put("items", items)
        }
    }

    private suspend fun handlePlaylistApi(method: String, args: List<JsonElement>): JsonElement = when (method) {
        "updateDetails" -> {
            val id = uriId(args.firstOrNull()?.prim?.contentOrNull.orEmpty())
            val patch = args.getOrNull(1) as? JsonObject ?: EMPTY_OBJECT
            val body = buildJsonObject {
                patch.str("name")?.let { put("name", it) }
                patch.str("description")?.let { put("description", it) }
            }
            if (body.isNotEmpty()) sendWebApi("PUT", "$WEB_API/playlists/$id", body.toString())
            JsonPrimitive(true)
        }
        "getMetadata" -> {
            val id = uriId(args.firstOrNull()?.prim?.contentOrNull.orEmpty())
            requireHttp().getJson("$WEB_API/playlists/$id?fields=name,description,public") ?: EMPTY_OBJECT
        }
        "getContents" -> {
            val id = uriId(args.firstOrNull()?.prim?.contentOrNull.orEmpty())
            val opts = args.getOrNull(1) as? JsonObject ?: EMPTY_OBJECT
            val offset = opts["offset"]?.prim?.intOrNull ?: 0
            val limit = (opts["limit"]?.prim?.intOrNull ?: 100).coerceIn(1, 100)
            val resp = requireHttp().getJson("$WEB_API/playlists/$id/tracks?offset=$offset&limit=$limit") as? JsonObject
            val rows = (resp?.get("items") as? JsonArray).orEmpty()
            buildJsonObject {
                putJsonArray("items") {
                    rows.forEach { row ->
                        val obj = row as? JsonObject ?: return@forEach
                        val trackUri = obj.at("track.uri")?.prim?.contentOrNull ?: return@forEach
                        val addedById = obj.at("added_by.id")?.prim?.contentOrNull.orEmpty()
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

    private suspend fun handlePlaylistPermissionsApi(method: String, args: List<JsonElement>): JsonElement {
        val id = uriId(args.firstOrNull()?.prim?.contentOrNull.orEmpty())
        val baseUrl = "$SPCLIENT/playlist-permission/v1/playlist/$id"
        return when (method) {
            "getBasePermission" -> {
                val (code, text) = requireHttp().send("GET", "$baseUrl/permission")
                if (code == 200) {
                    val level = (parseJson(text) as? JsonObject)?.str("basePermission.permissionLevel")
                        ?: (parseJson(text) as? JsonObject)?.str("permissionLevel")
                    if (!level.isNullOrBlank()) return JsonPrimitive(level)
                }
                val meta = runCatching {
                    requireHttp().getJson("$WEB_API/playlists/$id?fields=public,collaborative") as? JsonObject
                }.getOrNull()
                val collab = meta?.get("collaborative")?.prim?.booleanOrNull == true
                val pub = meta?.get("public")?.prim?.booleanOrNull ?: true
                JsonPrimitive(when { collab -> "CONTRIBUTOR"; pub -> "VIEWER"; else -> "BLOCKED" })
            }
            "setBasePermission" -> {
                val level = args.getOrNull(1)?.prim?.contentOrNull ?: "VIEWER"
                val body = buildJsonObject { put("permissionLevel", level) }.toString()
                val (code, _) = requireHttp().send("PUT", "$baseUrl/permission/base", body, contentType = "application/json")
                if (code !in 200..299) {
                    val webBody = buildJsonObject {
                        put("public", level != "BLOCKED")
                        put("collaborative", level == "CONTRIBUTOR")
                    }.toString()
                    sendWebApi("PUT", "$WEB_API/playlists/$id", webBody)
                }
                JsonPrimitive(true)
            }
            "getPermissionGrant" -> {
                val level = args.getOrNull(1)?.prim?.contentOrNull ?: "CONTRIBUTOR"
                val body = buildJsonObject {
                    putJsonObject("permission") { put("permissionLevel", level) }
                    put("ttlMs", 604_800_000L)
                }.toString()
                val (code, text) = requireHttp().send("POST", "$baseUrl/permission-grant", body, contentType = "application/json")
                if (code !in 200..299) throw BridgeException("getPermissionGrant HTTP $code: ${text.take(180)}")
                parseJson(text) ?: EMPTY_OBJECT
            }
            "claimPermissions" -> {
                val token = args.getOrNull(1)?.prim?.contentOrNull.orEmpty()
                val (code, text) = requireHttp().send("POST", "$baseUrl/permission-grant/token/$token/claim")
                if (code !in 200..299) throw BridgeException("claimPermissions HTTP $code: ${text.take(180)}")
                parseJson(text) ?: EMPTY_OBJECT
            }
            "getMembers" -> {
                val (code, text) = requireHttp().send("GET", "$baseUrl/permission/members")
                if (code == 200) parseJson(text) ?: buildJsonObject { putJsonArray("members") {} }
                else buildJsonObject { putJsonArray("members") {} }
            }
            "setMemberPermission" -> {
                val user = URLEncoder.encode(args.getOrNull(1)?.prim?.contentOrNull.orEmpty(), "UTF-8")
                val level = args.getOrNull(2)?.prim?.contentOrNull ?: "VIEWER"
                val body = buildJsonObject { put("permissionLevel", level) }.toString()
                val (code, text) = requireHttp().send("POST", "$baseUrl/permission/member/user/$user", body, contentType = "application/json")
                if (code !in 200..299) throw BridgeException("setMemberPermission HTTP $code: ${text.take(180)}")
                JsonPrimitive(true)
            }
            "removeMember" -> {
                val user = URLEncoder.encode(args.getOrNull(1)?.prim?.contentOrNull.orEmpty(), "UTF-8")
                val (code, text) = requireHttp().send("DELETE", "$baseUrl/permission/member/user/$user")
                if (code !in 200..299) throw BridgeException("removeMember HTTP $code: ${text.take(180)}")
                JsonPrimitive(true)
            }
            else -> throw BridgeException("PlaylistPermissionsAPI.$method unsupported")
        }
    }

    private suspend fun handleCollectionApi(method: String, args: List<JsonElement>): JsonElement {
        val set = args.firstOrNull()?.prim?.contentOrNull ?: throw BridgeException("CollectionPlatformAPI: missing set")
        val username = handleUserApi("getUser").jsonObject.str("username").orEmpty()
        return when (method) {
            "get" -> {
                val body = buildJsonObject { put("username", username); put("set", set) }.toString()
                val (code, text) = requireHttp().send("POST", "$SPCLIENT/collection/v2/paging?market=from_token", body, contentType = "application/json")
                if (code != 200) JsonArray(emptyList()) else (parseJson(text)?.at("items") as? JsonArray) ?: JsonArray(emptyList())
            }
            "add", "remove" -> {
                val uris = (args.getOrNull(1) as? JsonArray).orEmpty().mapNotNull { it.prim?.contentOrNull }
                val op = if (method == "add") "ADD" else "REMOVE"
                val body = buildJsonObject {
                    put("username", username)
                    put("set", set)
                    putJsonArray("items") {
                        uris.forEach { u ->
                            add(buildJsonObject { put("uri", u); put("removed", op == "REMOVE") })
                        }
                    }
                }.toString()
                requireHttp().send("POST", "$SPCLIENT/collection/v2/write?market=from_token", body, contentType = "application/json")
                JsonPrimitive(true)
            }
            else -> JsonArray(emptyList())
        }
    }

    private suspend fun handleRecentlyPlayedApi(method: String): JsonElement {
        if (method != "getContexts") return JsonArray(emptyList())
        val resp = requireHttp().getJson("$WEB_API/me/player/recently-played?limit=50") as? JsonObject ?: return JsonArray(emptyList())
        val items = (resp["items"] as? JsonArray).orEmpty()
        return buildJsonArray {
            for (row in items) {
                val track = row.at("track") as? JsonObject ?: continue
                val uri = track.str("uri") ?: continue
                add(buildJsonObject {
                    put("uri", uri)
                    put("name", track.str("name").orEmpty())
                    val imgs = (track.at("album.images") as? JsonArray).orEmpty()
                    put("images", JsonArray(imgs))
                })
            }
        }
    }

    private suspend fun handleConnectDevicesApi(method: String): JsonElement {
        if (method != "getDevices") return JsonArray(emptyList())
        val resp = runCatching { requireHttp().getJson("$WEB_API/me/player/devices") as? JsonObject }.getOrNull()
        val devices = (resp?.get("devices") as? JsonArray).orEmpty()
        return buildJsonArray {
            for (dev in devices) {
                val obj = dev as? JsonObject ?: continue
                val id = obj.str("id") ?: continue
                add(buildJsonObject {
                    put("id", id)
                    put("name", obj.str("name").orEmpty())
                    put("type", obj.str("type") ?: "unknown")
                    put("isActive", obj["is_active"]?.prim?.booleanOrNull == true)
                    val pct = obj["volume_percent"]?.prim?.intOrNull
                    if (pct != null) put("volume", pct / 100.0)
                    put("isLocal", false)
                })
            }
        }
    }

    private suspend fun handleConnectTransferApi(method: String, args: List<JsonElement>): JsonElement {
        if (method != "transferPlayback") return JsonNull
        val deviceId = args.firstOrNull()?.prim?.contentOrNull ?: return JsonNull
        val play = (args.getOrNull(1) as? JsonObject)?.get("playOnTransfer")?.prim?.booleanOrNull == true
        val body = buildJsonObject {
            putJsonArray("device_ids") { add(JsonPrimitive(deviceId)) }
            put("play", play)
        }.toString()
        sendWebApi("PUT", "$WEB_API/me/player", body)
        return JsonPrimitive(true)
    }

    private suspend fun handleSocialConnectApi(method: String, args: List<JsonElement>): JsonElement = when (method) {
        "getEnabled" -> JsonPrimitive("RESTRICTED")
        "fetchCurrentSession" -> JsonNull
        "getShortInviteLink" -> {
            val token = args.firstOrNull()?.prim?.contentOrNull.orEmpty()
            JsonPrimitive("https://open.spotify.com/socialsession/$token")
        }
        else -> JsonNull
    }

    private suspend fun pathfinderQuery(name: String, hash: String, variables: JsonObject): JsonElement {
        val body = buildJsonObject {
            put("variables", variables)
            put("operationName", name)
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("version", 1)
                    put("sha256Hash", hash)
                }
            }
        }.toString()
        val (code, text) = requireHttp().send("POST", PATHFINDER_URL, body)
        if (code != 200) throw BridgeException("gql.$name HTTP $code: ${text.take(180)}")
        return parseJson(text) ?: throw BridgeException("gql.$name returned non-JSON")
    }

    private suspend fun sendWebApi(method: String, url: String, body: String? = null) {
        val (code, text) = requireHttp().send(method, url, body, contentType = "application/json")
        if (code !in 200..299) throw BridgeException("Spotify Web API $method failed HTTP $code: ${text.take(180)}")
    }

    private fun requireHttp(): SpotifyHttp =
        httpProvider() ?: throw BridgeException("Spotify HTTP client not attached")

    companion object {
        private const val PATHFINDER_URL = "https://api-partner.spotify.com/pathfinder/v2/query"
        private const val WEB_API = "https://api.spotify.com/v1"
        private const val SPCLIENT = "https://spclient.wg.spotify.com"
        private val EMPTY_OBJECT = JsonObject(emptyMap())
        private val json = Json { ignoreUnknownKeys = true }

        private fun parseJson(text: String): JsonElement? =
            runCatching { json.parseToJsonElement(text) }.getOrNull()

        private fun uriType(uri: String): String =
            uri.split(':').getOrNull(1)?.lowercase().orEmpty()

        private fun uriId(uri: String): String =
            uri.substringAfterLast(':')

        private val JsonElement?.prim: JsonPrimitive?
            get() = this as? JsonPrimitive

        private fun JsonObject.str(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull

        private fun JsonObject.stringList(key: String): List<String> =
            (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

        private fun JsonElement?.at(path: String): JsonElement? {
            var cur = this
            for (part in path.split('.')) {
                cur = (cur as? JsonObject)?.get(part) ?: return null
            }
            return cur
        }
    }
}
