// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti

import android.content.Intent
import android.content.SharedPreferences
import android.os.SystemClock
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import app.myspoti.engine.R
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.LoginErrorDetails
import app.myspoti.host.android.LoginLoad
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.host.android.SessionWait
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.preferences.AccountProviderPref
import com.music.spotui.data.preferences.LookPref
import com.music.spotui.di.SessionActions
import com.music.spotui.di.YtmRuntime
import com.music.spotui.ui.screens.AfterChoice
import com.music.spotui.ui.screens.Onboarding
import com.music.spotui.ui.screens.Setup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Coordinates sign-in, onboarding, account switching, and Spotify Web Player session
 * confirmation state for [MainActivity].
 */
internal class MainActivitySession(
    private val activity: AppCompatActivity,
    private val prefs: SharedPreferences,
    private val tv: Boolean,
) {
    var signedIn by mutableStateOf(prefs.getBoolean(KEY_LOGGED_IN, false))
        private set
    var showingLogin by mutableStateOf(false)
        private set
    /** Back from Spotify's login, waiting for the session: a native loading screen, not the web page. */
    var connecting by mutableStateOf(false)
        private set
    /** The wait ended with a player that never became ready: an error with Try again, not another spinner. */
    var loginProblem by mutableStateOf(false)
        private set
    /** The one-time setup screen (permissions, battery) once the account is in place. */
    var setupNeeded by mutableStateOf(!tv && Setup.needed(activity))
        private set
    /** The music account was chosen (before any sign-in on a new install; see [Onboarding]). */
    var accountChosen by mutableStateOf(Setup.accountSeen(activity))
        private set
    /** On the account choice, between the welcome screen and any sign-in. */
    var choosingAccount by mutableStateOf(false)
        private set
    /** Debug builds: `am start ... --ez showLook true` opens the look step alone, signed in or not. */
    var showLook by mutableStateOf(false)
        private set

    private var returnToAccountChoice = false
    /** A pending wait for the session to prove itself after the login page came back. */
    private var loginWait: Job? = null
    private lateinit var root: FrameLayout

    private enum class WaitOutcome { CONFIRMED, TIMED_OUT_NOT_READY, TIMED_OUT_ANONYMOUS }

    private data class WaitResult(
        val outcome: WaitOutcome,
        val elapsedMs: Long,
        val waitedMs: Long,
    )

    fun attach(rootView: FrameLayout, showLookOverlay: Boolean) {
        root = rootView
        // A new activity while the sign-in page is open (the system let the old one go while the user
        // read the e-mail code): the page is still there and is put back in front as it was left.
        if (!signedIn && MyspotiRuntime.loginRequired.value && !withoutSpotify()) {
            showingLogin = true
            MyspotiRuntime.host.attach(root, visible = true)
        }
        showLook = showLookOverlay
        watchSession()
        watchLoginReturn()
        watchLogout()
        watchSwitch()
        val backFromLogin = object : OnBackPressedCallback(showingLogin) {
            override fun handleOnBackPressed() {
                handleBackFromLogin()
            }
        }
        activity.onBackPressedDispatcher.addCallback(activity, backFromLogin)
        activity.lifecycleScope.launch {
            snapshotFlow { showingLogin }.collect { backFromLogin.isEnabled = it }
        }
    }

    fun onLookComplete() {
        LookPref.setChosen(activity)
        showLook = false
        setupNeeded = Setup.needed(activity)
    }

    fun onSetupDone() {
        setupNeeded = false
    }

    fun onAccountBack() {
        choosingAccount = false
    }

    fun onWelcomeLogin() {
        if (Onboarding.welcomeChoosesAccount(tv)) {
            choosingAccount = true
        } else {
            showLogin()
        }
    }

    /**
     * The account choice's Continue: Spotify's sign-in page for Spotify; for another account
     * (signed in on its own page by then) or none, the setup and the app, with no sign-in.
     */
    fun onAccountDone() {
        Setup.setAccountSeen(activity)
        accountChosen = true
        choosingAccount = false
        val provider = AccountProviderPref.id
        AppLog.d("onboarding: music account $provider chosen before any sign-in")
        if (Onboarding.afterChoice(provider, YtmRuntime.signedIn) == AfterChoice.SPOTIFY_SIGN_IN) {
            returnToAccountChoice = true
            showLogin()
        }
    }

    fun onLoginRetry(load: LoginLoad) {
        if (load == LoginLoad.FAILED) {
            MyspotiRuntime.host.retryLogin()
        } else {
            loginProblem = false
            MyspotiRuntime.host.openLogin()
        }
    }

    /**
     * Back from the e-mail app: the session may have been established while away, or the page may
     * have reloaded into the anonymous player. Only the token decides - never the address.
     */
    fun onResume() {
        if (!showingLogin) return
        activity.lifecycleScope.launch {
            if (MyspotiRuntime.awaitSignedIn(RESUME_WAIT_MS)) {
                AppLog.d("back with a session")
                sessionConfirmed()
            } else if (MyspotiRuntime.spotify.ready.value && isBackOnPlayerUrl(MyspotiRuntime.host.url.value)) {
                // Ready: a player still booting has not answered yet, and is left to watchLoginReturn.
                AppLog.d("back without a session: sign-in page restored")
                MyspotiRuntime.host.openLogin()
            }
        }
    }

    private fun handleBackFromLogin() {
        loginWait?.cancel()
        connecting = false
        val canRestoreAccount = MyspotiRuntime.host.multiProfile &&
            MyspotiRuntime.host.accounts.list.value.others.isNotEmpty()
        if (canRestoreAccount && SessionActions.backToPreviousAccount(activity)) {
            MyspotiRuntime.host.accounts.list.value.current?.name?.let { name ->
                Toast.makeText(activity, activity.getString(R.string.accounts_back_to, name), Toast.LENGTH_SHORT).show()
            }
        }
        hideLogin()
        choosingAccount = returnToAccountChoice
        returnToAccountChoice = false
    }

    /** Another music account than Spotify (or none) was chosen: no Spotify sign-in is ever asked. */
    private fun withoutSpotify(): Boolean = Onboarding.opensWithoutSpotify(
        accountChosen,
        AccountProviderPref.id,
        tv,
    )

    /** Spotify's login page, full screen, until the Web Player comes back signed in. */
    private fun showLogin() {
        showingLogin = true
        MyspotiRuntime.host.attach(root, visible = true)
        MyspotiRuntime.host.openLogin()
    }

    private fun hideLogin() {
        showingLogin = false
        loginProblem = false
        MyspotiRuntime.host.attach(root, visible = false)
    }

    /**
     * The token says signed in: the screens take over from the sign-in page. One door for the three
     * places that find the session (the wait after the page came back, the return from the e-mail
     * app, the player becoming ready).
     */
    private fun sessionConfirmed() {
        if (activity.isFinishing) return
        loginProblem = false
        // Background Spotify readiness must preserve the selected music account.
        // Explicit Spotify sign-in selects it before opening the login page.
        if (SessionActions.signedOut.value || SessionActions.switching.value) {
            // Signed in again after a logout or an account switch, maybe as someone else: start the
            // screens over (a new activity also drops their view models).
            SessionActions.signedIn()
            prefs.edit().putBoolean(KEY_LOGGED_IN, true).apply()
            MyspotiRuntime.host.flushCookies()
            MyspotiRuntime.host.attach(root, visible = false)
            activity.startActivity(
                Intent(activity, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
            activity.finish()
            return
        }
        // Whose session this is, read now when not known: the likes kept for later and downloads go by it.
        ProfileCache.ensure(activity.applicationContext)
        // The player reports ready on every page load: only a change is a session being established.
        if (!signedIn || showingLogin || connecting) {
            AppLog.d("session established: player shown")
            MyspotiRuntime.host.flushCookies()
        }
        if (!signedIn) {
            prefs.edit().putBoolean(KEY_LOGGED_IN, true).apply()
            signedIn = true
        }
        connecting = false
        if (showingLogin) hideLogin()
    }

    private fun watchLogout() {
        var seen = SessionActions.loginRequest.value
        activity.lifecycleScope.launch {
            SessionActions.loginRequest.collect { seq ->
                if (seq > seen) {
                    seen = seq
                    signedIn = false
                    connecting = false
                    loginProblem = false
                    showingLogin = true
                    MyspotiRuntime.host.attach(root, visible = true)
                }
            }
        }
    }

    /**
     * An account switch: the page is rebuilt on the other account's profile, hidden, while the app's
     * own loading screen shows. Its session confirmed, the screens start over ([sessionConfirmed]).
     * Spotify's sign-in page instead, or no session in time: the sign-in page is shown.
     */
    private fun watchSwitch() {
        activity.lifecycleScope.launch {
            SessionActions.switching.collect { on ->
                if (!on) return@collect
                signedIn = false
                showingLogin = false
                loginProblem = false
                connecting = true
                MyspotiRuntime.host.attach(root, visible = false)
                loginWait?.cancel()
                loginWait = launch {
                    // The old page's state may still be published for a moment: the new one is looked at.
                    delay(SWITCH_SETTLE_MS)
                    val result = pollSessionWait(
                        requireReadyBeforeCheck = true,
                        breakOnLoginRequired = true,
                        breakOnAnonymous = true,
                    )
                    if (result.outcome == WaitOutcome.CONFIRMED) {
                        sessionConfirmed()
                        return@launch
                    }
                    AppLog.d("account switch: no session on that account, sign-in page shown")
                    connecting = false
                    // Its sign-in, on its own profile: a session still good there comes straight back.
                    showLogin()
                }
            }
        }
    }

    /**
     * Spotify sent the user back to the player: the page is veiled now, the session follows.
     * The address alone is never taken for a session: no token after [SESSION_WAIT_MS] restores login.
     */
    private fun watchLoginReturn() {
        activity.lifecycleScope.launch {
            MyspotiRuntime.host.url.collect { url ->
                if (!(showingLogin && isBackOnPlayerUrl(url))) {
                    // Spotify sent the page to its sign-in again while the waiting screen covered it:
                    // cancel the wait and unveil the sign-in page.
                    if (showingLogin && connecting && MyspotiRuntime.host.loginRequired.value) {
                        loginWait?.cancel()
                        connecting = false
                        MyspotiRuntime.host.veil(false)
                    }
                    return@collect
                }
                // Spotify's desktop player is not shown while the session is confirmed: the app's
                // waiting screen is shown behind the page made transparent.
                connecting = true
                loginProblem = false
                MyspotiRuntime.host.veil(true)
                loginWait?.cancel()
                loginWait = launch {
                    val result = pollSessionWait(
                        requireReadyBeforeCheck = false,
                        breakOnLoginRequired = false,
                        breakOnAnonymous = false,
                    )
                    if (result.outcome == WaitOutcome.CONFIRMED) {
                        sessionConfirmed()
                        return@launch
                    }
                    connecting = false
                    if (result.outcome == WaitOutcome.TIMED_OUT_NOT_READY) {
                        AppLog.d(
                            "no session after ${result.elapsedMs / 1000} s: the player never became ready " +
                                "(waited ${result.waitedMs / 1000} s with it ready)",
                        )
                        LoginErrorDetails.record("player_bridge_timeout")
                        loginProblem = true
                    } else {
                        AppLog.d("no session ${SESSION_WAIT_MS / 1000} s after the player came back: sign-in page restored")
                        if (!showingLogin) showLogin() else MyspotiRuntime.host.openLogin()
                    }
                }
            }
        }
    }

    /**
     * Signed in = the Web Player is ready with a user token. A Spotify login page while
     * signed in (expired session) brings the page back to the front.
     */
    private fun watchSession() {
        val api = MyspotiRuntime.spotify
        activity.lifecycleScope.launch {
            combine(api.ready, MyspotiRuntime.loginRequired) { ready, login -> ready to login }.collect { (ready, login) ->
                when {
                    login && !showingLogin && signedIn -> {
                        // The session expired: whoever signs in on that page may be another account.
                        SessionActions.sessionLost()
                        // Another music account was chosen: the app goes on without Spotify, nothing asked.
                        if (withoutSpotify()) {
                            AppLog.d("Spotify session gone, another music account chosen: no sign-in asked")
                            prefs.edit().putBoolean(KEY_LOGGED_IN, false).apply()
                            signedIn = false
                        } else {
                            showLogin()
                        }
                    }
                    ready && !login -> {
                        val answer = checkSignedInSafely()
                        when (sessionCheck(answer)) {
                            SessionCheck.SIGNED_IN -> sessionConfirmed()
                            // The session is kept as it is: the next page load asks again.
                            SessionCheck.UNKNOWN -> AppLog.d("session check failed (${answer.exceptionOrNull()?.message}): session kept")
                            SessionCheck.SIGNED_OUT -> if (signedIn) {
                                // The pref said "signed in", the token says anonymous: only the token counts.
                                AppLog.d("anonymous token while the app thought it was signed in: back to the sign-in page")
                                prefs.edit().putBoolean(KEY_LOGGED_IN, false).apply()
                                signedIn = false
                                connecting = false
                                SessionActions.sessionLost()
                                if (!withoutSpotify()) showLogin()
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun pollSessionWait(
        requireReadyBeforeCheck: Boolean,
        breakOnLoginRequired: Boolean,
        breakOnAnonymous: Boolean,
    ): WaitResult {
        val wait = SessionWait(SESSION_WAIT_MS, SESSION_LOAD_MAX_MS)
        var last = SystemClock.elapsedRealtime()
        while (!wait.expired) {
            if (breakOnLoginRequired && MyspotiRuntime.host.loginRequired.value) {
                return WaitResult(WaitOutcome.TIMED_OUT_ANONYMOUS, wait.elapsedMs, wait.waitedMs)
            }
            val answer = if (!requireReadyBeforeCheck || MyspotiRuntime.spotify.ready.value) {
                checkSignedInSafely()
            } else {
                null
            }
            if (answer?.getOrNull() == true) {
                return WaitResult(WaitOutcome.CONFIRMED, wait.elapsedMs, wait.waitedMs)
            }
            if (breakOnAnonymous && answer?.getOrNull() == false) {
                return WaitResult(WaitOutcome.TIMED_OUT_ANONYMOUS, wait.elapsedMs, wait.waitedMs)
            }
            delay(POLL_INTERVAL_MS)
            val now = SystemClock.elapsedRealtime()
            val resumed = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            wait.tick(now - last, resumed, MyspotiRuntime.spotify.ready.value)
            last = now
        }
        val outcome = if (wait.playerNeverReady) WaitOutcome.TIMED_OUT_NOT_READY else WaitOutcome.TIMED_OUT_ANONYMOUS
        return WaitResult(outcome, wait.elapsedMs, wait.waitedMs)
    }

    private suspend fun checkSignedInSafely(): Result<Boolean> = try {
        Result.success(MyspotiRuntime.isSignedIn())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private fun isBackOnPlayerUrl(url: String): Boolean =
        url.startsWith("https://open.spotify.com") && !url.contains("/login")

    private companion object {
        /**
         * How long the player page is given to prove the session (a non-anonymous token) once it
         * comes back. The sign-in page stays in front while this runs and only a real token hands
         * the screen to the player.
         */
        const val SESSION_WAIT_MS = 6_000L

        /** The most a returning page may take to get its bridge ready before the wait gives up anyway. */
        const val SESSION_LOAD_MAX_MS = 60_000L

        const val POLL_INTERVAL_MS = 500L
        const val SWITCH_SETTLE_MS = 1_000L
        const val RESUME_WAIT_MS = 1_500L
        const val KEY_LOGGED_IN = "LoggedIn"
    }
}
