/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Minimize
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAccessKeyState
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopLogLevel
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.host.DesktopBrowserSessionHelper
import app.revera.desktop.keys.DesktopKeyLeaseVerifier
import app.revera.desktop.os.DesktopUpdateCheckResult
import app.revera.desktop.os.DesktopUpdateChecker
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.shell.localizedLockReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun AppSystemSettingsSection(
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    showIntegration: Boolean = true,
    showDiagnostics: Boolean = true,
    forceExpandAdvanced: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val logEntries by services.logger.entries.collectAsState()
    var lastExportedFile by remember { mutableStateOf<File?>(null) }
    var exporting by remember { mutableStateOf(false) }
    val installedVersion = remember { DesktopUpdateChecker.installedVersion() }
    var checkingUpdates by remember { mutableStateOf(false) }
    var updateResult by remember { mutableStateOf<DesktopUpdateCheckResult?>(null) }
    val accessKeyState by services.accessKey.state.collectAsState()
    var checkingAccessKey by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (showIntegration && (services.accessKey.config.required || services.accessKey.config.isConfigured || accessKeyState is DesktopAccessKeyState.Active)) {
            var openingGetKey by remember { mutableStateOf(false) }
            val activeState = accessKeyState as? DesktopAccessKeyState.Active
            val keyStatusDescription = when (val st = accessKeyState) {
                is DesktopAccessKeyState.Active -> {
                    val expiryFormatted = if (st.lease.lifetime || st.lease.expiresAt <= 0L) {
                        "\u221E"
                    } else {
                        runCatching {
                            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                                .withLocale(strings.locale)
                                .format(Instant.ofEpochMilli(st.lease.expiresAt).atZone(ZoneId.systemDefault()))
                        }.getOrElse { st.lease.expiresAt.toString() }
                    }
                    val masked = DesktopKeyLeaseVerifier.maskKey(st.lease.keyId)
                    if (st.offlineGrace) {
                        strings.tf("keys.settings_active_offline", masked, expiryFormatted)
                    } else {
                        strings.tf("keys.settings_active", masked, expiryFormatted)
                    }
                }
                is DesktopAccessKeyState.Locked -> localizedLockReason(strings, st.reason)
                DesktopAccessKeyState.Checking -> strings.t("keys.activating")
                DesktopAccessKeyState.NotRequired -> strings.t("keys.settings_not_required")
            }
            SettingsGroup(
                title = strings.t("keys.settings_group"),
                footer = strings.tf("keys.device_id_label", services.accessKey.deviceId.take(18)),
            ) {
                SettingsActionRow(
                    title = strings.t("keys.settings_title"),
                    description = keyStatusDescription,
                    icon = Icons.Rounded.Key,
                    iconTint = if (activeState != null) palette.accent else palette.warning,
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (activeState != null) {
                            DesktopSecondaryButton(
                                label = if (checkingAccessKey) strings.t("keys.settings_checking") else strings.t("keys.settings_verify"),
                                icon = DesktopReveraIcons.Refresh,
                                enabled = !checkingAccessKey,
                                onClick = {
                                    scope.launch {
                                        checkingAccessKey = true
                                        try {
                                            val updated = services.accessKey.verifyNow()
                                            if (updated is DesktopAccessKeyState.Active) {
                                                navigator.showStatus(strings.t("keys.settings_verified_toast"))
                                            }
                                        } finally {
                                            checkingAccessKey = false
                                        }
                                    }
                                },
                            )
                            DesktopSecondaryButton(
                                label = strings.t("keys.settings_change"),
                                onClick = {
                                    scope.launch { services.accessKey.clearKey() }
                                },
                            )
                        }
                        if (services.accessKey.config.hasGetKeyDestination()) {
                            DesktopPrimaryButton(
                                label = strings.t("keys.get_key_btn"),
                                icon = DesktopReveraIcons.External,
                                enabled = !openingGetKey,
                                onClick = {
                                    if (openingGetKey) return@DesktopPrimaryButton
                                    openingGetKey = true
                                    scope.launch {
                                        try {
                                            val targetUrl = services.accessKey.resolveGetKeyUrl()
                                            if (!targetUrl.isNullOrBlank()) {
                                                kotlinx.coroutines.withContext(Dispatchers.IO) {
                                                    DesktopBrowserSessionHelper.openSystemBrowser(targetUrl, services.logger)
                                                }
                                            }
                                        } finally {
                                            openingGetKey = false
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
        if (showIntegration) {
            SettingsGroup(
                title = "Desktop Integration",
                footer = "Running on ${services.os.platform.displayName}",
            ) {
                SettingsToggleRow(
                    title = "Keep Playing in Tray on Close",
                    description = if (services.os.traySupported) {
                        "Hide to system tray instead of stopping music when closing."
                    } else {
                        "System tray is unavailable in this desktop session."
                    },
                    icon = Icons.Rounded.PictureInPictureAlt,
                    iconTint = palette.accent,
                    checked = settings.closeToTray,
                    enabled = services.os.traySupported,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(closeToTray = enabled) } }
                    },
                )
                SettingsRowDivider()
                SettingsToggleRow(
                    title = "Minimize to Tray",
                    description = "Move the window to the system tray when minimized.",
                    icon = Icons.Rounded.Minimize,
                    iconTint = Color(0xFF3B82F6),
                    checked = settings.minimizeToTray,
                    enabled = services.os.traySupported,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(minimizeToTray = enabled) } }
                    },
                )
                SettingsRowDivider()
                SettingsToggleRow(
                    title = "OS Media Controls",
                    description = if (services.os.mediaControlsSupported) {
                        "Show track info and controls in the OS media overlay (SMTC / MPRIS)."
                    } else {
                        "OS media controls are not supported in this session."
                    },
                    icon = Icons.Rounded.PlayCircle,
                    iconTint = Color(0xFF8B5CF6),
                    checked = settings.enableOsMediaControls,
                    enabled = services.os.mediaControlsSupported,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(enableOsMediaControls = enabled) } }
                    },
                )
                SettingsRowDivider()
                SettingsToggleRow(
                    title = "Global Media Keys",
                    description = "Respond to hardware Play/Pause, Next, and Previous keys.",
                    icon = Icons.Rounded.Keyboard,
                    iconTint = Color(0xFF14B8A6),
                    checked = settings.enableMediaKeys,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(enableMediaKeys = enabled) } }
                    },
                )
            }

            SettingsGroup(
                title = strings.t("settings.updates_group"),
                footer = strings.tf("settings.updates_version", installedVersion),
            ) {
                val updateStatusText = when (val res = updateResult) {
                    null -> strings.tf("settings.updates_version", installedVersion)
                    is DesktopUpdateCheckResult.UpToDate -> strings.tf("settings.updates_up_to_date", res.currentVersion)
                    is DesktopUpdateCheckResult.UpdateAvailable -> strings.tf("settings.updates_available", res.latestVersion)
                    is DesktopUpdateCheckResult.Offline -> strings.t("settings.updates_offline")
                }
                SettingsActionRow(
                    title = strings.t("settings.updates_title"),
                    description = updateStatusText,
                    icon = DesktopReveraIcons.Update,
                    iconTint = if (updateResult is DesktopUpdateCheckResult.UpdateAvailable) palette.accent else Color(0xFF38BDF8),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DesktopSecondaryButton(
                            label = if (checkingUpdates) strings.t("settings.updates_checking") else strings.t("settings.updates_check"),
                            icon = DesktopReveraIcons.Refresh,
                            enabled = !checkingUpdates,
                            onClick = {
                                scope.launch {
                                    checkingUpdates = true
                                    try {
                                        val result = withContext(Dispatchers.IO) {
                                            DesktopUpdateChecker.checkForUpdates(currentVersion = installedVersion)
                                        }
                                        updateResult = result
                                    } finally {
                                        checkingUpdates = false
                                    }
                                }
                            },
                        )
                        val available = updateResult as? DesktopUpdateCheckResult.UpdateAvailable
                        if (available != null) {
                            DesktopPrimaryButton(
                                label = strings.t("settings.updates_open_release"),
                                icon = DesktopReveraIcons.External,
                                onClick = {
                                    scope.launch(Dispatchers.IO) {
                                        DesktopBrowserSessionHelper.openSystemBrowser(available.releaseUrl, services.logger)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }

        if (showDiagnostics) {
            SettingsGroup(
                title = "Ad Blocking & Developer Tools",
                footer = "Debug mode has zero runtime overhead while disabled.",
            ) {
                SettingsToggleRow(
                    title = "Ad Blocker (uBlock Origin rules)",
                    description = "Block Spotify and YouTube Music audio/display ads and ad trackers on free accounts.",
                    icon = Icons.Rounded.Shield,
                    iconTint = Color(0xFF22C55E),
                    checked = settings.adBlockEnabled,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(adBlockEnabled = enabled) } }
                    },
                )
                SettingsRowDivider()
                SettingsToggleRow(
                    title = "Enhanced Debug Mode",
                    description = "Show live song caching, outgoing requests, extension hooks, and millisecond response timers.",
                    icon = Icons.Rounded.BugReport,
                    iconTint = Color(0xFFF59E0B),
                    checked = settings.debugModeEnabled,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(debugModeEnabled = enabled) } }
                        if (!enabled && navigator.rightPanel.value == DesktopRightPanel.DEBUG) {
                            navigator.closeRightPanel()
                        }
                    },
                )
                if (settings.debugModeEnabled) {
                    SettingsRowDivider()
                    SettingsActionRow(
                        title = "Debug Inspector",
                        description = "Open the live cache, HTTP request, and response timer side panel.",
                        icon = Icons.Rounded.Terminal,
                        iconTint = Color(0xFF38BDF8),
                    ) {
                        DesktopSecondaryButton(
                            label = "Open Inspector",
                            icon = Icons.Rounded.BugReport,
                            onClick = { navigator.openRightPanel(DesktopRightPanel.DEBUG) },
                        )
                    }
                }
            }

            CollapsibleAdvancedSection(
                title = "Advanced & Diagnostics",
                subtitle = "Export redacted system info and inspect logs (${logEntries.size} buffered)",
                forceExpanded = forceExpandAdvanced,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DesktopPrimaryButton(
                            label = if (exporting) "Exporting..." else "Export Diagnostics Report...",
                            icon = Icons.Rounded.BugReport,
                            enabled = !exporting,
                            onClick = {
                                scope.launch {
                                    exporting = true
                                    try {
                                        val dir = withContext(Dispatchers.IO) {
                                            services.os.pickDirectory("Export Diagnostics Report To", services.os.paths.logsDir)
                                        }
                                        if (dir != null) {
                                            val target = File(dir, "revera-diagnostics-${System.currentTimeMillis()}.txt")
                                            val saved = services.logger.exportDiagnostics(target)
                                            lastExportedFile = saved
                                            navigator.showStatus("Diagnostics saved to ${saved.name}")
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        navigator.showStatus(e.message ?: "Diagnostics export failed")
                                    } finally {
                                        exporting = false
                                    }
                                }
                            },
                        )
                        lastExportedFile?.let { file ->
                            DesktopSecondaryButton(
                                label = "Reveal Report",
                                icon = Icons.Rounded.FolderOpen,
                                onClick = {
                                    scope.launch { withContext(Dispatchers.IO) { services.os.revealInFileManager(file) } }
                                },
                            )
                        }
                    }

                    lastExportedFile?.let { file ->
                        Text(
                            text = "Saved: ${file.absolutePath}",
                            color = palette.accent,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    val recentLogs = remember(logEntries) { logEntries.takeLast(40).asReversed() }
                    if (recentLogs.isEmpty()) {
                        Text(
                            text = "No application log entries recorded in this session yet.",
                            color = palette.textMuted,
                            fontSize = 12.sp,
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .background(palette.page.copy(alpha = 0.65f))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            recentLogs.forEach { entry ->
                                val levelColor = when (entry.level) {
                                    DesktopLogLevel.ERROR -> palette.destructive
                                    DesktopLogLevel.WARN -> palette.warning
                                    DesktopLogLevel.INFO -> palette.accent
                                    DesktopLogLevel.DEBUG -> palette.textSecondary
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                ) {
                                    Text(
                                        text = formatLogTimestamp(entry.timestampMs),
                                        color = palette.textMuted,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    Text(
                                        text = entry.level.name,
                                        color = levelColor,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = FontFamily.Monospace,
                                        modifier = Modifier.width(42.dp),
                                    )
                                    Text(
                                        text = "[${entry.tag}] ${entry.message}",
                                        color = palette.textPrimary,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
