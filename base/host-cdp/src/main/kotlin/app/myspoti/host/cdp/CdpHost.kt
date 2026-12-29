/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.cdp

import app.myspoti.spotify.bridge.AdBlock
import app.myspoti.spotify.bridge.BridgeHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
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
import java.util.concurrent.TimeUnit

/**
 * [BridgeHost] on a desktop Chrome started with `--remote-debugging-port`.
 *
 * Attaches to the open.spotify.com tab (or opens one), relays bridge messages through a CDP
 * binding, and fails the requests [AdBlock] refuses with `BlockedByClient`, like the
 * Android host does in `shouldInterceptRequest`.
 */
class CdpHost private constructor(private val socket: WebSocket, private val listener: Listener) : BrowserControlHost {

    override val messages: SharedFlow<String> = listener.messages

    /** Suspends until the next page load; the API re-injects the bridge then. */
    suspend fun awaitLoad() {
        listener.pageLoads.first()
    }

    override suspend fun evaluate(script: String) {
        send("Runtime.evaluate", buildJsonObject { put("expression", script); put("awaitPromise", false) })
    }

    override suspend fun evaluateValue(script: String): String? {
        val response = send(
            "Runtime.evaluate",
            buildJsonObject {
                put("expression", script)
                put("awaitPromise", false)
                put("returnByValue", true)
            },
        )
        val remoteObject = response["result"] as? JsonObject ?: return null
        return remoteObject["value"]?.toString()
    }

    override suspend fun evaluateAsyncValue(script: String): String? {
        val response = send(
            "Runtime.evaluate",
            buildJsonObject {
                put("expression", script)
                put("awaitPromise", true)
                put("returnByValue", true)
            },
        )
        val exceptionDetails = response["exceptionDetails"] as? JsonObject
        if (exceptionDetails != null) {
            val exObj = exceptionDetails["exception"] as? JsonObject
            val msg = (exObj?.get("description") as? JsonPrimitive)?.contentOrNull
                ?: (exceptionDetails["text"] as? JsonPrimitive)?.contentOrNull
                ?: "JavaScript evaluation failed"
            throw IllegalStateException(msg)
        }
        val remoteObject = response["result"] as? JsonObject ?: return null
        val value = remoteObject["value"] ?: return null
        return (value as? JsonPrimitive)?.contentOrNull ?: value.toString()
    }

    /**
     * Sets each cookie ([name] to [value]) on [domain] for a year, secure, on the whole site.
     *
     * `__Host-*` cookies are host-only per RFC 6265bis and fail Chromium sanitization if a
     * `domain` parameter is passed, so they are scoped via `url` instead. Individual cookie
     * rejections do not abort valid sibling cookies (such as `sp_dc` and `sp_key`).
     */
    override suspend fun setCookies(cookies: List<Pair<String, String>>, domain: String) {
        if (cookies.isEmpty()) return
        val expires = System.currentTimeMillis() / 1000.0 + 365 * 24 * 3600
        val requests = cookies.mapNotNull { (name, value) ->
            buildSetCookieParams(name = name, value = value, domain = domain, expires = expires)
        }
        if (requests.isEmpty()) return

        var applied = 0
        var firstError: Exception? = null
        coroutineScope {
            val outcomes = requests.map { params ->
                async {
                    try {
                        send("Network.setCookie", params)
                        null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        e
                    }
                }
            }.awaitAll()
            for (err in outcomes) {
                if (err == null) {
                    applied++
                } else if (firstError == null) {
                    firstError = err
                }
            }
        }
        val failure = firstError
        if (applied == 0 && failure != null) {
            throw failure
        }
    }

    /** Returns `(name to value)` cookie pairs visible to [urls] in the current browser session. */
    suspend fun getCookies(
        urls: List<String> = listOf("https://open.spotify.com", "https://accounts.spotify.com"),
    ): List<Pair<String, String>> {
        val result = send(
            "Network.getCookies",
            buildJsonObject {
                put("urls", buildJsonArray { urls.forEach { add(JsonPrimitive(it)) } })
            },
        )
        val cookies = (result["cookies"] as? JsonArray).orEmpty()
        val seen = LinkedHashMap<String, String>(cookies.size)
        for (entry in cookies) {
            val obj = entry as? JsonObject ?: continue
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val value = (obj["value"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (name.isNotEmpty() && (value.isNotEmpty() || name !in seen)) {
                seen[name] = value
            }
        }
        return seen.entries.map { it.key to it.value }
    }

    override suspend fun clearBrowserCookies() {
        send("Network.clearBrowserCookies", EMPTY_CDP_OBJECT)
        sendBestEffort("Network.clearBrowserCache", EMPTY_CDP_OBJECT)
    }

    override suspend fun navigate(url: String) {
        send("Page.navigate", buildJsonObject { put("url", url) })
    }

    override suspend fun reload() {
        send("Page.reload", EMPTY_CDP_OBJECT)
    }

    @Volatile
    private var lowPowerEnabled: Boolean = false
    @Volatile
    private var adBlockEnabled: Boolean = AdBlock.active.value

    /**
     * Toggles low-power resource mode on the attached hidden Chromium tab:
     * blocks visual-only artwork/canvas/font CDNs natively inside Chromium's NetworkService,
     * throttles invisible rAF/CSS animations, and runs V8 garbage collection when enabled.
     * Never blocks audio streams, EME/Widevine licenses, API/GraphQL, scripts, or auth.
     */
    override suspend fun setLowPowerMode(enabled: Boolean) {
        lowPowerEnabled = enabled
        applyBlockedUrls()
        evaluateBestEffort("window.__reveraSetLowPower && window.__reveraSetLowPower(${if (enabled) "true" else "false"})")
    }

    /** Enables or disables Spotify Web Player ad blocking (network + in-page state-machine rewrite). */
    override suspend fun setAdBlockEnabled(enabled: Boolean) {
        adBlockEnabled = enabled
        listener.adBlockEnabled = enabled
        applyBlockedUrls()
        evaluateBestEffort("window.__reveraSetAdBlockEnabled && window.__reveraSetAdBlockEnabled(${if (enabled) "true" else "false"})")
    }

    /** Emergency mute guard for hidden Chromium media elements if an ad slips through server-side. */
    override suspend fun setAdMuted(muted: Boolean) {
        evaluateBestEffort("window.__reveraSetAdMuted && window.__reveraSetAdMuted(${if (muted) "true" else "false"})")
    }

    private suspend fun applyBlockedUrls() {
        val blocked = buildList {
            if (lowPowerEnabled) addAll(LOW_POWER_BLOCKED_URLS)
            if (adBlockEnabled) addAll(CdpAdBlock.SPOTIFY_NETWORK_BLOCKED_URLS)
        }.distinct()
        try {
            send("Network.enable", EMPTY_CDP_OBJECT)
            send(
                "Network.setBlockedURLs",
                buildJsonObject {
                    put("urls", buildJsonArray { blocked.forEach { add(JsonPrimitive(it)) } })
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Older Chromium targets without Network.setBlockedURLs continue normally.
        }
    }

    /** Applies playback rate and pitch preservation directly to Chromium media elements (works on Widevine EME). */
    override suspend fun setPlaybackRate(speed: Float, preservesPitch: Boolean) {
        val clamped = speed.takeIf { it.isFinite() }?.coerceIn(0.5f, 2.0f) ?: 1.0f
        val rateLiteral = String.format(Locale.ROOT, "%.3f", clamped)
        val pitchFlag = if (preservesPitch) "true" else "false"
        evaluateBestEffort(
            "if (window.__reveraSetPlaybackRate) window.__reveraSetPlaybackRate($rateLiteral, $pitchFlag); " +
                "else document.querySelectorAll('audio,video').forEach(e => { " +
                "e.preservesPitch = $pitchFlag; e.webkitPreservesPitch = $pitchFlag; e.playbackRate = $rateLiteral; });",
        )
    }

    /**
     * Reclaims transient V8 heap and ResourceTiming buffer memory while background playback is
     * paused >60s. Never calls `Memory.forciblyPurgeJavaScriptMemory` (which broadcasts
     * `MEMORY_PRESSURE_LEVEL_CRITICAL` and purges MSE audio SourceBuffers) or freezes lifecycle.
     */
    override suspend fun trimIdleMemory() {
        evaluateBestEffort(
            "if (window.__reveraTrimMemory) window.__reveraTrimMemory(); " +
                "else if (typeof performance !== 'undefined' && performance.clearResourceTimings) " +
                "performance.clearResourceTimings();",
        )
        sendBestEffort("HeapProfiler.collectGarbage", EMPTY_CDP_OBJECT)
    }

    override fun close() {
        socket.close(1000, null)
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
            // Optional CDP command not supported by every Chromium build.
        }
    }

    internal class Listener(
        private val onAdBlocked: ((String) -> Unit)? = null,
        private val onNetworkResponse: ((url: String, status: Int) -> Unit)? = null,
    ) : WebSocketListener() {
        @Volatile
        var adBlockEnabled: Boolean = AdBlock.active.value
        val messages = MutableSharedFlow<String>(
            extraBufferCapacity = 256,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        private val rpc = CdpRpcPendingMap()
        private val trackedLicenseRequests = object : LinkedHashMap<String, String>(32, 0.75f, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 64
        }
        val opened = CompletableDeferred<Unit>()
        private val loads = MutableSharedFlow<Unit>(
            extraBufferCapacity = 4,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val pageLoads: SharedFlow<Unit> = loads

        suspend fun send(ws: WebSocket, method: String, params: JsonObject): JsonObject =
            rpc.send(ws, method, params)

        override fun onOpen(webSocket: WebSocket, response: Response) {
            opened.complete(Unit)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val msg = cdpJson.parseToJsonElement(text).jsonObject
            if (rpc.handleReply(msg)) return
            val params = msg["params"] as? JsonObject ?: return
            when (msg["method"]?.jsonPrimitive?.contentOrNull) {
                "Runtime.bindingCalled" -> {
                    if (params["name"]?.jsonPrimitive?.contentOrNull == BINDING) {
                        params["payload"]?.jsonPrimitive?.contentOrNull?.let { messages.tryEmit(it) }
                    }
                }
                "Fetch.requestPaused" -> {
                    val requestId = params["requestId"]?.jsonPrimitive?.contentOrNull ?: return
                    val request = params["request"] as? JsonObject ?: return
                    val url = request["url"]?.jsonPrimitive?.contentOrNull ?: return
                    val method = request["method"]?.jsonPrimitive?.contentOrNull ?: "GET"
                    val reply = CdpAdBlock.buildFetchReply(
                        cmdId = rpc.nextId(),
                        requestId = requestId,
                        url = url,
                        method = method,
                        blocking = adBlockEnabled,
                        onAdBlocked = onAdBlocked,
                    )
                    webSocket.send(reply)
                }
                "Page.loadEventFired" -> loads.tryEmit(Unit)
                "Network.requestWillBeSent" -> {
                    if (onNetworkResponse != null) {
                        val requestId = params["requestId"]?.jsonPrimitive?.contentOrNull
                        val url = (params["request"] as? JsonObject)?.get("url")?.jsonPrimitive?.contentOrNull
                        if (requestId != null && url != null && isTrackedLicenseUrl(url)) {
                            synchronized(trackedLicenseRequests) { trackedLicenseRequests[requestId] = url }
                        }
                    }
                }
                "Network.responseReceived" -> {
                    val cb = onNetworkResponse
                    if (cb != null) {
                        val requestId = params["requestId"]?.jsonPrimitive?.contentOrNull
                        if (requestId != null) {
                            synchronized(trackedLicenseRequests) { trackedLicenseRequests.remove(requestId) }
                        }
                        val resp = params["response"] as? JsonObject
                        val url = resp?.get("url")?.jsonPrimitive?.contentOrNull
                        val status = resp?.get("status")?.jsonPrimitive?.intOrNull
                        if (url != null && status != null && isTrackedLicenseUrl(url)) {
                            cb(url, status)
                        }
                    }
                }
                "Network.loadingFailed" -> {
                    val cb = onNetworkResponse
                    if (cb != null) {
                        val requestId = params["requestId"]?.jsonPrimitive?.contentOrNull ?: return
                        val url = synchronized(trackedLicenseRequests) { trackedLicenseRequests.remove(requestId) }
                            ?: return
                        val canceled = params["canceled"]?.jsonPrimitive?.booleanOrNull == true
                        if (!canceled) {
                            cb(url, 0)
                        }
                    }
                }
                "Inspector.targetCrashed" -> {
                    webSocket.send("""{"id":${rpc.nextId()},"method":"Page.reload","params":{}}""")
                }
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

        internal val LOW_POWER_BLOCKED_URLS: List<String> = CdpHostSupport.LOW_POWER_BLOCKED_URLS

        internal fun matchesLowPowerBlockedUrl(url: String): Boolean =
            CdpHostSupport.matchesLowPowerBlockedUrl(url)

        internal fun wildcardPatternToRegex(pattern: String): Regex =
            CdpHostSupport.wildcardPatternToRegex(pattern)

        fun buildSetCookieParams(
            name: String,
            value: String,
            domain: String,
            expires: Double,
        ): JsonObject? = CdpHostSupport.buildSetCookieParams(name, value, domain, expires)

        fun selectTargetPage(targets: List<JsonObject>): JsonObject? =
            CdpHostSupport.selectTargetPage(targets)

        fun isTrackedLicenseUrl(url: String): Boolean =
            url.contains("widevine-license", ignoreCase = true) ||
                url.contains("/v1/audio/license", ignoreCase = true)

        /** Attaches to the Spotify tab of the Chrome listening on [cdpUrl]. */
        suspend fun connect(
            cdpUrl: String = "http://localhost:9222",
            http: OkHttpClient = defaultHttp,
            onAdBlocked: ((String) -> Unit)? = null,
            initialUrl: String = "https://open.spotify.com/",
            additionalDocumentStartScript: String? = null,
            onNetworkResponse: ((url: String, status: Int) -> Unit)? = null,
        ): CdpHost {
            val parsedTargets = CdpTargetHttp.fetchTargets(http, cdpUrl)
            val page = selectTargetPage(parsedTargets)
                ?: CdpTargetHttp.createTarget(http, cdpUrl, "about:blank")
            val currentUrl = page["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val wsUrl = page["webSocketDebuggerUrl"]?.jsonPrimitive?.contentOrNull
                ?: throw IOException("CDP page target missing webSocketDebuggerUrl")
            val listener = Listener(onAdBlocked = onAdBlocked, onNetworkResponse = onNetworkResponse)
            val socket = http.newWebSocket(Request.Builder().url(wsUrl).build(), listener)
            listener.opened.await()
            val host = CdpHost(socket, listener)
            val combinedDocumentScript = CdpHostSupport.buildCombinedDocumentScript(additionalDocumentStartScript)
            coroutineScope {
                listOf(
                    async { host.send("Inspector.enable", EMPTY_CDP_OBJECT) },
                    async { host.send("Runtime.enable", EMPTY_CDP_OBJECT) },
                    async { host.send("Page.enable", EMPTY_CDP_OBJECT) },
                    async { host.send("Network.enable", EMPTY_CDP_OBJECT) },
                    async { host.send("Runtime.addBinding", buildJsonObject { put("name", BINDING) }) },
                    async {
                        host.send(
                            "Page.addScriptToEvaluateOnNewDocument",
                            buildJsonObject { put("source", combinedDocumentScript) },
                        )
                    },
                    async {
                        host.send(
                            "Runtime.evaluate",
                            buildJsonObject {
                                put("expression", combinedDocumentScript)
                                put("awaitPromise", false)
                            },
                        )
                    },
                    async { host.send("Fetch.enable", CdpHostSupport.buildFetchEnableParams()) },
                ).awaitAll()
            }
            host.setAdBlockEnabled(AdBlock.active.value)
            if (CdpHostSupport.isBlankOrNewTabUrl(currentUrl)) {
                host.navigate(initialUrl)
            }
            return host
        }

        private val defaultHttp = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build()
    }
}
