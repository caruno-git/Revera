package app.myspoti.host.android

import android.content.Context
import android.os.Build
import android.os.Handler
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Manages Spotify sign-in page loading, blank-page probing, timeout/error transitions,
 * mobile vs desktop browser identity switching, and session clearing for [WebPlayerHost].
 */
internal class WebPlayerLoginController(
    private val context: Context,
    private val main: Handler,
    private val fingerprint: Fingerprint,
    private val currentView: () -> WebView,
    private val currentUrl: () -> String,
    private val cookies: () -> CookieManager,
    private val webStorage: () -> WebStorage,
    private val loginPageStateJs: String,
) {
    private val _loginLoad = MutableStateFlow(LoginLoad.NONE)
    val loginLoad: StateFlow<LoginLoad> = _loginLoad

    var mobileLoginBrowser = false
        private set
    private var loginSteps = 0
    private var loginProbes = 0
    private var loginReloaded = false

    fun isLoginPage(url: String?): Boolean = LoginLoad.isLoginUrl(url)

    fun isActiveOrPending(): Boolean = _loginLoad.value != LoginLoad.NONE

    fun shouldHideView(): Boolean =
        _loginLoad.value == LoginLoad.LOADING || _loginLoad.value == LoginLoad.FAILED

    fun noteLoginStep(method: String?, url: String) {
        loginSteps++
        AppLog.d("login step #$loginSteps $method ${url.substringAfter("accounts.spotify.com").substringBefore('?').take(90)}")
    }

    /** Configures desktop Linux Chrome user agent and client hints for the Spotify Web Player. */
    fun configurePlayerBrowser(target: WebView) {
        mobileLoginBrowser = false
        target.settings.userAgentString = fingerprint.userAgent
        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            val brands = fingerprint.brands.map {
                UserAgentMetadata.BrandVersion.Builder()
                    .setBrand(it.name)
                    .setMajorVersion(it.major)
                    .setFullVersion(it.fullVersion)
                    .build()
            }
            WebSettingsCompat.setUserAgentMetadata(
                target.settings,
                UserAgentMetadata.Builder()
                    .setBrandVersionList(brands)
                    .setFullVersion(fingerprint.fullVersion)
                    .setPlatform("Linux")
                    .setPlatformVersion(fingerprint.kernel)
                    .setArchitecture("x86")
                    .setBitness(64)
                    .setMobile(false)
                    .setModel("")
                    .setWow64(false)
                    .build(),
            )
        }
    }

    /** Configures mobile Android Chrome identity while on interactive Spotify sign-in pages. */
    private fun configureLoginBrowser() {
        mobileLoginBrowser = true
        val view = currentView()
        view.settings.userAgentString =
            WebSettings.getDefaultUserAgent(context).replace("; wv", "").replace(" Version/4.0", "")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            val match = CHROME_VERSION_RE.find(view.settings.userAgentString)?.groupValues?.get(1) ?: "124.0.0.0"
            val brands = listOf("Chromium", "Google Chrome").map {
                UserAgentMetadata.BrandVersion.Builder()
                    .setBrand(it)
                    .setMajorVersion(match.substringBefore('.'))
                    .setFullVersion(match)
                    .build()
            }
            WebSettingsCompat.setUserAgentMetadata(
                view.settings,
                UserAgentMetadata.Builder()
                    .setBrandVersionList(brands)
                    .setFullVersion(match)
                    .setPlatform("Android")
                    .setPlatformVersion(Build.VERSION.RELEASE)
                    .setArchitecture("arm")
                    .setBitness(64)
                    .setMobile(true)
                    .setModel(Build.MODEL)
                    .setWow64(false)
                    .build(),
            )
        }
    }

    fun onPageStarted(url: String) {
        if (!isLoginPage(url) && _loginLoad.value != LoginLoad.NONE && _loginLoad.value != LoginLoad.FAILED) {
            setLoginLoad(LoginLoad.NONE)
        }
    }

    fun onPageFinished(url: String) {
        if (_loginLoad.value == LoginLoad.LOADING && isLoginPage(url)) {
            loginProbes = 0
            main.removeCallbacks(loginProbe)
            main.postDelayed(loginProbe, LoginLoad.FIRST_PROBE_MS)
        }
    }

    fun beginLoginLoad() {
        configureLoginBrowser()
        loginProbes = 0
        loginReloaded = false
        main.removeCallbacks(loginProbe)
        main.removeCallbacks(loginTimeout)
        _loginLoad.value = LoginLoad.LOADING
        currentView().alpha = 0f
        main.postDelayed(loginTimeout, LoginLoad.TIMEOUT_MS)
        AppLog.d("sign-in page: opening")
    }

    fun setLoginLoad(state: LoginLoad) {
        if (_loginLoad.value == state) return
        _loginLoad.value = state
        if (state != LoginLoad.LOADING) {
            main.removeCallbacks(loginProbe)
            main.removeCallbacks(loginTimeout)
        }
        if (state == LoginLoad.SHOWN || state == LoginLoad.NONE) currentView().alpha = 1f
        if (state == LoginLoad.NONE) return
        AppLog.d("sign-in page: ${state.name.lowercase()}")
    }

    fun loginFailed(what: String) {
        if (_loginLoad.value == LoginLoad.FAILED) return
        AppLog.d("sign-in page failed ($what)")
        if (what.startsWith("no content")) LoginErrorDetails.record("timeout")
        else if (what.startsWith("blank")) LoginErrorDetails.record("blank")
        val view = currentView()
        runCatching { view.stopLoading() }
        view.alpha = 0f
        setLoginLoad(LoginLoad.FAILED)
    }

    fun cleanSlate(then: () -> Unit) {
        cookies().removeAllCookies {
            main.post {
                webStorage().deleteAllData()
                currentView().clearCache(true)
                then()
            }
        }
    }

    fun noteLoginPage(done: () -> Unit) = main.post {
        var finished = false
        val finish = { if (!finished) { finished = true; done() } }
        val url = currentUrl()
        AppLog.d("report asked from the sign-in: ${url.substringBefore("#").substringBefore("?").take(120)} load=${_loginLoad.value} steps=$loginSteps")
        if (!isLoginPage(url) && !LoginLoad.isSpotifyAccounts(url)) {
            finish()
            return@post
        }
        main.postDelayed({ finish() }, 1_500)
        currentView().evaluateJavascript(loginPageStateJs) { answer ->
            AppLog.d("sign-in page now: ${answer?.take(600)}")
            finish()
        }
    }

    private val loginTimeout = Runnable {
        if (_loginLoad.value != LoginLoad.LOADING) return@Runnable
        val view = currentView()
        view.evaluateJavascript(LoginLoad.PAINT_JS) { answer ->
            if (_loginLoad.value != LoginLoad.LOADING) return@evaluateJavascript
            if (LoginLoad.painted(answer) && isLoginPage(view.url)) setLoginLoad(LoginLoad.SHOWN)
            else loginFailed("no content after ${LoginLoad.TIMEOUT_MS / 1000} s")
        }
    }

    private val loginProbe: Runnable = Runnable {
        if (_loginLoad.value != LoginLoad.LOADING) return@Runnable
        val view = currentView()
        view.evaluateJavascript(LoginLoad.PAINT_JS) { answer ->
            if (_loginLoad.value != LoginLoad.LOADING) return@evaluateJavascript
            if (LoginLoad.painted(answer)) {
                setLoginLoad(LoginLoad.SHOWN)
                return@evaluateJavascript
            }
            when (LoginLoad.blank(++loginProbes, loginReloaded)) {
                LoginLoad.Blank.WAIT -> main.postDelayed(loginProbe, LoginLoad.PROBE_EVERY_MS)
                LoginLoad.Blank.RELOAD -> {
                    AppLog.d("sign-in page: finished but blank, loading it again")
                    loginReloaded = true
                    loginProbes = 0
                    view.loadUrl(WebPlayerHost.LOGIN_URL)
                }
                LoginLoad.Blank.FAIL -> loginFailed("blank after a second load")
            }
        }
    }

    companion object {
        private val CHROME_VERSION_RE = Regex("Chrome/([0-9.]+)")
    }
}
