/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopLogLevel
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.os.sanitizeWindowBounds
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.io.File

private val SystemFilterShape = RoundedCornerShape(10.dp)
private val LogSurfaceShape = RoundedCornerShape(12.dp)
private const val COLLAPSED_LOG_COUNT = 12
private const val EXPANDED_LOG_COUNT = 40

private enum class SessionLogFilter { ALL, WARNINGS_AND_ERRORS }
private data class RenderedLogLine(val timestamp: String, val level: DesktopLogLevel, val tag: String, val message: String)

@Composable
internal fun DiagnosticsAdvancedAccordion(
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    forceExpandAdvanced: Boolean,
    scope: CoroutineScope,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    val screen = remember { readSettingsScreenSize() }
    val geometrySummary = remember(settings.windowBounds, settings.sidebarWidthDp, settings.rightPanelWidthDp, settings.sidebarCollapsed) {
        val bounds = sanitizeWindowBounds(settings.windowBounds, screen.first, screen.second)
        val maxTag = if (bounds.maximized) " (Max)" else ""
        val sidebarText = if (settings.sidebarCollapsed) "Collapsed" else "${settings.sidebarWidthDp} dp"
        "Window ${bounds.width}x${bounds.height}$maxTag \u00B7 Sidebar $sidebarText \u00B7 Panel ${settings.rightPanelWidthDp} dp"
    }
    val logEntries by services.logger.entries.collectAsState()
    var lastExportedFile by remember { mutableStateOf<File?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var logFilter by remember { mutableStateOf(SessionLogFilter.ALL) }
    var showFullLogWindow by remember(forceExpandAdvanced) { mutableStateOf(forceExpandAdvanced) }

    val warnErrorCount = remember(logEntries) { logEntries.count { it.level == DesktopLogLevel.WARN || it.level == DesktopLogLevel.ERROR } }
    val matchingLogs = remember(logEntries, logFilter) {
        val base = when (logFilter) {
            SessionLogFilter.ALL -> logEntries
            SessionLogFilter.WARNINGS_AND_ERRORS -> logEntries.filter { it.level == DesktopLogLevel.WARN || it.level == DesktopLogLevel.ERROR }
        }
        base.takeLast(EXPANDED_LOG_COUNT).asReversed().map { RenderedLogLine(formatLogTimestamp(it.timestampMs), it.level, it.tag, it.message) }
    }
    val visibleLogs = remember(matchingLogs, showFullLogWindow) {
        if (showFullLogWindow) matchingLogs else matchingLogs.take(COLLAPSED_LOG_COUNT)
    }

    SettingsAdvancedAccordion(
        title = if (ru) "\u0414\u043E\u043F\u043E\u043B\u043D\u0438\u0442\u0435\u043B\u044C\u043D\u043E \u00B7 \u0414\u0438\u0430\u0433\u043D\u043E\u0441\u0442\u0438\u043A\u0430 \u0438 \u043B\u043E\u0433\u0438" else "Advanced \u00B7 Diagnostics & Logs",
        subtitle = if (ru) "\u0420\u0435\u0436\u0438\u043C \u043E\u0442\u043B\u0430\u0434\u043A\u0438, \u0438\u043D\u0441\u043F\u0435\u043A\u0442\u043E\u0440, \u0440\u0430\u0437\u043C\u0435\u0440\u044B \u043E\u043A\u043D\u0430 \u0438 \u0436\u0443\u0440\u043D\u0430\u043B \u0441\u0435\u0441\u0441\u0438\u0438" else "Debug mode, inspector, window geometry, and session logs",
        forceExpand = forceExpandAdvanced,
        icon = Icons.Rounded.BugReport,
    ) {
        SettingsToggleRow(
            title = if (ru) "\u0420\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u043D\u044B\u0439 \u0440\u0435\u0436\u0438\u043C \u043E\u0442\u043B\u0430\u0434\u043A\u0438" else "Enhanced Debug Mode",
            description = if (ru) "\u0417\u0430\u043F\u0438\u0441\u044B\u0432\u0430\u0442\u044C \u043A\u044D\u0448 \u0442\u0440\u0435\u043A\u043E\u0432, \u0441\u0435\u0442\u0435\u0432\u044B\u0435 \u0437\u0430\u043F\u0440\u043E\u0441\u044B, \u0445\u0443\u043A\u0438 \u0440\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u0439 \u0438 \u0442\u0430\u0439\u043C\u0435\u0440\u044B." else "Record live song caching, outgoing requests, extension hooks, and timers.",
            checked = settings.debugModeEnabled,
            onCheckedChange = { on ->
                scope.launch { services.settings.update { it.copy(debugModeEnabled = on) } }
                if (!on && navigator.rightPanel.value == DesktopRightPanel.DEBUG) navigator.closeRightPanel()
            },
            icon = Icons.Rounded.BugReport,
            iconTint = palette.textSecondary,
        )
        if (settings.debugModeEnabled) {
            SettingsRowDivider()
            SettingsActionRow(
                title = if (ru) "\u0418\u043D\u0441\u043F\u0435\u043A\u0442\u043E\u0440 \u043E\u0442\u043B\u0430\u0434\u043A\u0438" else "Debug Inspector",
                description = if (ru) "\u041E\u0442\u043A\u0440\u044B\u0442\u044C \u043F\u0430\u043D\u0435\u043B\u044C \u043A\u044D\u0448\u0430, HTTP-\u0437\u0430\u043F\u0440\u043E\u0441\u043E\u0432 \u0438 \u0442\u0430\u0439\u043C\u0435\u0440\u043E\u0432." else "Open the live cache, HTTP request, and response timer panel.",
                icon = Icons.Rounded.Terminal,
                iconTint = palette.textSecondary,
            ) {
                DesktopSecondaryButton(
                    label = if (ru) "\u041E\u0442\u043A\u0440\u044B\u0442\u044C \u0438\u043D\u0441\u043F\u0435\u043A\u0442\u043E\u0440" else "Open Inspector",
                    onClick = { navigator.openRightPanel(DesktopRightPanel.DEBUG) },
                    icon = Icons.Rounded.BugReport,
                )
            }
        }
        SettingsRowDivider(insetStart = 16.dp)
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = geometrySummary,
                color = palette.textMuted,
                style = TextStyle(fontSize = 11.sp, fontFeatureSettings = DesktopTabularNumsFeature),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DesktopPrimaryButton(
                    label = if (exporting) {
                        if (ru) "\u042D\u043A\u0441\u043F\u043E\u0440\u0442\u2026" else "Exporting\u2026"
                    } else {
                        if (ru) "\u042D\u043A\u0441\u043F\u043E\u0440\u0442 \u0434\u0438\u0430\u0433\u043D\u043E\u0441\u0442\u0438\u043A\u0438" else "Export Diagnostics"
                    },
                    icon = Icons.Rounded.BugReport,
                    enabled = !exporting,
                    onClick = {
                        scope.launch {
                            exporting = true
                            try {
                                val dir = withContext(Dispatchers.IO) {
                                    services.os.pickDirectory(
                                        if (ru) "\u0421\u043E\u0445\u0440\u0430\u043D\u0438\u0442\u044C \u043E\u0442\u0447\u0451\u0442 \u0434\u0438\u0430\u0433\u043D\u043E\u0441\u0442\u0438\u043A\u0438 \u0432" else "Export Diagnostics Report To",
                                        services.os.paths.logsDir,
                                    )
                                }
                                if (dir != null) {
                                    val saved = services.logger.exportDiagnostics(File(dir, "revera-diagnostics-${System.currentTimeMillis()}.txt"))
                                    lastExportedFile = saved
                                    navigator.showStatus(if (ru) "\u041E\u0442\u0447\u0451\u0442 \u0441\u043E\u0445\u0440\u0430\u043D\u0451\u043D: ${saved.name}" else "Diagnostics saved to ${saved.name}")
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                navigator.showStatus(if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u044D\u043A\u0441\u043F\u043E\u0440\u0442\u0438\u0440\u043E\u0432\u0430\u0442\u044C \u043E\u0442\u0447\u0451\u0442" else "Diagnostics export failed")
                            } finally {
                                exporting = false
                            }
                        }
                    },
                )
                DesktopSecondaryButton(
                    label = if (ru) "\u041F\u0430\u043F\u043A\u0430 \u043B\u043E\u0433\u043E\u0432" else "Open Logs Folder",
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                val dir = services.os.paths.logsDir.apply { if (!exists()) mkdirs() }
                                services.os.revealInFileManager(dir)
                            }
                        }
                    },
                    icon = Icons.Rounded.FolderOpen,
                )
                lastExportedFile?.let { file ->
                    DesktopSecondaryButton(
                        label = if (ru) "\u041F\u043E\u043A\u0430\u0437\u0430\u0442\u044C \u043E\u0442\u0447\u0451\u0442" else "Reveal Report",
                        onClick = { scope.launch { withContext(Dispatchers.IO) { services.os.revealInFileManager(file) } } },
                        icon = Icons.Rounded.FolderOpen,
                    )
                }
            }
            lastExportedFile?.let { file ->
                Text(
                    text = if (ru) "\u0421\u043E\u0445\u0440\u0430\u043D\u0435\u043D\u043E: ${file.name}" else "Saved: ${file.name}",
                    color = palette.accent,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SystemLogFilterButton(
                        label = if (ru) "\u0412\u0441\u0435 (${logEntries.size})" else "All (${logEntries.size})",
                        selected = logFilter == SessionLogFilter.ALL,
                        onClick = { logFilter = SessionLogFilter.ALL },
                    )
                    SystemLogFilterButton(
                        label = if (ru) "\u041E\u0448\u0438\u0431\u043A\u0438 ($warnErrorCount)" else "Warnings & Errors ($warnErrorCount)",
                        selected = logFilter == SessionLogFilter.WARNINGS_AND_ERRORS,
                        onClick = { logFilter = SessionLogFilter.WARNINGS_AND_ERRORS },
                    )
                }
                if (matchingLogs.size > COLLAPSED_LOG_COUNT) {
                    SystemLogFilterButton(
                        label = if (showFullLogWindow) {
                            if (ru) "\u0421\u0432\u0435\u0440\u043D\u0443\u0442\u044C" else "Show fewer"
                        } else {
                            if (ru) "\u041F\u043E\u043A\u0430\u0437\u0430\u0442\u044C \u0432\u0441\u0435 ${matchingLogs.size}" else "Show all ${matchingLogs.size}"
                        },
                        selected = false,
                        onClick = { showFullLogWindow = !showFullLogWindow },
                    )
                }
            }
            SessionLogSurface(entries = visibleLogs, totalLogCount = logEntries.size, ru = ru)
        }
    }
}

@Composable
private fun SessionLogSurface(entries: List<RenderedLogLine>, totalLogCount: Int, ru: Boolean) {
    val palette = LocalReveraPalette.current
    Column(
        modifier = Modifier.fillMaxWidth().clip(LogSurfaceShape).background(palette.page).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (entries.isEmpty()) {
            Text(
                text = if (totalLogCount == 0) {
                    if (ru) "\u0417\u0430\u043F\u0438\u0441\u0435\u0439 \u0436\u0443\u0440\u043D\u0430\u043B\u0430 \u0432 \u044D\u0442\u043E\u0439 \u0441\u0435\u0441\u0441\u0438\u0438 \u043F\u043E\u043A\u0430 \u043D\u0435\u0442." else "No application log entries recorded in this session yet."
                } else {
                    if (ru) "\u041F\u0440\u0435\u0434\u0443\u043F\u0440\u0435\u0436\u0434\u0435\u043D\u0438\u0439 \u0438 \u043E\u0448\u0438\u0431\u043E\u043A \u0432 \u044D\u0442\u043E\u0439 \u0441\u0435\u0441\u0441\u0438\u0438 \u043D\u0435\u0442." else "No warnings or errors recorded in this session."
                },
                color = palette.textMuted,
                fontSize = 12.sp,
            )
            return
        }
        entries.forEach { entry ->
            val levelColor = when (entry.level) {
                DesktopLogLevel.ERROR -> palette.destructive
                DesktopLogLevel.WARN -> palette.warning
                DesktopLogLevel.INFO -> palette.accent
                DesktopLogLevel.DEBUG -> palette.textSecondary
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(entry.timestamp, color = palette.textMuted, style = TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace, fontFeatureSettings = DesktopTabularNumsFeature))
                Text(entry.level.name, color = levelColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, modifier = Modifier.width(42.dp))
                Text("[${entry.tag}] ${entry.message}", color = palette.textPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun SystemLogFilterButton(label: String, selected: Boolean, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    val bg = when {
        selected -> palette.accent.copy(alpha = 0.16f)
        hovered -> palette.surfaceHover
        else -> palette.surfaceRaised
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .height(36.dp)
            .clip(SystemFilterShape)
            .background(bg)
            .then(
                when {
                    isKeyboardFocusVisible(focused) -> Modifier.border(2.dp, palette.accent, SystemFilterShape)
                    !selected && palette.isAmoled -> Modifier.border(1.dp, palette.border, SystemFilterShape)
                    else -> Modifier
                },
            )
            .hoverable(interaction)
            .focusable(interactionSource = interaction)
            .semantics { this.selected = selected }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
    ) {
        Text(
            text = label,
            color = if (selected) palette.accent else palette.textPrimary,
            style = TextStyle(
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                fontFeatureSettings = DesktopTabularNumsFeature,
            ),
            maxLines = 1,
        )
    }
}

private fun readSettingsScreenSize(): Pair<Int, Int> {
    if (GraphicsEnvironment.isHeadless()) return 1920 to 1080
    return runCatching {
        val dim = Toolkit.getDefaultToolkit().screenSize
        dim.width to dim.height
    }.getOrDefault(1920 to 1080)
}
