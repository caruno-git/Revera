/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopDebugCacheState
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun DesktopDebugPanel(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val s = LocalReveraStrings.current
    val events by services.debug.events.collectAsState()
    val cacheItems by services.debug.activeCaching.collectAsState()
    val inFlight = remember(events) { events.count { it.status == DesktopDebugEventStatus.PENDING } }
    val activeCaching = remember(cacheItems) {
        cacheItems.count { it.state == DesktopDebugCacheState.RESOLVING || it.state == DesktopDebugCacheState.CACHING }
    }
    val subtitle = buildString {
        append(if (s.isRussian) "\u0421\u043E\u0431\u044B\u0442\u0438\u0439: ${events.size}" else "${events.size} events")
        if (inFlight > 0) append(if (s.isRussian) " · \u0432 \u0440\u0430\u0431\u043E\u0442\u0435: $inFlight" else " · $inFlight in-flight")
        if (activeCaching > 0) append(if (s.isRussian) " · \u043A\u044D\u0448: $activeCaching" else " · $activeCaching caching")
    }

    Column(modifier = modifier.fillMaxSize().background(Color.Transparent)) {
        DesktopDrawerHeader(
            title = if (s.isRussian) "\u0418\u043D\u0441\u043F\u0435\u043A\u0442\u043E\u0440 \u043E\u0442\u043B\u0430\u0434\u043A\u0438" else "Debug Inspector",
            subtitle = subtitle,
            onClose = { navigator.closeRightPanel() },
        )
        DesktopDebugConsoleContent(
            services = services,
            navigator = navigator,
            compact = true,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

@Composable
fun DesktopDebugConsoleContent(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val debugEnabled by services.debug.enabled.collectAsState()
    val events by services.debug.events.collectAsState()
    val cacheItems by services.debug.activeCaching.collectAsState()

    var selectedKind by remember { mutableStateOf<DesktopDebugEventKind?>(null) }
    var filterQuery by remember { mutableStateOf("") }
    var exporting by remember { mutableStateOf(false) }

    val filteredEvents = remember(events, selectedKind, filterQuery) {
        val q = filterQuery.trim().lowercase()
        events.asReversed().filter { ev ->
            val matchesKind = selectedKind == null || ev.kind == selectedKind
            val matchesQuery = q.isEmpty() ||
                ev.source.lowercase().contains(q) ||
                ev.summary.lowercase().contains(q) ||
                ev.detail.lowercase().contains(q)
            matchesKind && matchesQuery
        }
    }
    val showCardBorder = palette.isAmoled || palette.isImmersive

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        DebugToolbarRow(
            enabled = debugEnabled,
            hasData = events.isNotEmpty() || cacheItems.isNotEmpty(),
            exporting = exporting,
            onToggleEnabled = { on ->
                scope.launch { services.settings.update { it.copy(debugModeEnabled = on) } }
            },
            onClear = {
                services.debug.clear()
                navigator.showStatus(
                    if (s.isRussian) "\u0416\u0443\u0440\u043D\u0430\u043B \u043E\u0442\u043B\u0430\u0434\u043A\u0438 \u043E\u0447\u0438\u0449\u0435\u043D" else "Cleared debug telemetry",
                )
            },
            onExport = {
                scope.launch {
                    exporting = true
                    try {
                        val dir = withContext(Dispatchers.IO) {
                            services.os.pickDirectory(
                                if (s.isRussian) "\u042D\u043A\u0441\u043F\u043E\u0440\u0442 \u0436\u0443\u0440\u043D\u0430\u043B\u0430 \u043E\u0442\u043B\u0430\u0434\u043A\u0438" else "Export Debug Log To",
                                services.os.paths.logsDir,
                            )
                        }
                        if (dir != null) {
                            val target = File(dir, "revera-debug-${System.currentTimeMillis()}.txt")
                            val saved = withContext(Dispatchers.IO) { services.debug.exportText(target) }
                            navigator.showStatus(
                                if (s.isRussian) "\u041B\u043E\u0433 \u0441\u043E\u0445\u0440\u0430\u043D\u0451\u043D: ${saved.name}" else "Debug export saved to ${saved.name}",
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        services.logger.warn("DebugPanel", "Debug export failed: ${e.message}")
                        navigator.showStatus(
                            if (s.isRussian) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u044D\u043A\u0441\u043F\u043E\u0440\u0442\u0438\u0440\u043E\u0432\u0430\u0442\u044C \u0436\u0443\u0440\u043D\u0430\u043B" else "Could not export debug log",
                        )
                    } finally {
                        exporting = false
                    }
                }
            },
        )

        if (!debugEnabled && events.isEmpty() && cacheItems.isEmpty()) {
            DebugDisabledBanner(
                onEnable = { scope.launch { services.settings.update { it.copy(debugModeEnabled = true) } } },
            )
            return@Column
        }

        if (cacheItems.isNotEmpty()) {
            DebugCacheBoard(items = cacheItems, compact = compact)
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            DebugFilterChip(
                label = if (s.isRussian) "\u0412\u0441\u0435" else "All",
                count = events.size,
                selected = selectedKind == null,
                onClick = { selectedKind = null },
            )
            DesktopDebugEventKind.entries.forEach { kind ->
                val count = events.count { it.kind == kind }
                DebugFilterChip(
                    label = debugKindLabel(kind),
                    count = count,
                    selected = selectedKind == kind,
                    onClick = { selectedKind = if (selectedKind == kind) null else kind },
                )
            }
        }

        DebugSearchBar(
            query = filterQuery,
            onQueryChange = { filterQuery = it },
            onClear = { filterQuery = "" },
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(DebugCardShape)
                .background(nowPlayingCardFill(palette))
                .then(if (showCardBorder) Modifier.border(0.5.dp, palette.border, DebugCardShape) else Modifier),
        ) {
            if (filteredEvents.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize().padding(18.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (debugEnabled) {
                            if (s.isRussian) {
                                "\u0412\u043A\u043B\u044E\u0447\u0438\u0442\u0435 \u0438\u043B\u0438 \u043F\u0435\u0440\u0435\u043A\u043B\u044E\u0447\u0438\u0442\u0435 \u0442\u0440\u0435\u043A, \u0447\u0442\u043E\u0431\u044B \u0443\u0432\u0438\u0434\u0435\u0442\u044C \u043A\u044D\u0448\u0438\u0440\u043E\u0432\u0430\u043D\u0438\u0435, HTTP-\u0437\u0430\u043F\u0440\u043E\u0441\u044B, \u0445\u0443\u043A\u0438 \u0440\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u0439 \u0438 \u0437\u0430\u0434\u0435\u0440\u0436\u043A\u0438."
                            } else {
                                "Play or skip a track to capture live song caching, outgoing HTTP requests, extension hooks, and ms timers."
                            }
                        } else if (s.isRussian) {
                            "\u0417\u0430\u043F\u0438\u0441\u044C \u043E\u0442\u043B\u0430\u0434\u043E\u0447\u043D\u044B\u0445 \u0441\u043E\u0431\u044B\u0442\u0438\u0439 \u043D\u0430 \u043F\u0430\u0443\u0437\u0435."
                        } else {
                            "Debug recording is paused."
                        },
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                    )
                }
            } else {
                val listState = rememberLazyListState()
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxSize().padding(end = 8.dp),
                ) {
                    items(items = filteredEvents, key = { it.id }) { event ->
                        DebugEventRow(event = event, compact = compact)
                    }
                }
                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(listState),
                    style = desktopScrollbarStyle(palette),
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun DebugToolbarRow(
    enabled: Boolean,
    hasData: Boolean,
    exporting: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onClear: () -> Unit,
    onExport: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val showBorder = palette.isAmoled || palette.isImmersive
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DebugCardShape)
            .background(nowPlayingCardFill(palette))
            .then(if (showBorder) Modifier.border(0.5.dp, palette.border, DebugCardShape) else Modifier)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.BugReport,
            contentDescription = null,
            tint = if (enabled) DebugColorAmber else palette.textMuted,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = if (enabled) {
                if (s.isRussian) "\u0417\u0430\u043F\u0438\u0441\u044C" else "Recording"
            } else if (s.isRussian) {
                "\u041F\u0430\u0443\u0437\u0430"
            } else {
                "Paused"
            },
            color = if (enabled) palette.textPrimary else palette.textMuted,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = enabled,
            onCheckedChange = onToggleEnabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = palette.onAccent,
                checkedTrackColor = palette.accent,
                uncheckedThumbColor = palette.textSecondary,
                uncheckedTrackColor = palette.surfaceRaised,
                uncheckedBorderColor = palette.border,
            ),
        )
        DesktopIconButton(
            icon = Icons.Rounded.Download,
            contentDescription = if (s.isRussian) "\u042D\u043A\u0441\u043F\u043E\u0440\u0442 \u043B\u043E\u0433\u0430" else "Export debug log",
            enabled = hasData && !exporting,
            onClick = onExport,
            size = 34.dp,
            iconSize = 17.dp,
        )
        DesktopIconButton(
            icon = Icons.Rounded.DeleteOutline,
            contentDescription = if (s.isRussian) "\u041E\u0447\u0438\u0441\u0442\u0438\u0442\u044C \u043B\u043E\u0433" else "Clear debug telemetry",
            enabled = hasData,
            onClick = onClear,
            size = 34.dp,
            iconSize = 17.dp,
        )
    }
}

@Composable
private fun DebugDisabledBanner(onEnable: () -> Unit) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val showBorder = palette.isAmoled || palette.isImmersive
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DebugCardShape)
            .background(nowPlayingCardFill(palette))
            .then(if (showBorder) Modifier.border(0.5.dp, palette.border, DebugCardShape) else Modifier)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = if (s.isRussian) "\u0420\u0435\u0436\u0438\u043C \u043E\u0442\u043B\u0430\u0434\u043A\u0438 \u0432\u044B\u043A\u043B\u044E\u0447\u0435\u043D" else "Enhanced Debug Mode is off",
            color = palette.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = if (s.isRussian) {
                "\u0412\u043A\u043B\u044E\u0447\u0438\u0442\u0435 \u0435\u0433\u043E, \u0447\u0442\u043E\u0431\u044B \u043E\u0442\u0441\u043B\u0435\u0436\u0438\u0432\u0430\u0442\u044C \u043A\u044D\u0448\u0438\u0440\u043E\u0432\u0430\u043D\u0438\u0435 \u0442\u0440\u0435\u043A\u043E\u0432, HTTP-\u0437\u0430\u043F\u0440\u043E\u0441\u044B \u0440\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u0439 \u0438 \u0442\u043E\u0447\u043D\u044B\u0435 \u0437\u0430\u0434\u0435\u0440\u0436\u043A\u0438 \u0432 \u043C\u0438\u043B\u043B\u0438\u0441\u0435\u043A\u0443\u043D\u0434\u0430\u0445."
            } else {
                "Enable it to inspect which songs are caching in real time, when extension HTTP requests go out, and exact millisecond response timers."
            },
            color = palette.textSecondary,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
        Box(
            modifier = Modifier
                .clip(DebugBadgeShape)
                .background(if (hovered) palette.accent.copy(alpha = 0.88f) else palette.accent)
                .hoverable(interaction)
                .pointerHoverIcon(PointerIcon.Hand)
                .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onEnable)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Text(
                text = if (s.isRussian) "\u0412\u043A\u043B\u044E\u0447\u0438\u0442\u044C \u0440\u0435\u0436\u0438\u043C \u043E\u0442\u043B\u0430\u0434\u043A\u0438" else "Enable Debug Mode",
                color = palette.onAccent,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}
