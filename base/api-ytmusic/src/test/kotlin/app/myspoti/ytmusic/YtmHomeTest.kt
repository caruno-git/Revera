package app.myspoti.ytmusic

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class YtmHomeTest {
    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject
    private fun toggle(icon: String) = obj("""{"menu":{"toggleMenuServiceItemRenderer":{
        "defaultIcon":{"iconType":"$icon"},
        "defaultServiceEndpoint":{"feedbackEndpoint":{"feedbackToken":"default"}},
        "toggledServiceEndpoint":{"feedbackEndpoint":{"feedbackToken":"opposite"}}
    }}}""")

    @Test fun `pin state comes from default icon and opposite command is retained`() {
        val pinned = YtmHomeParse.actions(toggle("KEEP_OFF"))
        assertEquals(true, pinned.pinned)
        assertEquals("default", pinned.unpin!!["feedbackEndpoint"]!!.jsonObject["feedbackToken"]!!.jsonPrimitive.content)
        assertEquals("opposite", pinned.pin!!["feedbackEndpoint"]!!.jsonObject["feedbackToken"]!!.jsonPrimitive.content)
        assertEquals(false, YtmHomeParse.actions(toggle("KEEP")).pinned)
        assertNull(YtmHomeParse.actions(toggle("REMOVE_CIRCLE")).hide)
    }

    @Test fun `home uses outer cursor and preserves encoded browse params`() {
        val page = YtmHomeParse.page(obj("""{"sectionListRenderer":{
            "continuations":[{"nextContinuationData":{"continuation":"OUTER"}}],
            "contents":[{"musicCarouselShelfRenderer":{"continuations":[{"nextContinuationData":{"continuation":"INNER"}}]}}]},
            "chipCloudChipRenderer":{"text":{"runs":[{"text":"Relax"}]},"isSelected":true,
            "navigationEndpoint":{"browseEndpoint":{"browseId":"FEmusic_home","params":"opaque%3D"}}}}"""))
        assertEquals("OUTER", page.continuation)
        assertEquals("opaque%3D", page.chips.single().browse.params)
        assertTrue(page.chips.single().selected)
    }

    @Test fun `home extracts continuationItemRenderer from sectionListContinuation and append action`() {
        val fromSection = YtmHomeParse.page(obj("""{"continuationContents":{"sectionListContinuation":{
            "contents":[{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"NEXT_SECTION"}}}}]
        }}}"""))
        assertEquals("NEXT_SECTION", fromSection.continuation)

        val fromAppend = YtmHomeParse.page(obj("""{"onResponseReceivedActions":[{"appendContinuationItemsAction":{
            "continuationItems":[{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"NEXT_APPEND"}}}}]
        }}]}"""))
        assertEquals("NEXT_APPEND", fromAppend.continuation)
    }

    @Test fun `full browse falls back to cards and preserves pins`() {
        val fixture = YtmParseTest.fixture("home-speed-dial")
        val cards = YtmParse.deep(fixture, "musicTwoRowItemRenderer")
        val answer = buildJsonObject { put("gridRenderer", buildJsonObject {
            put("items", JsonArray(cards.map { buildJsonObject { put("musicTwoRowItemRenderer", it) } }))
        }) }
        val page = YtmHomeParse.page(answer)
        assertTrue(page.shelves.single().items.size >= 20)
        assertTrue("ytmusic:album:MPREb_albumX" in page.shelves.single().pinnedUris)
    }

    @Test fun `failed feedback leaves cached state and version unchanged then unpin succeeds`() = runTest {
        var success = false
        var sent = ""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            sent = Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"feedbackResponses":[{"isProcessed":$success}]}""".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val api = InnerTube(client, cookies = { "SAPISID=test" }, clientVersion = { "1" })
        val home = YtmHome(api)
        val card = YtmParse.deep(YtmParseTest.fixture("home-speed-dial"), "musicTwoRowItemRenderer").first { YtmParse.twoRow(it) is YtmParse.Item.Song }
        val renderer = JsonObject(card + toggle("KEEP").toMap())
        home.remember(buildJsonObject { put("musicTwoRowItemRenderer", renderer) })
        val uri = (YtmParse.twoRow(renderer) as YtmParse.Item.Song).track.uri
        assertTrue(runCatching { home.act(uri, YtmHome.Action.PIN) }.isFailure)
        assertEquals(false, home.cachedActions(uri)!!.pinned)
        assertEquals(0L, home.version.value)
        success = true
        home.act(uri, YtmHome.Action.PIN)
        assertEquals(true, home.cachedActions(uri)!!.pinned)
        assertEquals(1L, home.version.value)
        assertEquals("default", obj(sent)["feedbackTokens"]!!.jsonArray.single().jsonPrimitive.content)
        home.act(uri, YtmHome.Action.UNPIN)
        assertEquals(false, home.cachedActions(uri)!!.pinned)
        assertEquals("opposite", obj(sent)["feedbackTokens"]!!.jsonArray.single().jsonPrimitive.content)
    }

    @Test fun `rating preserves playlist target and encoded browse params`() = runTest {
        val requests = mutableListOf<Pair<String, JsonObject>>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val body = Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
            requests += chain.request().url.encodedPath to obj(body)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("{}".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val api = InnerTube(client, cookies = { "SAPISID=test" }, clientVersion = { "1" })
        api.browse("FEmusic_listen_again", "encoded%3D")
        assertEquals("encoded%3D", requests.last().second["params"]!!.jsonPrimitive.content)
        api.execute(obj("""{"likeEndpoint":{"status":"LIKE","target":{"playlistId":"PLtest"}}}"""))
        assertEquals("/youtubei/v1/like/like", requests.last().first)
        assertEquals("PLtest", requests.last().second["target"]!!.jsonObject["playlistId"]!!.jsonPrimitive.content)
        api.execute(obj("""{"likeEndpoint":{"status":"INDIFFERENT","target":{"videoId":"video"}}}"""))
        assertEquals("/youtubei/v1/like/removelike", requests.last().first)
    }

    @Test fun `unsupported command never sends a request`() = runTest {
        val api = InnerTube(OkHttpClient(), cookies = { "SAPISID=test" }, clientVersion = { "1" })
        assertTrue(runCatching { api.execute(obj("""{"deletePlaylistEndpoint":{"playlistId":"x"}}""")) }.isFailure)
    }
}
