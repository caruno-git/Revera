/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.focus.onFocusChanged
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraBrandLogo
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraHoverLift
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetAddress

internal val WelcomeCardShape = RoundedCornerShape(10.dp)
internal val WelcomeButtonShape = RoundedCornerShape(8.dp)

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
    var qrExpanded by remember { mutableStateOf(authState is DesktopAuthState.AwaitingPassQr) }
    var qrStarting by remember { mutableStateOf(false) }
    var qrInviteUri by remember { mutableStateOf<String?>(null) }
    var qrError by remember { mutableStateOf<String?>(null) }
    var uriCopied by remember { mutableStateOf(false) }
    var browserLoginExpanded by remember { mutableStateOf(false) }
    var browserCookieInput by remember { mutableStateOf("") }
    var browserHelperUrl by remember { mutableStateOf<String?>(null) }
    var browserLoginError by remember { mutableStateOf<String?>(null) }
    var browserImporting by remember { mutableStateOf(false) }

    // Staggered entrance matching mobile WelcomeScreen.kt (logo -> headline -> actions).
    val parts = remember(palette.liteGpuMode) { List(3) { Animatable(if (palette.liteGpuMode) 1f else 0f) } }
    LaunchedEffect(palette.liteGpuMode) {
        if (palette.liteGpuMode) {
            parts.forEach { it.snapTo(1f) }
        } else {
            parts.forEachIndexed { idx, anim ->
                launch {
                    anim.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = 420,
                            delayMillis = 60 + idx * 90,
                            easing = FastOutSlowInEasing,
                        ),
                    )
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        try {
            services.auth.discoverBrowsers()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.warn("DesktopWelcome", "Browser discovery failed: ${e.message}", e)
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
        if (currentAuth !is DesktopAuthState.Connected) {
            pendingCompletion = true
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
            onComplete()
        }
    }

    LaunchedEffect(uriCopied) {
        if (uriCopied) {
            delay(2_200L)
            uriCopied = false
        }
    }

    val startSpotifySignIn: () -> Unit = {
        pendingCompletion = true
        browserLoginError = null
        scope.launch {
            try {
                services.auth.signInSpotify(interactive = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                services.logger.warn("DesktopWelcome", "Spotify sign-in failed: ${e.message}", e)
            }
        }
    }

    val startYouTubeSignIn: () -> Unit = {
        pendingCompletion = true
        browserLoginError = null
        scope.launch {
            try {
                services.auth.signInYouTubeMusic(interactive = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                services.logger.warn("DesktopWelcome", "YouTube Music sign-in failed: ${e.message}", e)
            }
        }
    }

    val continueWithoutAccount: () -> Unit = {
        pendingCompletion = false
        scope.launch {
            try {
                services.auth.stopBrowserSessionHelper()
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

    val submitBrowserCookies: (String) -> Unit = { raw ->
        browserLoginError = null
        browserImporting = true
        pendingCompletion = true
        scope.launch {
            try {
                val result = services.auth.importSpotifySessionCookies(raw)
                if (result is DesktopAuthState.Error) {
                    browserLoginError = strings.t("welcome.browser_invalid")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                browserLoginError = e.message?.ifBlank { null } ?: strings.t("welcome.browser_invalid")
            } finally {
                browserImporting = false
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
                if (uri.isBlank()) {
                    qrError = "Pairing listener returned an empty invite URI."
                } else {
                    qrInviteUri = uri
                }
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
            modifier = Modifier
                .weight(0.46f)
                .fillMaxHeight(),
        )

        Box(
            modifier = Modifier
                .weight(0.54f)
                .fillMaxHeight()
                .background(palette.page),
        ) {
            if (canDismiss) {
                WelcomeDismissButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(20.dp),
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 44.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 468.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.welcomeEntrance(0),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DesktopReveraBrandLogo(
                            accent = palette.accent,
                            modifier = Modifier.size(40.dp),
                        )
                        Text(
                            text = "Revera",
                            color = palette.textPrimary,
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.6).sp,
                        )
                    }

                    WelcomeRotatingHeadline(
                        liteGpuMode = palette.liteGpuMode,
                        modifier = Modifier.welcomeEntrance(1),
                    )

                    AuthProgressBanner(
                        authState = authState,
                        onRetry = { mode ->
                            when (mode) {
                                DesktopAccountMode.SPOTIFY -> startSpotifySignIn()
                                DesktopAccountMode.YTMUSIC -> startYouTubeSignIn()
                                DesktopAccountMode.NONE -> continueWithoutAccount()
                            }
                        },
                        onContinue = onComplete,
                        onSignOut = {
                            scope.launch {
                                try {
                                    services.auth.signOut()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    services.logger.warn("DesktopWelcome", "Sign-out failed: ${e.message}", e)
                                }
                            }
                        },
                    )

                    Column(
                        modifier = Modifier.welcomeEntrance(2),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        WelcomeBrowserSignInSection(
                            expanded = browserLoginExpanded,
                            cookieInput = browserCookieInput,
                            helperUrl = browserHelperUrl,
                            errorMessage = browserLoginError,
                            connecting = browserImporting,
                            onToggleExpand = {
                                browserLoginExpanded = !browserLoginExpanded
                                browserLoginError = null
                                if (!browserLoginExpanded) {
                                    browserHelperUrl = null
                                    scope.launch { services.auth.stopBrowserSessionHelper() }
                                }
                            },
                            onCookieInputChange = {
                                browserCookieInput = it
                                browserLoginError = null
                            },
                            onOpenSpotifyInBrowser = {
                                scope.launch(Dispatchers.IO) { services.auth.openSystemBrowserSpotifyLogin() }
                            },
                            onOpenLocalHelper = {
                                pendingCompletion = true
                                browserLoginError = null
                                scope.launch {
                                    val url = services.auth.startBrowserSessionHelper()
                                    if (url.isNotBlank()) browserHelperUrl = url
                                }
                            },
                            onPasteAndConnect = {
                                val pasted = readDesktopClipboardText().trim()
                                if (pasted.isEmpty()) {
                                    browserLoginError = strings.t("welcome.browser_invalid")
                                } else {
                                    browserCookieInput = pasted
                                    submitBrowserCookies(pasted)
                                }
                            },
                            onConnectSession = { submitBrowserCookies(browserCookieInput) },
                        )
                        ProviderActionButton(
                            title = strings.t("welcome.builtin_btn"),
                            subtitle = strings.t("welcome.builtin_sub"),
                            icon = DesktopReveraIcons.Playlists,
                            emphasized = true,
                            outlined = false,
                            enabled = true,
                            onClick = startSpotifySignIn,
                        )
                        ProviderActionButton(
                            title = strings.t("welcome.ytm_btn"),
                            subtitle = strings.t("welcome.ytm_sub"),
                            icon = DesktopReveraIcons.Play,
                            emphasized = false,
                            outlined = false,
                            enabled = true,
                            onClick = startYouTubeSignIn,
                        )
                        ProviderActionButton(
                            title = strings.t("welcome.local_btn"),
                            subtitle = strings.t("welcome.local_sub"),
                            icon = DesktopReveraIcons.LocalFiles,
                            emphasized = false,
                            outlined = true,
                            enabled = true,
                            onClick = continueWithoutAccount,
                        )
                        PhoneQrSection(
                            expanded = qrExpanded,
                            starting = qrStarting,
                            authState = authState,
                            inviteUri = qrInviteUri,
                            errorMessage = qrError,
                            copied = uriCopied,
                            onToggleExpand = {
                                if (qrExpanded) cancelQrReceive() else startQrReceive()
                            },
                            onRetry = startQrReceive,
                            onCancel = cancelQrReceive,
                            onCopyUri = { uri ->
                                if (copyTextToDesktopClipboard(uri)) {
                                    uriCopied = true
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomeDismissButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .clip(WelcomeButtonShape)
            .background(if (hovered) palette.surfaceHover else palette.surface)
            .border(if (focused) 1.5.dp else 1.dp, if (focused) palette.accent else palette.border, WelcomeButtonShape)
            .hoverable(interactionSource)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = strings.t("welcome.back_to_app") }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.95f, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(DesktopReveraIcons.Close, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(16.dp))
        Text(strings.t("welcome.back_to_app"), color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ProviderActionButton(
    title: String,
    subtitle: String,
    icon: ImageVector,
    emphasized: Boolean,
    outlined: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

    val background = when {
        emphasized -> if (hovered && enabled) palette.accent.copy(alpha = 0.90f) else palette.accent
        outlined -> if (hovered && enabled) palette.surfaceRaised else Color.Transparent
        else -> if (hovered && enabled) palette.surfaceHover else palette.surfaceRaised
    }.let { if (enabled) it else it.copy(alpha = 0.55f) }

    val borderColor = when {
        focused && enabled -> if (emphasized) Color.White else palette.accent
        emphasized -> Color.Transparent
        hovered && enabled -> palette.textSecondary.copy(alpha = 0.55f)
        else -> palette.border
    }

    val titleColor = if (emphasized) palette.onAccent else palette.textPrimary
    val subtitleColor = if (emphasized) palette.onAccent.copy(alpha = 0.92f) else palette.textSecondary
    val cardSurface = Modifier.clip(WelcomeCardShape).background(background)
        .border(if (focused && enabled) 2.dp else 1.dp, borderColor, WelcomeCardShape)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .reveraHoverLift(hovered = hovered && enabled, hoverScale = 1.012f, liteGpuMode = palette.liteGpuMode)
            .then(cardSurface)
            .hoverable(interactionSource)
            .onFocusChanged { focused = it.isFocused }
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .reveraPressable(pressedScale = 0.97f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = titleColor, modifier = Modifier.size(20.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = titleColor, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(2.dp))
            Text(text = subtitle, color = subtitleColor, fontSize = 12.sp, lineHeight = 16.sp)
        }
    }
}

private fun resolveDesktopHostName(): String = try {
    InetAddress.getLocalHost().hostName?.takeIf { it.isNotBlank() } ?: "Revera Desktop"
} catch (_: Exception) {
    "Revera Desktop"
}
