/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.cdp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The browser as a whole (not one tab): what is asked of it whichever tab or window the user is in,
 * as a sign-in that went through another page or a popup.
 */
object CdpBrowser {
    private val http = OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).build()

    /** The names of the browser's cookies on [domain] (and its subdomains): names only, never their values. */
    suspend fun cookieNames(cdpUrl: String, domain: String): Set<String> {
        val ws = CdpTargetHttp.fetchBrowserWsUrl(http, cdpUrl, requireSuccess = true)
            ?: throw IOException("CDP /json/version missing webSocketDebuggerUrl")
        val answer = CompletableDeferred<String>()
        val socket = http.newWebSocket(Request.Builder().url(ws).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send("""{"id":1,"method":"Storage.getCookies"}""") }
            override fun onMessage(webSocket: WebSocket, text: String) { if (text.startsWith("{\"id\":1")) answer.complete(text) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { answer.completeExceptionally(t) }
        })
        try {
            val text = withTimeout(10_000) { answer.await() }
            val cookies = cdpJson.parseToJsonElement(text).jsonObject["result"]
                ?.jsonObject?.get("cookies")?.jsonArray.orEmpty()
            return cookies.mapNotNull { entry ->
                val obj = entry as? JsonObject ?: return@mapNotNull null
                val d = obj["domain"]?.jsonPrimitive?.contentOrNull?.trimStart('.') ?: return@mapNotNull null
                if (d == domain || d.endsWith(".$domain")) obj["name"]?.jsonPrimitive?.contentOrNull else null
            }.toSet()
        } finally {
            socket.close(1000, null)
        }
    }

    /**
     * Gracefully closes the entire Chromium/Edge browser process tree via CDP `Browser.close`.
     * Essential when Windows de-elevation or a launcher stub hands off to a sibling browser PID.
     */
    suspend fun closeBrowser(cdpUrl: String) {
        val ws = CdpTargetHttp.fetchBrowserWsUrl(http, cdpUrl, requireSuccess = false) ?: return
        val done = CompletableDeferred<Unit>()
        val socket = http.newWebSocket(Request.Builder().url(ws).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send("""{"id":1,"method":"Browser.close"}""") }
            override fun onMessage(webSocket: WebSocket, text: String) { if (text.startsWith("{\"id\":1")) done.complete(Unit) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { done.complete(Unit) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { done.complete(Unit) }
        })
        try {
            withTimeout(2_000) { done.await() }
        } catch (_: TimeoutCancellationException) {
            // Browser process may close the WebSocket before sending a response.
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Browser process may close the WebSocket before sending a response.
        } finally {
            socket.close(1000, null)
        }
    }
}
