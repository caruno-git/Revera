// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.myspoti.engine.BuildConfig
import app.myspoti.engine.R
import app.myspoti.host.android.LoginErrorDetails
import app.myspoti.host.android.LoginLoad
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.App
import com.music.spotui.data.api.UpdateChecker
import com.music.spotui.data.preferences.AccountProviderPref
import com.music.spotui.data.preferences.Look
import com.music.spotui.data.preferences.LookPref
import com.music.spotui.data.preferences.OrientationPref
import com.music.spotui.extensions.ExtensionAuthHost
import com.music.spotui.extensions.ExtensionConfirmHost
import com.music.spotui.pass.PassLinkHost
import com.music.spotui.ui.components.BetaLogButton
import com.music.spotui.ui.components.DownloadAskHost
import com.music.spotui.ui.components.LoginHelpButton
import com.music.spotui.ui.components.LoginReportLink
import com.music.spotui.ui.components.PipSong
import com.music.spotui.ui.components.PipVideo
import com.music.spotui.ui.components.ProvideWindowSize
import com.music.spotui.ui.components.copyLoginError
import com.music.spotui.ui.look.LookOffer
import com.music.spotui.ui.look.LookStep
import com.music.spotui.ui.look.ProvideLook
import com.music.spotui.ui.screens.AccountChoiceScreen
import com.music.spotui.ui.screens.Entry
import com.music.spotui.ui.screens.Onboarding
import com.music.spotui.ui.screens.SetupScreen
import com.music.spotui.ui.screens.WelcomeScreen
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.SpotuiTheme
import com.music.spotui.ui.tv.TvApp
import kotlinx.coroutines.delay

/** Root Compose tree hosted by [MainActivity]. */
@Composable
internal fun MainActivityContent(
    session: MainActivitySession,
    pip: MainActivityPip,
    tv: Boolean,
    onOrientationConfig: (Configuration) -> Unit,
) {
    SpotuiTheme {
        ProvideLook {
            ProvideWindowSize {
                val orientation = OrientationPref.mode
                // Re-checked when the window changes (unfolded, moved to DeX, split screen).
                val config = LocalConfiguration.current
                LaunchedEffect(orientation, config.smallestScreenWidthDp, config.screenLayout) {
                    onOrientationConfig(config)
                }
                Box(Modifier.fillMaxSize()) {
                    // The music account first, Spotify's sign-in only when Spotify is the one chosen.
                    val entry = Onboarding.entry(
                        session.signedIn,
                        session.accountChosen,
                        AccountProviderPref.id,
                        session.setupNeeded,
                        session.connecting,
                        session.choosingAccount,
                        tv,
                    )
                    when {
                        session.showLook -> LookStep(onNext = session::onLookComplete)
                        entry == Entry.SETUP -> SetupScreen(onDone = session::onSetupDone)
                        entry == Entry.APP -> if (tv) TvApp() else App()
                        entry == Entry.CONNECTING -> ConnectingScreen()
                        entry == Entry.ACCOUNT -> AccountChoiceScreen(
                            onBack = session::onAccountBack,
                            onDone = session::onAccountDone,
                        )
                        else -> WelcomeScreen(onLogin = session::onWelcomeLogin)
                    }
                    // The sign-in page opening (never a white page) or not coming (an error with Try again):
                    // over whatever is under it.
                    if (session.showingLogin) {
                        val load by MyspotiRuntime.host.loginLoad.collectAsState()
                        when {
                            load == LoginLoad.FAILED || session.loginProblem -> LoginProblemScreen(
                                onRetry = { session.onLoginRetry(load) },
                            )
                            load == LoginLoad.LOADING -> ConnectingScreen()
                            // On Spotify's page itself: a way to a diagnostic report (settings are out of reach).
                            else -> LoginHelpButton()
                        }
                    }
                    // Existing users, once, right after the update: the new look, live.
                    if (Onboarding.lookOfferShown(
                            entry,
                            session.showLook,
                            session.showingLogin,
                            pip.inPip,
                            LookPref.offered,
                            tv,
                        )
                    ) {
                        LookOfferOverlay()
                    }
                    // A pass QR code scanned with the camera: confirmation before sending this phone's setup.
                    if (session.signedIn) PassLinkHost()
                    // "Ask each time": the download quality question, above every screen.
                    DownloadAskHost()
                    // An extension about to change the Spotify account waits for the user's yes.
                    ExtensionConfirmHost()
                    // An extension's sign-in page, in a web view of its own.
                    ExtensionAuthHost()
                    // Beta and dev builds only: hold the faint dot to copy the recent logs.
                    if (UpdateChecker.isBeta || BuildConfig.DEBUG) {
                        BetaLogButton(Modifier.align(Alignment.BottomEnd))
                    }
                    // Picture-in-picture: the clip or song card alone, over the app (which stays composed underneath).
                    if (pip.inPip) {
                        if (pip.pipSong) PipSong() else PipVideo()
                    }
                }
            }
        }
    }
}

@Composable
private fun LookOfferOverlay() {
    val context = LocalContext.current
    if (LookPref.look == Look.IMMERSIVE) {
        LaunchedEffect(Unit) {
            LookPref.setOffered(context)
        }
    } else {
        val close = { look: Look ->
            LookPref.set(context, look)
            LookPref.setOffered(context)
        }
        val keep = { close(Look.CLASSIC) }
        Dialog(
            onDismissRequest = keep,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            LookStep(
                onNext = { close(Look.IMMERSIVE) },
                offer = LookOffer(onKeep = keep),
            )
        }
    }
}

/** Shown between Spotify's login page and the first screen. */
@Composable
private fun ConnectingScreen() {
    Box(
        Modifier.fillMaxSize().background(AppBackground),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(color = AppAccent)
        // Reported: a loading that never ends after sign-in. Past a long wait, surface a report link.
        var long by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            delay(LONG_CONNECT_MS)
            long = true
        }
        if (long) {
            LoginReportLink(Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(bottom = 24.dp))
        }
    }
}

/** The sign-in page did not come (or the player did not start after it): what happened, and a way to retry. */
@Composable
private fun LoginProblemScreen(onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(AppBackground).systemBarsPadding().padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.login_failed_title),
            color = AppText,
            fontFamily = AppSans,
            fontWeight = FontWeight.Bold,
            fontSize = 20.sp,
            textAlign = TextAlign.Center,
        )
        Text(
            stringResource(R.string.login_failed_detail),
            color = AppText.copy(alpha = 0.6f),
            fontFamily = AppSans,
            fontSize = 15.sp,
            lineHeight = 21.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 10.dp, bottom = 28.dp),
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .clip(RoundedCornerShape(50))
                .background(AppAccent)
                .clickable(onClick = onRetry),
        ) {
            Text(
                stringResource(R.string.retry_button),
                color = Color.Black,
                fontFamily = AppSans,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp,
            )
        }
        val errorContext = LocalContext.current
        Text(
            LoginErrorDetails.summary(),
            color = AppText,
            modifier = Modifier.padding(top = 12.dp),
        )
        TextButton(onClick = { copyLoginError(errorContext) }) {
            Text(stringResource(R.string.login_copy_error))
        }
        LoginReportLink(Modifier.padding(top = 12.dp))
    }
}

private const val LONG_CONNECT_MS = 12_000L
