/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.spotify.bridge.BridgeException
import app.myspoti.spotify.gql.GqlOps
import app.myspoti.spotify.gql.SpotifyHttp
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Pure-HTTP implementations of the Spotify Web Player bridge commands (`library.*`, `service.call`,
 * `playlist.setCover`, `gql.query`) using Pathfinder GraphQL, `spclient`, and Web API endpoints.
 */
internal class DirectSpotifyServiceRouter(
    private val httpProvider: () -> SpotifyHttp?,
    private val opsProvider: () -> GqlOps = { GqlOps.bundled() },
) {
    @Volatile private var cachedUser: JsonObject? = null

    private val rpcContext = object : DirectSpotifyRpcContext {
        override fun requireHttp(): SpotifyHttp = this@DirectSpotifyServiceRouter.requireHttp()

        override fun currentOps(): GqlOps = opsProvider()

        override suspend fun pathfinderQuery(name: String, hash: String, variables: JsonObject): JsonElement =
            this@DirectSpotifyServiceRouter.pathfinderQuery(name, hash, variables)

        override suspend fun sendWebApi(method: String, url: String, body: String?) =
            this@DirectSpotifyServiceRouter.sendWebApi(method, url, body)

        override suspend fun resolveUsername(): String =
            handleUserApi("getUser").jsonObject.spotifyStr("username").orEmpty()
    }

    private val libraryService = DirectSpotifyLibraryService(rpcContext)
    private val playlistService = DirectSpotifyPlaylistService(rpcContext)
    private val socialConnect = DirectSpotifySocialConnect(
        transport = object : SocialConnectTransport {
            override suspend fun send(
                method: String,
                url: String,
                body: String?,
                contentType: String,
            ): Pair<Int, String> = requireHttp().send(method, url, body, contentType = contentType)

            override suspend fun queryAccountProduct(): String? {
                val hash = opsProvider().hash("accountAttributes")
                val resp = pathfinderQuery("accountAttributes", hash, EMPTY_SPOTIFY_OBJECT)
                return resp.spotifyAt("data.me.account.product")?.spotifyPrim?.contentOrNull
            }
        },
    )

    fun forgetUser() {
        cachedUser = null
        socialConnect.forgetAccount()
    }

    suspend fun handleGqlQuery(args: JsonObject): JsonElement {
        val name = args.spotifyStr("name") ?: throw BridgeException("gql.query: missing name")
        val hash = args.spotifyStr("hash") ?: opsProvider().hash(name)
        val variables = args["variables"] as? JsonObject ?: EMPTY_SPOTIFY_OBJECT
        return pathfinderQuery(name, hash, variables)
    }

    suspend fun handleLibraryContains(args: JsonObject): JsonElement =
        libraryService.handleLibraryContains(args)

    suspend fun handleLibraryMutate(args: JsonObject, add: Boolean): JsonElement =
        libraryService.handleLibraryMutate(args, add)

    suspend fun handlePlaylistSetCover(args: JsonObject): JsonElement =
        playlistService.handlePlaylistSetCover(args)

    suspend fun handleServiceCall(args: JsonObject): JsonElement {
        val service = args.spotifyStr("service") ?: throw BridgeException("service.call: missing service")
        val method = args.spotifyStr("method") ?: throw BridgeException("service.call: missing method")
        val callArgs = (args["args"] as? JsonArray).orEmpty()
        return when (service) {
            "UserAPI" -> handleUserApi(method)
            "RootlistAPI" -> playlistService.handleRootlistApi(method, callArgs)
            "PlaylistAPI" -> playlistService.handlePlaylistApi(method, callArgs)
            "PlaylistPermissionsAPI" -> playlistService.handlePlaylistPermissionsApi(method, callArgs)
            "CollectionPlatformAPI" -> libraryService.handleCollectionApi(method, callArgs)
            "RecentlyPlayedAPI" -> handleRecentlyPlayedApi(method)
            "ConnectDevicesAPI" -> socialConnect.handleConnectDevicesApi(method, callArgs)
            "ConnectTransferAPI" -> handleConnectTransferApi(method, callArgs)
            "SocialConnectAPI" -> socialConnect.handleSocialConnectApi(method, callArgs)
            "PrivateSessionAPI" -> buildJsonObject { put("isSupported", false) }
            else -> throw BridgeException("service $service.$method not supported in direct HTTP mode")
        }
    }

    private suspend fun handleUserApi(method: String): JsonElement {
        if (method != "getUser") throw BridgeException("UserAPI.$method unsupported")
        cachedUser?.let { return it }
        val hash = opsProvider().hash("profileAttributes")
        val resp = pathfinderQuery("profileAttributes", hash, EMPTY_SPOTIFY_OBJECT)
        val profile = resp.spotifyAt("data.me.profile") as? JsonObject ?: EMPTY_SPOTIFY_OBJECT
        val user = buildJsonObject {
            put("username", profile.spotifyStr("username").orEmpty())
            put("displayName", profile.spotifyStr("name") ?: profile.spotifyStr("username").orEmpty())
            put("uri", profile.spotifyStr("uri").orEmpty())
        }
        if (user.spotifyStr("username").orEmpty().isNotBlank()) cachedUser = user
        return user
    }

    private suspend fun handleRecentlyPlayedApi(method: String): JsonElement {
        if (method != "getContexts") return JsonArray(emptyList())
        val resp = requireHttp().getJson("$SPOTIFY_WEB_API_URL/me/player/recently-played?limit=50") as? JsonObject
            ?: return JsonArray(emptyList())
        val items = (resp["items"] as? JsonArray).orEmpty()
        return buildJsonArray {
            for (row in items) {
                val track = row.spotifyAt("track") as? JsonObject ?: continue
                val uri = track.spotifyStr("uri") ?: continue
                add(buildJsonObject {
                    put("uri", uri)
                    put("name", track.spotifyStr("name").orEmpty())
                    val imgs = (track.spotifyAt("album.images") as? JsonArray).orEmpty()
                    put("images", JsonArray(imgs))
                })
            }
        }
    }

    private suspend fun handleConnectTransferApi(method: String, args: List<JsonElement>): JsonElement {
        if (method != "transferPlayback") return JsonNull
        val deviceId = args.firstOrNull()?.spotifyPrim?.contentOrNull ?: return JsonNull
        val play = (args.getOrNull(1) as? JsonObject)?.get("playOnTransfer")?.spotifyPrim?.booleanOrNull == true
        val body = buildJsonObject {
            putJsonArray("device_ids") { add(JsonPrimitive(deviceId)) }
            put("play", play)
        }.toString()
        sendWebApi("PUT", "$SPOTIFY_WEB_API_URL/me/player", body)
        return JsonPrimitive(true)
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
        val (code, text) = requireHttp().send("POST", SPOTIFY_PATHFINDER_URL, body)
        if (code != 200) throw BridgeException("gql.$name HTTP $code: ${text.take(180)}")
        return parseSpotifyJson(text) ?: throw BridgeException("gql.$name returned non-JSON")
    }

    private suspend fun sendWebApi(method: String, url: String, body: String? = null) {
        val (code, text) = requireHttp().send(method, url, body, contentType = "application/json")
        if (code !in 200..299) throw BridgeException("Spotify Web API $method failed HTTP $code: ${text.take(180)}")
    }

    private fun requireHttp(): SpotifyHttp =
        httpProvider() ?: throw BridgeException("Spotify HTTP client not attached")
}
