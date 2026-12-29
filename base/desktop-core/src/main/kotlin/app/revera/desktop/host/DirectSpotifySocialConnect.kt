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
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.URLEncoder

/**
 * HTTP and account-attribute transport abstraction for [DirectSpotifySocialConnect].
 */
internal interface SocialConnectTransport {
    suspend fun send(
        method: String,
        url: String,
        body: String? = null,
        contentType: String = "application/json",
    ): Pair<Int, String>

    suspend fun queryAccountProduct(): String? = null
}

/**
 * Pure-HTTPS implementations of Spotify `SocialConnectAPI` (Jam sessions) and cluster-first
 * `ConnectDevicesAPI` (`connect-state/v1/cluster` before Web API fallback to avoid HTTP 429
 * rate limits on Spotify TV OAuth tokens).
 */
internal class DirectSpotifySocialConnect(
    private val transport: SocialConnectTransport,
) {
    @Volatile
    private var cachedAccountProduct: String? = null

    fun forgetAccount() {
        cachedAccountProduct = null
    }

    suspend fun handleSocialConnectApi(method: String, args: List<JsonElement>): JsonElement = when (method) {
        "getEnabled" -> handleGetEnabled()
        "fetchCurrentSession" -> handleFetchCurrentSession()
        "createSession" -> handleCreateSession()
        "getShortInviteLink" -> {
            val token = args.firstOrNull()?.spotifyPrim?.contentOrNull.orEmpty()
            JsonPrimitive("https://open.spotify.com/socialsession/$token")
        }
        "removeSessionMember" -> handleRemoveSessionMember(args)
        "setParticipantVolumeControl" -> handleSetParticipantVolumeControl(args)
        else -> JsonNull
    }

    suspend fun handleConnectDevicesApi(
        method: String,
        args: List<JsonElement> = emptyList(),
    ): JsonElement {
        if (method != "getDevices") return JsonArray(emptyList())
        val includeHidden = (args.firstOrNull() as? JsonObject)
            ?.get("includeHidden")?.spotifyPrim?.booleanOrNull == true

        val clusterDevices = tryFetchClusterDevices(includeHidden = includeHidden)
        if (clusterDevices != null) return clusterDevices

        return fetchWebApiDevicesFallback()
    }

    private suspend fun handleGetEnabled(): JsonElement {
        val currentCheck = safeSend("GET", "$SPCLIENT/social-connect/v2/sessions/current")
        if (currentCheck != null && currentCheck.first in 200..299) {
            return JsonPrimitive("ENABLED")
        }

        val knownProduct = cachedAccountProduct
        if (knownProduct != null && isFreeProduct(knownProduct)) {
            return JsonPrimitive("RESTRICTED")
        }

        val probe = safeSend("GET", "$SPCLIENT/social-connect/v2/sessions/current_or_new?activate=false")
        if (probe != null) {
            when {
                probe.first in 200..299 -> return JsonPrimitive("ENABLED")
                probe.first == 403 && isFreeUserNotAllowed(probe.second) -> {
                    cachedAccountProduct = "FREE"
                    return JsonPrimitive("RESTRICTED")
                }
            }
        }

        val queriedProduct = tryQueryAccountProduct()
        if (!queriedProduct.isNullOrBlank()) {
            cachedAccountProduct = queriedProduct
            return if (isFreeProduct(queriedProduct)) {
                JsonPrimitive("RESTRICTED")
            } else {
                JsonPrimitive("ENABLED")
            }
        }
        return JsonPrimitive("UNKNOWN")
    }

    private suspend fun handleFetchCurrentSession(): JsonElement {
        val (code, body) = transport.send("GET", "$SPCLIENT/social-connect/v2/sessions/current")
        return when {
            code in 200..299 -> parseSpotifyJson(body) ?: JsonNull
            code == 404 -> JsonNull
            else -> throw BridgeException("SocialConnectAPI.fetchCurrentSession HTTP $code: ${body.take(180)}")
        }
    }

    private suspend fun handleCreateSession(): JsonElement {
        val (code, body) = transport.send(
            method = "GET",
            url = "$SPCLIENT/social-connect/v2/sessions/current_or_new?activate=true",
        )
        if (code in 200..299) {
            val product = cachedAccountProduct
            if (product != null && isFreeProduct(product)) {
                cachedAccountProduct = null
            }
            return parseSpotifyJson(body) ?: throw BridgeException("SocialConnectAPI.createSession: empty response")
        }
        if (code == 403 && isFreeUserNotAllowed(body)) {
            cachedAccountProduct = "FREE"
            throw IllegalStateException(FREE_HOST_RESTRICTED_MESSAGE)
        }
        throw BridgeException("SocialConnectAPI.createSession HTTP $code: ${body.take(180)}")
    }

    private suspend fun handleRemoveSessionMember(args: List<JsonElement>): JsonElement {
        val username = args.firstOrNull()?.spotifyPrim?.contentOrNull?.trim().orEmpty()
        if (username.isEmpty()) {
            throw BridgeException("SocialConnectAPI.removeSessionMember: missing username")
        }
        val sessionId = fetchCurrentSessionId() ?: return JsonNull
        val encodedSession = URLEncoder.encode(sessionId, Charsets.UTF_8)
        val encodedUser = URLEncoder.encode(username, Charsets.UTF_8)
        val (code, body) = transport.send(
            method = "DELETE",
            url = "$SPCLIENT/social-connect/v2/sessions/$encodedSession/members/$encodedUser",
        )
        if (code !in 200..299 && code != 404) {
            throw BridgeException("SocialConnectAPI.removeSessionMember HTTP $code: ${body.take(180)}")
        }
        return JsonPrimitive(true)
    }

    private suspend fun handleSetParticipantVolumeControl(args: List<JsonElement>): JsonElement {
        val enabled = args.firstOrNull()?.spotifyPrim?.booleanOrNull == true
        val sessionId = fetchCurrentSessionId() ?: return JsonNull
        val encodedSession = URLEncoder.encode(sessionId, Charsets.UTF_8)
        val payload = buildJsonObject { put("volume_control_enabled", enabled) }.toString()
        val (code, body) = transport.send(
            method = "PUT",
            url = "$SPCLIENT/social-connect/v2/sessions/$encodedSession/volume_control",
            body = payload,
            contentType = "application/json",
        )
        return when {
            code in 200..299 -> parseSpotifyJson(body) ?: JsonPrimitive(true)
            code == 404 || code == 405 -> JsonNull
            else -> throw BridgeException("SocialConnectAPI.setParticipantVolumeControl HTTP $code: ${body.take(180)}")
        }
    }

    private suspend fun fetchCurrentSessionId(): String? {
        val session = handleFetchCurrentSession() as? JsonObject ?: return null
        return session.spotifyStr("session_id")?.takeIf { it.isNotBlank() }
            ?: session.spotifyStr("sessionId")?.takeIf { it.isNotBlank() }
    }

    private suspend fun tryFetchClusterDevices(includeHidden: Boolean): JsonArray? {
        val resp = safeSend("GET", "$SPCLIENT/connect-state/v1/cluster") ?: return null
        if (resp.first !in 200..299) return null
        val root = parseSpotifyJson(resp.second) as? JsonObject ?: return null
        val cluster = root["cluster"] as? JsonObject ?: root
        val devicesMap = cluster["devices"] as? JsonObject ?: return null
        val activeDeviceId = cluster.spotifyStr("active_device_id")?.takeIf { it.isNotBlank() }

        return buildJsonArray {
            for ((keyId, rawDevice) in devicesMap) {
                val dev = rawDevice as? JsonObject ?: continue
                val id = dev.spotifyStr("device_id")?.takeIf { it.isNotBlank() } ?: keyId
                if (id.isBlank()) continue
                if (!includeHidden && isHiddenClusterDevice(id, dev)) continue
                add(buildJsonObject {
                    put("id", id)
                    put("name", dev.spotifyStr("name").orEmpty())
                    put("type", dev.spotifyStr("device_type") ?: dev.spotifyStr("type") ?: "unknown")
                    put("isActive", activeDeviceId != null && id == activeDeviceId)
                    val rawVolume = dev["volume"]?.spotifyPrim?.longOrNull
                    if (rawVolume != null) {
                        put("volume", (rawVolume.toDouble() / MAX_CONNECT_VOLUME).coerceIn(0.0, 1.0))
                    }
                    put("isLocal", dev["is_local"]?.spotifyPrim?.booleanOrNull == true)
                })
            }
        }
    }

    private suspend fun fetchWebApiDevicesFallback(): JsonArray {
        val resp = safeSend("GET", "$WEB_API/me/player/devices") ?: return JsonArray(emptyList())
        if (resp.first !in 200..299) return JsonArray(emptyList())
        val obj = parseSpotifyJson(resp.second) as? JsonObject ?: return JsonArray(emptyList())
        val devices = (obj["devices"] as? JsonArray).orEmpty()
        return buildJsonArray {
            for (dev in devices) {
                val item = dev as? JsonObject ?: continue
                val id = item.spotifyStr("id") ?: continue
                add(buildJsonObject {
                    put("id", id)
                    put("name", item.spotifyStr("name").orEmpty())
                    put("type", item.spotifyStr("type") ?: "unknown")
                    put("isActive", item["is_active"]?.spotifyPrim?.booleanOrNull == true)
                    val pct = item["volume_percent"]?.spotifyPrim?.intOrNull
                    if (pct != null) put("volume", (pct / 100.0).coerceIn(0.0, 1.0))
                    put("isLocal", false)
                })
            }
        }
    }

    private suspend fun safeSend(method: String, url: String): Pair<Int, String>? = try {
        transport.send(method, url)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun tryQueryAccountProduct(): String? = try {
        transport.queryAccountProduct()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        const val SPCLIENT = SPOTIFY_SPCLIENT_URL
        const val WEB_API = SPOTIFY_WEB_API_URL
        const val FREE_HOST_RESTRICTED_MESSAGE =
            "Spotify restricts hosting Spotify Jams to Premium accounts. Create a Revera Room instead, or join an existing Spotify Jam."
        private const val MAX_CONNECT_VOLUME = 65_535.0

        private fun isFreeProduct(product: String): Boolean =
            product.equals("FREE", ignoreCase = true) || product.equals("OPEN", ignoreCase = true)

        private fun isFreeUserNotAllowed(body: String): Boolean =
            body.contains("FREE_USER_NOT_ALLOWED", ignoreCase = true) ||
                body.contains("not allowed", ignoreCase = true)

        private fun isHiddenClusterDevice(id: String, device: JsonObject): Boolean {
            if (id.startsWith("hobs_", ignoreCase = true)) return true
            val capabilities = device["capabilities"] as? JsonObject ?: return false
            if (capabilities["hidden"]?.spotifyPrim?.booleanOrNull == true) return true
            if (capabilities["can_be_player"]?.spotifyPrim?.booleanOrNull == false) return true
            return false
        }
    }
}
