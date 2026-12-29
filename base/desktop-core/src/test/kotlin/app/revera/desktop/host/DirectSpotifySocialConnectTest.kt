/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DirectSpotifySocialConnectTest {

    @Test
    fun `getEnabled distinguishes active session premium probe and free 403 restriction`() = runBlocking {
        // Active session -> ENABLED immediately.
        val activeClient = DirectSpotifySocialConnect(
            FakeTransport { method, url, _ ->
                assertEquals("GET", method)
                assertTrue(url.endsWith("/social-connect/v2/sessions/current"))
                200 to """{"session_id":"sess-1"}"""
            },
        )
        assertEquals(
            JsonPrimitive("ENABLED"),
            activeClient.handleSocialConnectApi("getEnabled", emptyList()),
        )

        // Premium account with no active session -> current 404, current_or_new?activate=false 200 -> ENABLED.
        val premiumClient = DirectSpotifySocialConnect(
            FakeTransport { _, url, _ ->
                when {
                    url.endsWith("/sessions/current") -> 404 to "{}"
                    url.contains("current_or_new?activate=false") -> 200 to """{"session_id":"new-1"}"""
                    else -> 500 to "{}"
                }
            },
        )
        assertEquals(
            JsonPrimitive("ENABLED"),
            premiumClient.handleSocialConnectApi("getEnabled", emptyList()),
        )

        // Free account -> current 404, current_or_new?activate=false 403 FREE_USER_NOT_ALLOWED -> RESTRICTED.
        val freeClient = DirectSpotifySocialConnect(
            FakeTransport { _, url, _ ->
                when {
                    url.endsWith("/sessions/current") -> 404 to "{}"
                    url.contains("current_or_new?activate=false") ->
                        403 to """{"error":"FREE_USER_NOT_ALLOWED","message":"Free users cannot host"}"""
                    else -> 500 to "{}"
                }
            },
        )
        assertEquals(
            JsonPrimitive("RESTRICTED"),
            freeClient.handleSocialConnectApi("getEnabled", emptyList()),
        )
    }

    @Test
    fun `fetchCurrentSession returns parsed json on 200 and JsonNull on 404`() = runBlocking {
        var status = 200
        val client = DirectSpotifySocialConnect(
            FakeTransport { _, _, _ ->
                if (status == 200) 200 to """{"session_id":"jam-88","join_session_token":"tok88"}"""
                else 404 to ""
            },
        )

        val fetched = client.handleSocialConnectApi("fetchCurrentSession", emptyList()) as JsonObject
        assertEquals("jam-88", fetched["session_id"]?.jsonPrimitive?.contentOrNull)
        assertEquals("tok88", fetched["join_session_token"]?.jsonPrimitive?.contentOrNull)

        status = 404
        assertEquals(JsonNull, client.handleSocialConnectApi("fetchCurrentSession", emptyList()))
    }

    @Test
    fun `createSession returns session on 200 and throws friendly IllegalStateException on free 403`() = runBlocking {
        val premiumClient = DirectSpotifySocialConnect(
            FakeTransport { method, url, _ ->
                assertEquals("GET", method)
                assertTrue(url.endsWith("/social-connect/v2/sessions/current_or_new?activate=true"))
                200 to """{"session_id":"host-77","join_session_token":"tok77"}"""
            },
        )
        val created = premiumClient.handleSocialConnectApi("createSession", emptyList()) as JsonObject
        assertEquals("host-77", created["session_id"]?.jsonPrimitive?.contentOrNull)

        val freeClient = DirectSpotifySocialConnect(
            FakeTransport { _, _, _ ->
                403 to """{"error":"FREE_USER_NOT_ALLOWED"}"""
            },
        )
        val err = assertThrows(IllegalStateException::class.java) {
            runBlocking { freeClient.handleSocialConnectApi("createSession", emptyList()) }
        }
        assertEquals(DirectSpotifySocialConnect.FREE_HOST_RESTRICTED_MESSAGE, err.message)
    }

    @Test
    fun `social connect helpers support short invite link member removal and graceful volume control`() = runBlocking {
        val calls = ArrayList<Pair<String, String>>()
        val client = DirectSpotifySocialConnect(
            FakeTransport { method, url, _ ->
                calls += method to url
                when {
                    url.endsWith("/sessions/current") -> 200 to """{"session_id":"sess-42"}"""
                    method == "DELETE" && url.contains("/sessions/sess-42/members/bob") -> 204 to ""
                    method == "PUT" && url.contains("/sessions/sess-42/volume_control") -> 405 to "Method Not Allowed"
                    else -> 404 to ""
                }
            },
        )

        assertEquals(
            JsonPrimitive("https://open.spotify.com/socialsession/abc99"),
            client.handleSocialConnectApi("getShortInviteLink", listOf(JsonPrimitive("abc99"))),
        )
        assertEquals(
            JsonPrimitive(true),
            client.handleSocialConnectApi("removeSessionMember", listOf(JsonPrimitive("bob"))),
        )
        assertEquals(
            JsonNull,
            client.handleSocialConnectApi("setParticipantVolumeControl", listOf(JsonPrimitive(true))),
        )
        assertTrue(calls.any { (m, u) -> m == "DELETE" && u.endsWith("/sessions/sess-42/members/bob") })
    }

    @Test
    fun `handleConnectDevicesApi reads cluster first scales 0 to 65535 volume and falls back to web api`() = runBlocking {
        val seenUrls = ArrayList<String>()
        val clusterClient = DirectSpotifySocialConnect(
            FakeTransport { _, url, _ ->
                seenUrls += url
                200 to """
                    {
                      "cluster": {
                        "active_device_id": "dev-speaker",
                        "devices": {
                          "dev-speaker": {
                            "device_id": "dev-speaker",
                            "name": "Living Room Speaker",
                            "device_type": "SPEAKER",
                            "volume": 32768
                          },
                          "dev-laptop": {
                            "device_id": "dev-laptop",
                            "name": "Work Laptop",
                            "device_type": "COMPUTER",
                            "volume": 65535
                          },
                          "hobs_observer99": {
                            "device_id": "hobs_observer99",
                            "name": "",
                            "device_type": "COMPUTER",
                            "capabilities": { "hidden": true, "can_be_player": false }
                          }
                        }
                      }
                    }
                """.trimIndent()
            },
        )

        val clusterResult = clusterClient.handleConnectDevicesApi("getDevices") as JsonArray
        assertEquals(1, seenUrls.size)
        assertTrue(seenUrls.single().endsWith("/connect-state/v1/cluster"))
        assertEquals(2, clusterResult.size)

        val byId = clusterResult.associateBy { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull }
        val speaker = byId["dev-speaker"]?.jsonObject
        val laptop = byId["dev-laptop"]?.jsonObject
        assertFalse(byId.containsKey("hobs_observer99"))
        assertEquals("Living Room Speaker", speaker?.get("name")?.jsonPrimitive?.contentOrNull)
        assertEquals("SPEAKER", speaker?.get("type")?.jsonPrimitive?.contentOrNull)
        assertEquals(true, speaker?.get("isActive")?.jsonPrimitive?.booleanOrNull)
        assertEquals(0.5, speaker?.get("volume")?.jsonPrimitive?.doubleOrNull ?: -1.0, 0.001)
        assertEquals(false, laptop?.get("isActive")?.jsonPrimitive?.booleanOrNull)
        assertEquals(1.0, laptop?.get("volume")?.jsonPrimitive?.doubleOrNull ?: -1.0, 0.001)

        // When cluster endpoint fails, fallback to Web API /me/player/devices.
        val fallbackUrls = ArrayList<String>()
        val fallbackClient = DirectSpotifySocialConnect(
            FakeTransport { _, url, _ ->
                fallbackUrls += url
                if (url.contains("/connect-state/v1/cluster")) {
                    503 to "Service Unavailable"
                } else {
                    200 to """{"devices":[{"id":"web-1","name":"Phone","type":"Smartphone","is_active":true,"volume_percent":75}]}"""
                }
            },
        )

        val fallbackResult = fallbackClient.handleConnectDevicesApi("getDevices") as JsonArray
        assertEquals(2, fallbackUrls.size)
        assertEquals(1, fallbackResult.size)
        val phone = fallbackResult.single().jsonObject
        assertEquals("web-1", phone["id"]?.jsonPrimitive?.contentOrNull)
        assertEquals("Phone", phone["name"]?.jsonPrimitive?.contentOrNull)
        assertEquals(true, phone["isActive"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(0.75, phone["volume"]?.jsonPrimitive?.doubleOrNull ?: -1.0, 0.001)
    }

    private class FakeTransport(
        private val product: String? = null,
        private val handler: suspend (method: String, url: String, body: String?) -> Pair<Int, String>,
    ) : SocialConnectTransport {
        override suspend fun send(
            method: String,
            url: String,
            body: String?,
            contentType: String,
        ): Pair<Int, String> = handler(method, url, body)

        override suspend fun queryAccountProduct(): String? = product
    }
}
