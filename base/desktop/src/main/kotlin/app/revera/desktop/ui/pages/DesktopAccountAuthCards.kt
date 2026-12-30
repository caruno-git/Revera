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
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Refresh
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
import androidx.compose.ui.graphics.ImageBitmap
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
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val RecessedInputShape = RoundedCornerShape(10.dp)
private val FlatBannerShape = RoundedCornerShape(12.dp)

@Composable
internal fun DirectSpotifyAudioSettingsContent(
    settings: DesktopSettings,
    authState: DesktopAuthState,
    isSpotifyAccount: Boolean,
    librespot: DesktopLibrespotStatus,
    slimChromium: DesktopSlimChromiumStatus,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    val scope = rememberCoroutineScope()
    val isPremiumAccount = (authState as? DesktopAuthState.Connected)?.isPremium == true

    if (isSpotifyAccount) {
        val statusDotColor = when {
            librespot.isPremiumReady -> SettingsActiveDotColor
            librespot.authorizing -> palette.warning
            !librespot.lastError.isNullOrBlank() -> palette.destructive
            else -> palette.textMuted.copy(alpha = 0.55f)
        }
        val statusLabel = when {
            librespot.isPremiumReady -> if (ru) "\u041F\u0440\u044F\u043C\u043E\u0439 \u043F\u043E\u0442\u043E\u043A 320 kbps \u0430\u043A\u0442\u0438\u0432\u0435\u043D" else "320 kbps active"
            librespot.authorizing -> if (ru) "\u041E\u0436\u0438\u0434\u0430\u043D\u0438\u0435 \u0431\u0440\u0430\u0443\u0437\u0435\u0440\u0430\u2026" else "Waiting for browser\u2026"
            !librespot.nativeAvailable -> if (ru) "\u0420\u0435\u0437\u0435\u0440\u0432\u043D\u044B\u0439 \u0440\u0435\u0436\u0438\u043C" else "Fallback mode"
            librespot.connected && !librespot.premium -> if (ru) "\u0411\u0435\u0441\u043F\u043B\u0430\u0442\u043D\u044B\u0439 \u0430\u043A\u043A\u0430\u0443\u043D\u0442" else "Free account"
            !isPremiumAccount && authState is DesktopAuthState.Connected -> if (ru) "\u0411\u0435\u0441\u043F\u043B\u0430\u0442\u043D\u044B\u0439 \u0440\u0435\u0436\u0438\u043C" else "Free fallback"
            else -> if (ru) "\u041D\u0435 \u043F\u043E\u0434\u043A\u043B\u044E\u0447\u0435\u043D\u043E" else "Not linked"
        }
        val statusDescription = when {
            librespot.isPremiumReady -> if (ru) {
                "\u041F\u043E\u0442\u043E\u043A Ogg Vorbis 320 kbps \u043D\u0430\u043F\u0440\u044F\u043C\u0443\u044E \u0438\u0437 Spotify CDN \u0447\u0435\u0440\u0435\u0437 \u0432\u0441\u0442\u0440\u043E\u0435\u043D\u043D\u044B\u0439 DSP \u0431\u0435\u0437 \u0431\u0440\u0430\u0443\u0437\u0435\u0440\u0430."
            } else {
                "Streaming Ogg Vorbis 320 kbps directly from Spotify CDN through native 32-bit DSP."
            }
            librespot.authorizing -> if (ru) {
                "\u041F\u043E\u0434\u0442\u0432\u0435\u0440\u0434\u0438\u0442\u0435 \u0434\u043E\u0441\u0442\u0443\u043F Spotify \u0432 \u043E\u0442\u043A\u0440\u044B\u0442\u043E\u043C \u043E\u043A\u043D\u0435 \u0431\u0440\u0430\u0443\u0437\u0435\u0440\u0430 \u0434\u043B\u044F \u043F\u0440\u044F\u043C\u043E\u0433\u043E \u043F\u043E\u0442\u043E\u043A\u0430 320 kbps."
            } else {
                "Approve Spotify access in your browser window to enable direct 320 kbps streaming."
            }
            !librespot.nativeAvailable -> if (ru) {
                "\u0412\u0441\u0442\u0440\u043E\u0435\u043D\u043D\u044B\u0439 \u043C\u043E\u0434\u0443\u043B\u044C librespot \u043D\u0435\u0434\u043E\u0441\u0442\u0443\u043F\u0435\u043D \u0432 \u044D\u0442\u043E\u0439 \u0441\u0431\u043E\u0440\u043A\u0435; \u0438\u0441\u043F\u043E\u043B\u044C\u0437\u0443\u0435\u0442\u0441\u044F YouTube / SoundCloud."
            } else {
                "Native librespot module is unavailable on this build; using YouTube / SoundCloud fallback."
            }
            librespot.connected && !librespot.premium -> if (ru) {
                "\u041F\u0440\u044F\u043C\u043E\u0439 \u0434\u043E\u0441\u0442\u0443\u043F Spotify \u0442\u0440\u0435\u0431\u0443\u0435\u0442 Premium. \u0418\u0441\u043F\u043E\u043B\u044C\u0437\u0443\u0435\u0442\u0441\u044F \u0432\u0441\u0442\u0440\u043E\u0435\u043D\u043D\u044B\u0439 \u0434\u0432\u0438\u0436\u043E\u043A YouTube / SoundCloud."
            } else {
                "Direct Spotify streaming requires Premium. Playing via the built-in YouTube / SoundCloud engine."
            }
            !isPremiumAccount && authState is DesktopAuthState.Connected -> if (ru) {
                "\u041E\u0431\u043D\u0430\u0440\u0443\u0436\u0435\u043D Spotify Free. \u0412\u043E\u0441\u043F\u0440\u043E\u0438\u0437\u0432\u0435\u0434\u0435\u043D\u0438\u0435 \u0438\u0434\u0451\u0442 \u0447\u0435\u0440\u0435\u0437 \u0440\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u044F \u0438 \u0432\u0441\u0442\u0440\u043E\u0435\u043D\u043D\u044B\u0439 \u0434\u0432\u0438\u0436\u043E\u043A."
            } else {
                "Spotify Free account detected. Playing automatically via extensions and the built-in engine."
            }
            else -> if (ru) {
                "\u041E\u0434\u043D\u043E\u043A\u0440\u0430\u0442\u043D\u0430\u044F \u043F\u0440\u0438\u0432\u044F\u0437\u043A\u0430 Spotify Premium \u0434\u043B\u044F \u043F\u0440\u044F\u043C\u043E\u0433\u043E \u043F\u043E\u0442\u043E\u043A\u0430 320 kbps \u0441 \u043F\u043E\u043B\u043D\u044B\u043C \u044D\u043A\u0432\u0430\u043B\u0430\u0439\u0437\u0435\u0440\u043E\u043C \u0438 DSP."
            } else {
                "One-time Spotify Premium link for direct 320 kbps audio with full 32-bit EQ and DSP."
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = if (ru) "\u041F\u0440\u044F\u043C\u043E\u0435 \u0430\u0443\u0434\u0438\u043E Spotify (librespot)" else "Direct Spotify Audio (librespot)",
                color = palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            SettingsStatusIndicator(
                label = statusLabel,
                dotColor = statusDotColor,
                textColor = palette.textPrimary,
            )
            Text(text = statusDescription, color = palette.textSecondary, fontSize = 12.sp, lineHeight = 17.sp)
            librespot.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                Text(text = err, color = palette.destructive, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (librespot.authorizing) {
                    SettingsActionButton(
                        label = strings.t("common.cancel"),
                        icon = Icons.Rounded.Close,
                        onClick = { scope.launch { services.auth.cancelLibrespotAuth() } },
                    )
                } else if (!librespot.isPremiumReady && librespot.nativeAvailable) {
                    SettingsActionButton(
                        label = if (ru) "\u0421\u0432\u044F\u0437\u0430\u0442\u044C Spotify 320 kbps" else "Link Spotify 320 kbps",
                        icon = Icons.Rounded.Bolt,
                        primary = true,
                        onClick = {
                            scope.launch {
                                val res = services.auth.authorizeLibrespot()
                                if (res.isPremiumReady) {
                                    navigator.showStatus(if (ru) "\u041F\u0440\u044F\u043C\u043E\u0439 \u043F\u043E\u0442\u043E\u043A 320 kbps \u043F\u043E\u0434\u043A\u043B\u044E\u0447\u0451\u043D" else "Direct Spotify 320 kbps linked")
                                } else if (res.connected && !res.premium) {
                                    navigator.showStatus(if (ru) "\u0411\u0435\u0441\u043F\u043B\u0430\u0442\u043D\u044B\u0439 \u0430\u043A\u043A\u0430\u0443\u043D\u0442. \u0418\u0441\u043F\u043E\u043B\u044C\u0437\u0443\u0435\u0442\u0441\u044F \u0432\u0441\u0442\u0440\u043E\u0435\u043D\u043D\u044B\u0439 \u0434\u0432\u0438\u0436\u043E\u043A." else "Free account detected. Using built-in engine.")
                                } else {
                                    navigator.showStatus(if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0441\u0432\u044F\u0437\u0430\u0442\u044C Spotify 320 kbps" else "Could not link direct Spotify audio")
                                }
                            }
                        },
                    )
                }
                if (librespot.connected || librespot.hasSavedCredentials) {
                    SettingsActionButton(
                        label = if (ru) "\u041E\u0442\u0432\u044F\u0437\u0430\u0442\u044C" else "Unlink",
                        icon = Icons.AutoMirrored.Rounded.Logout,
                        destructive = true,
                        onClick = {
                            scope.launch {
                                services.auth.disconnectLibrespot(clearSaved = true)
                                navigator.showStatus(if (ru) "\u041F\u0440\u044F\u043C\u043E\u0435 \u0430\u0443\u0434\u0438\u043E Spotify \u043E\u0442\u043A\u043B\u044E\u0447\u0435\u043D\u043E" else "Unlinked direct Spotify audio")
                            }
                        },
                    )
                }
            }
        }
        SettingsRowDivider(insetStart = 16.dp)
    }

    SpotifyTvAudioSettingsRow(
        settings = settings,
        slimChromium = slimChromium,
        services = services,
        navigator = navigator,
        icon = Icons.Rounded.Language,
        inactiveTint = palette.textSecondary,
        disabledDescription = if (ru) {
            "\u0412\u043E\u0441\u043F\u0440\u043E\u0438\u0437\u0432\u0435\u0434\u0435\u043D\u0438\u0435 Spotify Free \u0447\u0435\u0440\u0435\u0437 \u0444\u043E\u043D\u043E\u0432\u044B\u0439 \u0434\u0432\u0438\u0436\u043E\u043A Spotify TV (128 kbps AAC) \u0431\u0435\u0437 \u043E\u043A\u043D\u0430 \u0431\u0440\u0430\u0443\u0437\u0435\u0440\u0430."
        } else {
            "Play Spotify Free via built-in headless Spotify TV (128 kbps AAC) with no visible browser window."
        },
        idleDescription = if (ru) {
            "\u041E\u0436\u0438\u0434\u0430\u043D\u0438\u0435 \u0441\u0435\u0441\u0441\u0438\u0438 Spotify \u0438\u043B\u0438 \u043F\u0440\u0438\u0432\u044F\u0437\u043A\u0438 Spotify TV\u2026"
        } else {
            "Waiting for Spotify session or TV pairing\u2026"
        },
        showPairingCodeTag = true,
        usePrimaryPairButton = true,
        cancelLabel = strings.t("common.cancel"),
    )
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
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    val scope = rememberCoroutineScope()
    val description = when {
        !settings.slimChromiumSpotifyAudio -> disabledDescription
        slimChromium.ready -> if (ru) {
            "\u0410\u043A\u0442\u0438\u0432\u0435\u043D \u00B7 Spotify TV (128 kbps AAC, \u0444\u043E\u043D\u043E\u0432\u044B\u0439 \u0440\u0435\u0436\u0438\u043C)"
        } else {
            "Active \u00B7 Spotify TV (128 kbps AAC, headless via ${slimChromium.browserName.ifBlank { "Built-in Engine" }})."
        }
        slimChromium.downloadingRuntime -> if (ru) {
            "\u0417\u0430\u0433\u0440\u0443\u0437\u043A\u0430 \u043C\u043E\u0434\u0443\u043B\u044F Spotify TV (${slimChromium.downloadProgressPercent}%)\u2026"
        } else {
            "Downloading Spotify TV engine (${slimChromium.downloadProgressPercent}%)\u2026"
        }
        !slimChromium.pairingCode.isNullOrBlank() -> if (ru) {
            "\u041F\u043E\u0434\u0442\u0432\u0435\u0440\u0434\u0438\u0442\u0435 \u043A\u043E\u0434 ${slimChromium.pairingCode} \u043D\u0430 spotify.com/pair \u0432 \u0431\u0440\u0430\u0443\u0437\u0435\u0440\u0435."
        } else {
            "Approve code ${slimChromium.pairingCode} at spotify.com/pair in your browser."
        }
        slimChromium.starting -> if (ru) "\u0417\u0430\u043F\u0443\u0441\u043A \u0444\u043E\u043D\u043E\u0432\u043E\u0433\u043E \u0434\u0432\u0438\u0436\u043A\u0430 Spotify TV\u2026" else "Starting headless Spotify TV engine\u2026"
        slimChromium.pairingRequired -> if (ru) "\u0422\u0440\u0435\u0431\u0443\u0435\u0442\u0441\u044F \u043E\u0434\u043D\u043E\u043A\u0440\u0430\u0442\u043D\u0430\u044F \u043F\u0440\u0438\u0432\u044F\u0437\u043A\u0430 Spotify TV." else "One-time Spotify TV pairing is required."
        !slimChromium.lastError.isNullOrBlank() -> if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0437\u0430\u043F\u0443\u0441\u0442\u0438\u0442\u044C \u0434\u0432\u0438\u0436\u043E\u043A Spotify TV. \u041F\u043E\u043F\u0440\u043E\u0431\u0443\u0439\u0442\u0435 \u043F\u043E\u0432\u0442\u043E\u0440\u0438\u0442\u044C \u0438\u043B\u0438 \u043F\u0440\u0438\u0432\u044F\u0437\u0430\u0442\u044C \u0437\u0430\u043D\u043E\u0432\u043E." else "Spotify TV engine couldn't start. Try retrying or pairing again."
        else -> idleDescription
    }
    SettingsToggleRow(
        title = if (ru) "\u0410\u0443\u0434\u0438\u043E Spotify TV (Free \u00B7 128k AAC)" else "Spotify TV Audio (Free \u00B7 128k AAC)",
        description = description,
        icon = icon,
        iconTint = if (slimChromium.ready) palette.textPrimary else inactiveTint,
        checked = settings.slimChromiumSpotifyAudio,
        onCheckedChange = { enabled ->
            scope.launch { services.settings.update { it.copy(slimChromiumSpotifyAudio = enabled) } }
        },
    )
    if (settings.slimChromiumSpotifyAudio && !slimChromium.ready && !slimChromium.starting) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = if (showPairingCodeTag) 14.dp else 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!slimChromium.pairingCode.isNullOrBlank()) {
                if (showPairingCodeTag) {
                    SettingsStatusIndicator(
                        label = if (ru) "\u041A\u043E\u0434: ${slimChromium.pairingCode}" else "Code: ${slimChromium.pairingCode}",
                        dotColor = palette.accent,
                        textColor = palette.textPrimary,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                }
                SettingsActionButton(
                    label = cancelLabel,
                    icon = Icons.Rounded.Close,
                    onClick = { scope.launch { services.auth.cancelSpotifyTvPairing() } },
                )
            } else {
                val startPairing: () -> Unit = {
                    scope.launch {
                        val st = services.auth.startSpotifyTvPairing()
                        st.pairingCode?.let {
                            navigator.showStatus(
                                if (ru) "\u041F\u043E\u0434\u0442\u0432\u0435\u0440\u0434\u0438\u0442\u0435 \u043A\u043E\u0434 Spotify TV $it \u0432 \u0431\u0440\u0430\u0443\u0437\u0435\u0440\u0435" else "Approve Spotify TV code $it in browser",
                            )
                        }
                    }
                }
                val showRetry = !slimChromium.pairingRequired && !slimChromium.lastError.isNullOrBlank()
                if (showRetry) {
                    SettingsActionButton(
                        label = if (ru) "\u041F\u043E\u0432\u0442\u043E\u0440\u0438\u0442\u044C" else "Retry",
                        icon = Icons.Rounded.Refresh,
                        primary = usePrimaryPairButton,
                        onClick = { scope.launch { services.auth.retrySpotifyTvAudio() } },
                    )
                }
                SettingsActionButton(
                    label = if (ru) "\u041F\u0440\u0438\u0432\u044F\u0437\u0430\u0442\u044C Spotify TV" else "Pair Spotify TV",
                    icon = icon,
                    primary = usePrimaryPairButton && !showRetry,
                    onClick = startPairing,
                )
            }
        }
    }
}

@Composable
internal fun DirectHttpsSessionImportContent(
    settings: DesktopSettings,
    accountMode: DesktopAccountMode,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    val scope = rememberCoroutineScope()
    var inputFocused by remember { mutableStateOf(false) }
    val trackCookieFocus = rememberDesktopTextInputFocusCallback { inputFocused = it }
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

    SettingsControlBlock(
        title = if (ru) "\u0418\u043C\u043F\u043E\u0440\u0442 HTTPS-\u0441\u0435\u0441\u0441\u0438\u0438" else "Direct HTTPS Session Import",
        description = if (ru) {
            "\u0412\u0441\u0442\u0430\u0432\u044C\u0442\u0435 cookie \u0441\u0435\u0441\u0441\u0438\u0438 \u0438\u0437 \u043B\u044E\u0431\u043E\u0433\u043E \u0431\u0440\u0430\u0443\u0437\u0435\u0440\u0430 \u0438\u043B\u0438 \u043E\u0442\u043A\u0440\u043E\u0439\u0442\u0435 \u043B\u043E\u043A\u0430\u043B\u044C\u043D\u044B\u0439 \u043F\u043E\u043C\u043E\u0449\u043D\u0438\u043A \u0432\u0445\u043E\u0434\u0430."
        } else {
            "Paste a session cookie from any browser, or open the local browser helper."
        },
        icon = Icons.Rounded.Bolt,
        iconTint = palette.textSecondary,
    ) {
        SettingsSegmentedPills(
            options = listOf(DesktopAccountMode.SPOTIFY, DesktopAccountMode.YTMUSIC),
            selected = importMode,
            labelOf = { mode ->
                if (mode == DesktopAccountMode.YTMUSIC) "YouTube Music (SAPISID)" else "Spotify (sp_dc)"
            },
            onSelect = { importMode = it },
        )

        val placeholder = if (importMode == DesktopAccountMode.YTMUSIC) {
            if (ru) "\u0412\u0441\u0442\u0430\u0432\u044C\u0442\u0435 \u0437\u0430\u0433\u043E\u043B\u043E\u0432\u043E\u043A Cookie YouTube Music (\u0441 SAPISID) \u0438\u043B\u0438 JSON\u2026" else "Paste YouTube Music Cookie header (with SAPISID) or JSON\u2026"
        } else {
            if (ru) "\u0412\u0441\u0442\u0430\u0432\u044C\u0442\u0435 \u0437\u043D\u0430\u0447\u0435\u043D\u0438\u0435 cookie sp_dc Spotify, \u0437\u0430\u0433\u043E\u043B\u043E\u0432\u043E\u043A Cookie \u0438\u043B\u0438 JSON\u2026" else "Paste Spotify sp_dc cookie value, Cookie header, or JSON\u2026"
        }
        val inputFill = if (palette.isImmersive) palette.page.copy(alpha = 0.72f) else palette.page

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 68.dp)
                .clip(RecessedInputShape)
                .background(inputFill)
                .then(
                    when {
                        inputFocused -> Modifier.border(2.dp, palette.accent, RecessedInputShape)
                        palette.isAmoled -> Modifier.border(1.dp, palette.border, RecessedInputShape)
                        else -> Modifier
                    },
                )
                .padding(12.dp),
        ) {
            if (cookieInput.isEmpty()) {
                Text(
                    text = placeholder,
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                )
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
            SettingsActionButton(
                label = if (importing) {
                    if (ru) "\u041F\u043E\u0434\u043A\u043B\u044E\u0447\u0435\u043D\u0438\u0435\u2026" else "Connecting\u2026"
                } else {
                    if (ru) "\u041F\u043E\u0434\u043A\u043B\u044E\u0447\u0438\u0442\u044C \u0441\u0435\u0441\u0441\u0438\u044E" else "Connect Session"
                },
                icon = Icons.Rounded.Key,
                primary = true,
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
                                navigator.showStatus(
                                    if (ru) "\u041F\u043E\u0434\u043A\u043B\u044E\u0447\u0435\u043D\u043E: ${result.accountName}" else "Connected ${result.accountName}",
                                )
                            } else if (result is DesktopAuthState.Error) {
                                navigator.showStatus(if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043F\u0440\u043E\u0432\u0435\u0440\u0438\u0442\u044C \u0441\u0435\u0441\u0441\u0438\u044E" else "Could not verify session")
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            navigator.showStatus(if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0438\u043C\u043F\u043E\u0440\u0442\u0438\u0440\u043E\u0432\u0430\u0442\u044C \u0441\u0435\u0441\u0441\u0438\u044E" else "Session import failed")
                        } finally {
                            importing = false
                        }
                    }
                },
            )
            SettingsActionButton(
                label = if (ru) "\u041E\u0442\u043A\u0440\u044B\u0442\u044C \u043F\u043E\u043C\u043E\u0449\u043D\u0438\u043A \u0432 \u0431\u0440\u0430\u0443\u0437\u0435\u0440\u0435" else "Open Browser Helper",
                icon = Icons.Rounded.Language,
                onClick = {
                    scope.launch {
                        runTrackAction(navigator, if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043E\u0442\u043A\u0440\u044B\u0442\u044C \u043F\u043E\u043C\u043E\u0449\u043D\u0438\u043A \u0432 \u0431\u0440\u0430\u0443\u0437\u0435\u0440\u0435" else "Could not open browser helper") {
                            services.auth.startBrowserSessionHelper(importMode)
                            navigator.showStatus(if (ru) "\u041F\u043E\u043C\u043E\u0449\u043D\u0438\u043A \u043E\u0442\u043A\u0440\u044B\u0442 \u0432 \u0431\u0440\u0430\u0443\u0437\u0435\u0440\u0435" else "Opened session helper in browser")
                        }
                    }
                },
            )
        }
    }
}

@Composable
internal fun AuthStatusBlock(
    authState: DesktopAuthState,
    onCancelQr: () -> Unit,
    avatarBitmap: ImageBitmap? = null,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    when (authState) {
        DesktopAuthState.SignedOut -> Text(
            text = if (ru) {
                "\u0412\u044B \u043D\u0435 \u0432\u043E\u0448\u043B\u0438 \u0432 \u0441\u0442\u0440\u0438\u043C\u0438\u043D\u0433\u043E\u0432\u044B\u0439 \u0441\u0435\u0440\u0432\u0438\u0441. \u041F\u043E\u0434\u043A\u043B\u044E\u0447\u0438\u0442\u0435 Spotify \u0438\u043B\u0438 YouTube Music \u043B\u0438\u0431\u043E \u0441\u043B\u0443\u0448\u0430\u0439\u0442\u0435 \u043B\u043E\u043A\u0430\u043B\u044C\u043D\u044B\u0435 \u0442\u0440\u0435\u043A\u0438."
            } else {
                "Not signed in to a streaming service. Connect Spotify or YouTube Music, or listen to your local library."
            },
            color = palette.textSecondary,
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )

        is DesktopAuthState.LaunchingBrowser -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SettingsStatusIndicator(
                label = if (ru) "\u041F\u043E\u0434\u043A\u043B\u044E\u0447\u0435\u043D\u0438\u0435" else "Connecting",
                dotColor = palette.warning,
                textColor = palette.textPrimary,
            )
            Text(
                text = authState.message.ifBlank { if (ru) "\u0412\u044B\u043F\u043E\u043B\u043D\u044F\u0435\u0442\u0441\u044F \u043F\u043E\u0434\u043A\u043B\u044E\u0447\u0435\u043D\u0438\u0435\u2026" else "Connecting\u2026" },
                color = palette.textSecondary,
                fontSize = 13.sp,
            )
        }

        is DesktopAuthState.AwaitingLogin -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SettingsStatusIndicator(
                label = if (ru) "\u041E\u0436\u0438\u0434\u0430\u043D\u0438\u0435 \u0432\u0445\u043E\u0434\u0430" else "Waiting for sign-in",
                dotColor = palette.warning,
                textColor = palette.textPrimary,
            )
            Text(
                text = if (ru) {
                    "\u0417\u0430\u0432\u0435\u0440\u0448\u0438\u0442\u0435 \u0432\u0445\u043E\u0434 \u0432 \u0431\u0440\u0430\u0443\u0437\u0435\u0440\u0435 \u0438\u043B\u0438 \u0432\u0441\u0442\u0430\u0432\u044C\u0442\u0435 \u0434\u0430\u043D\u043D\u044B\u0435 \u0441\u0435\u0441\u0441\u0438\u0438 \u0432 \u0440\u0430\u0437\u0434\u0435\u043B\u0435 «\u0414\u043E\u043F\u043E\u043B\u043D\u0438\u0442\u0435\u043B\u044C\u043D\u043E»."
                } else {
                    "Finish signing in via your browser, or paste your session in Advanced below."
                },
                color = palette.textSecondary,
                fontSize = 12.sp,
            )
        }

        is DesktopAuthState.AwaitingSpotifyTvPair -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SettingsStatusIndicator(
                label = if (ru) "\u041A\u043E\u0434 Spotify TV: ${authState.userCode}" else "Spotify TV code: ${authState.userCode}",
                dotColor = palette.accent,
                textColor = palette.textPrimary,
            )
            Text(
                text = if (ru) "\u041F\u043E\u0434\u0442\u0432\u0435\u0440\u0434\u0438\u0442\u0435 \u043F\u0440\u0438\u0432\u044F\u0437\u043A\u0443 \u043D\u0430 ${authState.verificationUrl} \u0432 \u0431\u0440\u0430\u0443\u0437\u0435\u0440\u0435." else "Approve pairing at ${authState.verificationUrl} in your browser.",
                color = palette.textSecondary,
                fontSize = 12.sp,
            )
        }

        is DesktopAuthState.AwaitingSpotifyDesktopAuth -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SettingsStatusIndicator(
                label = if (ru) "\u0412\u0445\u043E\u0434 \u0447\u0435\u0440\u0435\u0437 Spotify Desktop" else "Spotify Desktop sign-in",
                dotColor = palette.accent,
                textColor = palette.textPrimary,
            )
            Text(
                text = if (ru) "\u041F\u043E\u0434\u0442\u0432\u0435\u0440\u0434\u0438\u0442\u0435 \u0432\u0445\u043E\u0434 \u0432 \u0431\u0440\u0430\u0443\u0437\u0435\u0440\u0435." else "Approve sign-in in your browser.",
                color = palette.textSecondary,
                fontSize = 12.sp,
            )
        }

        is DesktopAuthState.AwaitingPassQr -> Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(FlatBannerShape)
                .background(palette.surfaceRaised)
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            DesktopQrCode(
                data = authState.inviteUri,
                modifier = Modifier.size(128.dp).clip(RoundedCornerShape(8.dp)).padding(4.dp),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (ru) "\u041E\u0442\u0441\u043A\u0430\u043D\u0438\u0440\u0443\u0439\u0442\u0435 \u0432 Revera \u043D\u0430 \u0442\u0435\u043B\u0435\u0444\u043E\u043D\u0435" else "Scan from Revera Mobile",
                    color = palette.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (ru) {
                        "\u041E\u0442\u043A\u0440\u043E\u0439\u0442\u0435 Revera Pass \u043D\u0430 \u0442\u0435\u043B\u0435\u0444\u043E\u043D\u0435, \u0447\u0442\u043E\u0431\u044B \u0431\u044B\u0441\u0442\u0440\u043E \u043F\u0435\u0440\u0435\u043D\u0435\u0441\u0442\u0438 \u0441\u0435\u0441\u0441\u0438\u044E \u043D\u0430 \u044D\u0442\u043E \u0443\u0441\u0442\u0440\u043E\u0439\u0441\u0442\u0432\u043E."
                    } else {
                        "Open Revera Pass on your phone to transfer your session to ${authState.deviceName}."
                    },
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
                Spacer(Modifier.height(2.dp))
                SettingsActionButton(
                    label = if (ru) "\u041E\u0442\u043C\u0435\u043D\u0438\u0442\u044C QR-\u043F\u0435\u0440\u0435\u043D\u043E\u0441" else "Cancel QR Transfer",
                    onClick = onCancelQr,
                )
            }
        }

        is DesktopAuthState.Connected -> ConnectedAccountHeader(
            authState = authState,
            avatarBitmap = avatarBitmap,
        )

        is DesktopAuthState.Error -> Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(FlatBannerShape)
                .background(palette.destructive.copy(alpha = 0.12f))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = palette.destructive, modifier = Modifier.size(17.dp))
            Text(text = authState.message, color = palette.textPrimary, fontSize = 13.sp)
        }
    }
}
