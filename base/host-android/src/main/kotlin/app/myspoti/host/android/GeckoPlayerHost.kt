package app.myspoti.host.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import app.myspoti.engine.android.GeckoRuntimeHolder
import app.myspoti.spotify.bridge.BridgeHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * [BridgeHost] backed by Mozilla **GeckoView** (Gecko rendering + **Necko** network stack)
 * instead of Android Chromium WebView.
 *
 * - Never sends `X-Requested-With: <packageName>`.
 * - Runs `open.spotify.com` and `accounts.spotify.com` with Firefox 140 desktop UA + matching
 *   Necko TLS/HTTP2/HTTP3 fingerprint, Widevine EME DRM, and audible autoplay granted.
 * - Uses the built-in `gecko-bridge` WebExtension (`assets/gecko-bridge/`) over a native
 *   messaging port (`revera_bridge`) for bidirectional `evaluate` / `evaluateValue` / `messages`.
 */
class GeckoPlayerHost(context: Context) : BridgeHost {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val messages: SharedFlow<String> = _messages

    private val _url = MutableStateFlow("")
    val url: StateFlow<String> = _url

    private val _loginRequired = MutableStateFlow(false)
    val loginRequired: StateFlow<Boolean> = _loginRequired

    private val _loginLoad = MutableStateFlow(LoginLoad.NONE)
    val loginLoad: StateFlow<LoginLoad> = _loginLoad

    var onPageLoaded: (() -> Unit)? = null
    var onPageStarting: (() -> Unit)? = null

    val runtime = GeckoRuntimeHolder.runtime(app)
    val session: GeckoSession
    val view: GeckoView

    @Volatile private var bridgePort: WebExtension.Port? = null
    @Volatile private var bgPort: WebExtension.Port? = null
    @Volatile private var extensionReady: Boolean = false
    @Volatile private var pendingLoadUrl: String? = null
    private val pendingScripts = ConcurrentLinkedQueue<String>()
    private val nextEvalId = AtomicInteger(1)
    private val pendingValues = ConcurrentHashMap<Int, CompletableDeferred<String?>>()
    private var attachedContainer: ViewGroup? = null
    private var lastVisible: Boolean = false
    @Volatile private var topUrl: String = ""

    init {
        val settings = GeckoSessionSettings.Builder()
            .usePrivateMode(false)
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
            .build()
        session = GeckoSession(settings)
        view = GeckoView(app)

        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                val next = url.orEmpty()
                // Ignore subframe/iframe location changes (reCAPTCHA, about:blank, analytics)
                // so they never clobber the top-level Spotify URL before onPageStop.
                if (!isTopLevelSpotifyUrl(next)) return
                topUrl = next
                _url.value = next
                val login = isLoginUrl(next)
                _loginRequired.value = login
                if (login && _loginLoad.value == LoginLoad.LOADING) {
                    _loginLoad.value = LoginLoad.SHOWN
                    main.post { view.alpha = 1f }
                }
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError,
            ): GeckoResult<String>? {
                AppLog.d("gecko: load error ${error.code} on $uri")
                if (_loginLoad.value == LoginLoad.LOADING) _loginLoad.value = LoginLoad.FAILED
                return null
            }
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                if (url.isNotBlank() && url != "about:blank") {
                    topUrl = url
                    _url.value = url
                }
                val login = isLoginUrl(url)
                _loginRequired.value = login
                if (url.startsWith("https://open.spotify.com")) {
                    _loginLoad.value = LoginLoad.NONE
                    onPageStarting?.invoke()
                }
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                val current = topUrl.ifBlank { _url.value }
                if (isLoginUrl(current)) {
                    _loginLoad.value = if (success) LoginLoad.SHOWN else LoginLoad.FAILED
                    if (success) main.post { view.alpha = 1f }
                } else if (success && current.startsWith("https://open.spotify.com")) {
                    _loginRequired.value = false
                    _loginLoad.value = LoginLoad.NONE
                    AppLog.d("gecko: open.spotify.com loaded -> injecting bridge")
                    onPageLoaded?.invoke()
                }
            }
        }

        session.permissionDelegate = object : GeckoSession.PermissionDelegate {
            override fun onContentPermissionRequest(
                session: GeckoSession,
                perm: GeckoSession.PermissionDelegate.ContentPermission,
            ): GeckoResult<Int> {
                if (closed || retiring || session !== this@GeckoPlayerHost.session) {
                    return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
                }
                val allow = perm.permission == GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS ||
                    perm.permission == GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE ||
                    perm.permission == GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE ||
                    perm.permission == GeckoSession.PermissionDelegate.PERMISSION_PERSISTENT_STORAGE
                return GeckoResult.fromValue(
                    if (allow) GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                    else GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY,
                )
            }
        }

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            private fun recoverDeadContent(reason: String) {
                AppLog.d("gecko: content process $reason -> reloading player page")
                bridgePort = null
                pendingValues.keys.toList().forEach { id -> pendingValues.remove(id)?.complete(null) }
                onPageStarting?.invoke()
                val target = topUrl.takeIf { it.startsWith("https://open.spotify.com") } ?: "https://open.spotify.com/preferences"
                main.postDelayed({
                    runCatching {
                        session.setActive(true)
                        session.setPriorityHint(GeckoSession.PRIORITY_HIGH)
                        session.loadUri(target)
                    }
                }, 250L)
            }

            override fun onCrash(session: GeckoSession) = recoverDeadContent("crashed")
            override fun onKill(session: GeckoSession) = recoverDeadContent("killed by OS")
        }

        session.open(runtime)
        session.setActive(true)
        session.setPriorityHint(GeckoSession.PRIORITY_HIGH)
        view.setSession(session)
        installBridgeExtension()
    }

    private fun installBridgeExtension() {
        runtime.webExtensionController
            .ensureBuiltIn("resource://android/assets/gecko-bridge/", "revera-bridge@revera.app")
            .accept(
                { ext ->
                    if (ext == null) {
                        markExtensionReady()
                        return@accept
                    }
                    ext.setMessageDelegate(
                        object : WebExtension.MessageDelegate {
                            override fun onConnect(port: WebExtension.Port) {
                                AppLog.d("gecko: bg port connected")
                                bgPort = port
                                port.setDelegate(object : WebExtension.PortDelegate {
                                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                                        val obj = message as? JSONObject ?: return
                                        if (obj.optString("type") == "cookies_seeded") {
                                            val count = obj.optInt("count", 0)
                                            AppLog.d("gecko: migrated $count Spotify cookies from WebView")
                                            if (count > 0) {
                                                app.getSharedPreferences("gecko_migration", Context.MODE_PRIVATE)
                                                    .edit().putBoolean("cookies_v1", true).apply()
                                                main.post { session.loadUri("https://open.spotify.com/") }
                                            }
                                        }
                                    }

                                    override fun onDisconnect(port: WebExtension.Port) {
                                        if (bgPort === port) bgPort = null
                                    }
                                })
                                migrateLegacyCookiesIfNeeded(port)
                            }
                        },
                        "revera_bridge",
                    )
                    session.webExtensionController.setMessageDelegate(
                        ext,
                        object : WebExtension.MessageDelegate {
                            override fun onConnect(port: WebExtension.Port) {
                                AppLog.d("gecko: content port connected")
                                bridgePort = port
                                port.setDelegate(object : WebExtension.PortDelegate {
                                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                                        val obj = message as? JSONObject ?: return
                                        when (obj.optString("type")) {
                                            "debug" -> AppLog.d("gecko: ${obj.optString("msg")}")
                                            "host_msg" -> {
                                                val payload = obj.optString("payload")
                                                if (payload.isNotEmpty()) _messages.tryEmit(payload)
                                            }
                                            "eval_res" -> {
                                                val id = obj.optInt("reqId", -1)
                                                val value = obj.optString("value", "null")
                                                pendingValues.remove(id)?.complete(value)
                                            }
                                        }
                                    }

                                    override fun onDisconnect(port: WebExtension.Port) {
                                        if (bridgePort === port) {
                                            bridgePort = null
                                            pendingValues.keys.toList().forEach { id -> pendingValues.remove(id)?.complete(null) }
                                        }
                                    }
                                })
                                flushPendingScripts()
                            }
                        },
                        "revera_bridge_content",
                    )
                    AppLog.d("gecko: revera-bridge WebExtension ready")
                    markExtensionReady()
                },
                { err ->
                    AppLog.d("gecko: revera-bridge install failed: ${err?.message}")
                    markExtensionReady()
                },
            )
    }

    private fun markExtensionReady() {
        extensionReady = true
        val url = pendingLoadUrl
        if (url != null) {
            pendingLoadUrl = null
            main.post { session.loadUri(url) }
        }
    }

    private fun migrateLegacyCookiesIfNeeded(port: WebExtension.Port) {
        val prefs = app.getSharedPreferences("gecko_migration", Context.MODE_PRIVATE)
        if (prefs.getBoolean("cookies_v1", false)) return
        val raw = runCatching {
            val cm = android.webkit.CookieManager.getInstance()
            listOf("https://open.spotify.com", "https://accounts.spotify.com")
                .mapNotNull { cm.getCookie(it) }
                .joinToString("; ")
        }.getOrNull().orEmpty()
        if (raw.isBlank()) {
            prefs.edit().putBoolean("cookies_v1", true).apply()
            return
        }
        val wanted = setOf("sp_dc", "sp_key", "sp_t", "sp_landing", "sp_m")
        val seen = LinkedHashMap<String, String>()
        for (part in raw.split(';')) {
            val idx = part.indexOf('=')
            if (idx <= 0) continue
            val name = part.substring(0, idx).trim()
            val value = part.substring(idx + 1).trim()
            if (name in wanted && value.isNotEmpty()) seen[name] = value
        }
        if ("sp_dc" !in seen) {
            prefs.edit().putBoolean("cookies_v1", true).apply()
            return
        }
        val arr = JSONArray()
        for ((name, value) in seen) {
            arr.put(
                JSONObject()
                    .put("name", name)
                    .put("value", value)
                    .put("domain", ".spotify.com")
                    .put("path", "/")
                    .put("url", "https://open.spotify.com/"),
            )
        }
        runCatching {
            port.postMessage(JSONObject().put("type", "seed_cookies").put("cookies", arr))
        }
    }

    private fun flushPendingScripts() {
        val port = bridgePort ?: return
        while (true) {
            val script = pendingScripts.poll() ?: break
            runCatching {
                port.postMessage(JSONObject().put("type", "eval").put("script", script))
            }
        }
    }

    override suspend fun evaluate(script: String) {
        val port = bridgePort
        if (port == null) {
            pendingScripts.add(script)
            return
        }
        main.post {
            runCatching {
                port.postMessage(JSONObject().put("type", "eval").put("script", script))
            }
        }
    }

    override suspend fun evaluateValue(script: String): String? {
        val port = bridgePort ?: return null
        val id = nextEvalId.getAndIncrement()
        val deferred = CompletableDeferred<String?>()
        pendingValues[id] = deferred
        main.post {
            runCatching {
                port.postMessage(JSONObject().put("type", "eval_val").put("reqId", id).put("script", script))
            }.onFailure {
                pendingValues.remove(id)?.complete(null)
            }
        }
        return withTimeoutOrNull(8_000L) { deferred.await() }.also { pendingValues.remove(id) }
    }

    fun attach(container: ViewGroup, visible: Boolean) = main.post {
        attachedContainer = container
        lastVisible = visible
        (view.parent as? ViewGroup)?.removeView(view)
        val size = if (visible) ViewGroup.LayoutParams.MATCH_PARENT else 1
        container.addView(view, ViewGroup.LayoutParams(size, size))
        keepClearOfSystemBars(visible)
        view.alpha = if (!visible || _loginLoad.value == LoginLoad.LOADING || _loginLoad.value == LoginLoad.FAILED) 0f else 1f
        // Keep View.VISIBLE even when 1x1 hidden so Gecko does not throttle JS timers / bootstrap on open.spotify.com.
        view.visibility = View.VISIBLE
        session.setActive(true)
        view.importantForAccessibility = if (visible) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        view.isFocusable = visible
        view.isFocusableInTouchMode = visible
        if (visible) view.requestFocus()
        view.requestLayout()
    }

    private fun keepClearOfSystemBars(visible: Boolean) {
        val v = view
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(v) { _, insets ->
            val lp = v.layoutParams as? ViewGroup.MarginLayoutParams
            if (lp != null) {
                val bars = if (lastVisible) insets.getInsets(
                    androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                        androidx.core.view.WindowInsetsCompat.Type.displayCutout() or
                        androidx.core.view.WindowInsetsCompat.Type.ime(),
                ) else androidx.core.graphics.Insets.NONE
                if (lp.topMargin != bars.top || lp.bottomMargin != bars.bottom || lp.leftMargin != bars.left || lp.rightMargin != bars.right) {
                    lp.setMargins(bars.left, bars.top, bars.right, bars.bottom)
                    v.layoutParams = lp
                }
            }
            insets
        }
        if (visible) androidx.core.view.ViewCompat.requestApplyInsets(v)
        else (v.layoutParams as? ViewGroup.MarginLayoutParams)?.let { it.setMargins(0, 0, 0, 0); v.layoutParams = it }
    }

    fun detach(from: ViewGroup) = main.post {
        if (attachedContainer !== from) return@post
        attachedContainer = null
        lastVisible = false
        (view.parent as? ViewGroup)?.removeView(view)
    }

    fun veil(on: Boolean) = main.post { view.alpha = if (on) 0f else 1f }

    fun load(url: String = "https://open.spotify.com/") {
        if (!extensionReady) {
            pendingLoadUrl = url
            return
        }
        main.post { session.loadUri(url) }
    }

    fun openLogin(loginUrl: String = "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F") {
        main.post {
            _loginRequired.value = true
            _loginLoad.value = LoginLoad.LOADING
            if (!extensionReady) {
                pendingLoadUrl = loginUrl
            } else {
                session.loadUri(loginUrl)
            }
        }
    }

    fun reload() {
        main.post { session.reload() }
    }

    fun unload() {
        main.post { session.loadUri("about:blank") }
    }

    fun clearStorage(onDone: (() -> Unit)? = null) {
        main.post {
            runtime.storageController.clearData(StorageController.ClearFlags.ALL).accept(
                { onDone?.invoke() },
                { onDone?.invoke() },
            )
        }
    }

    fun close() {
        main.post {
            bridgePort?.disconnect()
            bridgePort = null
            view.releaseSession()
            session.close()
        }
    }

    companion object {
        const val FIREFOX_DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64; rv:148.0) Gecko/20100101 Firefox/148.0"

        private fun isLoginUrl(url: String): Boolean =
            url.contains("accounts.spotify.com", ignoreCase = true) ||
                url.contains("challenge.spotify.com", ignoreCase = true)

        private fun isTopLevelSpotifyUrl(url: String): Boolean =
            url.startsWith("https://open.spotify.com", ignoreCase = true) ||
                isLoginUrl(url)
    }
}
