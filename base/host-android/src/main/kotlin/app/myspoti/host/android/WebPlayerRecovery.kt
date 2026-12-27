package app.myspoti.host.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.SystemClock
import android.webkit.WebResourceResponse
import android.webkit.WebView
import app.myspoti.spotify.LicenceRefusals
import app.myspoti.spotify.report.Refusal402
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.ByteArrayInputStream

/**
 * Runtime resilience and lifecycle watchdogs for [WebPlayerHost]:
 * - Default network availability monitoring and connection-pool reset on network handovers.
 * - Widevine audio-licence rate-limit (429) hold and recent-refusal tracking.
 * - Page load startup watchdog, exponential retry backoff, load timeout, and DRM startup watch.
 * - Awake / idle throttling and periodic breathing timers on [AwakeWebView].
 */
internal class WebPlayerRecovery(
    private val context: Context,
    private val main: Handler,
    private val currentView: () -> WebView,
    private val currentUrl: () -> String,
    private val isLoginRequired: () -> Boolean,
    private val isLoginPage: (String?) -> Boolean,
    private val playerRoot: () -> String,
    private val onRebuildNeeded: () -> Unit,
) {
    private val _online = MutableStateFlow(true)
    val online: StateFlow<Boolean> = _online

    @Volatile private var heldLicenses = 0
    @Volatile private var licenseAnswersLogged = 0
    private val license429 = ArrayDeque<Long>()
    private var limitStreak = 0
    private var lastLimitAt = 0L
    private val _licenseLimitedUntil = MutableStateFlow(0L)
    val licenseLimitedUntil: StateFlow<Long> = _licenseLimitedUntil

    @Volatile private var licenceRefusedAt = 0L

    var pageStarts = 0
        private set
    var loadAsked = false
    var mainFrameFailed = false
        private set
    private var pageFailures = 0

    @Volatile var drmAsked = false
        private set
    private val drmRebuilds = ArrayDeque<Long>()

    @Volatile private var awakeUntil = 0L
    private var useful = true

    fun licenseLimited(): Boolean = SystemClock.elapsedRealtime() < _licenseLimitedUntil.value

    fun licenceRefusedWithin(ms: Long): Boolean =
        licenceRefusedAt != 0L && SystemClock.elapsedRealtime() - licenceRefusedAt < ms

    fun shouldHoldLicenceRequest(method: String?, url: String): Boolean =
        method == "POST" && licenseLimited() && url.contains(LICENSE_PATH)

    fun buildHeldLicenceResponse(): WebResourceResponse {
        if (heldLicenses++ == 0) AppLog.d("audio licence requests answered here while Spotify is limiting")
        Refusal402.licenceHeld()
        val left = ((_licenseLimitedUntil.value - SystemClock.elapsedRealtime()) / 1000).coerceAtLeast(1)
        val headers = mapOf(
            "Access-Control-Allow-Origin" to WebPlayerHost.PLAYER_URL.trimEnd('/'),
            "Access-Control-Allow-Credentials" to "true",
            "Access-Control-Expose-Headers" to "Retry-After",
            "Retry-After" to "$left",
        )
        return WebResourceResponse("application/octet-stream", "utf-8", 429, "Too Many Requests", headers, ByteArrayInputStream(EMPTY_BYTES))
    }

    fun onLicenceHttpError(path: String?, response: WebResourceResponse) {
        when (WebPlayerHost.classifyLicenceHttpError(path, response.statusCode)) {
            LicenceRefusals.HttpOutcome.RATE_LIMITED -> onLicenseLimited()
            LicenceRefusals.HttpOutcome.CLIENT_REFUSED,
            LicenceRefusals.HttpOutcome.SERVER_ERROR -> licenceRefusedAt = SystemClock.elapsedRealtime()
            LicenceRefusals.HttpOutcome.NONE -> {}
        }
        response.responseHeaders.entries.firstOrNull { it.key.equals("retry-after", true) }
            ?.let { Refusal402.licenceRetryAfter(it.value) }
        if (response.statusCode >= 400 && licenseAnswersLogged++ < LICENSE_ANSWERS_LOGGED) {
            val h = response.responseHeaders.entries
                .filter { (k, _) -> k.lowercase() in LICENSE_HEADERS }
                .joinToString(", ") { (k, v) -> "${k.lowercase()}=${v.take(60)}" }
            AppLog.d("licence answer ${response.statusCode}: $h")
        }
    }

    private fun onLicenseLimited() = synchronized(license429) {
        val now = SystemClock.elapsedRealtime()
        license429.addLast(now)
        while (license429.isNotEmpty() && now - license429.first() > LIMIT_WINDOW_MS) license429.removeFirst()
        if (license429.size < LIMIT_COUNT || licenseLimited()) return@synchronized
        if (now - lastLimitAt > LIMIT_FORGET_MS) limitStreak = 0
        lastLimitAt = now
        val hold = (LIMIT_HOLD_MS shl limitStreak.coerceAtMost(4)).coerceAtMost(LIMIT_HOLD_MAX_MS)
        limitStreak++
        license429.clear()
        AppLog.d("Spotify is limiting audio licences (429 x$LIMIT_COUNT in ${LIMIT_WINDOW_MS / 1000} s): playback held ${hold / 1000} s")
        heldLicenses = 0
        _licenseLimitedUntil.value = now + hold
    }

    fun startNetworkWatch() {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            _online.value = hasInternet(connectivity.getNetworkCapabilities(connectivity.activeNetwork))
            connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                private var current: Network? = null

                override fun onAvailable(network: Network) {
                    val was = current
                    current = network
                    setOnline(true)
                    if (was == null || was == network) return
                    AppLog.d("network changed: the relay's and the API's idle connections dropped")
                    ControlRelay.resetConnections()
                    MyspotiRuntime.resetApiConnections()
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (network == current) setOnline(hasInternet(caps))
                }

                override fun onLost(network: Network) {
                    if (network != current) return
                    current = null
                    setOnline(false)
                }
            })
        }.onFailure { _online.value = true; AppLog.d("network changes not watched: ${it.message}") }
    }

    private fun hasInternet(caps: NetworkCapabilities?): Boolean =
        caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

    private fun setOnline(now: Boolean) {
        if (_online.value == now) return
        _online.value = now
        AppLog.d(if (now) "network back: repairs resume" else "network lost: repairs held until it is back")
        if (now) main.post {
            if (!mainFrameFailed || !loadAsked || isLoginRequired()) return@post
            pageFailures = 0
            main.removeCallbacks(retryPlayerPage)
            retryPlayerPage.run()
        }
    }

    fun markDrmStarted() {
        drmAsked = true
        main.removeCallbacks(drmWatch)
    }

    fun newViewAllowed(): Boolean {
        val now = SystemClock.elapsedRealtime()
        while (drmRebuilds.isNotEmpty() && now - drmRebuilds.first() > DRM_REBUILD_WINDOW_MS) drmRebuilds.removeFirst()
        if (drmRebuilds.size >= DRM_REBUILDS_MAX) return false
        drmRebuilds.addLast(now)
        return true
    }

    fun shouldRebuildOnReload(): Boolean =
        pageStarts > 0 && !drmAsked && currentUrl().startsWith(WebPlayerHost.PLAYER_URL) && newViewAllowed()

    fun beginLoad(url: String, firstWatchMs: Long = LOAD_WATCH_MS) {
        pageStarts = 0
        loadAsked = true
        currentView().loadUrl(url)
        watchLoad(url, attempt = 1, firstWatchMs = firstWatchMs)
    }

    private fun watchLoad(url: String, attempt: Int, firstWatchMs: Long = LOAD_WATCH_MS) {
        main.postDelayed({
            if (pageStarts > 0 || !loadAsked || attempt > LOAD_RETRIES) return@postDelayed
            AppLog.d("page never started: loading again (attempt $attempt)")
            if (attempt > 1) currentView().stopLoading()
            currentView().loadUrl(url)
            watchLoad(url, attempt + 1)
        }, if (attempt == 1) firstWatchMs else LOAD_WATCH_MS * attempt)
    }

    fun onPageStarted(isPlayerHost: Boolean) {
        mainFrameFailed = false
        main.removeCallbacks(drmWatch)
        main.removeCallbacks(loadTimeout)
        if (isPlayerHost) main.postDelayed(loadTimeout, PAGE_LOAD_TIMEOUT_MS)
        pageStarts++
    }

    fun onPlayerStart() {
        drmAsked = false
        licenseAnswersLogged = 0
    }

    fun onPageFinished(url: String) {
        main.removeCallbacks(loadTimeout)
        if (url.startsWith(WebPlayerHost.PLAYER_URL) && !mainFrameFailed) {
            pageFailures = 0
            main.removeCallbacks(retryPlayerPage)
        }
    }

    fun scheduleDrmWatchIfNeeded() {
        if (!drmAsked) {
            main.removeCallbacks(drmWatch)
            main.postDelayed(drmWatch, DRM_WATCH_MS)
        }
    }

    fun playerPageFailed(what: String) {
        mainFrameFailed = true
        val wait = RETRY_PAGE_MS[pageFailures.coerceAtMost(RETRY_PAGE_MS.lastIndex)]
        pageFailures++
        AppLog.d("player page failed to load ($what): again in ${wait / 1000} s")
        main.removeCallbacks(retryPlayerPage)
        main.postDelayed(retryPlayerPage, wait)
    }

    fun cancelPlayerTimers() {
        main.removeCallbacks(retryPlayerPage)
        main.removeCallbacks(loadTimeout)
    }

    fun cancelDrmWatch() {
        main.removeCallbacks(drmWatch)
    }

    fun resetForProfileSwitch() {
        cancelPlayerTimers()
        mainFrameFailed = false
        pageFailures = 0
    }

    fun resetForRebuild() {
        pageStarts = 0
        loadAsked = false
    }

    fun setUseful(on: Boolean) = main.post {
        useful = on
        applyAwake()
        main.removeCallbacks(breath)
        if (!on) main.postDelayed(breath, BREATH_EVERY_MS)
    }

    fun wakeForCommand() = wake(COMMAND_AWAKE_MS)

    fun wakeForPlaybackReport() = wake(REPORT_AWAKE_MS)

    private fun wake(ms: Long) {
        val until = SystemClock.uptimeMillis() + ms
        if (until <= awakeUntil) return
        awakeUntil = until
        main.post {
            applyAwake()
            main.removeCallbacks(wakeOver)
            main.postDelayed(wakeOver, (awakeUntil - SystemClock.uptimeMillis()).coerceAtLeast(0))
        }
    }

    fun applyAwake() {
        val view = currentView()
        val awake = useful || SystemClock.uptimeMillis() < awakeUntil
        (view as? AwakeWebView)?.setAwake(awake)
        runCatching {
            view.setRendererPriorityPolicy(
                if (awake) WebView.RENDERER_PRIORITY_IMPORTANT else WebView.RENDERER_PRIORITY_BOUND,
                false,
            )
        }
    }

    private val drmWatch: Runnable = Runnable {
        val url = currentUrl()
        if (drmAsked || mainFrameFailed || !loadAsked || !url.startsWith(WebPlayerHost.PLAYER_URL) || isLoginPage(url)) {
            return@Runnable
        }
        if (!newViewAllowed()) {
            AppLog.d("player never started on this page (no DRM request); new WebViews used up for now")
            return@Runnable
        }
        AppLog.d("player never started on this page (no DRM request ${DRM_WATCH_MS / 1000} s after load): new WebView")
        onRebuildNeeded()
    }

    private val retryPlayerPage = Runnable {
        if (!loadAsked || isLoginRequired()) return@Runnable
        if (!_online.value) {
            AppLog.d("player page: offline, loaded again when the network is back")
            return@Runnable
        }
        AppLog.d("player page: load again (attempt ${pageFailures + 1})")
        val view = currentView()
        view.stopLoading()
        view.loadUrl(playerRoot())
    }

    private val loadTimeout = Runnable {
        if (!loadAsked || isLoginRequired()) return@Runnable
        currentView().stopLoading()
        playerPageFailed("still loading after ${PAGE_LOAD_TIMEOUT_MS / 1000} s")
    }

    private val wakeOver = Runnable { applyAwake() }

    private val breath: Runnable = Runnable {
        if (useful) return@Runnable
        wake(BREATH_MS)
        main.postDelayed(breath, BREATH_EVERY_MS)
    }

    companion object {
        private val EMPTY_BYTES = ByteArray(0)
        private const val PAGE_LOAD_TIMEOUT_MS = 35_000L
        private const val DRM_WATCH_MS = 25_000L
        private const val DRM_REBUILDS_MAX = 2
        private const val DRM_REBUILD_WINDOW_MS = 600_000L
        private const val LICENSE_PATH = "/widevine-license/v1/audio/license"
        private const val LICENSE_ANSWERS_LOGGED = 6
        private val LICENSE_HEADERS = setOf(
            "retry-after", "content-type", "server", "via",
            "x-ratelimit-remaining", "x-ratelimit-reset", "cf-ray", "x-envoy-upstream-service-time",
        )
        private const val LIMIT_COUNT = 6
        private const val LIMIT_WINDOW_MS = 10_000L
        private const val LIMIT_HOLD_MS = 60_000L
        private const val LIMIT_HOLD_MAX_MS = 600_000L
        private const val LIMIT_FORGET_MS = 1_800_000L
        private val RETRY_PAGE_MS = longArrayOf(2_000, 5_000, 15_000, 30_000, 60_000, 120_000, 300_000, 600_000)
        private const val COMMAND_AWAKE_MS = 10_000L
        private const val REPORT_AWAKE_MS = 3_000L
        private const val BREATH_EVERY_MS = 4 * 60_000L
        private const val BREATH_MS = 3_000L
        const val LOAD_WATCH_MS = 4_000L
        const val REBUILD_WATCH_MS = 1_500L
        private const val LOAD_RETRIES = 4
    }
}
