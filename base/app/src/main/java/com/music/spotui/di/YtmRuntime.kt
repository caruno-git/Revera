package com.music.spotui.di

import android.view.ViewGroup
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import app.myspoti.api.account.AccountProviders
import app.myspoti.catalog.ApiProvider
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.HiddenPageHost
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.ytmusic.Ytm
import app.myspoti.ytmusic.YtmAccount
import app.myspoti.ytmusic.YtmAdBlock
import app.myspoti.ytmusic.YtmPage
import com.music.spotui.data.DataSaver
import com.music.spotui.data.preferences.AccountProviderPref
import com.music.spotui.data.preferences.ConnectMirrorPref
import com.music.spotui.data.preferences.YtmAudioSourcePref
import com.music.spotui.extensions.BuiltinAudioSources
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.extensions.Extensions
import com.music.spotui.ui.screens.ContextViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * YouTube Music as the account provider ([AccountProviderPref]): hidden official web app page,
 * Google sign-in session, listen sync ([AccountSync]), library, and first-priority metadata.
 * Nothing is allocated (no WebView) until YTM is chosen as account or enabled as an audio source.
 */
object YtmRuntime {
    private const val PROFILE = "ytmusic"
    @Volatile private var made = false
    private var watchingSync = false
    private var window: WeakReference<ViewGroup>? = null

    val host: HiddenPageHost by lazy {
        made = true
        HiddenPageHost(Graph.app, PROFILE, Ytm.ORIGIN, Ytm.SESSION_URLS,
            if (MyspotiRuntime.isStarted) MyspotiRuntime.host.userAgent else null,
            documentStartScript = YtmPage.ERROR_SCRIPT + "\n" + YtmAdBlock.SCRIPT)
    }

    val account: YtmAccount by lazy {
        YtmAccount(host, host, MyspotiRuntime.apiHttp, MyspotiRuntime.scope,
            language = { Locale.getDefault().language.ifBlank { "en" } },
            country = { Locale.getDefault().country.takeIf { it.length == 2 } ?: "US" },
        ).also { a -> a.bridge.logger = { line -> AppLog.d("ytmusic $line") } }
    }

    /** The catalog's provider on the user's session (first in the chain while signed in). */
    val metadata: ApiProvider by lazy { ApiProvider(Ytm.PROVIDER, account.metadata, account.metadata) }

    /** Signed in, as the session's cookies said last (for the screens). */
    var signedIn by mutableStateOf(false)
        private set

    val chosen: Boolean get() = AccountProviderPref.id == AccountProviders.YTMUSIC
    val available: Boolean get() = chosen || YtmAudioSourcePref.on

    suspend fun refreshSession(): Boolean {
        val ok = account.refreshSignIn()
        withContext(Dispatchers.Main.immediate) { signedIn = ok }
        return ok
    }

    /** Refresh either role's session; only the main YTM account starts listen sync automatically. */
    fun startIfChosen() {
        watchSyncSetting()
        if (!available) { if (made && !YtmWebPlayback.active) host.unload(); return }
        window?.get()?.let(host::attach)
        MyspotiRuntime.scope.launch {
            val ok = try { refreshSession() } catch (ce: CancellationException) { throw ce } catch (ex: Exception) {
                AppLog.d("ytmusic: session refresh failed: ${ex.javaClass.simpleName}")
                withContext(Dispatchers.Main.immediate) { signedIn = false }
                false
            }
            val sync = chosen && ConnectMirrorPref.on
            AppLog.d("ytmusic: ${if (ok) "signed in" else "not signed in"}, listen sync ${if (sync) "on" else "off"}")
            if (ok && sync && !YtmWebPlayback.active && !DataSaver.active) {
                try { account.open() } catch (ce: CancellationException) { throw ce } catch (ex: Exception) {
                    AppLog.d("ytmusic: opening page failed: ${ex.javaClass.simpleName}")
                }
            } else if (!sync && !YtmWebPlayback.active && made) {
                host.unload()
            }
            if (chosen) AccountSync.listen.refresh()
        }
    }

    private fun watchSyncSetting() {
        if (watchingSync) return
        watchingSync = true
        MyspotiRuntime.scope.launch {
            snapshotFlow { ConnectMirrorPref.on }.drop(1).collect { if (chosen) startIfChosen() }
        }
    }

    fun signInFinished(ok: Boolean) {
        ContextViewModel.clearCache()
        AppLog.d("ytmusic: sign-in ${if (ok) "done" else "left signed out"}")
        host.flush()
        startIfChosen()
    }

    fun signOut() {
        YtmWebPlayback.stop()
        ContextViewModel.clearCache()
        if (chosen) AccountSync.listen.stop("signed out of YouTube Music")
        ExtensionAudio.forgetAll()
        MyspotiRuntime.scope.launch {
            try { account.signOut() } catch (ce: CancellationException) { throw ce } catch (ex: Exception) {
                AppLog.d("ytmusic: sign-out failed: ${ex.javaClass.simpleName}")
            }
            withContext(Dispatchers.Main.immediate) { signedIn = false }
            if (Extensions.sessionSource.value == BuiltinAudioSources.YTM) Extensions.setSessionSource(null)
            host.unload()
            if (chosen) AccountSync.listen.refresh()
        }
    }

    fun attach(container: ViewGroup) { window = WeakReference(container); if (available) host.attach(container) }
    fun detach(container: ViewGroup) { if (window?.get() === container) window = null; if (made) host.detach(container) }
}
