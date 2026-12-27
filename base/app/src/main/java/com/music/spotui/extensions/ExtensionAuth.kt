package com.music.spotui.extensions

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.myspoti.engine.R
import app.myspoti.extensions.AuthRequest
import app.myspoti.extensions.AuthResult
import app.myspoti.extensions.SafeNet
import app.myspoti.host.android.suppressRequestedWithHeader
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.ByteArrayInputStream
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger

/**
 * Sign-in pages of extensions (`webview.auth`): one at a time, full screen, in a WebView whose
 * profile belongs to that extension, so its cookies are isolated from the app and Spotify and
 * persist across sign-ins of the same extension. Nothing is injected into the page and nothing is
 * read except the URL: reaching the callback closes it and delivers an `auth` event.
 *
 * A hidden sign-in ([AuthRequest.hidden]) runs the same WebView off-screen first and becomes
 * visible after [AuthRequest.HIDDEN_MS] if it has not reached the callback.
 */
object ExtensionAuth {
    class Open(val extensionId: String, val id: String, val request: AuthRequest) {
        /** Shown to the user: at once, or once a hidden sign-in needed them. */
        val visible = MutableStateFlow(!request.hidden)
    }

    val open = MutableStateFlow<Open?>(null)
    private val counter = AtomicInteger()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    /** Shows [request] for [extensionId]; returns its id. Throws when it cannot be shown now. */
    fun open(extensionId: String, request: AuthRequest): String {
        request.checked()
        check(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            "this phone's WebView cannot keep sign-in pages apart (update Android System WebView)"
        }
        val o = Open(extensionId, "auth-${counter.incrementAndGet()}", request)
        synchronized(this) {
            check(open.value == null) { "a sign-in page is already open" }
            open.value = o
        }
        val mode = if (request.hidden) " (hidden)" else ""
        Extensions.log(extensionId, "sign-in ${o.id} opened on ${URI(request.url).host}$mode")
        return o.id
    }

    /** Closes [o] and delivers the outcome to its extension: [url] on callback, else [error]. */
    fun finish(o: Open, url: String?, error: String? = null) {
        synchronized(this) { if (open.value !== o) return; open.value = null }
        Extensions.authDone(o.extensionId, AuthResult(o.id, url = url, error = if (url == null) error ?: "closed" else null))
    }

    /** The extension stopped: close its page without delivering an answer. */
    fun cancel(extensionId: String) = synchronized(this) { if (open.value?.extensionId == extensionId) open.value = null }

    /** Deletes the extension's sign-in profile (cookies and storage); best effort, on the main thread. */
    fun forget(extensionId: String) {
        mainHandler.post { runCatching { ProfileStore.getInstance().deleteProfile(profile(extensionId)) } }
    }

    /** The WebView profile name for [extensionId]: its own cookies and storage. */
    fun profile(extensionId: String) = "ext-auth-" + extensionId.replace(Regex("[^A-Za-z0-9._-]"), "_")
}

/** Above every screen (MainActivity's root box): the open sign-in, hidden or full screen. */
@Composable
fun ExtensionAuthHost() {
    val o by ExtensionAuth.open.collectAsState()
    val current = o ?: return
    key(current) { AuthPage(current) }
}

@Composable
private fun AuthPage(current: ExtensionAuth.Open) {
    val visible by current.visible.collectAsState()
    val name = Extensions.registry.value.find(current.extensionId)?.name ?: current.extensionId
    var host by remember { mutableStateOf(runCatching { URI(current.request.url).host }.getOrNull().orEmpty()) }
    LaunchedEffect(Unit) {
        if (current.request.hidden) {
            delay(AuthRequest.HIDDEN_MS)
            if (ExtensionAuth.open.value === current && !current.visible.value) {
                Extensions.log(current.extensionId, "sign-in ${current.id} needs the user: shown")
                current.visible.value = true
            }
            delay(AuthRequest.TIMEOUT_MS - AuthRequest.HIDDEN_MS)
        } else delay(AuthRequest.TIMEOUT_MS)
        ExtensionAuth.finish(current, null, "timeout")
    }
    BackHandler(enabled = visible) { ExtensionAuth.finish(current, null, "closed") }
    // One WebView for both modes: showing a hidden page only moves it on-screen so its state stays intact.
    val frame = if (visible) Modifier.fillMaxSize().background(tone(0xFF121212))
        .clickable(remember { MutableInteractionSource() }, indication = null) {}
        .statusBarsPadding().navigationBarsPadding().imePadding()
    else Modifier.fillMaxSize().offset { IntOffset(100_000, 0) }.alpha(0f)
    Column(frame) {
        if (visible) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { ExtensionAuth.finish(current, null, "closed") }) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.ext_auth_close), tint = AppText)
                }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.ext_auth_title, name), color = AppText, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Lock, null, tint = AppMuted, modifier = Modifier.padding(end = 4.dp))
                        Text(host, color = AppMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Text(stringResource(R.string.ext_auth_notice), color = AppMuted, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        AndroidView(
            modifier = if (visible) Modifier.weight(1f).fillMaxWidth() else Modifier.fillMaxSize(),
            factory = { ctx -> authView(ctx, current) { h -> host = h } },
            onRelease = { it.stopLoading(); it.destroy() },
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun authView(ctx: Context, o: ExtensionAuth.Open, onHost: (String) -> Unit): WebView {
    val view = WebView(ctx)
    val acceptLang = Extensions.language().let { if (it.contains('-')) "$it,${it.substringBefore('-')};q=0.9" else it } + ",en;q=0.5"
    val language = mapOf("Accept-Language" to acceptLang)
    // Before anything else touches it: bind this WebView to the extension's isolated profile.
    val profile = ExtensionAuth.profile(o.extensionId)
    ProfileStore.getInstance().getOrCreateProfile(profile)
    WebViewCompat.setProfile(view, profile)
    WebViewCompat.getProfile(view).cookieManager.apply {
        setAcceptCookie(true)
        setAcceptThirdPartyCookies(view, true)
    }
    view.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        // window.open is intercepted in onCreateWindow and loaded here so challenges can hand off callbacks.
        javaScriptCanOpenWindowsAutomatically = true
        setSupportMultipleWindows(true)
        setGeolocationEnabled(false)
    }
    view.suppressRequestedWithHeader()

    fun reached(url: String): Boolean {
        if (!o.request.reached(url)) return false
        ExtensionAuth.finish(o, url)
        return true
    }

    fun refused(uri: Uri): Boolean {
        if (uri.scheme?.lowercase() != "https") return true
        val host = uri.host
        return host.isNullOrBlank() || SafeNet.isPrivateHost(host)
    }

    fun blockedSubresource(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase() ?: return true
        if (scheme == "data" || scheme == "blob" || scheme == "about") return false
        if (scheme != "https") return true
        val host = uri.host ?: return true
        return SafeNet.isPrivateHost(host)
    }

    fun forbiddenResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    view.webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            reached(request.url.toString()) || refused(request.url)

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            if (blockedSubresource(request.url)) forbiddenResponse() else null

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            // A form POSTed to an https callback does not pass through shouldOverrideUrlLoading.
            if (reached(url)) { view.stopLoading(); return }
            if (url != "about:blank" && refused(Uri.parse(url))) { view.stopLoading(); return }
            runCatching { URI(url).host }.getOrNull()?.let(onHost)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame && !o.request.reached(request.url.toString()))
                ExtensionAuth.finish(o, null, "network: ${error.description}")
        }
    }
    view.webChromeClient = object : WebChromeClient() {
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
            // A throwaway probe captures the popup target URL, then routes it into this WebView; no second window is shown.
            val probe = WebView(view.context)
            WebViewCompat.setProfile(probe, ExtensionAuth.profile(o.extensionId))
            probe.suppressRequestedWithHeader()
            probe.webViewClient = object : WebViewClient() {
                private var taken = false
                private fun take(url: String) {
                    if (taken) return
                    taken = true
                    probe.stopLoading()
                    if (!reached(url) && !refused(Uri.parse(url))) view.loadUrl(url, language)
                    probe.post { probe.destroy() }
                }
                override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean { take(request.url.toString()); return true }
                override fun shouldInterceptRequest(v: WebView, request: WebResourceRequest): WebResourceResponse? =
                    if (blockedSubresource(request.url)) forbiddenResponse() else null
                override fun onPageStarted(v: WebView, url: String, favicon: Bitmap?) { if (url != "about:blank") take(url) }
            }
            transport.webView = probe
            resultMsg.sendToTarget()
            return true
        }
    }
    view.loadUrl(o.request.url, language)
    return view
}
