/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.host.DesktopBrowserSessionHelper
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraStandardEasing
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import java.net.InetAddress

@Composable
internal fun WelcomeAuthPanels(
    authState: DesktopAuthState,
    qrExpanded: Boolean,
    qrStarting: Boolean,
    qrInviteUri: String?,
    qrError: String?,
    uriCopied: Boolean,
    pasteMode: DesktopAccountMode?,
    cookieInput: String,
    cookieImporting: Boolean,
    cookieError: String?,
    tvCodeCopied: Boolean,
    onCopyTvCode: (String) -> Unit,
    onCancelTvSignIn: () -> Unit,
    onCancelDesktopSignIn: () -> Unit = {},
    onCookieChange: (String) -> Unit,
    onSubmitCookies: () -> Unit,
    onOpenBrowserHelper: (DesktopAccountMode) -> Unit,
    onDismissPaste: () -> Unit,
    onStartQrReceive: () -> Unit,
    onCancelQrReceive: () -> Unit,
    onCopyQrUri: (String) -> Unit,
) {
    val liteGpu = LocalReveraPalette.current.liteGpuMode
    val tvPairState = authState as? DesktopAuthState.AwaitingSpotifyTvPair
    val desktopAuthState = authState as? DesktopAuthState.AwaitingSpotifyDesktopAuth
    val expandSpec = if (liteGpu) {
        EnterTransition.None
    } else {
        expandVertically(tween(220, easing = ReveraEaseOut)) + fadeIn(tween(180, easing = ReveraEaseOut))
    }
    val collapseSpec = if (liteGpu) {
        ExitTransition.None
    } else {
        shrinkVertically(tween(160, easing = ReveraStandardEasing)) + fadeOut(tween(130, easing = ReveraStandardEasing))
    }

    AnimatedVisibility(
        visible = tvPairState != null && !qrExpanded,
        enter = expandSpec,
        exit = collapseSpec,
    ) {
        tvPairState?.let { pair ->
            WelcomeSpotifyTvPairCard(
                userCode = pair.userCode,
                verificationUrl = pair.verificationUrl,
                forFreeTvPlayback = pair.forFreeTvPlayback,
                codeCopied = tvCodeCopied,
                onOpenPairUrl = { DesktopBrowserSessionHelper.openSystemBrowser(pair.verificationUrl) },
                onCopyCode = { onCopyTvCode(pair.userCode) },
                onCancel = onCancelTvSignIn,
            )
        }
    }

    AnimatedVisibility(
        visible = desktopAuthState != null && !qrExpanded,
        enter = expandSpec,
        exit = collapseSpec,
    ) {
        desktopAuthState?.let { pending ->
            WelcomeSpotifyDesktopAuthCard(
                authUrl = pending.authUrl,
                onOpenAuthUrl = { DesktopBrowserSessionHelper.openSystemBrowser(pending.authUrl) },
                onCancel = onCancelDesktopSignIn,
            )
        }
    }

    AnimatedVisibility(
        visible = pasteMode != null && tvPairState == null && desktopAuthState == null && !qrExpanded,
        enter = expandSpec,
        exit = collapseSpec,
    ) {
        val activePasteMode = pasteMode ?: DesktopAccountMode.SPOTIFY
        WelcomeSessionPasteSection(
            mode = activePasteMode,
            cookieText = cookieInput,
            busy = cookieImporting,
            errorMessage = cookieError,
            onCookieChange = onCookieChange,
            onSubmit = onSubmitCookies,
            onOpenHelper = { onOpenBrowserHelper(activePasteMode) },
            onDismiss = onDismissPaste,
        )
    }

    AnimatedVisibility(
        visible = qrExpanded,
        enter = expandSpec,
        exit = collapseSpec,
    ) {
        PhoneQrSection(
            expanded = true,
            starting = qrStarting,
            authState = authState,
            inviteUri = qrInviteUri,
            errorMessage = qrError,
            copied = uriCopied,
            onToggleExpand = onCancelQrReceive,
            onRetry = onStartQrReceive,
            onCancel = onCancelQrReceive,
            onCopyUri = onCopyQrUri,
        )
    }
}

internal fun DesktopAuthState.isSpotifyFlow(): Boolean = when (this) {
    is DesktopAuthState.LaunchingBrowser -> mode == DesktopAccountMode.SPOTIFY
    is DesktopAuthState.AwaitingLogin -> mode == DesktopAccountMode.SPOTIFY
    is DesktopAuthState.AwaitingSpotifyTvPair,
    is DesktopAuthState.AwaitingSpotifyDesktopAuth,
    -> true
    else -> true
}

@Composable
internal fun WelcomeStatusLine(authState: DesktopAuthState, waitingForWindow: Boolean, onRetry: () -> Unit) {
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
internal fun WelcomeBigButton(
    label: String,
    icon: ImageVector,
    primary: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    val bg = when {
        primary && hovered -> palette.accent.copy(alpha = 0.88f)
        primary -> palette.accent
        hovered -> palette.surfaceHover
        else -> palette.surface
    }
    val fg = if (primary) palette.onAccent else palette.textPrimary
    val borderMod = when {
        showFocus -> Modifier.border(2.dp, if (primary) Color.White else palette.accent, WelcomeButtonShape)
        !primary -> Modifier.border(1.dp, palette.border, WelcomeButtonShape)
        else -> Modifier
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(WelcomeButtonShape)
            .background(bg)
            .then(borderMod)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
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
internal fun WelcomeTextLink(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    Text(
        text = label,
        color = if (hovered || showFocus) palette.textPrimary else palette.textSecondary,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier
            .clip(WelcomeButtonShape)
            .then(if (showFocus) Modifier.border(2.dp, palette.accent, WelcomeButtonShape) else Modifier)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
    )
}

internal fun raiseReveraWindow() {
    java.awt.Window.getWindows().filter { it.isShowing }.forEach { window ->
        (window as? java.awt.Frame)?.let { frame -> if (frame.state == java.awt.Frame.ICONIFIED) frame.state = java.awt.Frame.NORMAL }
        window.isAlwaysOnTop = true
        window.toFront()
        window.isAlwaysOnTop = false
        window.requestFocus()
    }
}

internal fun resolveDesktopHostName(): String = try {
    InetAddress.getLocalHost().hostName?.takeIf { it.isNotBlank() } ?: "Revera Desktop"
} catch (_: Exception) {
    "Revera Desktop"
}
