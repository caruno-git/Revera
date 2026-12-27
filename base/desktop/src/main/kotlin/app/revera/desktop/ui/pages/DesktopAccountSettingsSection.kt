/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetAddress

@Composable
internal fun AccountSettingsSection(
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenWelcome: () -> Unit,
    forceExpandAdvanced: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val authState by services.auth.state.collectAsState()
    val accountMode by services.auth.accountMode.collectAsState()
    val listenSync by services.auth.listenSyncStatus.collectAsState()
    val librespot by services.auth.librespotStatus.collectAsState()
    val slimChromium by services.auth.slimChromiumStatus.collectAsState()

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        val accountFooter = if (slimChromium.running) {
            "Active mode: ${accountModeLabel(accountMode)} · Spotify TV worker (${slimChromium.browserName.ifBlank { "Chromium" }})"
        } else {
            "Active mode: ${accountModeLabel(accountMode)} · Direct HTTPS (0 MB browser RAM)"
        }
        SettingsGroup(
            title = "Connected Account",
            footer = accountFooter,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AuthStatusBlock(
                    authState = authState,
                    onCancelQr = { scope.launch { services.auth.cancelPassQrReceive() } },
                )

                if (listenSync.enabled || listenSync.running || !listenSync.note.isNullOrBlank()) {
                    val syncColor = when {
                        listenSync.licenceGuard.stormActive -> palette.warning
                        listenSync.running -> palette.accent
                        else -> palette.textSecondary
                    }
                    val syncText = buildList {
                        add(if (listenSync.running) "Listen Sync active" else "Listen Sync idle")
                        if (listenSync.provider.isNotBlank()) add(listenSync.provider)
                        listenSync.note?.takeIf { it.isNotBlank() }?.let { add(it) }
                    }.joinToString(" · ")
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DesktopStatusTag(label = if (listenSync.running) "Sync Active" else "Sync", color = syncColor)
                        Text(
                            text = syncText,
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            SettingsRowDivider(insetStart = 16.dp)

            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DesktopPrimaryButton(
                    label = "Switch Account",
                    icon = Icons.AutoMirrored.Rounded.Login,
                    onClick = onOpenWelcome,
                )
                DesktopSecondaryButton(
                    label = "Reconnect",
                    icon = Icons.Rounded.Refresh,
                    enabled = accountMode != DesktopAccountMode.NONE,
                    onClick = {
                        scope.launch {
                            runTrackAction(navigator, "Reconnect failed") {
                                services.auth.reconnect()
                                navigator.showStatus("Reconnected session")
                            }
                        }
                    },
                )
                DesktopSecondaryButton(
                    label = "Pair Phone (QR)",
                    icon = Icons.Rounded.QrCode2,
                    onClick = {
                        scope.launch {
                            runTrackAction(navigator, "Failed to start QR transfer") {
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
                if (accountMode != DesktopAccountMode.NONE || authState is DesktopAuthState.Connected) {
                    DesktopSecondaryButton(
                        label = "Sign Out",
                        icon = Icons.AutoMirrored.Rounded.Logout,
                        destructive = true,
                        onClick = {
                            scope.launch {
                                services.auth.signOut()
                                navigator.showStatus("Signed out")
                            }
                        },
                    )
                }
            }
        }

        if (accountMode == DesktopAccountMode.SPOTIFY || (authState as? DesktopAuthState.Connected)?.mode == DesktopAccountMode.SPOTIFY) {
            DirectSpotifyAudioSettingsGroup(
                settings = settings,
                authState = authState,
                librespot = librespot,
                slimChromium = slimChromium,
                services = services,
                navigator = navigator,
            )
        }

        DirectHttpsSessionImportSection(
            settings = settings,
            accountMode = accountMode,
            services = services,
            navigator = navigator,
            forceExpandAdvanced = forceExpandAdvanced,
        )
    }
}
