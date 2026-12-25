/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopPlatform
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopQrCode
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.CancellationException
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
    val browsers by services.auth.detectedBrowsers.collectAsState()
    var scanningBrowsers by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (browsers.isEmpty()) {
            try {
                services.auth.discoverBrowsers()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Users can pick a browser executable manually in Advanced.
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SettingsGroup(
            title = "Connected Account",
            footer = "Active mode: ${accountModeLabel(accountMode)}",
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
                        if (listenSync.licenceGuard.stormActive) {
                            add("DRM cooldown (${listenSync.licenceGuard.holdRemainingMs / 1000L}s)")
                        }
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
                            try {
                                services.auth.reconnect()
                                navigator.showStatus("Reconnected session")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                navigator.showStatus(e.message ?: "Reconnect failed")
                            }
                        }
                    },
                )
                DesktopSecondaryButton(
                    label = "Pair Phone (QR)",
                    icon = Icons.Rounded.QrCode2,
                    onClick = {
                        scope.launch {
                            try {
                                val host = withContext(Dispatchers.IO) {
                                    runCatching { InetAddress.getLocalHost().hostName }
                                        .getOrNull()
                                        ?.takeIf { it.isNotBlank() }
                                        ?: "Revera Desktop"
                                }
                                services.auth.startPassQrReceive(host)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                navigator.showStatus(e.message ?: "Failed to start QR transfer")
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

        CollapsibleAdvancedSection(
            title = "Advanced: Browser Engine",
            subtitle = "Custom Chromium executable path for Spotify & YouTube sessions",
            forceExpanded = forceExpandAdvanced,
        ) {
            val currentOverride = settings.browserExecutableOverride
            SettingsControlBlock(
                title = "Chromium Session Host",
                description = currentOverride ?: "Auto-detect installed Chromium browser",
                icon = Icons.Rounded.Language,
                iconTint = palette.textSecondary,
            ) {
                if (currentOverride != null) {
                    Text(
                        text = currentOverride,
                        color = palette.textMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DesktopFilterChip(
                        label = "Auto-detect",
                        selected = currentOverride.isNullOrBlank(),
                        onClick = {
                            scope.launch { services.settings.update { it.copy(browserExecutableOverride = null) } }
                        },
                    )
                    browsers.forEach { info ->
                        val label = if (!info.version.isNullOrBlank()) "${info.name} (${info.version})" else info.name
                        DesktopFilterChip(
                            label = label,
                            selected = currentOverride == info.executablePath,
                            onClick = {
                                scope.launch {
                                    services.settings.update { it.copy(browserExecutableOverride = info.executablePath) }
                                }
                            },
                        )
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DesktopSecondaryButton(
                        label = "Browse Executable...",
                        icon = Icons.Rounded.FolderOpen,
                        onClick = {
                            scope.launch {
                                val exts = if (services.os.platform == DesktopPlatform.WINDOWS) listOf("exe") else emptyList()
                                val chosen = withContext(Dispatchers.IO) {
                                    services.os.pickFile("Select Browser Executable", exts)
                                }
                                if (chosen != null) {
                                    services.settings.update { it.copy(browserExecutableOverride = chosen.absolutePath) }
                                    navigator.showStatus("Browser set to ${chosen.name}")
                                }
                            }
                        },
                    )
                    DesktopSecondaryButton(
                        label = if (scanningBrowsers) "Scanning..." else "Rescan Browsers",
                        icon = Icons.Rounded.Computer,
                        enabled = !scanningBrowsers,
                        onClick = {
                            scope.launch {
                                scanningBrowsers = true
                                try {
                                    val found = services.auth.discoverBrowsers()
                                    navigator.showStatus("Detected ${found.size} Chromium browser(s)")
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    navigator.showStatus(e.message ?: "Browser scan failed")
                                } finally {
                                    scanningBrowsers = false
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun AuthStatusBlock(
    authState: DesktopAuthState,
    onCancelQr: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    when (authState) {
        DesktopAuthState.SignedOut -> Text(
            text = "Not signed into a streaming service. Switch account to connect Spotify or YouTube Music, or keep listening offline.",
            color = palette.textSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )

        is DesktopAuthState.LaunchingBrowser -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DesktopStatusTag(label = "Launching", color = palette.warning)
            Text("${authState.browserName}: ${authState.message}", color = palette.textPrimary, fontSize = 13.sp)
        }

        is DesktopAuthState.AwaitingLogin -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            DesktopStatusTag(label = "Waiting for sign-in", color = palette.warning)
            Text("Complete sign-in in ${authState.browserName} (${authState.loginUrl}).", color = palette.textSecondary, fontSize = 12.sp)
        }

        is DesktopAuthState.AwaitingPassQr -> Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(palette.surfaceRaised)
                .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            DesktopQrCode(
                data = authState.inviteUri,
                modifier = Modifier.size(132.dp).clip(RoundedCornerShape(6.dp)).padding(4.dp),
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
                .clip(RoundedCornerShape(8.dp))
                .background(palette.destructive.copy(alpha = 0.12f))
                .border(1.dp, palette.destructive.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = palette.destructive, modifier = Modifier.size(18.dp))
            Text(text = authState.message, color = palette.textPrimary, fontSize = 13.sp)
        }
    }
}
