/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassCookie
import app.revera.desktop.contracts.DesktopAccountMode
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DesktopBrowserSessionHelperTest {

    @Test
    fun parsesRawTokenHeaderDevToolsRowsAndJsonExports() {
        val raw = DesktopBrowserSessionHelper.parseSpotifyCookieInput("AQB1234567890abcdef")
        assertEquals(listOf(PassCookie("sp_dc", "AQB1234567890abcdef")), raw)

        val header = DesktopBrowserSessionHelper.parseSpotifyCookieInput(
            "Cookie: sp_dc=AQHeaderToken12345; sp_key=key-987; _ga=ignored",
        )
        assertEquals(
            listOf(PassCookie("sp_dc", "AQHeaderToken12345"), PassCookie("sp_key", "key-987")),
            header,
        )

        val devToolsRow = DesktopBrowserSessionHelper.parseSpotifyCookieInput(
            "sp_dc\tAQDevToolsValue99999==\t.spotify.com\t/",
        )
        assertEquals(listOf(PassCookie("sp_dc", "AQDevToolsValue99999==")), devToolsRow)

        val jsonExport = DesktopBrowserSessionHelper.parseSpotifyCookieInput(
            """[{"name":"sp_dc","value":"AQJsonExportToken777"},{"name":"sp_t","value":"t-42"},{"name":"_fbp","value":"drop"}]""",
        )
        assertEquals(
            listOf(PassCookie("sp_dc", "AQJsonExportToken777"), PassCookie("sp_t", "t-42")),
            jsonExport,
        )

        assertTrue(DesktopBrowserSessionHelper.parseSpotifyCookieInput("").isEmpty())
        assertTrue(DesktopBrowserSessionHelper.parseSpotifyCookieInput("short").isEmpty())
        assertTrue(DesktopBrowserSessionHelper.parseSpotifyCookieInput("sp_key=onlykey").isEmpty())
    }

    @Test
    fun loopbackLoginHelperServesFormAndReceivesSubmittedCookies() {
        val received = CopyOnWriteArrayList<PassCookie>()
        val latch = CountDownLatch(1)
        val server = DesktopBrowserLoginServer { cookies ->
            received.addAll(cookies)
            latch.countDown()
        }
        val client = OkHttpClient()
        server.use {
            val connectUrl = it.start()
            assertTrue(connectUrl.endsWith("/connect?provider=spotify"))

            client.newCall(Request.Builder().url(connectUrl).get().build()).execute().use { resp ->
                assertEquals(200, resp.code)
                val html = resp.body.string()
                assertTrue(html.contains("Connect Spotify to Revera Desktop"))
                assertTrue(html.contains("sp_dc"))
            }

            val ytmUrl = it.start(DesktopAccountMode.YTMUSIC)
            assertTrue(ytmUrl.endsWith("/connect?provider=ytmusic"))
            client.newCall(Request.Builder().url(ytmUrl).get().build()).execute().use { resp ->
                assertEquals(200, resp.code)
                val html = resp.body.string()
                assertTrue(html.contains("Connect YouTube Music to Revera Desktop"))
                assertTrue(html.contains("SAPISID"))
            }

            val submitUrl = connectUrl.substringBefore('?').replace("/connect", "/submit")
            val badForm = FormBody.Builder().add("provider", "spotify").add("cookie", "invalid").build()
            client.newCall(Request.Builder().url(submitUrl).post(badForm).build()).execute().use { resp ->
                assertEquals(400, resp.code)
            }

            val validForm = FormBody.Builder()
                .add("provider", "spotify")
                .add("cookie", "sp_dc=AQLoopbackToken54321; sp_key=k99")
                .build()
            client.newCall(Request.Builder().url(submitUrl).post(validForm).build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertTrue(resp.body.string().contains("Session Received"))
            }

            assertTrue(latch.await(3, TimeUnit.SECONDS), "Expected cookie callback from loopback login helper")
            assertEquals(
                listOf(PassCookie("sp_dc", "AQLoopbackToken54321"), PassCookie("sp_key", "k99")),
                received.toList(),
            )
        }
    }
}
