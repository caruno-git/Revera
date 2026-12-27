/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraBrandLogo
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetAddress

internal val WelcomeCardShape = RoundedCornerShape(4.dp)
internal val WelcomeButtonShape = RoundedCornerShape(4.dp)

/**
 * One-button sign-in: the user presses "Sign in with Spotify", logs in inside the window that
 * opens, and Revera picks the session up by itself. Everything else is a small secondary link.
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

    val parts = remember(palette.liteGpuMode) { List(3) { Animatable(if (palette.liteGpuMode) 1f else 0f) } }
    LaunchedEffect(palette.liteGpuMode) {
        if (palette.liteGpuMode) {
            parts.forEach { it.snapTo(1f) }
        } else {
            parts.forEachIndexed { idx, anim ->
                launch {
                    anim.animateTo(1f, tween(durationMillis = 420, delayMillis = 60 + idx * 90, easing = FastOutSlowInEasing))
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
            if (currentAuth is DesktopAuthState.Error) cookieError = currentAuth.message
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
            services.auth.signInSpotifyTv(freshLogin = true, enableTvPlayback = chosenTv)
        }
    }
    val startSpotifyManualCookie: () -> Unit = {
        qrExpanded = false
        pasteMode = DesktopAccountMode.SPOTIFY
        cookieError = null
    }
    val startYouTubeSignIn: () -> Unit = {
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
                if (res is DesktopAuthState.Error) cookieError = res.message
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                cookieError = e.message ?: "Failed to connect session"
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
        qrExpanded = true
        qrStarting = true
        qrError = null
        pendingCompletion = true
        scope.launch {
            try {
                val deviceName = withContext(Dispatchers.IO) { resolveDesktopHostName() }
                val uri = services.auth.startPassQrReceive(deviceName)
                if (uri.isBlank()) qrError = "Pairing listener returned an empty invite URI." else qrInviteUri = uri
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                qrError = e.message?.ifBlank { null } ?: "Unable to start phone QR pairing."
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
        translationY = if (palette.liteGpuMode) 0f else (1f - p) * 18.dp.toPx()
    }

    val waitingForWindow = signInStarted &&
        (authState is DesktopAuthState.LaunchingBrowser ||
            authState is DesktopAuthState.AwaitingLogin ||
            authState is DesktopAuthState.AwaitingSpotifyTvPair)

    Row(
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
        DesktopWelcomeCoverWall(
            liteGpuMode = palette.liteGpuMode,
            pageColor = palette.page,
            services = services,
            modifier = Modifier.weight(0.5f).fillMaxHeight(),
        )

        Box(modifier = Modifier.weight(0.5f).fillMaxHeight().background(palette.page)) {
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
                    .padding(horizontal = 48.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().widthIn(max = 400.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    DesktopReveraBrandLogo(
                        accent = palette.accent,
                        modifier = Modifier.size(56.dp).welcomeEntrance(0),
                    )
                    Spacer(Modifier.height(20.dp))
                    WelcomeRotatingHeadline(
                        liteGpuMode = palette.liteGpuMode,
                        modifier = Modifier.welcomeEntrance(1),
                    )
                    Spacer(Modifier.height(32.dp))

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
                            label = if (useSpotifyTv) "${strings.t("welcome.spotify_btn")} (TV)" else strings.t("welcome.spotify_btn"),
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
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WelcomeTextLink(label = strings.t("welcome.offline_link"), onClick = continueWithoutAccount)
                            WelcomeTextLink(
                                label = strings.t("welcome.phone_link"),
                                onClick = { if (qrExpanded) cancelQrReceive() else startQrReceive() },
                            )
                            WelcomeTextLink(
                                label = "Cookie",
                                onClick = startSpotifyManualCookie,
                            )
                        }

                        val tvPairState = authState as? DesktopAuthState.AwaitingSpotifyTvPair
                        AnimatedVisibility(
                            visible = tvPairState != null && !qrExpanded,
                            enter = expandVertically(tween(220)) + fadeIn(tween(200)),
                            exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
                        ) {
                            tvPairState?.let { pair ->
                                WelcomeSpotifyTvPairCard(
                                    userCode = pair.userCode,
                                    verificationUrl = pair.verificationUrl,
                                    forFreeTvPlayback = pair.forFreeTvPlayback,
                                    codeCopied = tvCodeCopied,
                                    onOpenPairUrl = {
                                        app.revera.desktop.host.DesktopBrowserSessionHelper.openSystemBrowser(pair.verificationUrl)
                                    },
                                    onCopyCode = { if (copyTextToDesktopClipboard(pair.userCode)) tvCodeCopied = true },
                                    onCancel = {
                                        signInStarted = false
                                        scope.launch { services.auth.cancelSpotifyTvSignIn() }
                                    },
                                )
                            }
                        }

                        AnimatedVisibility(
                            visible = pasteMode != null && tvPairState == null && !qrExpanded,
                            enter = expandVertically(tween(220)) + fadeIn(tween(200)),
                            exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
                        ) {
                            val activePasteMode = pasteMode ?: DesktopAccountMode.SPOTIFY
                            WelcomeSessionPasteSection(
                                mode = activePasteMode,
                                cookieText = cookieInput,
                                busy = cookieImporting,
                                errorMessage = cookieError,
                                onCookieChange = { cookieInput = it; cookieError = null },
                                onSubmit = submitPastedCookies,
                                onOpenHelper = {
                                    scope.launch {
                                        runCatching { services.auth.startBrowserSessionHelper(activePasteMode) }
                                    }
                                },
                                onDismiss = {
                                    pasteMode = null
                                    cookieError = null
                                    scope.launch { services.auth.stopBrowserSessionHelper() }
                                },
                            )
                        }

                        AnimatedVisibility(
                            visible = qrExpanded,
                            enter = expandVertically(tween(220)) + fadeIn(tween(200)),
                            exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
                        ) {
                            PhoneQrSection(
                                expanded = true,
                                starting = qrStarting,
                                authState = authState,
                                inviteUri = qrInviteUri,
                                errorMessage = qrError,
                                copied = uriCopied,
                                onToggleExpand = cancelQrReceive,
                                onRetry = startQrReceive,
                                onCancel = cancelQrReceive,
                                onCopyUri = { uri -> if (copyTextToDesktopClipboard(uri)) uriCopied = true },
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun DesktopAuthState.isSpotifyFlow(): Boolean = when (this) {
    is DesktopAuthState.LaunchingBrowser -> mode == DesktopAccountMode.SPOTIFY
    is DesktopAuthState.AwaitingLogin -> mode == DesktopAccountMode.SPOTIFY
    is DesktopAuthState.AwaitingSpotifyTvPair -> true
    else -> true
}

@Composable
private fun WelcomeStatusLine(authState: DesktopAuthState, waitingForWindow: Boolean, onRetry: () -> Unit) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    when {
        waitingForWindow -> WelcomeNote(text = strings.t("welcome.waiting_login"), color = palette.accent, spinner = true)
        authState is DesktopAuthState.AwaitingLogin -> WelcomeNote(text = strings.t("welcome.session_expired"), color = palette.textSecondary)
        authState is DesktopAuthState.Error -> Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            WelcomeNote(text = strings.t("welcome.signin_failed"), color = palette.destructive)
            WelcomeTextLink(label = strings.t("common.retry"), onClick = onRetry)
        }
        else -> Unit
    }
}

@Composable
private fun WelcomeNote(text: String, color: Color, spinner: Boolean = false) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.padding(bottom = 4.dp),
    ) {
        if (spinner) CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = color)
        Text(text = text, color = color, fontSize = 13.sp, lineHeight = 18.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun WelcomeBigButton(
    label: String,
    icon: ImageVector,
    primary: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg = when {
        primary && hovered -> palette.accent.copy(alpha = 0.88f)
        primary -> palette.accent
        hovered -> Color.White.copy(alpha = 0.08f)
        else -> Color.Transparent
    }
    val fg = if (primary) palette.onAccent else palette.textPrimary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(WelcomeButtonShape)
            .background(bg)
            .then(if (primary) Modifier else Modifier.border(1.dp, Color.White.copy(alpha = 0.28f), WelcomeButtonShape))
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.98f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
    ) {
        if (busy) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = fg)
        } else {
            Icon(imageVector = icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
        }
        Text(text = label, color = fg, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun WelcomeTextLink(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Text(
        text = label,
        color = if (hovered) palette.textPrimary else palette.textSecondary,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier
            .clip(WelcomeButtonShape)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp),
    )
}

private fun raiseReveraWindow() {
    java.awt.Window.getWindows().filter { it.isShowing }.forEach { window ->
        (window as? java.awt.Frame)?.let { frame -> if (frame.state == java.awt.Frame.ICONIFIED) frame.state = java.awt.Frame.NORMAL }
        window.isAlwaysOnTop = true
        window.toFront()
        window.isAlwaysOnTop = false
        window.requestFocus()
    }
}

private fun resolveDesktopHostName(): String = try {
    InetAddress.getLocalHost().hostName?.takeIf { it.isNotBlank() } ?: "Revera Desktop"
} catch (_: Exception) {
    "Revera Desktop"
}
