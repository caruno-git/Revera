/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.cdp

import app.myspoti.spotify.bridge.AdBlock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * [BrowserControlHost] speaking W3C WebDriver BiDi directly to Mozilla Firefox launched with
 * `--headless --remote-debugging-port <port>` (`ws://127.0.0.1:<port>/session`).
 */
class BiDiHost private constructor(
    private val socket: WebSocket,
    private val listener: Listener,
    private val contextId: String,
) : BrowserControlHost {

    override val messages: SharedFlow<String> = listener.messages

    private val interceptLock = Mutex()
    private var activeInterceptId: String? = null
    @Volatile private var lowPowerEnabled: Boolean = false
    @Volatile private var adBlockEnabled: Boolean = AdBlock.active.value

    override suspend fun evaluate(script: String) {
        sendEvaluate(script, awaitPromise = false)
    }

    override suspend fun evaluateValue(script: String): String? {
        val result = sendEvaluate(script, awaitPromise = false)
        return decodeEvalResult(result, throwOnException = false)
    }

    override suspend fun evaluateAsyncValue(script: String): String? {
        val result = sendEvaluate(script, awaitPromise = true)
        return decodeEvalResult(result, throwOnException = true)
    }

    override suspend fun setCookies(cookies: List<Pair<String, String>>, domain: String) {
        if (cookies.isEmpty()) return
        val expirySec = System.currentTimeMillis() / 1_000L + 365L * 24L * 3_600L
        val requests = cookies.mapNotNull { (name, value) ->
            BiDiHostSupport.buildSetCookieParams(name, value, domain, expirySec)
        }
        if (requests.isEmpty()) return
        var applied = 0
        var firstError: Exception? = null
        coroutineScope {
            val outcomes = requests.map { params ->
                async {
                    try {
                        send("storage.setCookie", params)
                        null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        e
                    }
                }
            }.awaitAll()
            for (err in outcomes) {
                if (err == null) applied++
                else if (firstError == null) firstError = err
            }
        }
        val failure = firstError
        if (applied == 0 && failure != null) throw failure
    }

    override suspend fun clearBrowserCookies() {
        sendBestEffort("storage.deleteCookies", EMPTY_CDP_OBJECT)
    }

    override suspend fun navigate(url: String) {
        send(
            "browsingContext.navigate",
            buildJsonObject {
                put("context", contextId)
                put("url", url)
                put("wait", "none")
            },
        )
    }

    override suspend fun reload() {
        send(
            "browsingContext.reload",
            buildJsonObject {
                put("context", contextId)
                put("wait", "none")
            },
        )
    }

    override suspend fun setLowPowerMode(enabled: Boolean) {
        lowPowerEnabled = enabled
        listener.lowPowerEnabled = enabled
        refreshNetworkIntercept()
        evaluateBestEffort("window.__reveraSetLowPower && window.__reveraSetLowPower(${if (enabled) "true" else "false"})")
    }

    override suspend fun setAdBlockEnabled(enabled: Boolean) {
        adBlockEnabled = enabled
        listener.adBlockEnabled = enabled
        refreshNetworkIntercept()
        evaluateBestEffort("window.__reveraSetAdBlockEnabled && window.__reveraSetAdBlockEnabled(${if (enabled) "true" else "false"})")
    }

    override suspend fun setAdMuted(muted: Boolean) {
        evaluateBestEffort("window.__reveraSetAdMuted && window.__reveraSetAdMuted(${if (muted) "true" else "false"})")
    }

    override suspend fun setPlaybackRate(speed: Float, preservesPitch: Boolean) {
        val clamped = speed.takeIf { it.isFinite() }?.coerceIn(0.5f, 2.0f) ?: 1.0f
        val rateLiteral = String.format(Locale.ROOT, "%.3f", clamped)
        val pitchFlag = if (preservesPitch) "true" else "false"
        evaluateBestEffort(
            "if (window.__reveraSetPlaybackRate) window.__reveraSetPlaybackRate($rateLiteral, $pitchFlag); " +
                "else document.querySelectorAll('audio,video').forEach(e => { " +
                "e.preservesPitch = $pitchFlag; e.mozPreservesPitch = $pitchFlag; e.playbackRate = $rateLiteral; });",
        )
    }

    override suspend fun trimIdleMemory() {
        evaluateBestEffort(
            "if (window.__reveraTrimMemory) window.__reveraTrimMemory(); " +
                "else if (typeof performance !== 'undefined' && performance.clearResourceTimings) " +
                "performance.clearResourceTimings();",
        )
    }

    override fun close() {
        socket.close(1000, null)
    }

    private suspend fun sendEvaluate(script: String, awaitPromise: Boolean): JsonObject = send(
        "script.evaluate",
        buildJsonObject {
            put("expression", script)
            put("target", buildJsonObject { put("context", contextId) })
            put("awaitPromise", awaitPromise)
            put("resultOwnership", "none")
        },
    )

    private fun decodeEvalResult(evalResult: JsonObject, throwOnException: Boolean): String? {
        val type = (evalResult["type"] as? JsonPrimitive)?.contentOrNull
        if (type == "exception") {
            if (throwOnException) {
                throw IllegalStateException(BiDiHostSupport.extractExceptionMessage(evalResult))
            }
            return null
        }
        return BiDiHostSupport.decodeRemoteValue(evalResult["result"] as? JsonObject)
    }

    private suspend fun refreshNetworkIntercept() = interceptLock.withLock {
        val prev = activeInterceptId
        if (prev != null) {
            sendBestEffort("network.removeIntercept", buildJsonObject { put("intercept", prev) })
            activeInterceptId = null
        }
        val patterns = BiDiHostSupport.buildInterceptUrlPatterns(adBlockEnabled, lowPowerEnabled)
        if (patterns.isEmpty()) return@withLock
        try {
            val res = send(
                "network.addIntercept",
                buildJsonObject {
                    put("phases", buildJsonArray { add(JsonPrimitive("beforeRequestSent")) })
                    put("urlPatterns", patterns)
                },
            )
            activeInterceptId = (res["intercept"] as? JsonPrimitive)?.contentOrNull
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Best-effort network intercept; document-start scriptlets still active.
        }
    }

    private suspend fun send(method: String, params: JsonObject): JsonObject = listener.send(socket, method, params)

    private suspend fun evaluateBestEffort(script: String) {
        try {
            evaluate(script)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Ignore transient navigation evaluation failures.
        }
    }

    private suspend fun sendBestEffort(method: String, params: JsonObject) {
        try {
            send(method, params)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Optional BiDi command.
        }
    }

    internal class Listener(
        private val onAdBlocked: ((String) -> Unit)? = null,
        private val onNetworkResponse: ((url: String, status: Int) -> Unit)? = null,
    ) : WebSocketListener() {
        @Volatile var adBlockEnabled: Boolean = AdBlock.active.value
        @Volatile var lowPowerEnabled: Boolean = false

        val messages = MutableSharedFlow<String>(
            extraBufferCapacity = 256,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val opened = CompletableDeferred<Unit>()
        private val rpc = CdpRpcPendingMap()

        suspend fun send(ws: WebSocket, method: String, params: JsonObject): JsonObject =
            rpc.send(ws, method, params)

        override fun onOpen(webSocket: WebSocket, response: Response) {
            opened.complete(Unit)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val msg = runCatching { cdpJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
            if (rpc.handleReply(msg)) return
            val params = msg["params"] as? JsonObject ?: return
            when (msg["method"]?.jsonPrimitive?.contentOrNull) {
                "script.message" -> {
                    if (params["channel"]?.jsonPrimitive?.contentOrNull == CdpHost.BINDING) {
                        val payload = BiDiHostSupport.decodeRemoteValue(params["data"] as? JsonObject)
                        if (payload != null) messages.tryEmit(payload)
                    }
                }
                "network.beforeRequestSent" -> handleBeforeRequestSent(webSocket, params)
                "network.responseStarted" -> {
                    val cb = onNetworkResponse ?: return
                    val resp = params["response"] as? JsonObject ?: return
                    val url = resp["url"]?.jsonPrimitive?.contentOrNull ?: return
                    val status = resp["status"]?.jsonPrimitive?.intOrNull ?: return
                    if (CdpHost.isTrackedLicenseUrl(url)) cb(url, status)
                }
                "network.fetchError" -> {
                    val cb = onNetworkResponse ?: return
                    val req = params["request"] as? JsonObject ?: return
                    val url = req["url"]?.jsonPrimitive?.contentOrNull ?: return
                    if (CdpHost.isTrackedLicenseUrl(url)) cb(url, 0)
                }
            }
        }

        private fun handleBeforeRequestSent(webSocket: WebSocket, params: JsonObject) {
            if (params["isBlocked"]?.jsonPrimitive?.booleanOrNull != true) return
            val req = params["request"] as? JsonObject ?: return
            val requestId = req["request"]?.jsonPrimitive?.contentOrNull ?: return
            val url = req["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val method = req["method"]?.jsonPrimitive?.contentOrNull ?: "GET"
            val cmdId = rpc.nextId()
            val reply = when {
                CdpAdBlock.isSilentAudioAdUrl(url, adBlockEnabled) -> {
                    onAdBlocked?.invoke(url)
                    buildJsonObject {
                        put("id", cmdId)
                        put("method", "network.provideResponse")
                        put("params", BiDiHostSupport.buildProvideSilentMp3Params(requestId, method))
                    }.toString()
                }
                BiDiHostSupport.shouldBlockUrl(url, adBlockEnabled, lowPowerEnabled) -> {
                    if (adBlockEnabled && CdpAdBlock.isBlockedSpotifyAdUrl(url, blocking = true)) {
                        onAdBlocked?.invoke(url)
                    }
                    buildJsonObject {
                        put("id", cmdId)
                        put("method", "network.failRequest")
                        put("params", buildJsonObject { put("request", requestId) })
                    }.toString()
                }
                else -> buildJsonObject {
                    put("id", cmdId)
                    put("method", "network.continueRequest")
                    put("params", buildJsonObject { put("request", requestId) })
                }.toString()
            }
            webSocket.send(reply)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            val cause = IOException("BiDi WebSocket closed ($code: $reason)")
            opened.completeExceptionally(cause)
            rpc.failAll(cause)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            opened.completeExceptionally(t)
            rpc.failAll(t)
        }
    }

    companion object {
        suspend fun connect(
            bidiBaseUrl: String,
            http: OkHttpClient = defaultHttp,
            onAdBlocked: ((String) -> Unit)? = null,
            initialUrl: String = "https://api-partner.spotify.com/tvapp?platform=vidaa",
            additionalDocumentStartScript: String? = null,
            onNetworkResponse: ((url: String, status: Int) -> Unit)? = null,
        ): BiDiHost {
            val wsUrl = BiDiHostSupport.httpBaseToSessionWsUrl(bidiBaseUrl)
            val listener = Listener(onAdBlocked = onAdBlocked, onNetworkResponse = onNetworkResponse)
            val socket = http.newWebSocket(Request.Builder().url(wsUrl).build(), listener)
            listener.opened.await()
            try {
                listener.send(socket, "session.new", buildJsonObject { put("capabilities", EMPTY_CDP_OBJECT) })
                val tree = listener.send(socket, "browsingContext.getTree", EMPTY_CDP_OBJECT)
                val contexts = (tree["contexts"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
                val contextId = BiDiHostSupport.selectContextId(contexts)
                    ?: (listener.send(
                        socket,
                        "browsingContext.create",
                        buildJsonObject { put("type", "tab") },
                    )["context"] as? JsonPrimitive)?.contentOrNull
                    ?: throw IOException("Firefox WebDriver BiDi returned no browsing context")

                val host = BiDiHost(socket, listener, contextId)
                val combinedScript = CdpHostSupport.buildCombinedDocumentScript(additionalDocumentStartScript)
                val preloadDecl = BiDiHostSupport.buildPreloadFunctionDeclaration(combinedScript)
                val channelArg = buildJsonObject {
                    put("type", "channel")
                    put(
                        "value",
                        buildJsonObject {
                            put("channel", CdpHost.BINDING)
                            put("ownership", "none")
                        },
                    )
                }
                host.send(
                    "session.subscribe",
                    buildJsonObject {
                        put(
                            "events",
                            buildJsonArray {
                                add(JsonPrimitive("script.message"))
                                add(JsonPrimitive("network.beforeRequestSent"))
                                add(JsonPrimitive("network.responseStarted"))
                                add(JsonPrimitive("network.fetchError"))
                            },
                        )
                    },
                )
                host.send(
                    "script.addPreloadScript",
                    buildJsonObject {
                        put("functionDeclaration", preloadDecl)
                        put("arguments", buildJsonArray { add(channelArg) })
                    },
                )
                host.setAdBlockEnabled(AdBlock.active.value)
                host.navigate(initialUrl)
                return host
            } catch (e: CancellationException) {
                socket.close(1000, null)
                throw e
            } catch (e: Exception) {
                socket.close(1000, null)
                throw e
            }
        }

        fun closeBrowserBlocking(bidiBaseUrl: String?, http: OkHttpClient) {
            if (bidiBaseUrl.isNullOrBlank()) return
            runCatching {
                val wsUrl = BiDiHostSupport.httpBaseToSessionWsUrl(bidiBaseUrl)
                val latch = CountDownLatch(1)
                val ws = http.newWebSocket(Request.Builder().url(wsUrl).build(), object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send("""{"id":1,"method":"session.new","params":{"capabilities":{}}}""")
                        webSocket.send("""{"id":2,"method":"browser.close","params":{}}""")
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (text.contains("\"id\":2")) latch.countDown()
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = latch.countDown()
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = latch.countDown()
                })
                try {
                    latch.await(1_500L, TimeUnit.MILLISECONDS)
                } finally {
                    ws.close(1000, null)
                }
            }
        }

        private val defaultHttp = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build()
    }
}
