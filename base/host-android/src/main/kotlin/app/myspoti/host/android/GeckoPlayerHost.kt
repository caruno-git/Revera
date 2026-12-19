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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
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
class GeckoPlayerHost(context: Context, initialProfile: String) : BridgeHost {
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
    var onAudioLicenceStatus: ((Int) -> Unit)? = null

    val runtime = GeckoRuntimeHolder.runtime(app)
    lateinit var session: GeckoSession
        private set
    val view = GeckoView(app)
    private var profile = initialProfile
    @Volatile var contextId: String = GeckoBrowserScopes.contextId(app, "spotify", initialProfile)
        private set

    @Volatile private var bridgePort: WebExtension.Port? = null
    private val extensionInstall = GeckoInstallFence()
    private val extensionReady: Boolean get() = extensionInstall.ready
    private var loginWatchdog: Runnable? = null
    private var crashHeldUntil = 0L
    private var rendererRetryUrl: String? = null
    // A replacement session is not recovered merely because open() returned.
    private var recoveryEpoch: Long? = null
    private var recoveryPageReady = false
    private var recoveryPortReady: WebExtension.Port? = null
    private var recoveryStartedMs = 0L
    private var recoveryCheck: Runnable? = null

    private fun clearRecoveryTracking() {
        recoveryCheck?.let { main.removeCallbacks(it) }
        recoveryCheck = null
        recoveryEpoch = null
        recoveryPageReady = false
        recoveryPortReady = null
    }

    private fun reportRecoveryIfReady() {
        if (closed || retiring || recoveryEpoch != sessionGeneration ||
            !recoveryPageReady || recoveryPortReady == null || recoveryPortReady !== bridgePort) return
        diag("renderer recovery page+content ready ms=${android.os.SystemClock.elapsedRealtime() - recoveryStartedMs}", "info")
        clearRecoveryTracking()
    }

    private fun trackRendererRecovery(started: Long) {
        clearRecoveryTracking()
        recoveryEpoch = sessionGeneration
        recoveryStartedMs = started
        val epoch = sessionGeneration
        val task = Runnable {
            recoveryCheck = null
            if (!closed && !retiring && recoveryEpoch == epoch && sessionGeneration == epoch) {
                // Existing navigation retries remain the sole retry owner. Do not race them.
                diag("renderer recovery readiness unconfirmed page=$recoveryPageReady content=${recoveryPortReady != null}", "error")
            }
        }
        recoveryCheck = task
        main.postDelayed(task, 30_000L)
    }
    @Volatile private var pendingLoadUrl: String? = null
    private data class QueuedScript(val generation: Long, val source: String)
    private val pendingScripts = ConcurrentLinkedQueue<QueuedScript>()
    private val navigation = GeckoNavigationFence()
    private var online = true
    private var playerUrl: String? = null
    private var retryCount = 0
    private var watchdog: Runnable? = null
    private var retry: Runnable? = null
    private var closed = false
    private var retiring = false
    @Volatile var sessionGeneration: Long = 0L
        private set
    private val rendererCrashes = ArrayDeque<Long>()
    private val nextEvalId = AtomicInteger(1)
    private val pendingValues = ConcurrentHashMap<Int, CompletableDeferred<String?>>()
    private var attachedContainer: ViewGroup? = null
    private var lastVisible: Boolean = false
    @Volatile private var topUrl: String = ""

    private var pageStartMs = 0L
    private var diagnosticWindow = 0L
    private var diagnosticCount = 0
    private var suppressedDiagnostics = 0
    private val errorKinds = setOf("exception","rejection","console","parse","eval","mediaError","scriptLoad","command")
    private val mediaKinds = setOf("play","playing","pause","waiting","stalled","seeking","seeked","ended",
        "emptied","waitingforkey","encrypted","abort","loadedmetadata")
    private val infoKinds = setOf("installed","restored","hidden","visible","online","offline")
    private val exceptionKinds = setOf("TypeError","SyntaxError","RangeError","ReferenceError","Error","AbortError",
        "NotAllowedError","NotSupportedError","NetworkError","SecurityError","InvalidStateError","QuotaExceededError",
        "TimeoutError","DataError","DOMException")
    private val reasonKinds = setOf("timeout","network","missing","parse","denied","abort","decode","licence")
    private val diagnosticFields = listOf("line","column","ms","dropped","media","pos","ready","net","code","paused","seeking")

    private fun diag(event: String, group: String = "detail") {
        GeckoRuntimeHolder.diagnostic(group, "session=$sessionGeneration nav=${navigation.generation} $event")
    }

    // Called only after the native port, top-level sender, session and document checks.
    private fun receiveDiagnostic(obj: JSONObject) {
        if (!isPlayerUrl(topUrl)) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - diagnosticWindow >= 10_000L) {
            diagnosticWindow = now
            diagnosticCount = 0
            if (suppressedDiagnostics > 0) diag("js suppressed=$suppressedDiagnostics","info")
            suppressedDiagnostics = 0
        }
        if (diagnosticCount >= 64) { suppressedDiagnostics++; return }
        val kind = obj.opt("kind") as? String ?: return
        if (kind.length > 24) return
        val group = when (kind) {
            in errorKinds -> "error"
            in mediaKinds -> "media"
            "online","offline" -> "network"
            in infoKinds -> "detail"
            else -> return
        }
        diagnosticCount++
        val message = buildString {
            append("js event=").append(kind)
            if(kind=="scriptLoad") append(" DBG74 resource=").append((obj.opt("resource") as? String)?.takeIf { it in setOf("inline","blob","sameOrigin","spotifyCdn","external") } ?: "unknown")
            if (group == "error") {
                append(" class=").append((obj.opt("cls") as? String)?.takeIf { it.length <= 24 && it in exceptionKinds } ?: "other")
                append(" cause=").append((obj.opt("cause") as? String)?.takeIf { it.length <= 16 && it in reasonKinds } ?: "other")
            }
            for (key in diagnosticFields) {
                val n = (obj.opt(key) as? Number)?.toLong() ?: continue
                if (n in 0L..2147483647L) append(" ").append(key).append("=").append(n)
            }
        }
        diag(message, group)
    }

    init { createSession(); GeckoBrowserScopes.retryRetired(app) }

    private fun createSession() {
        check(!::session.isInitialized || !session.isOpen) { "Previous Gecko session is still open" }
        clearRecoveryTracking()
        sessionGeneration++
        retiring = false
        diag("session created","info")
        val settings = GeckoSessionSettings.Builder()
            .contextId(contextId)
            .usePrivateMode(false)
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
            .build()
        session = GeckoSession(settings)

        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                if (closed || retiring || session !== this@GeckoPlayerHost.session) return
                val next = url.orEmpty()
                // Ignore subframe/iframe location changes (reCAPTCHA, about:blank, analytics)
                // so they never clobber the top-level Spotify URL before onPageStop.
                if (!isTopLevelSpotifyUrl(next)) return
                topUrl = next
                _url.value = next
                val login = isLoginUrl(next)
                _loginRequired.value = login
                // A location change is not proof that the login page has rendered.
                if (login && _loginLoad.value == LoginLoad.NONE) _loginLoad.value = LoginLoad.LOADING
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError,
            ): GeckoResult<String>? {
                if (closed || retiring || session !== this@GeckoPlayerHost.session) return null
                AppLog.d("gecko: load error ${error.code}")
                diag("page load failure code=${error.code}", "error")
                if (_loginLoad.value == LoginLoad.LOADING) failLogin("network", error.code)
                else if (uri == topUrl || uri == playerUrl) playerFailed()
                return null
            }
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                if (closed || retiring || session !== this@GeckoPlayerHost.session) return
                val announce = navigation.started()
                pageStartMs = android.os.SystemClock.elapsedRealtime()
                diag("page start player=${isPlayerUrl(url)} login=${isLoginUrl(url)} retry=$retryCount")
                retireTransport()
                if (announce) onPageStarting?.invoke()
                topUrl = url
                _url.value = url
                val login = isLoginUrl(url)
                _loginRequired.value = login
                if (isPlayerUrl(url)) {
                    if (playerUrl == null) playerUrl = "https://open.spotify.com/"
                    _loginLoad.value = LoginLoad.NONE
                    armWatchdog(navigation.generation, 25_000L)
                    // A login redirect may reach the player before the built-in extension is ready.
                    if (!extensionReady) {
                        pendingLoadUrl = playerUrl
                        installBridgeExtension(session)
                    }
                } else {
                    playerUrl = null; cancelTimers(); clearRecoveryTracking()
                    if (login && _loginLoad.value != LoginLoad.SHOWN) {
                        _loginLoad.value = LoginLoad.LOADING
                        armLoginWatchdog(navigation.generation)
                    }
                }
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                if (closed || retiring || session !== this@GeckoPlayerHost.session || !navigation.hasStarted) return
                val current = topUrl.ifBlank { _url.value }
                diag("page stop success=$success ms=${android.os.SystemClock.elapsedRealtime() - pageStartMs}", if (success) "detail" else "error")
                if (isLoginUrl(current)) {
                    if (!success) { failLogin("network"); return }
                    navigation.finished()
                    // A successful document load alone does not prove a usable login page.
                    if (_loginLoad.value == LoginLoad.SHOWN) cancelTimers()
                } else if (success && isPlayerUrl(current)) {
                    if (!extensionReady) return // installation/retry owns the pending navigation
                    navigation.finished()
                    cancelTimers()
                    retryCount = 0
                    _loginRequired.value = false
                    _loginLoad.value = LoginLoad.NONE
                    AppLog.d("gecko: open.spotify.com loaded -> injecting bridge")
                    if (recoveryEpoch == sessionGeneration) recoveryPageReady = true
                    onPageLoaded?.invoke()
                    reportRecoveryIfReady()
                } else if (!success) playerFailed()
                else { navigation.finished(); cancelTimers() }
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
            override fun onFirstContentfulPaint(session: GeckoSession) {
                if (!closed && !retiring && session === this@GeckoPlayerHost.session) diag("first paint ms=${android.os.SystemClock.elapsedRealtime() - pageStartMs}")
                if (!closed && !retiring && session === this@GeckoPlayerHost.session &&
                    navigation.acceptsPort && isLoginUrl(topUrl) && _loginLoad.value == LoginLoad.LOADING) showLogin()
            }
            override fun onCrash(session: GeckoSession) = recoverRenderer(session, "crash")
            override fun onKill(session: GeckoSession) = recoverRenderer(session, "os_kill")
        }
        session.open(runtime)
        session.setActive(true)
        session.setPriorityHint(GeckoSession.PRIORITY_HIGH)
        view.setSession(session)
        installBridgeExtension(session)
    }

    private fun recoverRenderer(dead: GeckoSession, reason: String) {
        if (closed || retiring || dead !== session) return
        val now = android.os.SystemClock.elapsedRealtime()
        diag("renderer terminated reason=$reason", "error")
        while (rendererCrashes.isNotEmpty() && now - rendererCrashes.first() >= 300_000L) rendererCrashes.removeFirst()
        val player = playerUrl?.takeIf(::isPlayerUrl)
        val login = _loginRequired.value || _loginLoad.value != LoginLoad.NONE
        val canRecover = !login && player != null && rendererCrashes.size < 2
        if (canRecover) rendererCrashes.addLast(now)
        // Preserve account-scoped auxiliary views; renderer death is not account retirement.
        retireSession(rendererDeath = true)
        if (!canRecover) {
            // A deliberately unloaded host or failed login must not incur a player crash hold.
            crashHeldUntil = if (!login && player != null) now + 300_000L else 0L
            rendererRetryUrl = if (login) null else player
            _loginRequired.value = login
            _loginLoad.value = if (login) LoginLoad.FAILED else LoginLoad.NONE
            if (login) view.alpha = 0f
            diag("renderer recovery not started reason=$reason login=$login player=${player != null} budget=${rendererCrashes.size}/2", "info")
            return
        }
        try {
            createSession()
            crashHeldUntil = 0L
            trackRendererRecovery(now)
            diag("renderer restoring reason=$reason attempt=${rendererCrashes.size}/2", "info")
            navigate(checkNotNull(player), player = true)
        } catch (e: Exception) {
            // A failed open/attach/load must not escape a Gecko delegate or leave a half-open host.
            diag("renderer replacement failed type=${e.javaClass.simpleName}", "error")
            retireSession(rendererDeath = true, notifyStarting = false)
            rendererRetryUrl = player
            crashHeldUntil = android.os.SystemClock.elapsedRealtime() + 300_000L
            _loginRequired.value = false
            _loginLoad.value = LoginLoad.NONE
        }
    }

    private fun installBridgeExtension(target: GeckoSession) {
        if (closed || retiring || target !== session) return
        val attempt = extensionInstall.begin() ?: return
        diag("install begin attempt=$attempt")
        runtime.webExtensionController
            .ensureBuiltIn("resource://android/assets/gecko-bridge/", "revera-bridge@revera.app")
            .accept(
                { ext ->
                    if (!acceptExtensionAttempt(target, attempt)) return@accept
                    if (ext == null) {
                        extensionFailed(target, attempt)
                        return@accept
                    }
                    target.webExtensionController.setMessageDelegate(
                        ext,
                        object : WebExtension.MessageDelegate {
                            override fun onConnect(port: WebExtension.Port) {
                                val sender = port.sender
                                if (closed || retiring || target !== session || !navigation.acceptsPort ||
                                    sender.session !== target || !sender.isTopLevel() || !isPlayerUrl(sender.url) || !isPlayerUrl(topUrl)) {
                                    runCatching { port.disconnect() }; return
                                }
                                val generation = navigation.generation
                                val previous = bridgePort
                                bridgePort = port
                                if (previous != null && previous !== port) {
                                    recoveryPortReady = null
                                    pendingValues.values.forEach { it.complete(null) }; pendingValues.clear()
                                    runCatching { previous.disconnect() }
                                }
                                AppLog.d("gecko: content port connected")
                                diag("port connected replacement=${previous != null} queued=${pendingScripts.size}")
                                port.setDelegate(object : WebExtension.PortDelegate {
                                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                                        if (bridgePort !== port || target !== session || !navigation.matches(generation) || closed || retiring) return
                                        val obj = message as? JSONObject ?: return
                                        when (obj.optString("type")) {
                                            "gecko_diag" -> receiveDiagnostic(obj)
                                            "debug" -> {
                                                val ready = obj.optString("msg") == "content_ready shim=true"
                                                diag("content ready shim=$ready", if (ready) "detail" else "error")
                                                AppLog.d("gecko: content bridge ready")
                                                if (ready && recoveryEpoch == sessionGeneration) {
                                                    recoveryPortReady = port
                                                    reportRecoveryIfReady()
                                                }
                                            }
                                            "host_msg" -> {
                                                val payload = obj.optString("payload")
                                                if (isPlayerUrl(topUrl) && payload.isNotEmpty()) _messages.tryEmit(payload)
                                            }
                                            "audio_licence_status" -> {
                                                val status = obj.optInt("status", 0)
                                                if (isPlayerUrl(topUrl) && status in 100..599) diag("licence status=$status", "network")
                                                if (isPlayerUrl(topUrl) && status in 100..599) onAudioLicenceStatus?.invoke(status)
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
                                            diag("port disconnected pending=${pendingValues.size}", "info")
                                            bridgePort = null
                                            recoveryPortReady = null
                                            pendingValues.values.forEach { it.complete(null) }
                                            pendingValues.clear()
                                        }
                                    }
                                })
                                flushPendingScripts()
                                // A replacement port for a settled document needs a fresh announcement.
                                if (!navigation.inFlight && isPlayerUrl(topUrl) && playerUrl != null && pendingScripts.isEmpty()) onPageLoaded?.invoke()
                            }
                        },
                        "revera_bridge_content",
                    )
                    AppLog.d("gecko: revera-bridge WebExtension ready")
                    diag("extension ready attempt=$attempt")
                    markExtensionReady(target, attempt)
                },
                { _ ->
                    extensionFailed(target, attempt)
                },
            )
    }

    private fun acceptExtensionAttempt(target: GeckoSession, attempt: Long): Boolean =
        !closed && !retiring && target === session && extensionInstall.accepts(attempt)

    private fun extensionFailed(target: GeckoSession, attempt: Long) = main.post {
        if (!acceptExtensionAttempt(target, attempt) || !extensionInstall.failed(attempt)) return@post
        AppLog.d("gecko: built-in bridge installation failed")
        diag("extension failed attempt=$attempt","error")
        if (playerUrl != null && pendingLoadUrl != null) playerFailed()
    }

    private fun markExtensionReady(target: GeckoSession, attempt: Long) = main.post {
        if (!acceptExtensionAttempt(target, attempt) || !extensionInstall.succeeded(attempt)) return@post
        val url = pendingLoadUrl ?: return@post
        pendingLoadUrl = null
        dispatchLoad(url, navigation.generation)
    }

    private fun retireTransport() {
        val old = bridgePort
        bridgePort = null
        recoveryPortReady = null
        recoveryPageReady = false
        diag("transport retired values=${pendingValues.size} scripts=${pendingScripts.size}")
        pendingScripts.clear()
        pendingValues.values.forEach { it.complete(null) }
        pendingValues.clear()
        runCatching { old?.disconnect() }
    }

    private fun flushPendingScripts() {
        val port = bridgePort ?: return
        while (true) {
            val script = pendingScripts.poll() ?: break
            if (bridgePort !== port || !navigation.matches(script.generation)) continue
            runCatching { port.postMessage(JSONObject().put("type", "eval").put("script", script.source)) }
                .onFailure { diag("queued eval send failed","error") }
        }
    }

    override suspend fun evaluate(script: String) = withContext(Dispatchers.Main.immediate) {
        if (closed || retiring || !navigation.acceptsPort || !isPlayerUrl(topUrl)) return@withContext
        val port = bridgePort
        if (port == null) {
            if (pendingScripts.size < 8) pendingScripts.add(QueuedScript(navigation.generation, script))
            else diag("script queue full","error")
        } else {
            port.postMessage(JSONObject().put("type", "eval").put("script", script))
        }
        Unit
    }

    override suspend fun evaluateValue(script: String): String? = withContext(Dispatchers.Main.immediate) {
        val port = bridgePort ?: return@withContext null
        if (closed || retiring || !navigation.acceptsPort || !isPlayerUrl(topUrl)) return@withContext null
        val generation = navigation.generation
        val id = nextEvalId.getAndIncrement()
        val deferred = CompletableDeferred<String?>()
        pendingValues[id] = deferred
        try {
            port.postMessage(JSONObject().put("type", "eval_val").put("reqId", id).put("script", script))
            val value = withTimeoutOrNull(8_000L) { deferred.await() }
            if (value == null && !deferred.isCompleted) diag("eval timeout id=$id","error")
            if (port === bridgePort && navigation.matches(generation)) value else null
        } finally { pendingValues.remove(id) }
    }

    fun attach(container: ViewGroup, visible: Boolean) = main.post {
        if (closed) return@post
        attachedContainer = container
        lastVisible = visible
        (view.parent as? ViewGroup)?.removeView(view)
        val size = if (visible) ViewGroup.LayoutParams.MATCH_PARENT else 1
        container.addView(view, ViewGroup.LayoutParams(size, size))
        keepClearOfSystemBars(visible)
        view.alpha = if (!visible || _loginLoad.value == LoginLoad.LOADING || _loginLoad.value == LoginLoad.FAILED) 0f else 1f
        // Keep View.VISIBLE even when 1x1 hidden so Gecko does not throttle JS timers / bootstrap on open.spotify.com.
        view.visibility = View.VISIBLE
        if (!retiring && session.isOpen) session.setActive(true)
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

    fun veil(on: Boolean) = main.post {
        if (closed) return@post
        view.alpha = if (on || !lastVisible || _loginLoad.value == LoginLoad.LOADING || _loginLoad.value == LoginLoad.FAILED) 0f else 1f
    }

    private fun cancelTimers() {
        watchdog?.let { main.removeCallbacks(it) }; watchdog = null
        retry?.let { main.removeCallbacks(it) }; retry = null
        loginWatchdog?.let { main.removeCallbacks(it) }; loginWatchdog = null
    }

    private fun armLoginWatchdog(generation: Long) {
        loginWatchdog?.let { main.removeCallbacks(it) }
        val epoch = sessionGeneration
        val task = Runnable {
            if (!closed && !retiring && epoch == sessionGeneration && navigation.matches(generation) &&
                _loginLoad.value == LoginLoad.LOADING) failLogin()
        }
        loginWatchdog = task
        main.postDelayed(task, LoginLoad.TIMEOUT_MS)
    }
    private fun showLogin() {
        loginWatchdog?.let { main.removeCallbacks(it) }; loginWatchdog = null
        _loginLoad.value = LoginLoad.SHOWN
        if (lastVisible) view.alpha = 1f
    }
    private fun failLogin(stage: String = "timeout", code: Int = 0) {
        LoginErrorDetails.record(stage, code)
        AppLog.d("gecko: login failed ($stage)")
        cancelTimers()
        navigation.failed()
        _loginRequired.value = true
        _loginLoad.value = LoginLoad.FAILED
        view.alpha = 0f
        if (!retiring && session.isOpen) session.stop()
    }

    private fun dispatchLoad(url: String, generation: Long) {
        if (closed || retiring || !navigation.matches(generation)) return
        if (url != "about:blank") session.setActive(true)
        session.loadUri(url)
        if (playerUrl != null) armWatchdog(generation, 25_000L)
        else if (isLoginUrl(url)) armLoginWatchdog(generation)
    }

    private fun navigate(url: String, player: Boolean, resetRetries: Boolean = true) {
        if (closed || retiring) return
        cancelTimers()
        if (resetRetries) retryCount = 0
        playerUrl = if (player) url else null
        navigation.requested()
        retireTransport()
        onPageStarting?.invoke()
        pendingLoadUrl = null
        if (url != "about:blank") session.setActive(true)
        // Login has no privileged bridge; it must not wait for extension installation.
        if (player && !extensionReady) {
            pendingLoadUrl = url
            installBridgeExtension(session)
            armWatchdog(navigation.generation, 25_000L)
        } else dispatchLoad(url, navigation.generation)
    }

    private fun armWatchdog(generation: Long, delay: Long) {
        watchdog?.let { main.removeCallbacks(it) }
        val task = Runnable {
            if (!closed && navigation.matches(generation) && navigation.inFlight && playerUrl != null) {
                diag("watchdog expired delay=$delay","error")
                playerFailed()
            }
        }
        watchdog = task
        main.postDelayed(task, delay)
    }

    private fun playerFailed() {
        if (closed || playerUrl == null || !navigation.failed()) return
        diag("navigation failed retry=$retryCount online=$online","error")
        cancelTimers()
        pendingLoadUrl = null
        if (!extensionReady) extensionInstall.cancel()
        retireTransport()
        onPageStarting?.invoke()
        scheduleRetry()
    }

    private fun scheduleRetry() {
        val url = playerUrl ?: return
        if (closed || !online || !navigation.hasFailed || retryCount >= 4 || retry != null) return
        val generation = navigation.generation
        val delay = longArrayOf(2_000L, 5_000L, 15_000L, 60_000L)[retryCount]
        val task = Runnable {
            retry = null
            if (!closed && online && navigation.matches(generation) && navigation.hasFailed && playerUrl == url) {
                retryCount++
                AppLog.d("gecko: retrying player page ($retryCount/4)")
                navigate(url, player = true, resetRetries = false)
            }
        }
        retry = task
        main.postDelayed(task, delay)
    }

    fun setOnline(value: Boolean) = main.post {
        online = value
        diag("online=$value","network")
        if (value && navigation.hasFailed) scheduleRetry()
    }

    private fun postForScope(action: () -> Unit) {
        val expected = sessionGeneration
        main.post { if (!closed && sessionGeneration == expected) action() }
    }

    private fun loadPlayer(url: String) {
        if (_loginRequired.value || _loginLoad.value != LoginLoad.NONE || !isPlayerUrl(url)) return
        if (retiring && android.os.SystemClock.elapsedRealtime() < crashHeldUntil) return
        clearRecoveryTracking()
        if (retiring) {
            try {
                createSession()
                navigate(url, player = true)
            } catch (e: Exception) {
                AppLog.d("gecko: player retry failed type=${e.javaClass.simpleName}")
                retireSession(rendererDeath = true, notifyStarting = false)
                rendererRetryUrl = url
                crashHeldUntil = android.os.SystemClock.elapsedRealtime() + 300_000L
                return
            }
        } else navigate(url, player = true)
        rendererRetryUrl = null
    }

    fun load(url: String = "https://open.spotify.com/") = postForScope { loadPlayer(url) }

    fun openLogin(loginUrl: String = "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F") = postForScope {
        rendererRetryUrl = null
        clearRecoveryTracking()
        if (retiring) createSession()
        _loginRequired.value = true
        _loginLoad.value = LoginLoad.LOADING
        view.alpha = 0f
        navigate(loginUrl, player = false)
    }

    fun reload() = postForScope {
        (playerUrl ?: rendererRetryUrl)?.let { loadPlayer(it) }
    }

    fun unload() = postForScope {
        rendererRetryUrl = null
        clearRecoveryTracking()
        if (!retiring) {
            navigate("about:blank", player = false)
            session.setActive(false)
        }
    }

    private fun retireSession(rendererDeath: Boolean = false, notifyStarting: Boolean = true) {
        clearRecoveryTracking()
        sessionGeneration++
        retiring = true
        cancelTimers()
        playerUrl = null
        rendererRetryUrl = null
        pendingLoadUrl = null
        extensionInstall.reset()
        navigation.requested()
        retireTransport()
        if (notifyStarting) runCatching { onPageStarting?.invoke() }
            .onFailure { AppLog.d("gecko: retirement callback failed") }
        try {
            if (!rendererDeath) GeckoBrowserScopes.closeAuxiliary(contextId)
        } finally {
            releasePlayerSession()
        }
        topUrl = ""
        _url.value = ""
        _loginRequired.value = false
        _loginLoad.value = LoginLoad.NONE
        retryCount = 0
    }

    // Release and close are independent: a detached/dead view must not prevent session close.
    private fun releasePlayerSession() {
        runCatching { view.releaseSession() }
            .onFailure { AppLog.d("gecko: player view release failed") }
        runCatching { if (session.isOpen) session.close() }
            .onFailure { AppLog.d("gecko: player session close failed") }
    }

    /** Main-thread account transition: stable flows, new isolated storage and a new session. */
    fun setSessionActive(active: Boolean) {
        if (!closed && !retiring && session.isOpen) session.setActive(active)
        if (!closed && !retiring) diag("active requested=$active")
    }

    fun switchProfile(next: String) {
        if (closed || next == profile) return
        diag("profile switch","info")
        val nextId = GeckoBrowserScopes.contextId(app, "spotify", next)
        if (!retiring) retireSession() else GeckoBrowserScopes.closeAuxiliary(contextId)
        rendererRetryUrl = null
        profile = next
        contextId = nextId
        rendererCrashes.clear()
        crashHeldUntil = 0L
        createSession()
    }

    fun clearStorage(onDone: (() -> Unit)? = null) {
        val expected = sessionGeneration
        val action = Runnable {
            if (closed || sessionGeneration != expected) return@Runnable
            rendererRetryUrl = null
            if (!retiring) retireSession() else GeckoBrowserScopes.closeAuxiliary(contextId)
            try {
                GeckoBrowserScopes.retire(app, "spotify", profile)
                contextId = GeckoBrowserScopes.contextId(app, "spotify", profile)
                createSession()
                onDone?.invoke()
            } catch (e: Exception) {
                _loginRequired.value = true
                _loginLoad.value = LoginLoad.FAILED
                AppLog.d("gecko: could not rotate account storage scope")
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) action.run() else main.post(action)
    }

    fun close() = main.post {
        if (closed) return@post
        closed = true
        rendererRetryUrl = null
        clearRecoveryTracking()
        (view.parent as? ViewGroup)?.removeView(view)
        attachedContainer = null
        cancelTimers()
        pendingLoadUrl = null
        navigation.requested()
        retireTransport()
        runCatching { GeckoBrowserScopes.closeAuxiliary(contextId) }
            .onFailure { AppLog.d("gecko: auxiliary close failed") }
        releasePlayerSession()
    }

    companion object {
        const val FIREFOX_DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64; rv:148.0) Gecko/20100101 Firefox/148.0"

        private fun isLoginUrl(url: String): Boolean = LoginLoad.isLoginUrl(url)

        private fun isPlayerUrl(url: String): Boolean = runCatching {
            val uri = java.net.URI(url)
            uri.scheme.equals("https", true) && uri.host.equals("open.spotify.com", true) && !isLoginUrl(url)
        }.getOrDefault(false)

        private fun isTopLevelSpotifyUrl(url: String): Boolean = isPlayerUrl(url) || isLoginUrl(url)
    }
}
