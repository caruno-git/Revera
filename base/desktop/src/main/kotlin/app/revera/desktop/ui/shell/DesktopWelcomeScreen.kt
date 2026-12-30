/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.copyToDesktopClipboard
import app.revera.desktop.ui.look.DesktopReveraBrandLogo
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraEaseOut
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val WelcomePanelShape = RoundedCornerShape(14.dp)
internal val WelcomeCardShape = RoundedCornerShape(12.dp)
internal val WelcomeButtonShape = RoundedCornerShape(12.dp)

/**
 * One-button sign-in: the user presses "Sign in with Spotify", logs in inside the window that
 * opens, and Revera picks the session up by itself. Secondary methods expand smoothly below.
 */
@Composable
fun DesktopWelcomeScreen(
    services: DesktopAppServices,
    onComplete: () -> Unit,
    canDismiss: Boolean = false,
    onDismiss: () -> Unit = onComplete,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val authState by services.auth.state.collectAsState()

    val initiallyConnected = remember { authState is DesktopAuthState.Connected }
    var pendingCompletion by remember { mutableStateOf(!initiallyConnected) }
    var signInStarted by remember { mutableStateOf(false) }
    var qrExpanded by remember { mutableStateOf(authState is DesktopAuthState.AwaitingPassQr) }
    var qrStarting by remember { mutableStateOf(false) }
    var qrInviteUri by remember { mutableStateOf<String?>(null) }
    var qrError by remember { mutableStateOf<String?>(null) }
    var uriCopied by remember { mutableStateOf(false) }
    var pasteMode by remember { mutableStateOf<DesktopAccountMode?>(null) }
    var cookieInput by remember { mutableStateOf("") }
    var cookieImporting by remember { mutableStateOf(false) }
    var cookieError by remember { mutableStateOf<String?>(null) }
    var useSpotifyTv by remember { mutableStateOf(services.settings.current().slimChromiumSpotifyAudio) }
    var tvCodeCopied by remember { mutableStateOf(false) }

    val genericSessionError = if (strings.isRussian) {
        "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043F\u043E\u0434\u043A\u043B\u044E\u0447\u0438\u0442\u044C \u0441\u0435\u0441\u0441\u0438\u044E. \u041F\u0440\u043E\u0432\u0435\u0440\u044C\u0442\u0435 \u0434\u0430\u043D\u043D\u044B\u0435 \u0438 \u043F\u043E\u043F\u0440\u043E\u0431\u0443\u0439\u0442\u0435 \u0441\u043D\u043E\u0432\u0430."
    } else {
        "Could not connect this session. Check the details and try again."
    }
    val genericQrError = if (strings.isRussian) {
        "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0437\u0430\u043F\u0443\u0441\u0442\u0438\u0442\u044C \u043F\u043E\u0434\u043A\u043B\u044E\u0447\u0435\u043D\u0438\u0435 \u0441 \u0442\u0435\u043B\u0435\u0444\u043E\u043D\u0430."
    } else {
        "Could not start phone pairing right now."
    }

    val parts = remember(palette.liteGpuMode) { List(3) { Animatable(if (palette.liteGpuMode) 1f else 0f) } }
    LaunchedEffect(palette.liteGpuMode) {
        if (palette.liteGpuMode) {
            parts.forEach { it.snapTo(1f) }
        } else {
            parts.forEachIndexed { idx, anim ->
                launch {
                    anim.animateTo(1f, tween(durationMillis = 380, delayMillis = 50 + idx * 80, easing = ReveraEaseOut))
                }
            }
        }
    }

    LaunchedEffect(authState) {
        val currentAuth = authState
        if (currentAuth is DesktopAuthState.AwaitingPassQr) {
            qrExpanded = true
            qrInviteUri = currentAuth.inviteUri
            qrStarting = false
            qrError = null
        }
        if (currentAuth is DesktopAuthState.AwaitingLogin) {
            pasteMode = currentAuth.mode
            cookieImporting = false
        }
        if (currentAuth !is DesktopAuthState.Connected) pendingCompletion = true
        if (currentAuth is DesktopAuthState.SignedOut || currentAuth is DesktopAuthState.Error) {
            signInStarted = false
            cookieImporting = false
            if (currentAuth is DesktopAuthState.Error) {
                cookieError = strings.t("welcome.signin_failed")
            }
        }
    }

    LaunchedEffect(pendingCompletion, authState) {
        if (pendingCompletion && authState is DesktopAuthState.Connected) {
            pendingCompletion = false
            try {
                services.settings.update { it.copy(onboardingCompleted = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                services.logger.warn("DesktopWelcome", "Failed to save onboarding state: ${e.message}", e)
            }
            raiseReveraWindow()
            onComplete()
        }
    }

    LaunchedEffect(uriCopied) {
        if (uriCopied) {
            delay(2_200L)
            uriCopied = false
        }
    }
    LaunchedEffect(tvCodeCopied) {
        if (tvCodeCopied) {
            delay(2_200L)
            tvCodeCopied = false
        }
    }

    fun launchSignIn(label: String, block: suspend () -> Unit) {
        pendingCompletion = true
        signInStarted = true
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                services.logger.warn("DesktopWelcome", "$label sign-in failed: ${e.message}", e)
            }
        }
    }

    val startSpotifySignIn: () -> Unit = {
        pasteMode = null
        qrExpanded = false
        cookieError = null
        val chosenTv = useSpotifyTv
        launchSignIn("Spotify") {
            if (chosenTv) {
                services.auth.signInSpotifyTv(freshLogin = true, enableTvPlayback = true)
            } else {
                services.auth.signInSpotifyDesktop(freshLogin = true)
            }
        }
    }
    val toggleSpotifyManualCookie: () -> Unit = {
        qrExpanded = false
        cookieError = null
        pasteMode = if (pasteMode == DesktopAccountMode.SPOTIFY) null else DesktopAccountMode.SPOTIFY
    }
    val startYouTubeSignIn: () -> Unit = {
        qrExpanded = false
        pasteMode = DesktopAccountMode.YTMUSIC
        cookieError = null
        launchSignIn("YouTube Music") { services.auth.signInYouTubeMusic(interactive = true, freshLogin = true) }
    }
    val submitPastedCookies: () -> Unit = {
        val targetMode = pasteMode ?: DesktopAccountMode.SPOTIFY
        cookieImporting = true
        cookieError = null
        pendingCompletion = true
        scope.launch {
            try {
                val res = if (targetMode == DesktopAccountMode.YTMUSIC) {
                    services.auth.importYouTubeMusicSessionCookies(cookieInput)
                } else {
                    services.settings.update { it.copy(slimChromiumSpotifyAudio = useSpotifyTv) }
                    services.auth.importSpotifySessionCookies(cookieInput)
                }
                if (res is DesktopAuthState.Error) {
                    services.logger.warn("DesktopWelcome", "Session cookie import returned error: ${res.message}")
                    cookieError = genericSessionError
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                services.logger.warn("DesktopWelcome", "Session cookie import failed: ${e.message}", e)
                cookieError = genericSessionError
            } finally {
                cookieImporting = false
            }
        }
    }

    val continueWithoutAccount: () -> Unit = {
        pendingCompletion = false
        scope.launch {
            try {
                services.auth.useNoAccountMode()
                services.settings.update { it.copy(onboardingCompleted = true) }
                onComplete()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                services.logger.warn("DesktopWelcome", "Offline mode setup failed: ${e.message}", e)
            }
        }
    }

    val startQrReceive: () -> Unit = {
        pasteMode = null
        qrExpanded = true
        qrStarting = true
        qrError = null
        pendingCompletion = true
        scope.launch {
            try {
                val deviceName = withContext(Dispatchers.IO) { resolveDesktopHostName() }
                val uri = services.auth.startPassQrReceive(deviceName)
                if (uri.isBlank()) {
                    qrError = genericQrError
                } else {
                    qrInviteUri = uri
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                qrError = genericQrError
                services.logger.warn("DesktopWelcome", "Pass QR start failed: ${e.message}", e)
            } finally {
                qrStarting = false
            }
        }
    }

    val cancelQrReceive: () -> Unit = {
        qrExpanded = false
        qrStarting = false
        qrInviteUri = null
        qrError = null
        scope.launch {
            try {
                services.auth.cancelPassQrReceive()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                services.logger.warn("DesktopWelcome", "Pass QR cancel failed: ${e.message}", e)
            }
        }
    }

    fun Modifier.welcomeEntrance(idx: Int): Modifier = graphicsLayer {
        val p = parts[idx].value
        alpha = p
        translationY = if (palette.liteGpuMode) 0f else (1f - p) * 16.dp.toPx()
    }

    val waitingForWindow = signInStarted &&
        (authState is DesktopAuthState.LaunchingBrowser ||
            authState is DesktopAuthState.AwaitingLogin ||
            authState is DesktopAuthState.AwaitingSpotifyTvPair ||
            authState is DesktopAuthState.AwaitingSpotifyDesktopAuth)
    val browserOptionLabel = if (strings.isRussian) {
        "\u0427\u0435\u0440\u0435\u0437 \u0431\u0440\u0430\u0443\u0437\u0435\u0440"
    } else {
        "Browser & Cookie"
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(palette.page)
            .onPreviewKeyEvent { keyEvent ->
                if (canDismiss && keyEvent.type == KeyEventType.KeyDown && keyEvent.key == Key.Escape) {
                    onDismiss()
                    true
                } else {
                    false
                }
            },
    ) {
        val showCoverWall = maxWidth >= 840.dp
        val horizontalPadding = if (showCoverWall) 48.dp else 24.dp

        Row(modifier = Modifier.fillMaxSize()) {
            if (showCoverWall) {
                DesktopWelcomeCoverWall(
                    liteGpuMode = palette.liteGpuMode,
                    pageColor = palette.page,
                    services = services,
                    modifier = Modifier.weight(0.5f).fillMaxHeight(),
                )
            }

            Box(
                modifier = Modifier
                    .weight(if (showCoverWall) 0.5f else 1f)
                    .fillMaxHeight()
                    .background(palette.page),
            ) {
                if (canDismiss) {
                    WelcomeTextLink(
                        label = strings.t("welcome.back_to_app"),
                        onClick = onDismiss,
                        modifier = Modifier.align(Alignment.TopEnd).padding(20.dp),
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = horizontalPadding, vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().widthIn(max = 408.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        DesktopReveraBrandLogo(
                            accent = palette.accent,
                            modifier = Modifier.size(56.dp).welcomeEntrance(0),
                        )
                        Spacer(Modifier.height(18.dp))
                        WelcomeRotatingHeadline(
                            liteGpuMode = palette.liteGpuMode,
                            modifier = Modifier.welcomeEntrance(1),
                        )
                        Spacer(Modifier.height(28.dp))

                        Column(
                            modifier = Modifier.fillMaxWidth().welcomeEntrance(2),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            WelcomeStatusLine(authState = authState, waitingForWindow = waitingForWindow, onRetry = startSpotifySignIn)

                            WelcomeSpotifyPlanSelector(
                                useSpotifyTv = useSpotifyTv,
                                onSelectTv = { useSpotifyTv = it },
                            )

                            WelcomeBigButton(
                                label = strings.t("welcome.spotify_btn"),
                                icon = DesktopReveraIcons.Play,
                                primary = true,
                                busy = waitingForWindow && authState.isSpotifyFlow(),
                                onClick = startSpotifySignIn,
                            )
                            WelcomeBigButton(
                                label = strings.t("welcome.ytm_btn"),
                                icon = DesktopReveraIcons.Radio,
                                primary = false,
                                busy = waitingForWindow && !authState.isSpotifyFlow(),
                                onClick = startYouTubeSignIn,
                            )
                            Spacer(Modifier.height(4.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                WelcomeTextLink(label = strings.t("welcome.offline_link"), onClick = continueWithoutAccount)
                                WelcomeTextLink(
                                    label = strings.t("welcome.phone_link"),
                                    onClick = { if (qrExpanded) cancelQrReceive() else startQrReceive() },
                                )
                                WelcomeTextLink(
                                    label = browserOptionLabel,
                                    onClick = toggleSpotifyManualCookie,
                                )
                            }

                            WelcomeAuthPanels(
                                authState = authState,
                                qrExpanded = qrExpanded,
                                qrStarting = qrStarting,
                                qrInviteUri = qrInviteUri,
                                qrError = qrError,
                                uriCopied = uriCopied,
                                pasteMode = pasteMode,
                                cookieInput = cookieInput,
                                cookieImporting = cookieImporting,
                                cookieError = cookieError,
                                tvCodeCopied = tvCodeCopied,
                                onCopyTvCode = { code -> if (copyToDesktopClipboard(code)) tvCodeCopied = true },
                                onCancelTvSignIn = {
                                    signInStarted = false
                                    scope.launch { services.auth.cancelSpotifyTvSignIn() }
                                },
                                onCancelDesktopSignIn = {
                                    signInStarted = false
                                    scope.launch { services.auth.cancelSpotifyDesktopSignIn() }
                                },
                                onCookieChange = { cookieInput = it; cookieError = null },
                                onSubmitCookies = submitPastedCookies,
                                onOpenBrowserHelper = { activePasteMode ->
                                    scope.launch {
                                        runCatching { services.auth.startBrowserSessionHelper(activePasteMode) }
                                    }
                                },
                                onDismissPaste = {
                                    pasteMode = null
                                    cookieError = null
                                    scope.launch { services.auth.stopBrowserSessionHelper() }
                                },
                                onStartQrReceive = startQrReceive,
                                onCancelQrReceive = cancelQrReceive,
                                onCopyQrUri = { uri -> if (copyToDesktopClipboard(uri)) uriCopied = true },
                            )
                        }
                    }
                }
            }
        }
    }
}
