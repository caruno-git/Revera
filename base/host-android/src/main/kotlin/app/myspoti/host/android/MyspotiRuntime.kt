package app.myspoti.host.android

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.os.SystemClock
import app.myspoti.api.MyspotiApi
import app.myspoti.spotify.AccountPlan
import app.myspoti.spotify.SpotifyApi
import app.myspoti.spotify.gql.ClientTokenStore
import app.myspoti.spotify.gql.GqlOpsUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.OkHttpClient
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * The app's single Spotify session: one WebView host and one [SpotifyApi] for the process.
 * Created on the main thread (WebView requirement), usually from Application.onCreate.
 */
object MyspotiRuntime {
    @Volatile private var _host: WebPlayerHost? = null
    var host: WebPlayerHost
        get() = _host ?: throw UninitializedPropertyAccessException("lateinit property host has not been initialized")
        set(value) { _host = value }

    /** Clears [host] between unit tests that install a synthetic host without calling [start]. */
    fun clearHostForTest() {
        _host = null
    }
    private var appContext: Context? = null
    lateinit var spotify: SpotifyApi
        private set

    /**
     * What the app reads its music from: [spotify] itself, or the app's wrapper over it ([useApi]: the metadata
     * catalog, for searches and the items they lead to). Spotify's own parts stay [spotify]'s.
     */
    val api: MyspotiApi get() = wrapped ?: spotify
    @Volatile private var wrapped: MyspotiApi? = null

    /** The app's wrapper over [spotify], set once [start] made it. */
    fun useApi(api: MyspotiApi) { wrapped = api }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** A plan not known yet is asked again after this (a failed or unclear answer). */
    private const val PLAN_ASK_GAP_MS = 60_000L
    /** The status loop's pace while a song plays or the page is not up, and while nothing plays. */
    private const val STATUS_MS = 10_000L
    private const val STATUS_IDLE_MS = 60_000L

    val isStarted: Boolean get() = _host != null
    val loginRequired: StateFlow<Boolean> get() = host.loginRequired

    /**
     * The client of every read the app makes itself (GraphQL, the client token, the operations
     * update), one pool for them all.
     */
    val apiHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /** The phone moved to another network: the API's idle connections belong to the old one. Not on the main thread. */
    fun resetApiConnections() { if (isStarted) apiHttp.connectionPool.evictAll() }

    /**
     * [loadPage] false: the page is not loaded now. With [held] (the data saver on a metered
     * network) nothing goes out until [resume]; without, the page loads at the first call made into
     * it ([app.myspoti.spotify.bridge.Bridge.onCallUnready]).
     */
    fun start(context: Context, loadPage: Boolean = true, held: Boolean = false) {
        if (isStarted) return
        val startupAt = SystemClock.elapsedRealtime()
        fun startupStage(stage: String) = AppLog.d("startup $stage: ${SystemClock.elapsedRealtime() - startupAt} ms")
        appContext = context.applicationContext
        val updater = GqlOpsUpdater(apiHttp, File(context.filesDir, "spotify/gql-ops.json"))
        host = WebPlayerHost(context)
        AudioModeWatch.install(context.applicationContext)
        spotify = SpotifyApi(
            host, scope, http = apiHttp, language = Locale.getDefault().language, ops = updater.load(),
            deviceId = clientDeviceId(context, host.accounts.list.value.active), userAgent = host.userAgent,
            tokenStore = clientTokens(context),
        )
        spotify.bridge.logger = { line -> AppLog.d(line) }
        spotify.bridge.verbose = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        pageHeld = held
        spotify.bridge.onCallUnready = { loadOnDemand() }
        host.onPageLoaded = { startupStage("page loaded"); scope.launch { spotify.onPageLoaded() } }
        host.onPageStarting = { startupStage("page starting"); spotify.onPageStarting() }
        startupStage("runtime configured")
        scope.launch { spotify.ready.first { it }; startupStage("first bridge ready") }
        spotify.player.reloadHost = { host.reload() }
        spotify.player.recoverFrozenHost = { host.recoverFrozenPage() }
        spotify.player.recoveryHeld = { host.licenseLimited() || host.loginRequired.value || !host.online.value || PhoneCall.busy }
        spotify.player.playbackHeld = { host.licenseLimited() }
        watchPageUsefulness()
        watchLicenseHold()
        startStatusLoop()
        if (!loadPage) return
        pageWanted = true
        host.load()
        if (updater.due()) scheduleOpsRefresh(context, updater)
    }

    private fun watchPageUsefulness() {
        scope.launch {
            combine(spotify.ready, spotify.player.state, spotify.player.adPlaying, spotify.player.playsElsewhere, host.loginRequired) { ready, s, ad, elsewhere, login ->
                val engine = spotify.player.audio?.let { it.on && it.holdsPlayback } == true
                !ready || login || ad || elsewhere || (s != null && !s.isPaused && !engine)
            }.distinctUntilChanged().collect { host.setUseful(it) }
        }
    }

    private fun watchLicenseHold() {
        scope.launch {
            host.licenseLimitedUntil.collect { until ->
                if (until > SystemClock.elapsedRealtime()) runCatching { spotify.player.pause() }
            }
        }
    }

    private fun startStatusLoop() {
        scope.launch {
            var last = ""
            var sawSignedOut = false
            var notReadySince = 0L
            var notReadyWait = 60_000L
            while (true) {
                val idle = spotify.ready.value && spotify.player.state.value.let { it == null || it.isPaused }
                delay(if (idle) STATUS_IDLE_MS else STATUS_MS)
                val clock = SystemClock.elapsedRealtime()
                val waiting = !spotify.ready.value && !host.loginRequired.value && !host.licenseLimited() &&
                    host.online.value && host.url.value.startsWith(WebPlayerHost.PLAYER_URL)
                if (!waiting) {
                    notReadySince = 0L
                    if (spotify.ready.value) notReadyWait = 60_000L
                } else if (notReadySince == 0L) {
                    notReadySince = clock
                } else if (clock - notReadySince >= notReadyWait) {
                    AppLog.d("player not ready for ${(clock - notReadySince) / 1000} s: loading it again")
                    notReadySince = 0L
                    notReadyWait = (notReadyWait * 2).coerceAtMost(600_000L)
                    host.reload()
                }
                val known = spotify.signedInHint() == true && AccountPlan.premium.value != null
                val signedIn = spotify.ready.value && !host.loginRequired.value &&
                    (known || runCatching { isSignedIn() }.getOrDefault(false))
                if (signedIn) {
                    host.noteSignedIn(fresh = sawSignedOut)
                    maybeFetchAccountPlan()
                }
                val s = spotify.player.state.value
                val session = when {
                    host.loginRequired.value -> "login-page"
                    else -> when (spotify.signedInHint()) { true -> "signed-in"; false -> "anonymous"; null -> "unknown" }
                }
                if (session == "login-page" || session == "anonymous") {
                    sawSignedOut = true
                    AccountPlan.set(null)
                }
                val line = "status ready=${spotify.ready.value} session=$session " +
                    "track=${s?.item?.name} paused=${s?.isPaused} buffering=${s?.isBuffering} url=${host.url.value.take(60)}"
                if (line != last) {
                    last = line
                    AppLog.d(line)
                }
            }
        }
    }

    private suspend fun maybeFetchAccountPlan() {
        val now = SystemClock.elapsedRealtime()
        if (AccountPlan.premium.value != null || (planAskedAt != 0L && now - planAskedAt < PLAN_ASK_GAP_MS)) return
        planAskedAt = now
        val profile = host.profile
        runCatching {
            val answer = spotify.raw.gql("accountAttributes", buildJsonObject { })
            val a = ((answer as JsonObject)["data"] as JsonObject)
                .let { (it["me"] as JsonObject)["account"] as JsonObject }
            val attrs = a["attributes"] as? JsonObject
            fun v(o: JsonObject?, k: String): String? = (o?.get(k) as? JsonPrimitive)?.content
            val plan = AccountPlan.fromAnswer(answer)
            host.accounts.update { it.plan(profile, plan) }
            if (host.profile == profile) AccountPlan.set(plan)
            val summary = "product=${v(a, "product")} country=${v(a, "country")} " +
                "catalogue=${v(attrs, "catalogue")} onDemand=${v(attrs, "onDemand")} ads=${v(attrs, "ads")}"
            AppLog.d("account: $summary")
            DiagnosticReport.fact("account", summary)
        }
    }

    private fun scheduleOpsRefresh(context: Context, updater: GqlOpsUpdater) {
        scope.launch {
            withTimeoutOrNull(30_000) { spotify.ready.first { it } }
            val metered = runCatching {
                (context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered
            }.getOrDefault(true)
            runCatching { updater.refresh(spotify.opsInUse, bundlesAllowed = !metered) }.getOrNull()?.let(spotify::updateOps)
        }
    }

    /**
     * True when the Web Player holds a signed-in user's token (not an anonymous one), and never
     * while a Spotify sign-in page is open.
     */
    suspend fun isSignedIn(): Boolean = !host.loginRequired.value && spotify.isSignedIn()

    /** Waits for a signed-in session (a non-anonymous token) up to [timeoutMs]. */
    suspend fun awaitSignedIn(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (runCatching { isSignedIn() }.getOrDefault(false)) return true
            delay(500)
        }
        return runCatching { isSignedIn() }.getOrDefault(false)
    }

    @Volatile private var planAskedAt = 0L

    /** Resets account-scoped state when moving to another Spotify profile. */
    fun accountChanged() {
        appContext?.let { spotify.http.useDeviceId(clientDeviceId(it, host.accounts.list.value.active)) }
        AccountPlan.set(null)
        planAskedAt = 0L
        scope.launch { spotify.forgetAccount() }
    }

    @Volatile private var pageHeld = false
    @Volatile private var pageWanted = false

    /** A call into a page that is not up: loaded now, once, unless the data saver holds it off. */
    fun loadOnDemand() {
        if (pageHeld || pageWanted || !isStarted) return
        pageWanted = true
        AppLog.d("spotify: the Web Player is loaded now, at its first use")
        host.load()
    }

    /** Data saver: frees the page; [resume] loads it again (if it was in use). */
    fun suspendPlayer() { pageHeld = true; host.unload() }
    fun resume() { pageHeld = false; if (pageWanted) host.load() }

    private fun clientTokens(context: Context) = object : ClientTokenStore {
        private fun file(id: String) = File(context.filesDir, "spotify/client-token-" + id.filter { it.isLetterOrDigit() || it == '-' })
        override fun load(deviceId: String): String? = runCatching { file(deviceId).readText() }.getOrNull()
        override fun save(deviceId: String, text: String) {
            val f = file(deviceId)
            runCatching { f.parentFile?.mkdirs(); val tmp = File(f.path + ".tmp"); tmp.writeText(text); tmp.renameTo(f) }
        }
    }

    private fun clientDeviceId(context: Context, profile: String): String {
        val name = if (profile == AccountList.DEFAULT_PROFILE) "device-id"
        else "device-id-" + profile.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
        val file = File(context.filesDir, "spotify/$name")
        runCatching { file.readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        val id = UUID.randomUUID().toString()
        runCatching { file.parentFile?.mkdirs(); file.writeText(id) }
        return id
    }
}
