package com.music.spotui.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import android.webkit.WebView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.myspoti.api.account.AccountProviders
import app.myspoti.ytmusic.Ytm
import app.myspoti.engine.R
import com.music.spotui.di.YtmRuntime

/** The name of an account provider, resolved dynamically from installed provider extensions. */
@Composable
fun accountProviderLabel(id: String): String =
    com.music.spotui.extensions.ProviderExtensions.byKey(id)?.name ?: when (id) {
        AccountProviders.SPOTIFY -> "Spotify"
        AccountProviders.YTMUSIC -> "YouTube Music"
        AccountProviders.DEEZER -> "Deezer"
        else -> stringResource(R.string.settings_account_provider_none)
    }

/**
 * Generic WebView sign-in dialog for ANY provider extension that declares `signInUrl` and `origin`
 * in `manifest.json` `"provider"`. Uses that extension's isolated WebView profile.
 */
@Composable
fun ProviderSignInDialog(extensionId: String, onSignedIn: () -> Unit = {}, onDismiss: () -> Unit) {
    val info = remember(extensionId) { com.music.spotui.extensions.ProviderExtensions.byExtensionId(extensionId) } ?: return
    val signInUrl = info.spec.signInUrl ?: return
    val webView = remember { mutableStateOf<WebView?>(null) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val host = remember(extensionId) { com.music.spotui.extensions.ProviderExtensions.hostFor(ctx, info) }
    Dialog(onDismissRequest = {
        val web = webView.value
        if (web != null && web.canGoBack()) web.goBack() else onDismiss()
    }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Color(0xFF121212)).statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.settings_sign_in_close), tint = Color.White)
                }
                Text(info.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            AndroidView(
                modifier = Modifier.fillMaxWidth().weight(1f),
                factory = { viewCtx ->
                    val origin = info.spec.origin.trimEnd('/')
                    host.signInView(
                        viewCtx,
                        signInUrl,
                        finished = { url -> url == origin || url.startsWith("$origin/") },
                        signedIn = { cookie -> info.spec.authCookie == null || com.music.spotui.extensions.ProviderExtensions.cookieMatch(cookie, info.spec) != null },
                    ) { ok ->
                        host.flush()
                        com.music.spotui.extensions.ProviderExtensions.markSignedIn(extensionId, ok)
                        if (info.spec.key == AccountProviders.YTMUSIC) com.music.spotui.di.YtmRuntime.signInFinished(ok)
                        if (ok) onSignedIn()
                        onDismiss()
                    }.also { webView.value = it }
                },
                onRelease = {
                    webView.value = null
                    it.destroy()
                },
            )
        }
    }
}

/**
 * YouTube Music's own sign-in (Google's web sign-in for YouTube), full screen, for the user to sign in
 * themself. It closes once the flow is back on YouTube Music; the session is then the page's.
 * Shared by both looks' settings.
 */
@Composable
fun YtmSignInDialog(onSignedIn: () -> Unit = {}, onDismiss: () -> Unit) {
    val webView = remember { mutableStateOf<WebView?>(null) }
    Dialog(onDismissRequest = {
        val web = webView.value
        if (web != null && web.canGoBack()) web.goBack() else onDismiss()
    }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Color(0xFF121212)).statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.settings_sign_in_close), tint = Color.White)
                }
                Text(stringResource(R.string.settings_ytm_sign_in_title), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            AndroidView(
                modifier = Modifier.fillMaxWidth().weight(1f),
                factory = { ctx ->
                    YtmRuntime.host.signInView(ctx, Ytm.SIGN_IN_URL, finished = Ytm::signInDone, signedIn = Ytm::signedIn) { ok ->
                        YtmRuntime.signInFinished(ok)
                        if (ok) onSignedIn()
                        onDismiss()
                    }.also { webView.value = it }
                },
                onRelease = {
                    webView.value = null
                    it.destroy()
                },
            )
        }
    }
}
