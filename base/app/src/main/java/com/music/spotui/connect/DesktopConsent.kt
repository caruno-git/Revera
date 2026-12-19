package com.music.spotui.connect

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.host.android.GeckoBrowserView
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Spotify's consent page for its desktop client ([CodeExchange.authorizeUrl]), the last way to a
 * Sonos code: shown full screen over the device picker (both looks share it), in an activity of its
 * own ([DesktopConsentActivity]), in a web view of the active account's profile, so
 * accounts.spotify.com sees the session the Web Player signed in and the user only allows. Nothing in the page is touched or read but its address: when it goes to the desktop
 * redirect, it closes on that address. Closed, refused, a page that cannot load, or the picker gone:
 * no code.
 */
object DesktopConsent {
    class Open(val url: String, val deviceName: String) {
        val result = CompletableDeferred<String?>()
    }

    val open = MutableStateFlow<Open?>(null)
    /** Pickers on screen to show the page in (changed on the main thread). */
    @Volatile private var hosts = 0
    private const val TIMEOUT_MS = 5 * 60_000L

    /** The address the page ended on once the user allowed, or null. */
    suspend fun ask(url: String, deviceName: String): String? {
        if (hosts == 0) { ConnectCode.log("consent: no device picker on screen"); return null }
        val o = Open(url, deviceName)
        open.value = o
        ConnectCode.log("consent: shown")
        return try {
            withTimeoutOrNull(TIMEOUT_MS) { o.result.await() }.also { if (it == null) ConnectCode.log("consent: cancelled") }
        } finally {
            open.compareAndSet(o, null)
        }
    }

    fun finish(o: Open, url: String?) {
        o.result.complete(url)
        open.compareAndSet(o, null)
    }

    internal fun hosted(on: Boolean) {
        hosts += if (on) 1 else -1
        if (hosts == 0) open.value?.let { finish(it, null) }
    }
}

/**
 * In the device picker: opens [DesktopConsentActivity] when a page is asked. Not a dialog window:
 * on an Android 10 phone the page showed only a strip of 160 px, the rest left blank (a Compose
 * dialog sizes its window itself and pads it for a keyboard that older Androids report wrongly);
 * an activity's window is sized and resized for the keyboard by Android.
 */
@Composable
fun DesktopConsentHost() {
    DisposableEffect(Unit) {
        DesktopConsent.hosted(true)
        onDispose { DesktopConsent.hosted(false) }
    }
    val o by DesktopConsent.open.collectAsState()
    val context = LocalContext.current
    LaunchedEffect(o) {
        if (o == null) return@LaunchedEffect
        val intent = Intent(context, DesktopConsentActivity::class.java)
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}

/** The page asked by [DesktopConsent.ask]; it closes once that page is answered or dropped. */
class DesktopConsentActivity : ComponentActivity() {
    private var asked: DesktopConsent.Open? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Nothing asked (gone already, or the app restarted under it): nothing to show.
        val o = DesktopConsent.open.value ?: run { finish(); return }
        asked = o
        setContent { ConsentPage(o) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = DesktopConsent.finish(o, null)
        })
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                DesktopConsent.open.collect { if (it !== o) finish() }
            }
        }
    }

    override fun onDestroy() {
        // Left by the task switcher or the system, not turned: the page is refused.
        if (isFinishing) asked?.let { if (DesktopConsent.open.value === it) DesktopConsent.finish(it, null) }
        super.onDestroy()
    }
}

@Composable
private fun ConsentPage(o: DesktopConsent.Open) {
    var host by remember { mutableStateOf(runCatching { java.net.URI(o.url).host }.getOrNull().orEmpty()) }
    Column(Modifier.fillMaxSize().background(tone(0xFF121212)).statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { DesktopConsent.finish(o, null) }) {
                Icon(Icons.Rounded.Close, stringResource(R.string.ext_auth_close), tint = AppText)
            }
            Column(Modifier.weight(1f)) {
                Text(o.deviceName, color = AppText, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Lock, null, tint = AppMuted, modifier = Modifier.padding(end = 4.dp))
                    Text(host, color = AppMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Text(stringResource(R.string.lan_sonos_consent, o.deviceName), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            factory = { ctx -> consentView(ctx, o) { h -> host = h } },
            onRelease = { it.dispose() },
        )
    }
}

private fun consentView(ctx: android.content.Context, o: DesktopConsent.Open, onHost: (String) -> Unit): GeckoBrowserView =
    GeckoBrowserView(ctx, MyspotiRuntime.host.geckoContextId,
        onCallback = { url ->
            if (DesktopConsent.open.value === o && CodeExchange.redirected(url) != null) {
                DesktopConsent.finish(o, url); true
            } else false
        },
        onLocation = { url -> runCatching { java.net.URI(url).host }.getOrNull()?.let(onHost) },
        onFailure = { DesktopConsent.finish(o, null) },
    ).also { it.load(o.url) }
