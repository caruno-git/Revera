package app.myspoti.host.android

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.myspoti.spotify.LicenceRefusals
import app.myspoti.spotify.bridge.BridgeException
import app.myspoti.spotify.bridge.BridgeHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * [BridgeHost] on an Android WebView that loads the official Web Player.
 *
 * - The WebView is built on the application context, so playback outlives activities.
 * - Desktop user agent: on a phone UA the Web Player only offers to open the app.
 * - Protected media (Widevine) is allowed; what [app.myspoti.spotify.bridge.AdBlock] refuses is refused.
 * - [loginRequired] turns true on Spotify's login pages: the UI then shows [view] so the
 *   user signs in on Spotify's own page.
 */
class WebPlayerHost(private val context: Context) : BridgeHost {
    private val main = Handler(Looper.getMainLooper())

    // DROP_OLDEST: tryEmit under a main-thread stall must not drop the newest
    // state/result (the default SUSPEND overflow drops exactly the new value).
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val messages: SharedFlow<String> = _messages

    private val _url = MutableStateFlow("")
    /** The page's current URL. */
    val url: StateFlow<String> = _url

    private val _loginRequired = MutableStateFlow(false)
    val loginRequired: StateFlow<Boolean> = _loginRequired

    /** Fires after each Web Player page load; the API injects the bridge then. */
    var onPageLoaded: (() -> Unit)? = null

    /** Fires when a Web Player page load starts: the old page and its bridge are gone. */
    var onPageStarting: (() -> Unit)? = null

    private val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    /**
     * This install's browser identity, drawn once (see [Fingerprint]) and handed to the API as
     * well: the page and the app's own calls must present the *same* browser.
     */
    internal val fingerprint = Fingerprint.of(context)
    val userAgent: String get() = fingerprint.userAgent

    private lateinit var relay: ControlRelay
    private var hostChannel: PlayerChannel? = null

    /** Fetches the audio files itself: the last request the WebView would stamp with its package. */
    private val media = MediaProxy(MediaProxy.client()) { relay.identityPair() }

    /**
     * WebView profiles (androidx.webkit MULTI_PROFILE): each account keeps its own cookies and Web
     * storage, so several stay signed in at once.
     */
    val multiProfile: Boolean = runCatching {
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
    }.getOrDefault(false)

    /** The accounts kept on this phone and the active one ([AccountList]). */
    val accounts = AccountStore(File(context.filesDir, "spotify/accounts.json"))

    /** The profile the page is built with: the active account's, chosen before the WebView loads anything. */
    @Volatile var profile: String = if (multiProfile) accounts.list.value.active else AccountList.DEFAULT_PROFILE
        private set

    private val roots by lazy { context.getSharedPreferences("web_player", Context.MODE_PRIVATE) }

    /** The container the page is attached to, so a rebuilt page goes back to the same place. */
    private var container: ViewGroup? = null
    private var lastVisible = false

    private val login = WebPlayerLoginController(
        context = context,
        main = main,
        fingerprint = fingerprint,
        currentView = { view },
        currentUrl = { _url.value },
        cookies = ::cookies,
        webStorage = ::webStorage,
        loginPageStateJs = LOGIN_PAGE_STATE_JS,
    )

    private val recovery = WebPlayerRecovery(
        context = context,
        main = main,
        currentView = { view },
        currentUrl = { _url.value },
        isLoginRequired = { _loginRequired.value },
        isLoginPage = login::isLoginPage,
        playerRoot = ::playerRoot,
        onRebuildNeeded = { rebuild() },
    )

    private val clients = WebPlayerClients(
        debuggable = debuggable,
        media = media,
        recovery = recovery,
        login = login,
        currentView = { view },
        currentUrl = { _url.value },
        setUrl = { _url.value = it },
        setLoginRequired = { _loginRequired.value = it },
        onPlayerStarting = { webView ->
            onPageStarting?.invoke()
            armChannels(webView, renew = true)
            relay.injectNow()
        },
        onPlayerFinished = { webView ->
            armChannels(webView, renew = false)
            onPageLoaded?.invoke()
        },
        onRecordPlayerRoot = { loadedUrl ->
            if (PLAYER_ROOT.matches(loadedUrl) && loadedUrl != roots.getString(ROOT_KEY, null)) {
                roots.edit().putString(ROOT_KEY, loadedUrl).apply()
            }
        },
        onRendererGone = {
            onPageStarting?.invoke()
            rebuild()
        },
    )

    /** The phone's default network can reach the internet (airplane mode, no signal: false). */
    val online: StateFlow<Boolean> get() = recovery.online

    /** Elapsed-realtime end of the current audio-licence hold, 0 or past when none. */
    val licenseLimitedUntil: StateFlow<Long> get() = recovery.licenseLimitedUntil
    fun licenseLimited(): Boolean = recovery.licenseLimited()

    /** Whether Spotify failed to issue this page an audio licence (4xx/5xx excluding 429) within [ms]. */
    fun licenceRefusedWithin(ms: Long): Boolean = recovery.licenceRefusedWithin(ms)

    /** How the sign-in page is opening: the UI covers it while it loads and shows an error if it fails. */
    val loginLoad: StateFlow<LoginLoad> get() = login.loginLoad

    init {
        if (debuggable) WebView.setWebContentsDebuggingEnabled(true)
        recovery.startNetworkWatch()
        if (!multiProfile && accounts.list.value.active != AccountList.DEFAULT_PROFILE) {
            accounts.update { it.copy(active = AccountList.DEFAULT_PROFILE) }
        }
        purgeRemovedProfiles()
    }

    @SuppressLint("SetJavaScriptEnabled")
    var view: WebView = createView()

    private fun armChannels(target: WebView, renew: Boolean) {
        for (channel in listOfNotNull(hostChannel, relay.channel)) {
            if (renew) channel.newPage()
            target.evaluateJavascript(channel.shim(), null)
        }
    }

    /**
     * Builds the page view. Called once at startup, and again after a renderer crash: a WebView
     * whose renderer died can never be reused.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private fun createView(): WebView = AwakeWebView(MutableContextWrapper(context.applicationContext)).apply {
        useProfile(this)
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
            loadWithOverviewMode = true
            useWideViewPort = true
        }
        if (suppressRequestedWithHeader()) {
            AppLog.d("x-requested-with: off for every origin")
        } else {
            AppLog.d("x-requested-with: cannot be turned off on this WebView")
        }
        login.configurePlayerBrowser(this)
        setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        relay = ControlRelay(this, fingerprint).also {
            it.onDeviceRegistered = { recovery.markDrmStarted() }
            it.onPlaybackReport = { recovery.wakeForPlaybackReport() }
            it.install()
        }
        LoginTransport(this) { cookies() }.install()
        val webView = this
        cookies().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }
        hostChannel = exposeToPlayer("MyspotiHost") { json -> _messages.tryEmit(json) }
        webChromeClient = clients.createChromeClient()
        webViewClient = clients.createViewClient()
    }

    /** Replaces the page after its renderer died or when switching profiles. */
    private fun rebuild(then: (() -> Unit)? = null): Boolean = main.post {
        recovery.cancelDrmWatch()
        val wasLoaded = recovery.loadAsked
        val wasLogin = _loginRequired.value || login.isActiveOrPending()
        val box = container
        box?.let { runCatching { it.removeView(view) } }
        (view as? AwakeWebView)?.releaseFromWindow()
        runCatching { view.stopLoading() }
        runCatching { view.destroy() }
        view = createView()
        recovery.applyAwake()
        recovery.resetForRebuild()
        _url.value = ""
        box?.let { attach(it, lastVisible) }
        if (then != null) {
            then()
            return@post
        }
        if (wasLogin) {
            recovery.loadAsked = wasLoaded
            login.beginLoginLoad()
            view.loadUrl(LOGIN_URL)
        } else if (wasLoaded) {
            load(firstWatchMs = WebPlayerRecovery.REBUILD_WATCH_MS)
        } else {
            view.loadUrl("about:blank")
        }
    }

    fun load() = load(firstWatchMs = WebPlayerRecovery.LOAD_WATCH_MS)

    private fun load(firstWatchMs: Long) = main.post {
        recovery.beginLoad(playerRoot(), firstWatchMs)
    }

    /** When a signed-in session was first seen in this WebView since the last sign-out (0 never, -1 unknown). */
    val signedInSince: Long get() = roots.getLong(SIGNED_IN_KEY, 0L)

    /** A signed-in session is there; [fresh]: it came after a login page or an anonymous one in this run. */
    fun noteSignedIn(fresh: Boolean) {
        if (signedInSince != 0L) return
        roots.edit().putLong(SIGNED_IN_KEY, if (fresh) System.currentTimeMillis() else -1L).apply()
    }

    private fun playerRoot(): String =
        roots.getString(ROOT_KEY, null)?.takeIf { PLAYER_ROOT.matches(it) } ?: PLAYER_URL

    /** The player's own URL, not the page's current one: the bridge parks the page on an empty route. */
    fun reload() = main.post {
        recovery.wakeForCommand()
        if (recovery.shouldRebuildOnReload()) {
            AppLog.d("reload: the player never started on this page (no DRM request): new WebView instead")
            rebuild()
        } else {
            view.loadUrl(playerRoot())
        }
    }

    /** A page that misses both media reads and bridge pings needs a fresh view, even after DRM started. */
    fun recoverFrozenPage() = main.post {
        if (_loginRequired.value || login.isActiveOrPending() || login.isLoginPage(_url.value)) return@post
        if (!recovery.newViewAllowed()) {
            AppLog.d("page not answering: new WebViews used up for now")
            return@post
        }
        AppLog.d("page not answering: replacing WebView")
        recovery.wakeForCommand()
        onPageStarting?.invoke()
        rebuild()
    }

    /** Hides the page without hiding it from Chromium while the session is being confirmed. */
    fun veil(on: Boolean) = main.post { view.alpha = if (on) 0f else 1f }

    fun openLogin() = main.post {
        recovery.cancelPlayerTimers()
        login.beginLoginLoad()
        view.loadUrl(LOGIN_URL)
    }

    /** Signs out of Spotify in this WebView, then shows the login page. */
    fun logout() = main.post {
        roots.edit().remove(SIGNED_IN_KEY).apply()
        accounts.update { it.signedOut(profile) }
        login.beginLoginLoad()
        login.cleanSlate { view.loadUrl(LOGIN_URL) }
    }

    /** "Try again" after the sign-in page failed: clears cookies/storage/cache and reloads login. */
    fun retryLogin() = main.post {
        login.beginLoginLoad()
        login.cleanSlate { view.loadUrl(LOGIN_URL) }
    }

    /** Records a redacted snapshot of what the sign-in page currently displays into [AppLog]. */
    fun noteLoginPage(done: () -> Unit) = login.noteLoginPage(done)

    /** Writes the session cookies to disk now. */
    fun flushCookies() = cookies().flush()

    /** The active profile's cookies (the default ones without profiles). Main thread. */
    fun cookies(): CookieManager =
        if (multiProfile) ProfileStore.getInstance().getOrCreateProfile(profile).cookieManager
        else CookieManager.getInstance()

    private fun webStorage(): WebStorage =
        if (multiProfile) ProfileStore.getInstance().getOrCreateProfile(profile).webStorage
        else WebStorage.getInstance()

    /** Puts [webView] on the active account's profile before anything else is done with it. Main thread. */
    fun useProfile(webView: WebView) {
        if (!multiProfile) return
        ProfileStore.getInstance().getOrCreateProfile(profile)
        WebViewCompat.setProfile(webView, profile)
    }

    /** Switches the player page to the account kept in [profileName]. */
    fun switchProfile(profileName: String) {
        if (!multiProfile) return
        val list = accounts.update { it.switchTo(profileName, System.currentTimeMillis()) }
        if (list.active != profileName) return
        moveTo(profileName) { load(firstWatchMs = WebPlayerRecovery.REBUILD_WATCH_MS) }
    }

    /** "Add account": a new, empty profile becomes the active one and opens Spotify's sign-in page. */
    fun addProfile() {
        if (!multiProfile) return
        var name = ""
        accounts.update { list -> list.adding(System.currentTimeMillis()).also { name = it.second }.first }
        moveTo(name) {
            recovery.loadAsked = true
            login.beginLoginLoad()
            view.loadUrl(LOGIN_URL)
        }
    }

    /** Removes [profileName] and schedules deletion of its cookies/storage/cache. */
    fun removeProfile(profileName: String) {
        if (profileName == accounts.list.value.active) return
        accounts.update { it.removed(profileName) }
        main.post { purgeRemovedProfiles() }
        main.postDelayed({ purgeRemovedProfiles() }, PURGE_RETRY_MS)
    }

    private fun moveTo(profileName: String, open: () -> Unit) = main.post {
        AppLog.d("account: page moved to another profile")
        profile = profileName
        roots.edit().remove(SIGNED_IN_KEY).remove(ROOT_KEY).apply()
        recovery.resetForProfileSwitch()
        login.setLoginLoad(LoginLoad.NONE)
        _loginRequired.value = false
        onPageStarting?.invoke()
        rebuild(then = open)
        main.post { purgeRemovedProfiles() }
    }

    private fun purgeRemovedProfiles() {
        if (!multiProfile) return
        for (name in accounts.list.value.doomed) {
            if (name == profile) continue
            val done = runCatching {
                val store = ProfileStore.getInstance()
                if (name == AccountList.DEFAULT_PROFILE) {
                    store.getProfile(name)?.let { p ->
                        p.cookieManager.removeAllCookies(null)
                        p.webStorage.deleteAllData()
                    }
                } else {
                    store.deleteProfile(name)
                }
            }
            if (done.isSuccess) accounts.update { it.deleted(name) }
            else AppLog.d("account: a removed profile is still in use, deleted later (${done.exceptionOrNull()?.javaClass?.simpleName})")
        }
    }

    override suspend fun evaluate(script: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching { view.evaluateJavascript(script, null) }
                .onFailure { AppLog.d("script not run in the page: ${it.message}") }
            return
        }
        val done = CompletableDeferred<Unit>()
        main.post {
            runCatching { view.evaluateJavascript(script, null) }
                .onFailure { AppLog.d("script not run in the page: ${it.message}") }
            done.complete(Unit)
        }
        done.await()
    }

    override suspend fun evaluateValue(script: String): String? {
        val done = CompletableDeferred<String?>()
        val invoke: () -> Unit = {
            runCatching { view.evaluateJavascript(script) { value -> done.complete(value) } }
                .onFailure { done.completeExceptionally(BridgeException("page not reachable: ${it.message}")) }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) invoke() else main.post(invoke)
        return done.await()
    }

    /** Keeps the page attached to a window, full screen when [visible] (login) or 1 px INVISIBLE otherwise. */
    fun attach(container: ViewGroup, visible: Boolean) = main.post {
        this.container = container
        lastVisible = visible
        (view.context as? MutableContextWrapper)?.baseContext =
            if (visible) container.context else context.applicationContext
        (view.parent as? ViewGroup)?.removeView(view)
        val size = if (visible) ViewGroup.LayoutParams.MATCH_PARENT else 1
        container.addView(view, ViewGroup.LayoutParams(size, size))
        keepClearOfSystemBars(visible)
        view.alpha = if (login.shouldHideView()) 0f else 1f
        view.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        view.importantForAccessibility = if (visible) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        view.isFocusable = visible
        view.isFocusableInTouchMode = visible
        view.descendantFocusability = if (visible) ViewGroup.FOCUS_AFTER_DESCENDANTS else ViewGroup.FOCUS_BLOCK_DESCENDANTS
        if (visible) view.requestFocus()
        view.requestLayout()
        if (visible) view.postInvalidateOnAnimation()
        if (recovery.loadAsked && _url.value.isEmpty() && recovery.pageStarts == 0 && !login.isActiveOrPending()) {
            view.loadUrl(playerRoot())
        }
    }

    private fun keepClearOfSystemBars(visible: Boolean) {
        val v = view
        ViewCompat.setOnApplyWindowInsetsListener(v) { _, insets ->
            val lp = v.layoutParams as? ViewGroup.MarginLayoutParams
            if (lp != null) {
                val bars = if (lastVisible) insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or
                        WindowInsetsCompat.Type.displayCutout() or
                        WindowInsetsCompat.Type.ime(),
                ) else Insets.NONE
                if (lp.topMargin != bars.top || lp.bottomMargin != bars.bottom || lp.leftMargin != bars.left || lp.rightMargin != bars.right) {
                    lp.setMargins(bars.left, bars.top, bars.right, bars.bottom)
                    v.layoutParams = lp
                }
            }
            insets
        }
        if (visible) ViewCompat.requestApplyInsets(v)
        else (v.layoutParams as? ViewGroup.MarginLayoutParams)?.let { it.setMargins(0, 0, 0, 0); v.layoutParams = it }
    }

    /** Only the Activity that owns the current attachment may release it. */
    fun detach(from: ViewGroup) = main.post {
        if (container !== from) return@post
        container = null
        lastVisible = false
        (view.parent as? ViewGroup)?.removeView(view)
        (view.context as? MutableContextWrapper)?.baseContext = context.applicationContext
    }

    /** Tells Chromium whether the page is actively in use or may throttle as a background tab. */
    fun setUseful(on: Boolean) = recovery.setUseful(on)

    override fun commandComing() = recovery.wakeForCommand()

    /** Frees the page (data saver, low memory). [load] brings it back. */
    fun unload() = main.post {
        recovery.loadAsked = false
        view.loadUrl("about:blank")
    }

    companion object {
        /** Logcat tag of the engine: `adb logcat -s Myspoti`. */
        const val LOG = "Myspoti"
        const val PLAYER_URL = "https://open.spotify.com/"
        const val LOGIN_URL = "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F"

        private val PLAYER_ROOT = Regex("""https://open\.spotify\.com/intl-[a-z]{2,3}(?:-[a-zA-Z]{2,4})?/""")
        private const val ROOT_KEY = "player_root"
        private const val SIGNED_IN_KEY = "signed_in_since"
        private const val PURGE_RETRY_MS = 10_000L

        internal fun classifyLicenceHttpError(path: String?, statusCode: Int): LicenceRefusals.HttpOutcome =
            if (path?.contains("widevine-license") == true) LicenceRefusals.classifyHttpStatus(statusCode)
            else LicenceRefusals.HttpOutcome.NONE

        /**
         * What the sign-in page shows, for [noteLoginPage]: path, title, first heading, the text of its
         * alerts and error banners, and which fields are there (by type, never their values).
         */
        private const val LOGIN_PAGE_STATE_JS = """(function(){try{
var t=function(e){return (e.innerText||'').replace(/\s+/g,' ').trim().slice(0,160)};
var seen={},msgs=[];
document.querySelectorAll('[role=alert],[aria-live],[data-encore-id*=anner],[class*=rror],[class*=anner],[id*=rror]').forEach(function(e){
var s=t(e); if(s&&!seen[s]&&msgs.length<6){seen[s]=1;msgs.push(s)}});
var f=[]; document.querySelectorAll('input').forEach(function(i){if(i.type!=='hidden')f.push(i.type+(i.autocomplete?'/'+i.autocomplete:''))});
var h=document.querySelector('h1,h2');
return JSON.stringify({path:location.host+location.pathname,title:document.title.slice(0,80),heading:h?t(h):null,
messages:msgs,fields:f.slice(0,8),captcha:!!document.querySelector('iframe[src*=captcha],iframe[src*=challenge],[class*=aptcha]'),
ready:document.readyState});
}catch(e){return 'failed: '+e}})()"""
    }
}
