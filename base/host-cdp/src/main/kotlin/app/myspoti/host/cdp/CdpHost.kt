package app.myspoti.host.cdp

import app.myspoti.spotify.bridge.AdBlock
import app.myspoti.spotify.bridge.BridgeHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * [BridgeHost] on a desktop Chrome started with `--remote-debugging-port`.
 *
 * Attaches to the open.spotify.com tab (or opens one), relays bridge messages through a CDP
 * binding, and fails the requests [AdBlock] refuses with `BlockedByClient`, like the
 * Android host does in `shouldInterceptRequest`.
 */
class CdpHost private constructor(private val socket: WebSocket, private val listener: Listener) : BridgeHost {

    override val messages: SharedFlow<String> = listener.messages

    /** Suspends until the next page load; the API re-injects the bridge then. */
    suspend fun awaitLoad() { listener.pageLoads.first() }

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

    suspend fun evaluateAsyncValue(script: String): String? {
        val response = send(
            "Runtime.evaluate",
            buildJsonObject {
                put("expression", script)
                put("awaitPromise", true)
                put("returnByValue", true)
            },
        )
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
    suspend fun setCookies(cookies: List<Pair<String, String>>, domain: String) {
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

    suspend fun clearBrowserCookies() {
        send("Network.clearBrowserCookies", EMPTY_OBJECT)
        try {
            send("Network.clearBrowserCache", EMPTY_OBJECT)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Optional cache clear.
        }
    }

    suspend fun navigate(url: String) {
        send("Page.navigate", buildJsonObject { put("url", url) })
    }

    suspend fun reload() {
        send("Page.reload", EMPTY_OBJECT)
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
    suspend fun setLowPowerMode(enabled: Boolean) {
        lowPowerEnabled = enabled
        applyBlockedUrls()
        try {
            evaluate("window.__reveraSetLowPower && window.__reveraSetLowPower(${if (enabled) "true" else "false"})")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Ignore transient navigation evaluation failures.
        }
    }

    /** Enables or disables Spotify Web Player ad blocking (network + in-page state-machine rewrite). */
    suspend fun setAdBlockEnabled(enabled: Boolean) {
        adBlockEnabled = enabled
        applyBlockedUrls()
        try {
            evaluate("window.__reveraSetAdBlockEnabled && window.__reveraSetAdBlockEnabled(${if (enabled) "true" else "false"})")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Ignore transient navigation evaluation failures.
        }
    }

    /** Emergency mute guard for hidden Chromium media elements if an ad slips through server-side. */
    suspend fun setAdMuted(muted: Boolean) {
        try {
            evaluate("window.__reveraSetAdMuted && window.__reveraSetAdMuted(${if (muted) "true" else "false"})")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Ignore transient navigation evaluation failures.
        }
    }

    private suspend fun applyBlockedUrls() {
        val blocked = buildList {
            if (lowPowerEnabled) addAll(LOW_POWER_BLOCKED_URLS)
            if (adBlockEnabled) addAll(CdpAdBlock.SPOTIFY_AD_BLOCKED_URLS)
        }.distinct()
        try {
            send("Network.enable", EMPTY_OBJECT)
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
    suspend fun setPlaybackRate(speed: Float, preservesPitch: Boolean) {
        val clamped = speed.takeIf { it.isFinite() }?.coerceIn(0.5f, 2.0f) ?: 1.0f
        val rateLiteral = String.format(java.util.Locale.ROOT, "%.3f", clamped)
        val pitchFlag = if (preservesPitch) "true" else "false"
        try {
            evaluate(
                "if (window.__reveraSetPlaybackRate) window.__reveraSetPlaybackRate($rateLiteral, $pitchFlag); " +
                    "else document.querySelectorAll('audio,video').forEach(e => { " +
                    "e.preservesPitch = $pitchFlag; e.webkitPreservesPitch = $pitchFlag; e.playbackRate = $rateLiteral; });",
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Ignore transient navigation evaluation failures.
        }
    }

    /**
     * Reclaims transient V8 heap and ResourceTiming buffer memory while background playback is
     * paused >60s. Never calls `Memory.forciblyPurgeJavaScriptMemory` (which broadcasts
     * `MEMORY_PRESSURE_LEVEL_CRITICAL` and purges MSE audio SourceBuffers) or freezes lifecycle.
     */
    suspend fun trimIdleMemory() {
        try {
            evaluate(
                "if (window.__reveraTrimMemory) window.__reveraTrimMemory(); " +
                    "else if (typeof performance !== 'undefined' && performance.clearResourceTimings) " +
                    "performance.clearResourceTimings();",
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Ignore transient navigation evaluation failures.
        }
        collectV8Garbage()
    }

    private suspend fun collectV8Garbage() {
        try {
            send("HeapProfiler.collectGarbage", EMPTY_OBJECT)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Optional V8 GC hint.
        }
    }

    fun close() = socket.close(1000, null)

    private suspend fun send(method: String, params: JsonObject): JsonObject = listener.send(socket, method, params)

    internal class Listener(
        private val onAdBlocked: ((String) -> Unit)? = null,
    ) : WebSocketListener() {
        val messages = MutableSharedFlow<String>(
            extraBufferCapacity = 256,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        private val ids = AtomicInteger(0)
        private val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonObject>>()
        val opened = CompletableDeferred<Unit>()
        private val loads = MutableSharedFlow<Unit>(
            extraBufferCapacity = 4,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val pageLoads: SharedFlow<Unit> = loads

        suspend fun send(ws: WebSocket, method: String, params: JsonObject): JsonObject {
            val id = ids.incrementAndGet()
            val waiter = CompletableDeferred<JsonObject>()
            pending[id] = waiter
            ws.send(buildJsonObject { put("id", id); put("method", method); put("params", params) }.toString())
            return try { withTimeout(30_000) { waiter.await() } } finally { pending.remove(id) }
        }

        override fun onOpen(webSocket: WebSocket, response: Response) { opened.complete(Unit) }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val msg = json.parseToJsonElement(text).jsonObject
            msg["id"]?.let { id ->
                val waiter = pending.remove(id.jsonPrimitive.int) ?: return
                msg["error"]?.let { waiter.completeExceptionally(IllegalStateException(it.toString())) }
                    ?: waiter.complete(msg["result"]?.jsonObject ?: EMPTY_OBJECT)
                return
            }
            val params = msg["params"]?.jsonObject ?: return
            when (msg["method"]?.jsonPrimitive?.content) {
                "Runtime.bindingCalled" ->
                    if (params["name"]?.jsonPrimitive?.content == BINDING) messages.tryEmit(params["payload"]!!.jsonPrimitive.content)
                "Fetch.requestPaused" -> {
                    val requestId = params["requestId"]!!.jsonPrimitive.content
                    val request = params["request"]!!.jsonObject
                    val url = request["url"]!!.jsonPrimitive.content
                    val quotedId = json.encodeToString(String.serializer(), requestId)
                    // The device registration goes through as the Web Player sends it (see
                    // DeviceRegistration.withDeviceName): the desktop host keeps the browser's own name.
                    val reply = if (CdpAdBlock.isBlockedSpotifyAdUrl(url)) {
                        onAdBlocked?.invoke(url)
                        """{"id":${ids.incrementAndGet()},"method":"Fetch.failRequest","params":{"requestId":$quotedId,"errorReason":"BlockedByClient"}}"""
                    } else {
                        """{"id":${ids.incrementAndGet()},"method":"Fetch.continueRequest","params":{"requestId":$quotedId}}"""
                    }
                    webSocket.send(reply)
                }
                "Page.loadEventFired" -> loads.tryEmit(Unit)
                "Inspector.targetCrashed" -> {
                    webSocket.send("""{"id":${ids.incrementAndGet()},"method":"Page.reload","params":{}}""")
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            opened.completeExceptionally(t)
            pending.values.forEach { it.completeExceptionally(t) }
            pending.clear()
        }
    }

    companion object {
        const val BINDING = "__mspHostPost"
        private const val COOKIE_NAME_SEPARATORS = "()<>@,;:\\\"/[]?={}"
        private val json = Json { ignoreUnknownKeys = true }
        private val EMPTY_OBJECT = JsonObject(emptyMap())
        internal val LOW_POWER_BLOCKED_URLS: List<String> = listOf(
            "*://i.scdn.co/image/*",
            "*://mosaic.scdn.co/*",
            "*://image-cdn-ak.spotifycdn.com/*",
            "*://image-cdn-fa.spotifycdn.com/*",
            "*://seeded-session-images.scdn.co/*",
            "*://seed-mix-image.spotifycdn.com/*",
            "*://daily-mix.scdn.co/*",
            "*://newjams-images.scdn.co/*",
            "*://lineup-images.scdn.co/*",
            "*://charts-images.scdn.co/*",
            "*://thisis-images.spotifycdn.com/*",
            "*://wrapped-images.spotifycdn.com/*",
            "*://pickasso.spotifycdn.com/*",
            "*://canvas.scdn.co/*",
            "*://*.canvas.scdn.co/*",
            "*://canvaz.scdn.co/*",
            "*://*.canvaz.scdn.co/*",
            "*://*.sentry.io/*",
            "*://sentry.io/*",
            "*://crashdump.spotify.com/*",
            "*://pixel.spotify.com/*",
            "*://pixel-static.spotify.com/*",
            "*://adeventtracker.spotify.com/*",
            "*://*/gabo-receiver-service/*",
            "*://encore.scdn.co/fonts/*",
            "*://*.woff2*",
            "*://*.woff*",
            "*://*.ttf*",
            "*://*.otf*",
        )

        private val lowPowerBlockedRegexes: List<Regex> by lazy {
            LOW_POWER_BLOCKED_URLS.map(::wildcardPatternToRegex)
        }

        internal fun matchesLowPowerBlockedUrl(url: String): Boolean =
            lowPowerBlockedRegexes.any { regex -> regex.matches(url) }

        internal fun wildcardPatternToRegex(pattern: String): Regex {
            val sb = StringBuilder(pattern.length + 16)
            sb.append('^')
            for (ch in pattern) {
                when (ch) {
                    '*' -> sb.append(".*")
                    '\\', '.', '+', '?', '^', '$', '(', ')', '[', ']', '{', '}', '|' -> {
                        sb.append('\\')
                        sb.append(ch)
                    }
                    else -> sb.append(ch)
                }
            }
            sb.append('$')
            return Regex(sb.toString(), RegexOption.IGNORE_CASE)
        }

        /**
         * Builds a Chromium CDP `Network.setCookie` payload, or returns `null` when [name]/[value]
         * cannot pass RFC 6265 sanitization.
         */
        fun buildSetCookieParams(
            name: String,
            value: String,
            domain: String,
            expires: Double,
        ): JsonObject? {
            val cleanName = name.trim()
            if (!isValidCookieName(cleanName) || !isValidCookieValue(value)) return null
            val hostOnly = cleanName.startsWith("__Host-", ignoreCase = true)
            val cleanDomain = domain.trim()
            if (cleanDomain.isEmpty()) return null
            return buildJsonObject {
                put("name", cleanName)
                put("value", value)
                if (hostOnly) {
                    put("url", hostCookieUrlFor(cleanDomain))
                } else {
                    put("domain", cleanDomain)
                }
                put("path", "/")
                put("secure", true)
                put("expires", expires)
            }
        }

        private fun hostCookieUrlFor(domain: String): String {
            val bare = domain.trimStart('.').lowercase()
            val host = if (bare == "spotify.com") "open.spotify.com" else bare
            return "https://$host/"
        }

        private fun isValidCookieName(name: String): Boolean {
            if (name.isEmpty()) return false
            for (ch in name) {
                val code = ch.code
                if (code <= 0x20 || code >= 0x7F || ch in COOKIE_NAME_SEPARATORS) return false
            }
            return true
        }

        private fun isValidCookieValue(value: String): Boolean {
            for (ch in value) {
                if (ch == '\r' || ch == '\n' || ch == '\u0000' || ch == ';') return false
            }
            return true
        }

        /**
         * Selects the existing Spotify or blank page target to reuse so login and playback stay in
         * one single browser tab instead of spawning duplicate tabs.
         */
        fun selectTargetPage(targets: List<JsonObject>): JsonObject? {
            val pages = targets.filter { it["type"]?.jsonPrimitive?.contentOrNull == "page" }
            return pages.firstOrNull { target ->
                val url = target["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                url.startsWith("https://open.spotify.com")
            } ?: pages.firstOrNull { target ->
                val url = target["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                url.startsWith("https://accounts.spotify.com")
            } ?: pages.firstOrNull { target ->
                val url = target["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                url.isBlank() || url == "about:blank" || url.startsWith("chrome://newtab")
            }
        }

        /** Attaches to the Web Player tab of the Chrome listening on [cdpUrl]. */
        suspend fun connect(
            cdpUrl: String = "http://localhost:9222",
            http: OkHttpClient = defaultHttp,
            onAdBlocked: ((String) -> Unit)? = null,
        ): CdpHost {
            val targets = withContext(Dispatchers.IO) {
                http.newCall(Request.Builder().url("$cdpUrl/json/list").build()).execute().use { it.body.string() }
            }
            val parsedTargets = json.parseToJsonElement(targets).jsonArray.map { it.jsonObject }
            val page = selectTargetPage(parsedTargets) ?: withContext(Dispatchers.IO) {
                val created = http.newCall(Request.Builder().url("$cdpUrl/json/new?https://open.spotify.com/").put(okhttp3.RequestBody.EMPTY).build())
                    .execute().use { it.body.string() }
                json.parseToJsonElement(created).jsonObject
            }
            val currentUrl = page["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val wsUrl = page["webSocketDebuggerUrl"]!!.jsonPrimitive.content
            val listener = Listener(onAdBlocked = onAdBlocked)
            val socket = http.newWebSocket(Request.Builder().url(wsUrl).build(), listener)
            listener.opened.await()
            val host = CdpHost(socket, listener)
            val combinedDocumentScript = buildString {
                append(CdpEmeAudioSync.DOCUMENT_START_SCRIPT)
                append('\n')
                append(CdpEmeAudioSync.LOW_POWER_SCRIPT)
                append('\n')
                append(CdpAdBlock.SPOTIFY_DOCUMENT_START_SCRIPT)
            }
            coroutineScope {
                listOf(
                    async { host.send("Inspector.enable", EMPTY_OBJECT) },
                    async { host.send("Runtime.enable", EMPTY_OBJECT) },
                    async { host.send("Page.enable", EMPTY_OBJECT) },
                    async { host.send("Runtime.addBinding", buildJsonObject { put("name", BINDING) }) },
                    async {
                        host.send(
                            "Page.addScriptToEvaluateOnNewDocument",
                            buildJsonObject {
                                put("source", combinedDocumentScript)
                            },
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
                    async {
                        host.send("Fetch.enable", buildJsonObject {
                            put("patterns", buildJsonArray {
                                CdpAdBlock.SPOTIFY_AD_BLOCKED_URLS.forEach { pattern ->
                                    add(buildJsonObject { put("urlPattern", pattern) })
                                }
                                add(buildJsonObject { put("urlPattern", "*/track-playback/v1/devices") })
                            })
                        })
                    },
                ).awaitAll()
            }
            host.setAdBlockEnabled(AdBlock.active.value)
            if (currentUrl.isBlank() || currentUrl == "about:blank" || currentUrl.startsWith("chrome://newtab")) {
                host.navigate("https://open.spotify.com/")
            }
            return host
        }

        private val defaultHttp = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build()
    }
}

/**
 * The browser as a whole (not one tab): what is asked of it whichever tab or window the user is in,
 * as a sign-in that went through another page or a popup.
 */
object CdpBrowser {
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).build()

    /** The names of the browser's cookies on [domain] (and its subdomains): names only, never their values. */
    suspend fun cookieNames(cdpUrl: String, domain: String): Set<String> {
        val version = withContext(Dispatchers.IO) {
            http.newCall(Request.Builder().url("$cdpUrl/json/version").build()).execute().use { it.body.string() }
        }
        val ws = json.parseToJsonElement(version).jsonObject["webSocketDebuggerUrl"]!!.jsonPrimitive.content
        val answer = kotlinx.coroutines.CompletableDeferred<String>()
        val socket = http.newWebSocket(Request.Builder().url(ws).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send("""{"id":1,"method":"Storage.getCookies"}""") }
            override fun onMessage(webSocket: WebSocket, text: String) { if (text.startsWith("{\"id\":1")) answer.complete(text) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { answer.completeExceptionally(t) }
        })
        try {
            val text = kotlinx.coroutines.withTimeout(10_000) { answer.await() }
            val cookies = json.parseToJsonElement(text).jsonObject["result"]?.jsonObject?.get("cookies")?.jsonArray.orEmpty()
            return cookies.mapNotNull { c ->
                val o = c.jsonObject
                val d = o["domain"]?.jsonPrimitive?.content?.trimStart('.') ?: return@mapNotNull null
                if (d == domain || d.endsWith(".$domain")) o["name"]?.jsonPrimitive?.content else null
            }.toSet()
        } finally { socket.close(1000, null) }
    }
}
