/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.cdp

import app.myspoti.web.PageHost
import app.myspoti.web.SessionCookies
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * An account provider's hidden page ([PageHost]) in a tab of a desktop Chrome started with
 * `--remote-debugging-port`, for the tests on a PC: the tab of [origin] (or a new one), the page
 * script's messages through a CDP binding, the page loads, and the session's cookies as that
 * Chrome keeps them ([SessionCookies]). Unlike the Spotify host, it blocks and rewrites nothing.
 * The user signs in in that tab themself.
 */
class CdpPageHost private constructor(
    private val socket: WebSocket,
    private val listener: Listener,
    private val sessionUrls: List<String>,
) : PageHost, SessionCookies {
    override val messages: SharedFlow<String> = listener.messages
    override val loads: SharedFlow<String> = listener.loads

    override suspend fun evaluate(script: String) {
        send("Runtime.evaluate", buildJsonObject { put("expression", script); put("awaitPromise", false) })
    }

    override suspend fun navigate(url: String) {
        send("Page.navigate", buildJsonObject { put("url", url) })
    }

    private suspend fun getCookiesFor(urls: List<String>): List<JsonObject> =
        send("Network.getCookies", buildJsonObject { put("urls", buildJsonArray { urls.forEach { add(JsonPrimitive(it)) } }) })["cookies"]
            ?.jsonArray?.mapNotNull { it as? JsonObject }.orEmpty()

    override suspend fun header(url: String): String? =
        getCookiesFor(listOf(url)).mapNotNull { cookie ->
            val name = cookie["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val value = cookie["value"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            "$name=$value"
        }.joinToString("; ").ifEmpty { null }

    override suspend fun clear() {
        val list = getCookiesFor(sessionUrls)
        if (list.isEmpty()) return
        coroutineScope {
            list.mapNotNull { cookie ->
                val name = cookie["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val domain = cookie["domain"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val path = cookie["path"]?.jsonPrimitive?.contentOrNull ?: "/"
                async {
                    send("Network.deleteCookies", buildJsonObject {
                        put("name", name)
                        put("domain", domain)
                        put("path", path)
                    })
                }
            }.awaitAll()
        }
    }

    suspend fun clearBrowserCookies() {
        send("Network.clearBrowserCookies", EMPTY_CDP_OBJECT)
        sendBestEffort("Network.clearBrowserCache", EMPTY_CDP_OBJECT)
    }

    fun close() = socket.close(1000, null)

    private suspend fun send(method: String, params: JsonObject): JsonObject = listener.send(socket, method, params)

    private suspend fun sendBestEffort(method: String, params: JsonObject): JsonObject = try {
        send(method, params)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        EMPTY_CDP_OBJECT
    }

    internal class Listener : WebSocketListener() {
        val messages = MutableSharedFlow<String>(extraBufferCapacity = 256)
        val loads = MutableSharedFlow<String>(extraBufferCapacity = 8)
        private val rpc = CdpRpcPendingMap()
        val opened = CompletableDeferred<Unit>()
        @Volatile private var url = ""

        suspend fun send(ws: WebSocket, method: String, params: JsonObject): JsonObject = rpc.send(ws, method, params)

        override fun onOpen(webSocket: WebSocket, response: Response) { opened.complete(Unit) }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val msg = cdpJson.parseToJsonElement(text).jsonObject
            if (rpc.handleReply(msg)) return
            val params = msg["params"] as? JsonObject ?: return
            when (msg["method"]?.jsonPrimitive?.contentOrNull) {
                "Runtime.bindingCalled" -> if (params["name"]?.jsonPrimitive?.contentOrNull == BINDING) {
                    params["payload"]?.jsonPrimitive?.contentOrNull?.let { messages.tryEmit(it) }
                }
                "Page.frameNavigated" -> (params["frame"] as? JsonObject)?.takeIf { it["parentId"] == null }
                    ?.get("url")?.jsonPrimitive?.contentOrNull?.let { url = it }
                "Page.loadEventFired" -> loads.tryEmit(url)
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            val cause = IOException("CDP WebSocket closed ($code: $reason)")
            opened.completeExceptionally(cause)
            rpc.failAll(cause)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            opened.completeExceptionally(t)
            rpc.failAll(t)
        }
    }

    companion object {
        const val BINDING = "__mspHostPost"
        private val defaultHttp = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build()

        /** Attaches to the tab of [origin] in the Chrome listening on [cdpUrl] (opens [startUrl] in a new one when there is none). */
        suspend fun connect(
            origin: String,
            startUrl: String,
            sessionUrls: List<String>,
            cdpUrl: String = "http://localhost:9222",
            http: OkHttpClient = defaultHttp,
            documentStartScript: String? = null,
            blockedUrlPatterns: List<String> = emptyList(),
        ): CdpPageHost {
            val page = CdpTargetHttp.fetchTargets(http, cdpUrl).firstOrNull {
                it["type"]?.jsonPrimitive?.contentOrNull == "page" &&
                    it["url"]?.jsonPrimitive?.contentOrNull?.startsWith(origin) == true
            } ?: CdpTargetHttp.createTarget(http, cdpUrl, startUrl)
            val wsUrl = page["webSocketDebuggerUrl"]?.jsonPrimitive?.contentOrNull
                ?: throw IOException("CDP page target missing webSocketDebuggerUrl")
            val listener = Listener()
            val socket = http.newWebSocket(Request.Builder().url(wsUrl).build(), listener)
            listener.opened.await()
            val host = CdpPageHost(socket, listener, sessionUrls)
            coroutineScope {
                val jobs = mutableListOf(
                    async { host.send("Runtime.enable", EMPTY_CDP_OBJECT) },
                    async { host.send("Page.enable", EMPTY_CDP_OBJECT) },
                    async { host.send("Network.enable", EMPTY_CDP_OBJECT) },
                    async { host.send("Runtime.addBinding", buildJsonObject { put("name", BINDING) }) },
                )
                if (!documentStartScript.isNullOrBlank()) {
                    jobs += async {
                        host.send("Page.addScriptToEvaluateOnNewDocument", buildJsonObject { put("source", documentStartScript) })
                    }
                    jobs += async {
                        host.send("Runtime.evaluate", buildJsonObject { put("expression", documentStartScript); put("awaitPromise", false) })
                    }
                }
                if (blockedUrlPatterns.isNotEmpty()) {
                    jobs += async {
                        host.sendBestEffort(
                            "Network.setBlockedURLs",
                            buildJsonObject {
                                put("urls", buildJsonArray { blockedUrlPatterns.forEach { add(JsonPrimitive(it)) } })
                            },
                        )
                    }
                }
                jobs.awaitAll()
            }
            return host
        }
    }
}
