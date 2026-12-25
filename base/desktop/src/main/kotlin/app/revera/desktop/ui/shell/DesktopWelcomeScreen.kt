/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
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
import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopReveraBrandLogo
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraHoverLift
import app.revera.desktop.ui.look.reveraLiquidGlass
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
    val scope = rememberCoroutineScope()
    val settings by services.settings.settings.collectAsState()
    val authState by services.auth.state.collectAsState()
    val detectedBrowsers by services.auth.detectedBrowsers.collectAsState()

    var browserScanCompleted by remember { mutableStateOf(false) }
    var pendingCompletion by remember { mutableStateOf(false) }
    var qrExpanded by remember { mutableStateOf(authState is DesktopAuthState.AwaitingPassQr) }
    var qrStarting by remember { mutableStateOf(false) }
    var qrInviteUri by remember { mutableStateOf<String?>(null) }
    var qrError by remember { mutableStateOf<String?>(null) }
    var uriCopied by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        try {
            services.auth.discoverBrowsers()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.warn("DesktopWelcome", "Browser discovery failed: ${e.message}", e)
        } finally {
            browserScanCompleted = true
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
        scope.launch {
            try {
                services.auth.signInSpotify(interactive = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pendingCompletion = false
                services.logger.warn("DesktopWelcome", "Spotify sign-in failed: ${e.message}", e)
            }
        }
    }

    val startYouTubeSignIn: () -> Unit = {
        pendingCompletion = true
        scope.launch {
            try {
                services.auth.signInYouTubeMusic(interactive = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pendingCompletion = false
                services.logger.warn("DesktopWelcome", "YouTube Music sign-in failed: ${e.message}", e)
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
                if (uri.isBlank()) {
                    qrError = "Pairing listener returned an empty invite URI."
                    pendingCompletion = false
                } else {
                    qrInviteUri = uri
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                qrError = e.message?.ifBlank { null } ?: "Unable to start phone QR pairing."
                pendingCompletion = false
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
        pendingCompletion = false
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

    val authBusy = authState is DesktopAuthState.LaunchingBrowser ||
        authState is DesktopAuthState.AwaitingLogin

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
            liteGpuMode = settings.liteGpuMode,
            pageColor = palette.page,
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
                    .padding(horizontal = 44.dp, vertical = 36.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 460.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DesktopReveraBrandLogo(
                            accent = palette.accent,
                            modifier = Modifier.size(42.dp),
                        )
                        Text(
                            text = "Revera",
                            color = palette.textPrimary,
                            fontSize = 30.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.6).sp,
                        )
                    }

                    Text(
                        text = "Desktop music player for Spotify, YouTube Music, local audio folders, and extensions.",
                        color = palette.textSecondary,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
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

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ProviderActionButton(
                            title = "Sign in with Spotify",
                            subtitle = "Opens an isolated Chromium session for your library, playlists, and devices.",
                            icon = Icons.Rounded.MusicNote,
                            emphasized = true,
                            outlined = false,
                            enabled = !authBusy,
                            onClick = startSpotifySignIn,
                        )
                        ProviderActionButton(
                            title = "Sign in with YouTube Music",
                            subtitle = "Opens an isolated Chromium session for YouTube Music playback and mixes.",
                            icon = DesktopReveraIcons.Play,
                            emphasized = false,
                            outlined = false,
                            enabled = !authBusy,
                            onClick = startYouTubeSignIn,
                        )
                        ProviderActionButton(
                            title = "Continue without Account",
                            subtitle = "Play local audio folders and installed extensions with no cloud sign-in.",
                            icon = DesktopReveraIcons.LocalFiles,
                            emphasized = false,
                            outlined = true,
                            enabled = !authBusy,
                            onClick = continueWithoutAccount,
                        )
                    }

                    DetectedBrowserNote(
                        browsers = detectedBrowsers,
                        scanCompleted = browserScanCompleted,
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

@Composable
private fun WelcomeDismissButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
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
            .semantics { contentDescription = "Back to app" }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Rounded.Close, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(16.dp))
        Text("Back to App", color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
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
    val cardSurface = if (palette.isImmersive && !emphasized) {
        Modifier.reveraLiquidGlass(
            shape = WelcomeCardShape,
            tint = if (outlined) palette.glassFill.copy(alpha = 0.35f) else palette.glassFill,
            hovered = hovered && enabled,
            liteGpuMode = palette.liteGpuMode,
        )
    } else {
        Modifier.clip(WelcomeCardShape).background(background)
            .border(if (focused && enabled) 2.dp else 1.dp, borderColor, WelcomeCardShape)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .reveraHoverLift(hovered = hovered && enabled, hoverScale = 1.012f, liteGpuMode = palette.liteGpuMode)
            .then(cardSurface)
            .then(if (focused && enabled && palette.isImmersive && !emphasized) Modifier.border(2.dp, palette.accent, WelcomeCardShape) else Modifier)
            .hoverable(interactionSource)
            .onFocusChanged { focused = it.isFocused }
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .reveraPressable(pressedScale = 0.97f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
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

@Composable
private fun DetectedBrowserNote(browsers: List<DesktopBrowserInfo>, scanCompleted: Boolean) {
    val palette = LocalReveraPalette.current
    val text = when {
        browsers.isNotEmpty() -> {
            val primary = browsers.first().name
            if (browsers.size > 1) "Detected browser: $primary (+${browsers.size - 1} more)" else "Detected browser: $primary"
        }

        scanCompleted -> "No Chromium browser found automatically. Set a custom path in Settings or pair from phone."
        else -> "Checking installed Chromium browsers..."
    }
    Text(text = text, color = palette.textMuted, fontSize = 12.sp, lineHeight = 16.sp)
}

private fun resolveDesktopHostName(): String = try {
    InetAddress.getLocalHost().hostName?.takeIf { it.isNotBlank() } ?: "Revera Desktop"
} catch (_: Exception) {
    "Revera Desktop"
}
