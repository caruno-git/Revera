/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopLibrespotStatus
import app.revera.desktop.contracts.DesktopListenSyncSnapshot
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSlimChromiumStatus
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.util.Locale

internal val SettingsActiveDotColor = Color(0xFF34D399)

@Composable
internal fun AccountSettingsSection(
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenWelcome: () -> Unit,
    forceExpandAdvanced: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val authState by services.auth.state.collectAsState()
    val accountMode by services.auth.accountMode.collectAsState()
    val listenSync by services.auth.listenSyncStatus.collectAsState()
    val librespot by services.auth.librespotStatus.collectAsState()
    val slimChromium by services.auth.slimChromiumStatus.collectAsState()
    val connected = authState as? DesktopAuthState.Connected
    val avatarBitmap = rememberDesktopArtwork(coverUrl = connected?.avatarUrl, services = services)
    val isSpotifyAccount = accountMode == DesktopAccountMode.SPOTIFY || connected?.mode == DesktopAccountMode.SPOTIFY
    val ru = strings.isRussian

    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        SettingsGroup(
            title = if (ru) "\u041F\u043E\u0434\u043A\u043B\u044E\u0447\u0451\u043D\u043D\u044B\u0439 \u0430\u043A\u043A\u0430\u0443\u043D\u0442" else "Connected Account",
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AuthStatusBlock(
                    authState = authState,
                    onCancelQr = { scope.launch { services.auth.cancelPassQrReceive() } },
                    avatarBitmap = avatarBitmap,
                )
            }

            SettingsRowDivider(insetStart = 16.dp)

            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SettingsActionButton(
                    label = if (ru) "\u0421\u043C\u0435\u043D\u0438\u0442\u044C \u0430\u043A\u043A\u0430\u0443\u043D\u0442" else "Switch Account",
                    icon = Icons.AutoMirrored.Rounded.Login,
                    primary = true,
                    onClick = onOpenWelcome,
                )
                SettingsActionButton(
                    label = if (ru) "\u041F\u0435\u0440\u0435\u043F\u043E\u0434\u043A\u043B\u044E\u0447\u0438\u0442\u044C" else "Reconnect",
                    icon = Icons.Rounded.Refresh,
                    enabled = accountMode != DesktopAccountMode.NONE,
                    onClick = {
                        scope.launch {
                            runTrackAction(navigator, if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043F\u0435\u0440\u0435\u043F\u043E\u0434\u043A\u043B\u044E\u0447\u0438\u0442\u044C\u0441\u044F" else "Reconnect failed") {
                                services.auth.reconnect()
                                navigator.showStatus(if (ru) "\u0421\u0435\u0441\u0441\u0438\u044F \u0432\u043E\u0441\u0441\u0442\u0430\u043D\u043E\u0432\u043B\u0435\u043D\u0430" else "Session reconnected")
                            }
                        }
                    },
                )
                SettingsActionButton(
                    label = if (ru) "\u041F\u043E\u0434\u043A\u043B\u044E\u0447\u0438\u0442\u044C \u0442\u0435\u043B\u0435\u0444\u043E\u043D (QR)" else "Pair Phone (QR)",
                    icon = Icons.Rounded.QrCode2,
                    onClick = {
                        scope.launch {
                            runTrackAction(navigator, if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0437\u0430\u043F\u0443\u0441\u0442\u0438\u0442\u044C QR-\u043F\u043E\u0434\u043A\u043B\u044E\u0447\u0435\u043D\u0438\u0435" else "Could not start QR pairing") {
                                val host = withContext(Dispatchers.IO) {
                                    runCatching { InetAddress.getLocalHost().hostName }
                                        .getOrNull()
                                        ?.takeIf { it.isNotBlank() }
                                        ?: "Revera Desktop"
                                }
                                services.auth.startPassQrReceive(host)
                            }
                        }
                    },
                )
                if (accountMode != DesktopAccountMode.NONE || connected != null) {
                    SettingsActionButton(
                        label = strings.t("topbar.menu_sign_out"),
                        icon = Icons.AutoMirrored.Rounded.Logout,
                        destructive = true,
                        onClick = {
                            scope.launch {
                                services.auth.signOut()
                                navigator.showStatus(if (ru) "\u0412\u044B\u0445\u043E\u0434 \u0432\u044B\u043F\u043E\u043B\u043D\u0435\u043D" else "Signed out")
                            }
                        },
                    )
                }
            }
        }

        SettingsAdvancedAccordion(
            title = if (ru) "\u0414\u043E\u043F\u043E\u043B\u043D\u0438\u0442\u0435\u043B\u044C\u043D\u043E \u00B7 \u0414\u0432\u0438\u0436\u043E\u043A \u0432\u043E\u0441\u043F\u0440\u043E\u0438\u0437\u0432\u0435\u0434\u0435\u043D\u0438\u044F" else "Advanced \u00B7 Streaming Engine",
            subtitle = if (ru) {
                "\u041F\u0440\u044F\u043C\u043E\u0435 \u0430\u0443\u0434\u0438\u043E Spotify, Spotify TV \u0438 \u0440\u0443\u0447\u043D\u043E\u0439 \u0438\u043C\u043F\u043E\u0440\u0442 \u0441\u0435\u0441\u0441\u0438\u0438"
            } else {
                "Direct Spotify audio, Spotify TV, and manual session import"
            },
            forceExpand = forceExpandAdvanced,
            icon = Icons.Rounded.Tune,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AccountRealStatusStrip(
                    isSpotifyAccount = isSpotifyAccount,
                    spotifyTvEnabled = settings.slimChromiumSpotifyAudio,
                    librespot = librespot,
                    slimChromium = slimChromium,
                    listenSync = listenSync,
                )
                listenSync.note?.takeIf { it.isNotBlank() }?.let { note ->
                    Text(
                        text = note,
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            SettingsRowDivider(insetStart = 16.dp)

            DirectSpotifyAudioSettingsContent(
                settings = settings,
                authState = authState,
                isSpotifyAccount = isSpotifyAccount,
                librespot = librespot,
                slimChromium = slimChromium,
                services = services,
                navigator = navigator,
            )

            SettingsRowDivider(insetStart = 16.dp)

            DirectHttpsSessionImportContent(
                settings = settings,
                accountMode = accountMode,
                services = services,
                navigator = navigator,
            )
        }
    }
}

@Composable
internal fun ConnectedAccountHeader(
    authState: DesktopAuthState.Connected,
    avatarBitmap: ImageBitmap?,
) {
    val palette = LocalReveraPalette.current
    val initials = remember(authState.accountName, authState.accountHandle) {
        accountInitials(authState.accountName.ifBlank { authState.accountHandle })
    }
    val tierLabel = if (authState.isPremium) "Premium" else "Free"
    val handleText = buildList {
        val handle = authState.accountHandle.trim()
        if (handle.isNotEmpty() && !handle.equals(authState.accountName.trim(), ignoreCase = true)) {
            add(if (handle.startsWith("@")) handle else "@$handle")
        }
        add(accountModeLabel(authState.mode))
    }.joinToString(" \u00B7 ")

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(palette.surfaceRaised),
        ) {
            if (avatarBitmap != null) {
                Image(
                    bitmap = avatarBitmap,
                    contentDescription = authState.accountName,
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.Medium,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    text = initials,
                    color = palette.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = authState.accountName.ifBlank { authState.accountHandle },
                    color = palette.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = tierLabel,
                    color = palette.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            Text(
                text = handleText,
                color = palette.textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AccountRealStatusStrip(
    isSpotifyAccount: Boolean,
    spotifyTvEnabled: Boolean,
    librespot: DesktopLibrespotStatus,
    slimChromium: DesktopSlimChromiumStatus,
    listenSync: DesktopListenSyncSnapshot,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    val idleDot = palette.textMuted.copy(alpha = 0.55f)

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (isSpotifyAccount || librespot.connected || librespot.authorizing) {
            val librespotDot = when {
                librespot.isPremiumReady -> SettingsActiveDotColor
                librespot.authorizing -> palette.warning
                !librespot.lastError.isNullOrBlank() -> palette.destructive
                else -> idleDot
            }
            val librespotLabel = when {
                librespot.isPremiumReady -> "Librespot: 320 kbps"
                librespot.authorizing -> if (ru) "Librespot: \u0430\u0432\u0442\u043E\u0440\u0438\u0437\u0430\u0446\u0438\u044F" else "Librespot: Authorizing"
                !librespot.nativeAvailable -> if (ru) "Librespot: \u0440\u0435\u0437\u0435\u0440\u0432\u043D\u044B\u0439 \u0440\u0435\u0436\u0438\u043C" else "Librespot: Fallback"
                librespot.connected && !librespot.premium -> if (ru) "Librespot: \u0431\u0435\u0441\u043F\u043B\u0430\u0442\u043D\u044B\u0439 \u0440\u0435\u0436\u0438\u043C" else "Librespot: Free fallback"
                else -> if (ru) "Librespot: \u043D\u0435 \u0441\u0432\u044F\u0437\u0430\u043D" else "Librespot: Not linked"
            }
            SettingsStatusIndicator(label = librespotLabel, dotColor = librespotDot)
        }

        if (isSpotifyAccount || spotifyTvEnabled || slimChromium.running) {
            val tvDot = when {
                slimChromium.ready -> SettingsActiveDotColor
                slimChromium.starting || slimChromium.downloadingRuntime || !slimChromium.pairingCode.isNullOrBlank() -> palette.warning
                !slimChromium.lastError.isNullOrBlank() -> palette.destructive
                else -> idleDot
            }
            val tvLabel = when {
                slimChromium.ready -> if (ru) "Spotify TV: \u0430\u043A\u0442\u0438\u0432\u0435\u043D" else "Spotify TV: Active"
                slimChromium.downloadingRuntime -> if (ru) "Spotify TV: \u0437\u0430\u0433\u0440\u0443\u0437\u043A\u0430 (${slimChromium.downloadProgressPercent}%)" else "Spotify TV: Downloading (${slimChromium.downloadProgressPercent}%)"
                !slimChromium.pairingCode.isNullOrBlank() -> if (ru) "Spotify TV: \u043F\u0440\u0438\u0432\u044F\u0437\u043A\u0430" else "Spotify TV: Pairing"
                slimChromium.starting -> if (ru) "Spotify TV: \u0437\u0430\u043F\u0443\u0441\u043A" else "Spotify TV: Starting"
                spotifyTvEnabled -> if (ru) "Spotify TV: \u043E\u0436\u0438\u0434\u0430\u043D\u0438\u0435" else "Spotify TV: Idle"
                else -> if (ru) "Spotify TV: \u0432\u044B\u043A\u043B." else "Spotify TV: Off"
            }
            SettingsStatusIndicator(label = tvLabel, dotColor = tvDot)
        }

        val syncDot = when {
            listenSync.licenceGuard.stormActive -> palette.warning
            listenSync.running -> SettingsActiveDotColor
            else -> idleDot
        }
        val syncLabel = when {
            listenSync.running && listenSync.provider.isNotBlank() -> "Listen Sync: ${listenSync.provider}"
            listenSync.running -> if (ru) "Listen Sync: \u0430\u043A\u0442\u0438\u0432\u0435\u043D" else "Listen Sync: Active"
            listenSync.enabled -> if (ru) "Listen Sync: \u043E\u0436\u0438\u0434\u0430\u043D\u0438\u0435" else "Listen Sync: Idle"
            else -> if (ru) "Listen Sync: \u0432\u044B\u043A\u043B." else "Listen Sync: Off"
        }
        SettingsStatusIndicator(label = syncLabel, dotColor = syncDot)
    }
}

private fun accountInitials(rawName: String): String {
    val parts = rawName.trim().split(' ').filter { it.isNotBlank() }
    if (parts.isEmpty()) return "?"
    if (parts.size == 1) return parts[0].take(2).uppercase(Locale.ROOT)
    return "${parts[0].first()}${parts[1].first()}".uppercase(Locale.ROOT)
}
