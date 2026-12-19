package app.myspoti.host.android

import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import app.myspoti.spotify.bridge.BridgeHost
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicLong

/** Compatibility name for the application's single Spotify browser host. All rendering is Gecko. */
class WebPlayerHost(context: Context) : BridgeHost {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    val multiProfile: Boolean = true
    val accounts = AccountStore(java.io.File(this.context.filesDir, "spotify/accounts.json"))
    @Volatile var profile: String = accounts.list.value.active
        private set
    private val gecko = GeckoPlayerHost(this.context, profile)
    val geckoContextId: String get() = gecko.contextId
    val geckoSessionGeneration: Long get() = gecko.sessionGeneration
    val view: org.mozilla.geckoview.GeckoView get() = gecko.view
    override val messages: SharedFlow<String> get() = gecko.messages
    val url: StateFlow<String> get() = gecko.url
    val loginRequired: StateFlow<Boolean> get() = gecko.loginRequired
    val loginLoad: StateFlow<LoginLoad> get() = gecko.loginLoad
    val userAgent: String get() = GeckoPlayerHost.FIREFOX_DESKTOP_UA
    var onPageLoaded: (() -> Unit)?
        get() = gecko.onPageLoaded
        set(value) { gecko.onPageLoaded = value }
    var onPageStarting: (() -> Unit)?
        get() = gecko.onPageStarting
        set(value) { gecko.onPageStarting = value }
    var onAudioLicenceStatus: ((Int) -> Unit)? = null
    private val _online = MutableStateFlow(true)
    val online: StateFlow<Boolean> = _online
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var closed = false
    private val accountEpoch = AtomicLong()
    private val roots by lazy { this.context.getSharedPreferences("web_player", Context.MODE_PRIVATE) }
    private var loadAsked = false
    private var container: ViewGroup? = null

    private val license429 = ArrayDeque<Long>()
    private var limitStreak = 0
    private var lastLimitAt = 0L
    private val _licenseLimitedUntil = MutableStateFlow(0L)
    /** Elapsed-realtime end of the current hold, 0 or past when none. */
    val licenseLimitedUntil: StateFlow<Long> = _licenseLimitedUntil
    fun licenseLimited(): Boolean = android.os.SystemClock.elapsedRealtime() < _licenseLimitedUntil.value

    /**
     * When Spotify last refused this page an audio licence (403 and the like, not a 429 limit). The
     * page then skips the song by itself, and on to the next one, a second or so each: those moves are
     * not the user's (see the listen sync, app.myspoti.spotify.sync.SpotifyListenSync).
     */
    @Volatile private var licenceRefusedAt = 0L
    fun licenceRefusedWithin(ms: Long): Boolean =
        licenceRefusedAt != 0L && android.os.SystemClock.elapsedRealtime() - licenceRefusedAt < ms

    private fun onLicenseLimited() = synchronized(license429) {
        val now = android.os.SystemClock.elapsedRealtime()
        license429.addLast(now)
        while (license429.isNotEmpty() && now - license429.first() > LIMIT_WINDOW_MS) license429.removeFirst()
        if (license429.size < LIMIT_COUNT || licenseLimited()) return@synchronized
        if (now - lastLimitAt > LIMIT_FORGET_MS) limitStreak = 0
        lastLimitAt = now
        val hold = (LIMIT_HOLD_MS shl limitStreak.coerceAtMost(4)).coerceAtMost(LIMIT_HOLD_MAX_MS)
        limitStreak++
        license429.clear()
        AppLog.d("Spotify is limiting audio licences (429 x$LIMIT_COUNT in ${LIMIT_WINDOW_MS / 1000} s): playback held ${hold / 1000} s")
        _licenseLimitedUntil.value = now + hold
    }

    init {
        gecko.onAudioLicenceStatus = { status ->
            if (!closed && profile == accounts.list.value.active) {
                if (status == 429) onLicenseLimited()
                else if (status in 400..499) licenceRefusedAt = android.os.SystemClock.elapsedRealtime()
                onAudioLicenceStatus?.invoke(status)
            }
        }
        watchNetwork()
        NetworkReport.logOnce(this.context)
    }

    private fun watchNetwork() {
        val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return
        runCatching {
            // No default network at start (airplane mode) calls nothing: the state is read once here.
            _online.value = hasInternet(connectivity.getNetworkCapabilities(connectivity.activeNetwork))
            gecko.setOnline(_online.value)
            val callback = object : android.net.ConnectivityManager.NetworkCallback() {
                private var current: android.net.Network? = null

                override fun onAvailable(network: android.net.Network) {
                    val was = current
                    current = network
                    setOnline(true)
                    // The first call names the network the app started on: nothing to drop.
                    if (was == null || was == network) return
                    AppLog.d("network changed: the API's idle connections dropped")
                    MyspotiRuntime.resetApiConnections()
                }

                override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
                    if (network == current) setOnline(hasInternet(caps))
                }

                // Called for the default network only when no other one takes its place.
                override fun onLost(network: android.net.Network) {
                    if (network != current) return
                    current = null
                    setOnline(false)
                }
            }
            connectivity.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        }.onFailure { _online.value = true; AppLog.d("network changes not watched: ${it.message}") }
    }

    /*
     * INTERNET, not VALIDATED: a network the system has not validated (some carriers, a portal
     * that answers late) still plays, and taking it for offline held every repair on it.
     */
    private fun hasInternet(caps: android.net.NetworkCapabilities?): Boolean =
        caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

    /**
     * Offline, the player's repairs wait (see MyspotiRuntime): a seek, a reload or a skip can do
     * nothing without a network but throw the page away. The network back, a player page that
     * failed to load meanwhile is loaded again at once rather than at its next retry.
     */
    private fun setOnline(now: Boolean) {
        if (closed || _online.value == now) return
        _online.value = now
        AppLog.d(if (now) "network back: repairs resume" else "network lost: repairs held until it is back")
        gecko.setOnline(now)
    }

    private fun postForCurrentAccount(action: () -> Unit) {
        val expected = profile
        val epoch = accountEpoch.get()
        val session = geckoSessionGeneration
        main.post {
            if (!closed && epoch == accountEpoch.get() && session == geckoSessionGeneration &&
                expected == profile && expected == accounts.list.value.active) action()
        }
    }

    // Load the existing bridge parking route directly, avoiding the heavy home page.
    private fun playerRoot(): String = "https://open.spotify.com/preferences"
    val signedInSince: Long get() = roots.getLong(SIGNED_IN_KEY, 0L)
    fun noteSignedIn(fresh: Boolean) {
        if (closed || profile != accounts.list.value.active) return
        if (signedInSince == 0L) roots.edit().putLong(SIGNED_IN_KEY, if (fresh) System.currentTimeMillis() else -1L).apply()
        // Duplicate account consolidation can retire an inactive scope without an account switch.
        main.post { if (!closed && profile == accounts.list.value.active) purgeRemovedProfiles() }
    }

    fun load() = postForCurrentAccount { loadAsked = true; gecko.load(playerRoot()) }
    fun reload() = postForCurrentAccount {
        if (loadAsked && !loginRequired.value && loginLoad.value == LoginLoad.NONE) gecko.load(playerRoot())
    }
    fun recoverFrozenPage() = postForCurrentAccount {
        if (loadAsked && !loginRequired.value && loginLoad.value == LoginLoad.NONE && !LoginLoad.isLoginUrl(url.value)) {
            AppLog.d("gecko: page not answering, reloading session")
            gecko.load(playerRoot())
        }
    }
    fun openLogin() = postForCurrentAccount { loadAsked = true; gecko.openLogin(LOGIN_URL) }
    fun logout() = rotateAccountStorage(signOut = true)
    fun retryLogin() = rotateAccountStorage(signOut = false)
    private fun rotateAccountStorage(signOut: Boolean) {
        val expected = accounts.list.value.active
        val epoch = accountEpoch.incrementAndGet()
        main.post {
            if (closed || epoch != accountEpoch.get() || expected != profile || expected != accounts.list.value.active) return@post
            loadAsked = true
            if (signOut) {
                roots.edit().remove(SIGNED_IN_KEY).apply()
                accounts.update { it.signedOut(expected) }
            }
            gecko.clearStorage {
                if (!closed && epoch == accountEpoch.get() && expected == profile && expected == accounts.list.value.active) {
                    if (MyspotiRuntime.isStarted) MyspotiRuntime.accountChanged()
                    gecko.openLogin(LOGIN_URL)
                }
            }
        }
    }
    fun noteLoginPage(done: () -> Unit) = main.post {
        val current = url.value
        AppLog.d("report asked from Gecko sign-in: ${current.substringBefore("#").substringBefore("?").take(120)} load=${loginLoad.value}")
        done()
    }
    fun flushCookies() = Unit // Gecko owns its persistent storage.

    fun switchProfile(profileName: String) {
        val before = accounts.list.value.active
        if (before == profileName) return
        val list = accounts.update { it.switchTo(profileName, System.currentTimeMillis()) }
        if (list.active != profileName) return
        moveTo(profileName, login = false)
    }
    fun addProfile() {
        var name = ""
        accounts.update { list -> list.adding(System.currentTimeMillis()).also { name = it.second }.first }
        moveTo(name, login = true)
    }
    fun removeProfile(profileName: String) {
        if (profileName == accounts.list.value.active) return
        accounts.update { it.removed(profileName) }
        main.post { if (!closed) purgeRemovedProfiles() }
    }
    private fun moveTo(profileName: String, login: Boolean) {
        val epoch = accountEpoch.incrementAndGet()
        main.post {
            if (closed || epoch != accountEpoch.get() || profileName != accounts.list.value.active) return@post
            if (profile != profileName) {
                roots.edit().remove(SIGNED_IN_KEY).remove(ROOT_KEY).apply()
                gecko.switchProfile(profileName)
                profile = profileName
                if (MyspotiRuntime.isStarted) MyspotiRuntime.accountChanged()
            }
            loadAsked = true
            if (login) gecko.openLogin(LOGIN_URL) else gecko.load(playerRoot())
            purgeRemovedProfiles()
        }
    }
    private fun purgeRemovedProfiles() {
        for (name in accounts.list.value.doomed) {
            if (name == profile) continue
            runCatching { GeckoBrowserScopes.retire(context, "spotify", name) }
                .onSuccess { accounts.update { it.deleted(name) } }
                .onFailure { AppLog.d("gecko: retired account cleanup could not be scheduled") }
        }
    }

    override suspend fun evaluate(script: String) = gecko.evaluate(script)
    override suspend fun evaluateValue(script: String): String? = gecko.evaluateValue(script)
    fun attach(container: ViewGroup, visible: Boolean) {
        if (closed) return
        this.container = container
        gecko.attach(container, visible)
    }
    fun detach(from: ViewGroup) {
        if (container === from) container = null
        gecko.detach(from)
    }
    fun veil(on: Boolean) = gecko.veil(on)
    // Retain active background playback. An unloaded page must not be woken by a delayed command.
    fun setUseful(on: Boolean) = postForCurrentAccount { gecko.setSessionActive(loadAsked || loginRequired.value) }
    override fun commandComing() { postForCurrentAccount { if (loadAsked) gecko.setSessionActive(true) } }
    fun unload() = postForCurrentAccount { loadAsked = false; gecko.unload() }
    fun close() = main.post {
        if (closed) return@post
        closed = true
        accountEpoch.incrementAndGet()
        networkCallback?.let { callback -> runCatching { context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback) } }
        networkCallback = null
        container = null
        gecko.close()
    }

    companion object {
        const val LOG = "Myspoti"
        const val PLAYER_URL = "https://open.spotify.com/"
        const val LOGIN_URL = "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F"
        private const val ROOT_KEY = "player_root"
        private const val SIGNED_IN_KEY = "signed_in_since"
        private const val LIMIT_COUNT = 6
        private const val LIMIT_WINDOW_MS = 10_000L
        private const val LIMIT_HOLD_MS = 60_000L
        private const val LIMIT_HOLD_MAX_MS = 600_000L
        private const val LIMIT_FORGET_MS = 1_800_000L
    }
}
