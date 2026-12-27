/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.spotify.gql.GqlOps
import app.myspoti.spotify.gql.SpotifyHttp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal const val SPOTIFY_PATHFINDER_URL: String = "https://api-partner.spotify.com/pathfinder/v2/query"
internal const val SPOTIFY_WEB_API_URL: String = "https://api.spotify.com/v1"
internal const val SPOTIFY_SPCLIENT_URL: String = "https://spclient.wg.spotify.com"

internal val EMPTY_SPOTIFY_OBJECT: JsonObject = JsonObject(emptyMap())
internal val directSpotifyJson: Json = Json { ignoreUnknownKeys = true }

/**
 * Shared RPC and transport context passed from [DirectSpotifyServiceRouter] to domain handlers.
 */
internal interface DirectSpotifyRpcContext {
    fun requireHttp(): SpotifyHttp

    fun currentOps(): GqlOps

    suspend fun pathfinderQuery(name: String, hash: String, variables: JsonObject): JsonElement

    suspend fun sendWebApi(method: String, url: String, body: String? = null)

    suspend fun resolveUsername(): String
}

internal fun parseSpotifyJson(text: String): JsonElement? =
    if (text.isBlank()) null else runCatching { directSpotifyJson.parseToJsonElement(text) }.getOrNull()

internal fun spotifyUriType(uri: String): String =
    uri.split(':').getOrNull(1)?.lowercase().orEmpty()

internal fun spotifyUriId(uri: String): String =
    uri.substringAfterLast(':')

internal val JsonElement?.spotifyPrim: JsonPrimitive?
    get() = this as? JsonPrimitive

internal fun JsonObject.spotifyStr(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.spotifyStringList(key: String): List<String> =
    (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

internal fun JsonElement?.spotifyAt(path: String): JsonElement? {
    var cur = this
    for (part in path.split('.')) {
        cur = (cur as? JsonObject)?.get(part) ?: return null
    }
    return cur
}
