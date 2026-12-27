/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopLibrespotStatus
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSlimChromiumStatus
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopQrCode
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun DirectSpotifyAudioSettingsGroup(
    settings: DesktopSettings,
    authState: DesktopAuthState,
    librespot: DesktopLibrespotStatus,
    slimChromium: DesktopSlimChromiumStatus,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val isPremiumAccount = (authState as? DesktopAuthState.Connected)?.isPremium == true
    val statusColor = when {
        librespot.isPremiumReady -> palette.accent
        librespot.authorizing -> palette.warning
        !librespot.lastError.isNullOrBlank() -> palette.destructive
        else -> palette.textSecondary
    }
    val badgeLabel = when {
        librespot.isPremiumReady -> "320 kbps Active"
        librespot.authorizing -> "Waiting for browser..."
        !librespot.nativeAvailable -> "Fallback Mode"
        librespot.connected && !librespot.premium -> "Free Account"
        !isPremiumAccount && authState is DesktopAuthState.Connected -> "Free Fallback"
        else -> "Not Linked"
    }
    val statusDescription = when {
        librespot.isPremiumReady ->
            "Streaming Ogg Vorbis 320 kbps directly from Spotify CDN through native 32-bit DSP (no browser)."
        librespot.authorizing ->
            "Approve Spotify access in your browser window to enable direct 320 kbps native streaming."
        !librespot.nativeAvailable ->
            "Native librespot module is unavailable on this build; using built-in YouTube / SoundCloud fallback."
        librespot.connected && !librespot.premium ->
            "Spotify Access Point requires Premium. Playing automatically via built-in YouTube / SoundCloud engine."
        !isPremiumAccount && authState is DesktopAuthState.Connected ->
            "Spotify Free account detected. Playing automatically via extensions and built-in YouTube / SoundCloud engine."
        else ->
            "One-time Spotify Premium link for direct 320 kbps Spotify CDN audio with full 32-bit EQ / Slowed / Reverb (~15 MB RAM)."
    }

    SettingsGroup(
        title = "Direct Spotify Audio (librespot)",
        footer = if (librespot.isPremiumReady && librespot.username.isNotBlank()) {
            "Linked user: ${librespot.username} · Auto-falls back to YouTube / SoundCloud if a track is unavailable"
        } else {
            "Premium: direct Spotify 320 kbps CDN · Free: automatic YouTube / HLS / SoundCloud engine"
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = statusColor, modifier = Modifier.size(18.dp))
                DesktopStatusTag(label = badgeLabel, color = statusColor)
            }
            Text(text = statusDescription, color = palette.textSecondary, fontSize = 12.sp, lineHeight = 17.sp)
            librespot.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                Text(text = err, color = palette.destructive, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (librespot.authorizing) {
                    DesktopSecondaryButton(
                        label = "Cancel",
                        icon = Icons.Rounded.Close,
                        onClick = { scope.launch { services.auth.cancelLibrespotAuth() } },
                    )
                } else if (!librespot.isPremiumReady && librespot.nativeAvailable) {
                    DesktopPrimaryButton(
                        label = "Link Spotify 320 kbps",
                        icon = Icons.Rounded.Bolt,
                        onClick = {
                            scope.launch {
                                val res = services.auth.authorizeLibrespot()
                                if (res.isPremiumReady) {
                                    navigator.showStatus("Direct Spotify 320 kbps linked")
                                } else if (res.connected && !res.premium) {
                                    navigator.showStatus("Free account detected \u2014 using built-in engine")
                                } else {
                                    res.lastError?.takeIf { it.isNotBlank() }?.let { navigator.showStatus(it) }
                                }
                            }
                        },
                    )
                }
                if (librespot.connected || librespot.hasSavedCredentials) {
                    DesktopSecondaryButton(
                        label = "Unlink",
                        icon = Icons.AutoMirrored.Rounded.Logout,
                        destructive = true,
                        onClick = {
                            scope.launch {
                                services.auth.disconnectLibrespot(clearSaved = true)
                                navigator.showStatus("Unlinked direct Spotify audio")
                            }
                        },
                    )
                }
            }
        }
        if (!isPremiumAccount || settings.slimChromiumSpotifyAudio) {
            SettingsRowDivider(insetStart = 16.dp)
            SpotifyTvAudioSettingsRow(
                settings = settings,
                slimChromium = slimChromium,
                services = services,
                navigator = navigator,
                icon = Icons.Rounded.Language,
                inactiveTint = palette.textSecondary,
                disabledDescription = "Play Spotify Free via built-in headless Spotify TV (128 kbps AAC) \u2014 zero visible browser window, no Chrome required.",
                idleDescription = "Waiting for Spotify session or TV pairing\u2026",
                showPairingCodeTag = true,
                usePrimaryPairButton = true,
                cancelLabel = "Cancel",
            )
        }
    }
}

@Composable
internal fun SpotifyTvAudioSettingsRow(
    settings: DesktopSettings,
    slimChromium: DesktopSlimChromiumStatus,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    icon: ImageVector,
    inactiveTint: Color,
    disabledDescription: String,
    idleDescription: String,
    showPairingCodeTag: Boolean,
    usePrimaryPairButton: Boolean,
    cancelLabel: String,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val description = when {
        !settings.slimChromiumSpotifyAudio -> disabledDescription
        slimChromium.ready -> "Active · Spotify TV (128 kbps AAC, headless via ${slimChromium.browserName.ifBlank { "Built-in Engine" }})."
        slimChromium.downloadingRuntime -> "Downloading self-contained Spotify TV engine (${slimChromium.downloadProgressPercent}%)\u2026"
        !slimChromium.pairingCode.isNullOrBlank() -> "Approve code ${slimChromium.pairingCode} at spotify.com/pair in your browser to link Spotify TV."
        slimChromium.starting -> "Starting headless Spotify TV engine\u2026"
        !slimChromium.lastError.isNullOrBlank() -> slimChromium.lastError ?: "Spotify TV engine unavailable"
        else -> idleDescription
    }
    SettingsToggleRow(
        title = "Spotify TV Audio (Free · 128k AAC)",
        description = description,
        icon = icon,
        iconTint = if (slimChromium.ready) palette.accent else inactiveTint,
        checked = settings.slimChromiumSpotifyAudio,
        onCheckedChange = { enabled ->
            scope.launch { services.settings.update { it.copy(slimChromiumSpotifyAudio = enabled) } }
        },
    )
    if (settings.slimChromiumSpotifyAudio && !slimChromium.ready && !slimChromium.starting) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = if (showPairingCodeTag) 14.dp else 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!slimChromium.pairingCode.isNullOrBlank()) {
                if (showPairingCodeTag) {
                    DesktopStatusTag(label = "Code: ${slimChromium.pairingCode}", color = palette.accent)
                }
                DesktopSecondaryButton(
                    label = cancelLabel,
                    icon = Icons.Rounded.Close,
                    onClick = { scope.launch { services.auth.cancelSpotifyTvPairing() } },
                )
            } else {
                val startPairing: () -> Unit = {
                    scope.launch {
                        val st = services.auth.startSpotifyTvPairing()
                        st.pairingCode?.let { navigator.showStatus("Approve Spotify TV code $it in browser") }
                    }
                }
                if (usePrimaryPairButton) {
                    DesktopPrimaryButton(label = "Pair Spotify TV", icon = icon, onClick = startPairing)
                } else {
                    DesktopSecondaryButton(label = "Pair Spotify TV", icon = icon, onClick = startPairing)
                }
            }
        }
    }
}

@Composable
internal fun DirectHttpsSessionImportSection(
    settings: DesktopSettings,
    accountMode: DesktopAccountMode,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    forceExpandAdvanced: Boolean,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val trackCookieFocus = rememberDesktopTextInputFocusCallback()
    var importMode by remember(settings.accountMode, accountMode) {
        mutableStateOf(
            if (accountMode == DesktopAccountMode.YTMUSIC || settings.accountMode == DesktopAccountMode.YTMUSIC) {
                DesktopAccountMode.YTMUSIC
            } else {
                DesktopAccountMode.SPOTIFY
            },
        )
    }
    var cookieInput by remember { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }

    CollapsibleAdvancedSection(
        title = "Direct HTTPS Session Import",
        subtitle = "Zero Chrome dependency · connect Spotify or YouTube Music from any browser",
        forceExpanded = forceExpandAdvanced,
    ) {
        SettingsControlBlock(
            title = "Pure-HTTP Session",
            description = "No Chromium process is launched. Paste a session cookie from Firefox, Edge, Chrome, Brave, or Safari, or open the local helper.",
            icon = Icons.Rounded.Bolt,
            iconTint = palette.accent,
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DesktopFilterChip(
                    label = "Spotify (sp_dc)",
                    selected = importMode == DesktopAccountMode.SPOTIFY,
                    onClick = { importMode = DesktopAccountMode.SPOTIFY },
                )
                DesktopFilterChip(
                    label = "YouTube Music (SAPISID)",
                    selected = importMode == DesktopAccountMode.YTMUSIC,
                    onClick = { importMode = DesktopAccountMode.YTMUSIC },
                )
            }

            val placeholder = if (importMode == DesktopAccountMode.YTMUSIC) {
                "Paste YouTube Music Cookie header (with SAPISID) or JSON export..."
            } else {
                "Paste Spotify sp_dc cookie value, Cookie header, or JSON export..."
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(palette.page)
                    .border(1.dp, palette.border, RoundedCornerShape(6.dp))
                    .padding(10.dp),
            ) {
                if (cookieInput.isEmpty()) {
                    Text(text = placeholder, color = palette.textMuted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
                BasicTextField(
                    value = cookieInput,
                    onValueChange = { cookieInput = it },
                    textStyle = TextStyle(color = palette.textPrimary, fontSize = 12.sp, fontFamily = FontFamily.Monospace),
                    cursorBrush = SolidColor(palette.accent),
                    modifier = Modifier.fillMaxWidth().onFocusChanged { trackCookieFocus(it.isFocused) },
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DesktopPrimaryButton(
                    label = if (importing) "Connecting..." else "Connect Session",
                    icon = Icons.Rounded.Key,
                    enabled = !importing && cookieInput.isNotBlank(),
                    onClick = {
                        scope.launch {
                            importing = true
                            try {
                                val result = if (importMode == DesktopAccountMode.YTMUSIC) {
                                    services.auth.importYouTubeMusicSessionCookies(cookieInput)
                                } else {
                                    services.auth.importSpotifySessionCookies(cookieInput)
                                }
                                if (result is DesktopAuthState.Connected) {
                                    cookieInput = ""
                                    navigator.showStatus("Connected ${result.accountName}")
                                } else if (result is DesktopAuthState.Error) {
                                    navigator.showStatus(result.message)
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                navigator.showStatus(e.message ?: "Session import failed")
                            } finally {
                                importing = false
                            }
                        }
                    },
                )
                DesktopSecondaryButton(
                    label = "Open Browser Helper",
                    icon = Icons.Rounded.Language,
                    onClick = {
                        scope.launch {
                            runTrackAction(navigator, "Could not open browser helper") {
                                services.auth.startBrowserSessionHelper(importMode)
                                navigator.showStatus("Opened session helper in your browser")
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
internal fun AuthStatusBlock(
    authState: DesktopAuthState,
    onCancelQr: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    when (authState) {
        DesktopAuthState.SignedOut -> Text(
            text = "Not signed into a streaming service. Switch account to connect Spotify or YouTube Music over direct HTTPS, or listen offline.",
            color = palette.textSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )

        is DesktopAuthState.LaunchingBrowser -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DesktopStatusTag(label = "Connecting", color = palette.warning)
            Text(authState.message.ifBlank { "Connecting directly over HTTPS..." }, color = palette.textPrimary, fontSize = 13.sp)
        }

        is DesktopAuthState.AwaitingLogin -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            DesktopStatusTag(label = "Waiting for session", color = palette.warning)
            Text(
                text = "Paste your session cookie below or submit it in your browser helper (${authState.loginUrl}).",
                color = palette.textSecondary,
                fontSize = 12.sp,
            )
        }

        is DesktopAuthState.AwaitingSpotifyTvPair -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            DesktopStatusTag(label = "Spotify TV Code: ${authState.userCode}", color = palette.accent)
            Text(text = "Approve pairing at ${authState.verificationUrl} in your browser.", color = palette.textSecondary, fontSize = 12.sp)
        }

        is DesktopAuthState.AwaitingPassQr -> Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(palette.surfaceRaised)
                .border(1.dp, palette.border, RoundedCornerShape(6.dp))
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            DesktopQrCode(
                data = authState.inviteUri,
                modifier = Modifier.size(132.dp).clip(RoundedCornerShape(4.dp)).padding(4.dp),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Scan from Revera Mobile", color = palette.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "Listening on ${authState.hostAddress} as ${authState.deviceName}. Open Revera Pass on your phone to pair.",
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
                Spacer(Modifier.height(2.dp))
                DesktopSecondaryButton(label = "Cancel QR Transfer", onClick = onCancelQr)
            }
        }

        is DesktopAuthState.Connected -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DesktopStatusTag(label = "Connected", color = palette.accent)
            if (authState.isPremium) {
                DesktopStatusTag(label = "Premium", color = palette.textSecondary)
            }
            Text(
                text = buildString {
                    append(authState.accountName)
                    if (authState.accountHandle.isNotBlank() && authState.accountHandle != authState.accountName) {
                        append(" (${authState.accountHandle})")
                    }
                },
                color = palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        is DesktopAuthState.Error -> Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(4.dp))
                .background(palette.destructive.copy(alpha = 0.12f))
                .border(1.dp, palette.destructive.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = palette.destructive, modifier = Modifier.size(18.dp))
            Text(text = authState.message, color = palette.textPrimary, fontSize = 13.sp)
        }
    }
}
