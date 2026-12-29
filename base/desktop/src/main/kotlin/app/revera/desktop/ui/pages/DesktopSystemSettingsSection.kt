/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Minimize
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAccessKeyState
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.host.DesktopBrowserSessionHelper
import app.revera.desktop.keys.DesktopKeyLeaseVerifier
import app.revera.desktop.os.DesktopUpdateCheckResult
import app.revera.desktop.os.DesktopUpdateChecker
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import app.revera.desktop.ui.shell.localizedLockReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    val scope = rememberCoroutineScope()
    val accessKeyState by services.accessKey.state.collectAsState()
    val installedVersion = remember { DesktopUpdateChecker.installedVersion() }

    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (showIntegration && (services.accessKey.config.required || services.accessKey.config.isConfigured || accessKeyState is DesktopAccessKeyState.Active)) {
            AccessKeySettingsGroup(accessKeyState, services, navigator, scope)
        }
        if (showIntegration) {
            DesktopIntegrationGroup(settings, services, navigator, scope)
            GraphicsPerformanceGroup(settings, services, scope)
            UpdatesVersionGroup(installedVersion, services, scope)
            AdBlockerGroup(settings, services, scope)
        }
        if (showDiagnostics) {
            if (!showIntegration) {
                AdBlockerGroup(settings, services, scope)
            }
            DiagnosticsAdvancedAccordion(settings, services, navigator, forceExpandAdvanced, scope)
        }
    }
}

@Composable
private fun AccessKeySettingsGroup(
    accessKeyState: DesktopAccessKeyState,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    scope: CoroutineScope,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    var checkingAccessKey by remember { mutableStateOf(false) }
    var openingGetKey by remember { mutableStateOf(false) }
    val activeState = accessKeyState as? DesktopAccessKeyState.Active
    val keyStatusDescription = when (accessKeyState) {
        is DesktopAccessKeyState.Active -> {
            val expiryFormatted = if (accessKeyState.lease.lifetime || accessKeyState.lease.expiresAt <= 0L) {
                "\u221E"
            } else {
                runCatching {
                    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                        .withLocale(strings.locale)
                        .format(Instant.ofEpochMilli(accessKeyState.lease.expiresAt).atZone(ZoneId.systemDefault()))
                }.getOrElse { accessKeyState.lease.expiresAt.toString() }
            }
            val masked = DesktopKeyLeaseVerifier.maskKey(accessKeyState.lease.keyId)
            val key = if (accessKeyState.offlineGrace) "keys.settings_active_offline" else "keys.settings_active"
            strings.tf(key, masked, expiryFormatted)
        }
        is DesktopAccessKeyState.Locked -> localizedLockReason(strings, accessKeyState.reason)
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
            iconTint = if (activeState != null) palette.textSecondary else palette.warning,
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (activeState != null) {
                    DesktopSecondaryButton(
                        label = if (checkingAccessKey) strings.t("keys.settings_checking") else strings.t("keys.settings_verify"),
                        icon = DesktopReveraIcons.Refresh,
                        enabled = !checkingAccessKey,
                        onClick = {
                            scope.launch {
                                checkingAccessKey = true
                                try {
                                    if (services.accessKey.verifyNow() is DesktopAccessKeyState.Active) {
                                        navigator.showStatus(strings.t("keys.settings_verified_toast"))
                                    }
                                } finally {
                                    checkingAccessKey = false
                                }
                            }
                        },
                    )
                    DesktopSecondaryButton(strings.t("keys.settings_change"), { scope.launch { services.accessKey.clearKey() } })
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
                                    val url = services.accessKey.resolveGetKeyUrl()
                                    if (!url.isNullOrBlank()) withContext(Dispatchers.IO) { DesktopBrowserSessionHelper.openSystemBrowser(url, services.logger) }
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

@Composable
private fun DesktopIntegrationGroup(
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    scope: CoroutineScope,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    val defaults = remember { DesktopSettings() }
    val isDefaultLayout = settings.windowBounds == defaults.windowBounds &&
        settings.sidebarWidthDp == defaults.sidebarWidthDp &&
        settings.rightPanelWidthDp == defaults.rightPanelWidthDp &&
        settings.sidebarCollapsed == defaults.sidebarCollapsed

    SettingsGroup(
        title = if (ru) "\u0418\u043D\u0442\u0435\u0433\u0440\u0430\u0446\u0438\u044F \u0441 \u0441\u0438\u0441\u0442\u0435\u043C\u043E\u0439" else "Desktop Integration",
        footer = if (ru) "\u041F\u043B\u0430\u0442\u0444\u043E\u0440\u043C\u0430: ${services.os.platform.displayName}" else "Running on ${services.os.platform.displayName}",
    ) {
        SettingsToggleRow(
            title = if (ru) "\u0421\u0432\u043E\u0440\u0430\u0447\u0438\u0432\u0430\u0442\u044C \u0432 \u0442\u0440\u0435\u0439 \u043F\u0440\u0438 \u0437\u0430\u043A\u0440\u044B\u0442\u0438\u0438" else "Keep Playing in Tray on Close",
            description = if (services.os.traySupported) {
                if (ru) "\u0421\u043A\u0440\u044B\u0432\u0430\u0442\u044C \u043E\u043A\u043D\u043E \u0432 \u0441\u0438\u0441\u0442\u0435\u043C\u043D\u044B\u0439 \u0442\u0440\u0435\u0439 \u0432\u043C\u0435\u0441\u0442\u043E \u043E\u0441\u0442\u0430\u043D\u043E\u0432\u043A\u0438 \u043C\u0443\u0437\u044B\u043A\u0438." else "Hide to the system tray instead of stopping playback when closing."
            } else {
                if (ru) "\u0421\u0438\u0441\u0442\u0435\u043C\u043D\u044B\u0439 \u0442\u0440\u0435\u0439 \u043D\u0435\u0434\u043E\u0441\u0442\u0443\u043F\u0435\u043D \u0432 \u0442\u0435\u043A\u0443\u0449\u0435\u0439 \u0441\u0435\u0441\u0441\u0438\u0438." else "System tray is unavailable in this desktop session."
            },
            checked = settings.closeToTray,
            onCheckedChange = { on -> scope.launch { services.settings.update { it.copy(closeToTray = on) } } },
            icon = Icons.Rounded.PictureInPictureAlt,
            iconTint = palette.textSecondary,
            enabled = services.os.traySupported,
        )
        SettingsRowDivider()
        SettingsToggleRow(
            title = if (ru) "\u0421\u0432\u043E\u0440\u0430\u0447\u0438\u0432\u0430\u0442\u044C \u0432 \u0442\u0440\u0435\u0439" else "Minimize to Tray",
            description = if (ru) "\u041F\u0435\u0440\u0435\u043D\u043E\u0441\u0438\u0442\u044C \u043E\u043A\u043D\u043E \u0432 \u0441\u0438\u0441\u0442\u0435\u043C\u043D\u044B\u0439 \u0442\u0440\u0435\u0439 \u043F\u0440\u0438 \u0441\u0432\u043E\u0440\u0430\u0447\u0438\u0432\u0430\u043D\u0438\u0438." else "Move the window to the system tray when minimized.",
            checked = settings.minimizeToTray,
            onCheckedChange = { on -> scope.launch { services.settings.update { it.copy(minimizeToTray = on) } } },
            icon = Icons.Rounded.Minimize,
            iconTint = palette.textSecondary,
            enabled = services.os.traySupported,
        )
        SettingsRowDivider()
        SettingsToggleRow(
            title = if (ru) "\u0421\u0438\u0441\u0442\u0435\u043C\u043D\u044B\u0435 \u043C\u0435\u0434\u0438\u0430-\u044D\u043B\u0435\u043C\u0435\u043D\u0442\u044B" else "System Media Controls",
            description = if (services.os.mediaControlsSupported) {
                if (ru) "\u041F\u043E\u043A\u0430\u0437\u044B\u0432\u0430\u0442\u044C \u043E\u0431\u043B\u043E\u0436\u043A\u0443 \u0438 \u0443\u043F\u0440\u0430\u0432\u043B\u0435\u043D\u0438\u0435 \u043F\u043B\u0435\u0435\u0440\u043E\u043C \u0432 \u0441\u0438\u0441\u0442\u0435\u043C\u043D\u043E\u0439 \u043F\u0430\u043D\u0435\u043B\u0438." else "Show track artwork and playback controls in your system media overlay."
            } else {
                if (ru) "\u0421\u0438\u0441\u0442\u0435\u043C\u043D\u044B\u0435 \u043C\u0435\u0434\u0438\u0430-\u044D\u043B\u0435\u043C\u0435\u043D\u0442\u044B \u043D\u0435 \u043F\u043E\u0434\u0434\u0435\u0440\u0436\u0438\u0432\u0430\u044E\u0442\u0441\u044F \u0432 \u044D\u0442\u043E\u0439 \u0441\u0435\u0441\u0441\u0438\u0438." else "System media controls are not supported in this session."
            },
            checked = settings.enableOsMediaControls,
            onCheckedChange = { on -> scope.launch { services.settings.update { it.copy(enableOsMediaControls = on) } } },
            icon = Icons.Rounded.PlayCircle,
            iconTint = palette.textSecondary,
            enabled = services.os.mediaControlsSupported,
        )
        SettingsRowDivider()
        SettingsToggleRow(
            title = if (ru) "\u0413\u043B\u043E\u0431\u0430\u043B\u044C\u043D\u044B\u0435 \u043C\u0435\u0434\u0438\u0430-\u043A\u043B\u0430\u0432\u0438\u0448\u0438" else "Global Media Keys",
            description = if (ru) "\u0420\u0435\u0430\u0433\u0438\u0440\u043E\u0432\u0430\u0442\u044C \u043D\u0430 \u0430\u043F\u043F\u0430\u0440\u0430\u0442\u043D\u044B\u0435 \u043A\u043D\u043E\u043F\u043A\u0438 \u041F\u0430\u0443\u0437\u0430, \u0421\u043B\u0435\u0434\u0443\u044E\u0449\u0438\u0439 \u0438 \u041F\u0440\u0435\u0434\u044B\u0434\u0443\u0449\u0438\u0439." else "Respond to hardware Play/Pause, Next, and Previous keys.",
            checked = settings.enableMediaKeys,
            onCheckedChange = { on -> scope.launch { services.settings.update { it.copy(enableMediaKeys = on) } } },
            icon = Icons.Rounded.Keyboard,
            iconTint = palette.textSecondary,
        )
        SettingsRowDivider()
        SettingsActionRow(
            title = if (ru) "\u0420\u0430\u0441\u043F\u043E\u043B\u043E\u0436\u0435\u043D\u0438\u0435 \u043E\u043A\u043D\u0430" else "Window Layout",
            description = if (ru) "\u0412\u043E\u0441\u0441\u0442\u0430\u043D\u043E\u0432\u0438\u0442\u044C \u0441\u0442\u0430\u043D\u0434\u0430\u0440\u0442\u043D\u044B\u0439 \u0440\u0430\u0437\u043C\u0435\u0440 \u043E\u043A\u043D\u0430 \u0438 \u0448\u0438\u0440\u0438\u043D\u0443 \u0431\u043E\u043A\u043E\u0432\u044B\u0445 \u043F\u0430\u043D\u0435\u043B\u0435\u0439." else "Restore the default window size and panel widths.",
            icon = Icons.Rounded.OpenInFull,
            iconTint = palette.textSecondary,
        ) {
            DesktopSecondaryButton(
                label = if (ru) "\u0421\u0431\u0440\u043E\u0441\u0438\u0442\u044C \u043C\u0430\u043A\u0435\u0442" else "Reset Layout",
                onClick = {
                    scope.launch {
                        services.settings.update {
                            it.copy(
                                windowBounds = defaults.windowBounds,
                                sidebarWidthDp = defaults.sidebarWidthDp,
                                rightPanelWidthDp = defaults.rightPanelWidthDp,
                                sidebarCollapsed = defaults.sidebarCollapsed,
                            )
                        }
                        navigator.showStatus(if (ru) "\u0420\u0430\u0441\u043F\u043E\u043B\u043E\u0436\u0435\u043D\u0438\u0435 \u043E\u043A\u043D\u0430 \u0441\u0431\u0440\u043E\u0448\u0435\u043D\u043E" else "Window layout reset")
                    }
                },
                icon = Icons.Rounded.RestartAlt,
                enabled = !isDefaultLayout,
            )
        }
    }
}

@Composable
private fun GraphicsPerformanceGroup(settings: DesktopSettings, services: DesktopAppServices, scope: CoroutineScope) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    SettingsGroup(title = if (ru) "\u0413\u0440\u0430\u0444\u0438\u043A\u0430 \u0438 \u043F\u0440\u043E\u0438\u0437\u0432\u043E\u0434\u0438\u0442\u0435\u043B\u044C\u043D\u043E\u0441\u0442\u044C" else "Graphics & Performance") {
        SettingsToggleRow(
            title = if (ru) "\u042D\u043A\u043E\u043D\u043E\u043C\u043D\u044B\u0439 \u0440\u0435\u0436\u0438\u043C GPU" else "Lite GPU Mode",
            description = if (ru) "\u041E\u0442\u043A\u043B\u044E\u0447\u0438\u0442\u044C \u0440\u0430\u0437\u043C\u044B\u0442\u0438\u0435, \u0442\u0435\u043D\u0438 \u0438 \u043B\u0438\u0448\u043D\u0438\u0435 \u043F\u0435\u0440\u0435\u0445\u043E\u0434\u044B \u0434\u043B\u044F \u0441\u043D\u0438\u0436\u0435\u043D\u0438\u044F \u043D\u0430\u0433\u0440\u0443\u0437\u043A\u0438." else "Disable blur effects, shadows, and extra transitions to lower GPU usage.",
            checked = settings.liteGpuMode,
            onCheckedChange = { on -> scope.launch { services.settings.update { it.copy(liteGpuMode = on) } } },
            icon = Icons.Rounded.Computer,
            iconTint = palette.textSecondary,
        )
        SettingsRowDivider()
        SettingsToggleRow(
            title = if (ru) "\u0417\u0438\u043C\u043D\u0438\u0439 \u0441\u043D\u0435\u0433\u043E\u043F\u0430\u0434" else "Winter Snowfall",
            description = if (ru) "\u041C\u044F\u0433\u043A\u0438\u0435 \u0441\u043D\u0435\u0436\u0438\u043D\u043A\u0438 \u043D\u0430 \u043F\u0430\u043D\u0435\u043B\u044F\u0445 \u0438 \u044D\u043B\u0435\u043C\u0435\u043D\u0442\u0430\u0445 \u043E\u043A\u043D\u0430." else "Render gentle falling snow particles across window chrome.",
            checked = settings.snowfallEnabled,
            onCheckedChange = { on -> scope.launch { services.settings.update { it.copy(snowfallEnabled = on) } } },
            icon = Icons.Rounded.AcUnit,
            iconTint = palette.textSecondary,
        )
    }
}

@Composable
private fun UpdatesVersionGroup(installedVersion: String, services: DesktopAppServices, scope: CoroutineScope) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    var checkingUpdates by remember { mutableStateOf(false) }
    var updateResult by remember { mutableStateOf<DesktopUpdateCheckResult?>(null) }

    SettingsGroup(title = strings.t("settings.updates_group")) {
        val statusText = when (val res = updateResult) {
            null -> strings.tf("settings.updates_version", installedVersion)
            is DesktopUpdateCheckResult.UpToDate -> strings.tf("settings.updates_up_to_date", res.currentVersion)
            is DesktopUpdateCheckResult.UpdateAvailable -> strings.tf("settings.updates_available", res.latestVersion)
            is DesktopUpdateCheckResult.Offline -> strings.t("settings.updates_offline")
        }
        SettingsActionRow(
            title = strings.t("settings.updates_title"),
            description = statusText,
            icon = DesktopReveraIcons.Update,
            iconTint = if (updateResult is DesktopUpdateCheckResult.UpdateAvailable) palette.accent else palette.textSecondary,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "v$installedVersion",
                    color = palette.textSecondary,
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = DesktopTabularNumsFeature),
                )
                DesktopSecondaryButton(
                    label = if (checkingUpdates) strings.t("settings.updates_checking") else strings.t("settings.updates_check"),
                    icon = DesktopReveraIcons.Refresh,
                    enabled = !checkingUpdates,
                    onClick = {
                        scope.launch {
                            checkingUpdates = true
                            try {
                                updateResult = withContext(Dispatchers.IO) { DesktopUpdateChecker.checkForUpdates(currentVersion = installedVersion) }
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
                        onClick = { scope.launch(Dispatchers.IO) { DesktopBrowserSessionHelper.openSystemBrowser(available.releaseUrl, services.logger) } },
                    )
                }
            }
        }
    }
}

@Composable
private fun AdBlockerGroup(settings: DesktopSettings, services: DesktopAppServices, scope: CoroutineScope) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    SettingsGroup(title = if (ru) "\u0417\u0430\u0449\u0438\u0442\u0430 \u043E\u0442 \u0440\u0435\u043A\u043B\u0430\u043C\u044B" else "Ad Blocker") {
        SettingsToggleRow(
            title = if (ru) "\u0411\u043B\u043E\u043A\u0438\u0440\u043E\u0432\u043A\u0430 \u0440\u0435\u043A\u043B\u0430\u043C\u044B \u0438 \u0442\u0440\u0435\u043A\u0435\u0440\u043E\u0432" else "Block Ads & Trackers",
            description = if (ru) {
                "\u0411\u043B\u043E\u043A\u0438\u0440\u043E\u0432\u0430\u0442\u044C \u0430\u0443\u0434\u0438\u043E\u0440\u0435\u043A\u043B\u0430\u043C\u0443, \u0431\u0430\u043D\u043D\u0435\u0440\u044B \u0438 \u0442\u0440\u0435\u043A\u0435\u0440\u044B \u043D\u0430 \u0431\u0435\u0441\u043F\u043B\u0430\u0442\u043D\u044B\u0445 \u0430\u043A\u043A\u0430\u0443\u043D\u0442\u0430\u0445."
            } else {
                "Block audio ads, display banners, and trackers on free accounts."
            },
            checked = settings.adBlockEnabled,
            onCheckedChange = { on -> scope.launch { services.settings.update { it.copy(adBlockEnabled = on) } } },
            icon = Icons.Rounded.Shield,
            iconTint = palette.textSecondary,
        )
    }
}
