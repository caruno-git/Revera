package com.music.spotui.extensions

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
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
import app.myspoti.host.android.GeckoBrowserView
import app.myspoti.host.android.GeckoBrowserScopes
import app.myspoti.engine.R
import app.myspoti.extensions.AuthRequest
import app.myspoti.extensions.AuthResult
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.atomic.AtomicInteger

/**
 * Sign-in pages of extensions (`webview.auth`): one at a time, full screen, in a web view whose
 * profile belongs to that extension, so its cookies are never the app's or Spotify's and stay
 * between two sign-ins of the same extension. Nothing is injected in the page and nothing of it is
 * read but the address: when the page goes to the callback, it closes and the extension gets that
 * address (`auth` event). The extension's own page (`webview.page`) stays locked as it is.
 *
 * A hidden sign-in ([AuthRequest.hidden]) runs the same web view out of sight first: a check that
 * passes by itself (a redirect, an invisible captcha) ends without any screen. If it has not reached
 * the callback after [AuthRequest.HIDDEN_MS], the very same page (nothing reloaded) is shown with its
 * Close button. Whatever the mode, it ends after [AuthRequest.TIMEOUT_MS] with "timeout", and a page
 * that cannot be loaded ends with "network: …".
 */
object ExtensionAuth {
    class Open(val extensionId: String, val id: String, val request: AuthRequest) {
        /** Shown to the user: at once, or once a hidden sign-in needed them. */
        val visible = MutableStateFlow(!request.hidden)
    }

    val open = MutableStateFlow<Open?>(null)
    private val counter = AtomicInteger()

    /** Shows [request] for [extensionId]; its id. Throws when it cannot be shown now. */
    fun open(extensionId: String, request: AuthRequest): String {
        val o = Open(extensionId, "auth-${counter.incrementAndGet()}", request)
        synchronized(this) {
            check(open.value == null) { "a sign-in page is already open" }
            open.value = o
        }
        Extensions.log(extensionId, "sign-in ${o.id} opened on ${java.net.URI(request.url).host}" + if (request.hidden) " (hidden)" else "")
        return o.id
    }

    /** Closes [o] and tells its extension: [url] when the callback was reached, else [error]. */
    fun finish(o: Open, url: String?, error: String? = null) {
        synchronized(this) { if (open.value !== o) return; open.value = null }
        Extensions.authDone(o.extensionId, AuthResult(o.id, url = url, error = if (url == null) error ?: "closed" else null))
    }

    /** The extension stopped: its page goes, without an answer. */
    fun cancel(extensionId: String) = synchronized(this) { if (open.value?.extensionId == extensionId) open.value = null }

    /** The web view profile of [extensionId]: its own cookies and storage. */
    /** Deletes the extension's sign-in profile (cookies and storage); best effort, on the main thread. */
    fun forget(context: android.content.Context, extensionId: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching { GeckoBrowserScopes.retire(context.applicationContext, "extension-auth", extensionId) }
        }
    }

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
    var host by remember { mutableStateOf(runCatching { java.net.URI(current.request.url).host }.getOrNull().orEmpty()) }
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
    // One web view for both modes: showing a hidden page only moves it, its state stays. Hidden, it is
    // laid out full screen (a 1 dp page lays itself out for 1 px and stays zoomed in once shown), so its
    // scripts run as on screen, but placed beside the screen and transparent: never seen, never touched.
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
            onRelease = { it.dispose() },
        )
    }
}

private fun authView(ctx: android.content.Context, o: ExtensionAuth.Open, onHost: (String) -> Unit): GeckoBrowserView {
    val id = GeckoBrowserScopes.contextId(ctx, "extension-auth", o.extensionId)
    return GeckoBrowserView(ctx, id,
        onCallback = { url ->
            if (o.request.reached(url) && ExtensionAuth.open.value === o) {
                ExtensionAuth.finish(o, url); true
            } else false
        },
        onLocation = { url -> runCatching { java.net.URI(url).host }.getOrNull()?.let(onHost) },
        onFailure = { ExtensionAuth.finish(o, null, "network or renderer error") },
    ).also { it.load(o.request.url) }
}
