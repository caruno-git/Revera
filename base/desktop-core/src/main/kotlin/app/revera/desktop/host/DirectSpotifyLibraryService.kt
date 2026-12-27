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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Direct-HTTP handler for Spotify library membership, save/remove mutations, and
 * `CollectionPlatformAPI` operations.
 */
internal class DirectSpotifyLibraryService(
    private val ctx: DirectSpotifyRpcContext,
) {
    suspend fun handleLibraryContains(args: JsonObject): JsonElement {
        val uris = args.spotifyStringList("uris")
        if (uris.isEmpty()) return JsonArray(emptyList())
        val gqlResult = try {
            val hash = ctx.currentOps().hash("areEntitiesInLibrary")
            val resp = ctx.pathfinderQuery("areEntitiesInLibrary", hash, buildJsonObject {
                putJsonArray("uris") { uris.forEach { add(JsonPrimitive(it)) } }
            })
            val items = resp.spotifyAt("data.lookup") as? JsonArray
            if (items != null && items.size == uris.size) {
                JsonArray(items.map { item ->
                    val saved = item.spotifyAt("data.saved")?.spotifyPrim?.booleanOrNull
                        ?: item.spotifyAt("saved")?.spotifyPrim?.booleanOrNull
                        ?: false
                    JsonPrimitive(saved)
                })
            } else {
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (gqlResult != null) return gqlResult

        val out = BooleanArray(uris.size)
        val grouped = uris.withIndex().groupBy { spotifyUriType(it.value) }
        for ((kind, entries) in grouped) {
            val ids = entries.map { spotifyUriId(it.value) }
            val endpoint = when (kind) {
                "track" -> "$SPOTIFY_WEB_API_URL/me/tracks/contains?ids=${ids.joinToString(",")}"
                "album" -> "$SPOTIFY_WEB_API_URL/me/albums/contains?ids=${ids.joinToString(",")}"
                "show" -> "$SPOTIFY_WEB_API_URL/me/shows/contains?ids=${ids.joinToString(",")}"
                "episode" -> "$SPOTIFY_WEB_API_URL/me/episodes/contains?ids=${ids.joinToString(",")}"
                "artist" -> "$SPOTIFY_WEB_API_URL/me/following/contains?type=artist&ids=${ids.joinToString(",")}"
                else -> null
            } ?: continue
            val (code, body) = ctx.requireHttp().send("GET", endpoint)
            if (code == 200) {
                val arr = parseSpotifyJson(body) as? JsonArray
                if (arr != null && arr.size == entries.size) {
                    entries.forEachIndexed { i, indexed ->
                        out[indexed.index] = arr[i].spotifyPrim?.booleanOrNull == true
                    }
                }
            }
        }
        return JsonArray(out.map { JsonPrimitive(it) })
    }

    suspend fun handleLibraryMutate(args: JsonObject, add: Boolean): JsonElement {
        val uris = args.spotifyStringList("uris")
        if (uris.isEmpty()) return JsonNull
        val opName = if (add) "addToLibrary" else "removeFromLibrary"
        val gqlOk = try {
            val hash = ctx.currentOps().hash(opName)
            val resp = ctx.pathfinderQuery(opName, hash, buildJsonObject {
                putJsonArray("uris") { uris.forEach { add(JsonPrimitive(it)) } }
            })
            resp.spotifyAt("errors") == null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (gqlOk) return JsonPrimitive(true)

        val method = if (add) "PUT" else "DELETE"
        val grouped = uris.groupBy(::spotifyUriType)
        for ((kind, list) in grouped) {
            val ids = list.map(::spotifyUriId)
            when (kind) {
                "track" -> ctx.sendWebApi(method, "$SPOTIFY_WEB_API_URL/me/tracks?ids=${ids.joinToString(",")}")
                "album" -> ctx.sendWebApi(method, "$SPOTIFY_WEB_API_URL/me/albums?ids=${ids.joinToString(",")}")
                "show" -> ctx.sendWebApi(method, "$SPOTIFY_WEB_API_URL/me/shows?ids=${ids.joinToString(",")}")
                "episode" -> ctx.sendWebApi(method, "$SPOTIFY_WEB_API_URL/me/episodes?ids=${ids.joinToString(",")}")
                "artist" -> ctx.sendWebApi(method, "$SPOTIFY_WEB_API_URL/me/following?type=artist&ids=${ids.joinToString(",")}")
                "playlist" -> ids.forEach { id ->
                    if (add) {
                        ctx.sendWebApi("PUT", "$SPOTIFY_WEB_API_URL/playlists/$id/followers", """{"public":true}""")
                    } else {
                        ctx.sendWebApi("DELETE", "$SPOTIFY_WEB_API_URL/playlists/$id/followers")
                    }
                }
            }
        }
        return JsonPrimitive(true)
    }

    suspend fun handleCollectionApi(method: String, args: List<JsonElement>): JsonElement {
        val set = args.firstOrNull()?.spotifyPrim?.contentOrNull
            ?: throw BridgeException("CollectionPlatformAPI: missing set")
        val username = ctx.resolveUsername()
        return when (method) {
            "get" -> {
                val body = buildJsonObject { put("username", username); put("set", set) }.toString()
                val (code, text) = ctx.requireHttp().send(
                    "POST",
                    "$SPOTIFY_SPCLIENT_URL/collection/v2/paging?market=from_token",
                    body,
                    contentType = "application/json",
                )
                if (code != 200) {
                    JsonArray(emptyList())
                } else {
                    (parseSpotifyJson(text)?.spotifyAt("items") as? JsonArray) ?: JsonArray(emptyList())
                }
            }
            "add", "remove" -> {
                val uris = (args.getOrNull(1) as? JsonArray).orEmpty().mapNotNull { it.spotifyPrim?.contentOrNull }
                val removed = method == "remove"
                val body = buildJsonObject {
                    put("username", username)
                    put("set", set)
                    putJsonArray("items") {
                        uris.forEach { u ->
                            add(buildJsonObject { put("uri", u); put("removed", removed) })
                        }
                    }
                }.toString()
                ctx.requireHttp().send(
                    "POST",
                    "$SPOTIFY_SPCLIENT_URL/collection/v2/write?market=from_token",
                    body,
                    contentType = "application/json",
                )
                JsonPrimitive(true)
            }
            else -> JsonArray(emptyList())
        }
    }
}
