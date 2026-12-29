package com.music.spotui.di

import android.content.Context
import app.myspoti.api.account.AccountProviders
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.host.android.PlaybackService
import com.music.spotui.connect.ConnectCode
import com.music.spotui.data.LibraryOutbox
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.EditablePlaylists
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.api.TopStats
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.offline.OfflineAccounts
import com.music.spotui.data.preferences.AccountProviderPref
import com.music.spotui.ui.screens.ContextViewModel
import com.music.spotui.video.MusicVideoController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Session-wide actions the screens trigger. */
object SessionActions {
    private val LEGACY_ACCOUNT_PREFS = listOf(
        "LibraryCache",
        "RecentItems",
        "PlaybackState",
        "LikedSongs",
        "LikedSongsFromSpotify",
        "LikedAlbums",
        "FollowedArtists",
    )

    private val _signedOut = MutableStateFlow(false)
    val signedOut: StateFlow<Boolean> = _signedOut

    private val _loginRequest = MutableStateFlow(0L)
    val loginRequest: StateFlow<Long> = _loginRequest

    private val _switching = MutableStateFlow(false)

    /** True from an account switch until the target account's session is confirmed. */
    val switching: StateFlow<Boolean> = _switching

    fun openSpotifyLogin(context: Context) {
        val appCtx = context.applicationContext
        AccountProviderPref.set(appCtx, AccountProviders.SPOTIFY)
        AppLog.d("account: opening Spotify sign-in (multiProfile=${MyspotiRuntime.host.multiProfile})")
        _signedOut.value = true
        _loginRequest.value += 1L
        MyspotiRuntime.host.openLogin()
    }

    /** Signs out and clears all account-scoped state; parks downloads under the account. */
    fun logout(context: Context) {
        val host = MyspotiRuntime.host
        val list = host.accounts.list.value
        AppLog.d("account: logout (multiProfile=${host.multiProfile}, others=${list.others.size})")
        if (host.multiProfile && list.others.isNotEmpty()) {
            removeAccount(context, list.active)
            return
        }
        leaveAccount(context.applicationContext, forget = true)
        _signedOut.value = true
        _loginRequest.value += 1L
        host.logout()
    }

    private fun leaveAccount(app: Context, forget: Boolean) {
        val account = ProfileCache.id
        val key = account?.let(OfflineAccounts::keyOf) ?: MyspotiRuntime.host.accounts.list.value.current?.key
        MyspotiRuntime.scope.launch {
            runCatching { OfflineAccounts.park(app, account) }
                .onFailure { AppLog.d("offline: sign-out park failed: ${it.message}") }
        }
        app.getSharedPreferences("myspoti_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("LoggedIn", false).remove("CurrentAccountName").apply()
        LocalPlayer.stop()
        MusicVideoController.clearSession()
        PlaybackService.end()
        runCatching { MyspotiRuntime.scope.launch { runCatching { MyspotiRuntime.api.player.pause() } } }
        ContextViewModel.clearCache()
        Api.HomeCache.clear()
        Api.LikedCache.tracks = null
        TopStats.clear()
        ProfileCache.clearSession()
        LibraryOutbox.signedOut()
        SongPlayer.clearSession()
        ConnectCode.clear(app)
        EditablePlaylists.clear()
        LEGACY_ACCOUNT_PREFS.forEach { name ->
            app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().apply()
        }
        if (forget) ListenHistory.clear() else ListenHistory.park(key)
        AutoBrowser.clearSession()
        MyspotiRuntime.accountChanged()
    }

    /** Switches to another kept WebView profile; falls back to logout when multi-profile is unavailable. */
    fun switchAccount(context: Context, profile: String) {
        val host = MyspotiRuntime.host
        if (!host.multiProfile) { logout(context); return }
        val list = host.accounts.list.value
        if (profile == list.active || list.accounts.none { it.profile == profile }) return
        AppLog.d("account: switching to another account kept on the phone")
        leaveAccount(context.applicationContext, forget = false)
        _switching.value = true
        host.switchProfile(profile)
    }

    fun addAccount(context: Context) {
        val appCtx = context.applicationContext
        AccountProviderPref.set(appCtx, AccountProviders.SPOTIFY)
        val host = MyspotiRuntime.host
        if (!host.multiProfile) { logout(context); return }
        AppLog.d("account: adding an account")
        leaveAccount(appCtx, forget = false)
        _signedOut.value = true
        _loginRequest.value += 1L
        host.addProfile()
    }

    /** Returns to the previously active account from an aborted add-account flow. */
    fun backToPreviousAccount(context: Context): Boolean {
        val host = MyspotiRuntime.host
        if (!host.multiProfile) return false
        val list = host.accounts.list.value
        val previous = list.others.firstOrNull() ?: return false
        val left = list.current
        switchAccount(context, previous.profile)
        if (left != null && !left.known) host.removeProfile(left.profile)
        return true
    }

    /** Removes [profile] from the phone, switching to the next kept account if removing the active one. */
    fun removeAccount(context: Context, profile: String) {
        val host = MyspotiRuntime.host
        val list = host.accounts.list.value
        val gone = list.accounts.firstOrNull { it.profile == profile } ?: return
        if (profile == list.active) {
            val next = list.others.firstOrNull()
            if (!host.multiProfile || next == null) {
                leaveAccount(context.applicationContext, forget = true)
                _signedOut.value = true
                host.logout()
                return
            }
            AppLog.d("account: removing the active account, the one used last takes over")
            leaveAccount(context.applicationContext, forget = true)
            _switching.value = true
            host.switchProfile(next.profile)
        } else {
            AppLog.d("account: removing an account kept on the phone")
            gone.key?.let(ListenHistory::forget)
        }
        host.removeProfile(profile)
    }

    /** Session lost without an explicit sign-out: drops in-memory profile/outbox without parking downloads. */
    fun sessionLost() {
        AppLog.d("session lost without a sign-out: the account is read again at the next session")
        ProfileCache.clearSession()
        LibraryOutbox.signedOut()
    }

    /** The new account is signed in. */
    fun signedIn() { _signedOut.value = false; _switching.value = false }
}
