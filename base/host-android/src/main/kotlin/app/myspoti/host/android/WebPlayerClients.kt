package app.myspoti.host.android

import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.webkit.ConsoleMessage
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import app.myspoti.spotify.bridge.AdBlock
import app.myspoti.spotify.bridge.PageAuth
import java.io.ByteArrayInputStream

/**
 * Builds [WebChromeClient] and [WebViewClient] for [WebPlayerHost]:
 * - Ad/tracker interception, licence 429 hold responses, login step trails, and audio proxying.
 * - Page lifecycle hooks, error/SSL/HTTP diagnostics, navigation allowlist, and renderer recovery.
 */
internal class WebPlayerClients(
    private val debuggable: Boolean,
    private val media: MediaProxy,
    private val recovery: WebPlayerRecovery,
    private val login: WebPlayerLoginController,
    private val currentView: () -> WebView,
    private val currentUrl: () -> String,
    private val setUrl: (String) -> Unit,
    private val setLoginRequired: (Boolean) -> Unit,
    private val onPlayerStarting: (WebView) -> Unit,
    private val onPlayerFinished: (WebView) -> Unit,
    private val onRecordPlayerRoot: (String) -> Unit,
    private val onRendererGone: () -> Unit,
) {
    fun createChromeClient(): WebChromeClient = object : WebChromeClient() {
        override fun onConsoleMessage(message: ConsoleMessage): Boolean {
            if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR ||
                message.messageLevel() == ConsoleMessage.MessageLevel.WARNING
            ) {
                if (CONSOLE_NOISE.none { it.containsMatchIn(message.message()) }) {
                    AppLog.d("console ${message.messageLevel()}: ${message.message().take(300)}")
                }
            }
            return true
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            AppLog.d("permission request: ${request.resources.joinToString()}")
            if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID in request.resources) {
                recovery.markDrmStarted()
            }
            val allowed = request.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
            if (allowed.isNotEmpty()) request.grant(allowed.toTypedArray()) else request.deny()
        }
    }

    fun createViewClient(): WebViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url.toString()
            if (AdBlock.isBlocked(url)) {
                AppLog.d("blocked request ${url.substringBefore("#").substringBefore("?").take(120)}")
                return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(EMPTY_BYTES))
            }
            if (recovery.shouldHoldLicenceRequest(request.method, url)) {
                return recovery.buildHeldLicenceResponse()
            }
            if (url.startsWith("https://accounts.spotify.com/")) {
                login.noteLoginStep(request.method, url)
            }
            if (media.handles(url)) {
                val proxied = media.fetch(request)
                if (proxied != null) {
                    if (debuggable) AppLog.d("audio proxied ${url.substringAfterLast('/').take(12)}…")
                    return proxied
                }
                AppLog.d("audio proxy failed, the WebView fetches it: ${url.substringBefore("#").substringBefore("?").take(110)}")
            }
            return null
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            val isPlayerHost = Uri.parse(url).host == PLAYER_HOST
            if (login.mobileLoginBrowser && isPlayerHost) {
                login.configurePlayerBrowser(view)
                view.stopLoading()
                view.loadUrl(WebPlayerHost.PLAYER_URL)
                return
            }
            AppLog.d("page start ${url.substringBefore("#").substringBefore("?").take(120)}")
            recovery.onPageStarted(isPlayerHost)
            login.onPageStarted(url)
            setUrl(url)
            setLoginRequired(login.isLoginPage(url))
            if (url.startsWith(WebPlayerHost.PLAYER_URL)) {
                recovery.onPlayerStart()
                onPlayerStarting(view)
            }
            onRecordPlayerRoot(url)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            val reqUrl = request.url.toString()
            if (LoginLoad.isSpotifyAccounts(reqUrl) || (request.isForMainFrame && login.isLoginPage(reqUrl))) {
                LoginErrorDetails.record("network", error.errorCode)
            }
            if (request.url.host?.contains("spotify") == true || login.isLoginPage(reqUrl)) {
                AppLog.d("load error ${error.errorCode} ${error.description} ${reqUrl.substringBefore("#").substringBefore("?").take(120)}")
            }
            if (request.isForMainFrame && request.url.host == PLAYER_HOST && "ERR_ABORTED" !in error.description.toString()) {
                recovery.playerPageFailed("load error ${error.errorCode}")
            }
            if (request.isForMainFrame && login.isActiveOrPending() &&
                (LoginLoad.isSpotifyAccounts(reqUrl) || login.isLoginPage(reqUrl)) &&
                "ERR_ABORTED" !in error.description.toString()
            ) {
                login.loginFailed("load error ${error.errorCode}")
            }
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            val url = error.url.orEmpty()
            val curUrl = currentUrl()
            AppLog.d("ssl error ${error.primaryError} ${url.substringBefore("#").substringBefore("?").take(120)}")
            if (login.isActiveOrPending() || login.isLoginPage(curUrl) || login.isLoginPage(url)) {
                LoginErrorDetails.record("ssl", error.primaryError)
                if (url.isEmpty() || url == curUrl || LoginLoad.isSpotifyAccounts(url) || login.isLoginPage(url)) {
                    handler.cancel()
                    login.loginFailed("ssl error ${error.primaryError}")
                    return
                }
            }
            handler.cancel()
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            val reqUrl = request.url.toString()
            if (LoginLoad.isSpotifyAccounts(reqUrl) || (request.isForMainFrame && login.isLoginPage(reqUrl))) {
                LoginErrorDetails.record("http", response.statusCode)
            }
            if (request.url.host?.contains("spotify") == true && request.url.path?.contains("widevine-license") != true) {
                AppLog.d("http ${response.statusCode} ${request.method} ${reqUrl.substringBefore('?').take(120)}")
            }
            if (response.statusCode == 401 && request.url.host?.endsWith("spotify.com") == true && !login.isLoginPage(currentUrl())) {
                PageAuth.unauthorized(
                    "http ${request.method} ${request.url.path?.take(80)}",
                    licence = request.url.path?.let { it.contains("widevine-license") || it.endsWith("/license_url") } == true,
                )
            }
            if (request.isForMainFrame && request.url.host == PLAYER_HOST && (response.statusCode >= 500 || response.statusCode == 429)) {
                recovery.playerPageFailed("http ${response.statusCode}")
            }
            if (request.isForMainFrame && login.isActiveOrPending() && LoginLoad.isSpotifyAccounts(reqUrl) && response.statusCode >= 500) {
                login.loginFailed("http ${response.statusCode}")
            }
            if (request.url.path?.contains("widevine-license") == true) {
                recovery.onLicenceHttpError(request.url.path, response)
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            AppLog.d("page finished ${url.substringBefore("#").substringBefore("?").take(120)}")
            recovery.onPageFinished(url)
            setUrl(url)
            setLoginRequired(login.isLoginPage(url))
            login.onPageFinished(url)
            if (url.startsWith(WebPlayerHost.PLAYER_URL) && !recovery.mainFrameFailed) {
                onPlayerFinished(view)
                recovery.scheduleDrmWatchIfNeeded()
            }
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val host = request.url.host.orEmpty()
            val allowed = ALLOWED_NAV_HOSTS.any { host == it || host.endsWith(".$it") }
            val secure = request.url.scheme == "https"
            if (!allowed || !secure) {
                val schemeNote = if (allowed && !secure) " (${request.url.scheme}, not https)" else ""
                AppLog.d("navigation refused: ${host.ifEmpty { request.url.scheme.orEmpty() }}$schemeNote")
            }
            return !(allowed && secure)
        }

        override fun onRenderProcessGone(gone: WebView, detail: RenderProcessGoneDetail): Boolean {
            if (gone !== currentView()) return true
            AppLog.d("renderer gone (crashed=${detail.didCrash()}, priority=${detail.rendererPriorityAtExit()}): rebuilding the page")
            onRendererGone()
            return true
        }
    }

    companion object {
        private const val PLAYER_HOST = "open.spotify.com"
        private val ALLOWED_NAV_HOSTS = listOf("spotify.com", "spotify.net", "scdn.co", "google.com", "facebook.com", "apple.com")
        private val EMPTY_BYTES = ByteArray(0)
        private val CONSOLE_NOISE = listOf(
            Regex("^The resource .* was preloaded"),
            Regex("^requestStorageAccess: Permission denied"),
        )
    }
}
