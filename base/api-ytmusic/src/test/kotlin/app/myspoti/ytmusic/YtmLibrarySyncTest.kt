package app.myspoti.ytmusic

import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlinx.coroutines.test.runTest
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody

class YtmLibrarySyncTest {
    private fun answer(types: List<String?>): JsonObject {
        val rows = types.mapIndexed { i, type -> buildJsonObject {
            putJsonObject("musicResponsiveListItemRenderer") {
                putJsonArray("flexColumns") { add(buildJsonObject { putJsonObject("musicResponsiveListItemFlexColumnRenderer") {
                    putJsonObject("text") { putJsonArray("runs") { add(buildJsonObject {
                        put("text", "Song $i")
                        putJsonObject("navigationEndpoint") { putJsonObject("watchEndpoint") {
                            put("videoId", "vidAAAAAAA$i")
                            if (type != null) putJsonObject("watchEndpointMusicSupportedConfigs") { putJsonObject("watchEndpointMusicConfig") { put("musicVideoType", type) } }
                        } }
                    }) } }
                } }) }
                putJsonArray("fixedColumns") { add(buildJsonObject { putJsonObject("musicResponsiveListItemFixedColumnRenderer") {
                    putJsonObject("text") { put("simpleText", "3:00") }
                } }) }
            }
        } }
        return buildJsonObject { putJsonObject("musicPlaylistShelfRenderer") { put("contents", JsonArray(rows)) } }
    }
    @Test fun `backup admits only explicit art track provenance, not OMV UGC or unknown types`() {
        val songs = YtmLibrarySync.catalogTracks("MPREb_album", answer(listOf("MUSIC_VIDEO_TYPE_ATV", "MUSIC_VIDEO_TYPE_OMV", "MUSIC_VIDEO_TYPE_UGC", null)))
        assertEquals(listOf("ytmusic:track:vidAAAAAAA0"), songs.map { it.uri })
    }
    @Test fun `empty official subset does not promote an arbitrary music video`() {
        assertTrue(YtmLibrarySync.catalogTracks("MPREb_album", answer(listOf("MUSIC_VIDEO_TYPE_UGC"))).isEmpty())
    }

    @Test fun `recommendation metadata cannot promote a UGC row from the album shelf`() {
        val wrapped = buildJsonObject {
            put("album", answer(listOf("MUSIC_VIDEO_TYPE_UGC")))
            putJsonObject("recommendations") {
                put("musicShelfRenderer", answer(listOf("MUSIC_VIDEO_TYPE_ATV"))["musicPlaylistShelfRenderer"]!!)
            }
        }
        assertTrue(YtmLibrarySync.catalogTracks("MPREb_album", wrapped).isEmpty())
    }

    @Test fun `rate limit retains status and retry delay without exposing response content`() = runTest {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(429).message("Limited")
                .header("Retry-After", "9000").body("private server response".toResponseBody()).build()
        }.build()
        val error = runCatching { InnerTube(http, cookies = { "SAPISID=test" }).browse("VLLM") }.exceptionOrNull()
        assertTrue(error is YtmHttpFailure)
        assertEquals(429, (error as YtmHttpFailure).status)
        assertEquals(9_000_000L, error.retryAfterMs)
        assertFalse(error.message.orEmpty().contains("private"))
    }

    @Test fun `append permits intentional duplicate occurrences`() = runTest {
        var sent: JsonObject? = null
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            sent = Json.parseToJsonElement(okio.Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()).jsonObject
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("{\"status\":\"STATUS_SUCCEEDED\"}".toResponseBody()).build()
        }.build()
        YtmLibrarySync(InnerTube(http, cookies = { "SAPISID=test" }))
            .append("ytmusic:playlist:PLtest", "ytmusic:track:vidAAAAAAA0")
        assertEquals("DEDUPE_OPTION_SKIP", sent!!["actions"]!!.jsonArray.single().jsonObject["dedupeOption"]!!.jsonPrimitive.content)
    }
}
