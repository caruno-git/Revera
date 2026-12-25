/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopLogLevel
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun SystemDiagnosticsSettingsSection(
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val logEntries by services.logger.entries.collectAsState()
    var lastExportedFile by remember { mutableStateOf<File?>(null) }
    var exporting by remember { mutableStateOf(false) }

    SettingsSectionCard(
        title = "Desktop Integration",
        subtitle = "Platform: ${services.os.platform.displayName}",
    ) {
        SettingsToggleRow(
            title = "Keep Playing in Tray on Close",
            description = if (services.os.traySupported) {
                "Closing the window hides Revera to the system tray instead of stopping playback."
            } else {
                "System tray is unavailable in this desktop session."
            },
            checked = settings.closeToTray,
            enabled = services.os.traySupported,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(closeToTray = enabled) } }
            },
        )
        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))
        SettingsToggleRow(
            title = "Minimize to Tray",
            description = "Send the window to the system tray when minimized.",
            checked = settings.minimizeToTray,
            enabled = services.os.traySupported,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(minimizeToTray = enabled) } }
            },
        )
        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))
        SettingsToggleRow(
            title = "OS Media Controls (SMTC / MPRIS)",
            description = if (services.os.mediaControlsSupported) {
                "Publish current track metadata and playback buttons to the OS media overlay."
            } else {
                "OS media controls are not supported in this environment."
            },
            checked = settings.enableOsMediaControls,
            enabled = services.os.mediaControlsSupported,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(enableOsMediaControls = enabled) } }
            },
        )
        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))
        SettingsToggleRow(
            title = "Global Media Keys",
            description = "Respond to hardware Play/Pause, Next, and Previous keys.",
            checked = settings.enableMediaKeys,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(enableMediaKeys = enabled) } }
            },
        )
    }

    SettingsSectionCard(
        title = "Diagnostics & Application Logs",
        subtitle = "Export redacted system info and recent logs (${logEntries.size} buffered).",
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
                    label = "Reveal Exported Report",
                    icon = Icons.Rounded.FolderOpen,
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { services.os.revealInFileManager(file) }
                        }
                    },
                )
            }
        }

        lastExportedFile?.let { file ->
            Text(
                text = "Saved: ${file.absolutePath}",
                color = palette.accent,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))

        val recentLogs = remember(logEntries) { logEntries.takeLast(40).asReversed() }
        if (recentLogs.isEmpty()) {
            Text(
                text = "No application log entries recorded in this session yet.",
                color = palette.textSecondary,
                fontSize = 12.sp,
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.page)
                    .border(1.dp, palette.border, RoundedCornerShape(8.dp))
                    .padding(10.dp),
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
                            color = palette.textSecondary,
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
