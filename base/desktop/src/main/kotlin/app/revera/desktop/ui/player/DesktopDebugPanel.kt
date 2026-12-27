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
    val events by services.debug.events.collectAsState()
    val cacheItems by services.debug.activeCaching.collectAsState()
    val inFlight = remember(events) { events.count { it.status == DesktopDebugEventStatus.PENDING } }
    val activeCaching = remember(cacheItems) {
        cacheItems.count { it.state == DesktopDebugCacheState.RESOLVING || it.state == DesktopDebugCacheState.CACHING }
    }
    val subtitle = buildString {
        append("${events.size} events")
        if (inFlight > 0) append(" · $inFlight in-flight")
        if (activeCaching > 0) append(" · $activeCaching caching")
    }

    Column(modifier = modifier.fillMaxSize().background(Color.Transparent)) {
        DesktopDrawerHeader(
            title = "Debug Inspector",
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
                navigator.showStatus("Cleared debug telemetry")
            },
            onExport = {
                scope.launch {
                    exporting = true
                    try {
                        val dir = withContext(Dispatchers.IO) {
                            services.os.pickDirectory("Export Debug Log To", services.os.paths.logsDir)
                        }
                        if (dir != null) {
                            val target = File(dir, "revera-debug-${System.currentTimeMillis()}.txt")
                            val saved = withContext(Dispatchers.IO) { services.debug.exportText(target) }
                            navigator.showStatus("Debug export saved to ${saved.name}")
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        navigator.showStatus(e.message ?: "Debug export failed")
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
                label = "All",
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
                .background(palette.surface)
                .border(1.dp, palette.border, DebugCardShape),
        ) {
            if (filteredEvents.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize().padding(18.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (debugEnabled) {
                            "Play or skip a track to capture live song caching, outgoing HTTP requests, extension hooks, and ms timers."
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DebugCardShape)
            .background(palette.surface)
            .border(1.dp, palette.border, DebugCardShape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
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
            text = if (enabled) "Recording" else "Paused",
            color = if (enabled) palette.textPrimary else palette.textMuted,
            fontSize = 12.sp,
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
            contentDescription = "Export debug log",
            enabled = hasData && !exporting,
            onClick = onExport,
            size = 28.dp,
            iconSize = 16.dp,
        )
        DesktopIconButton(
            icon = Icons.Rounded.DeleteOutline,
            contentDescription = "Clear debug telemetry",
            enabled = hasData,
            onClick = onClear,
            size = 28.dp,
            iconSize = 16.dp,
        )
    }
}

@Composable
private fun DebugDisabledBanner(onEnable: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DebugCardShape)
            .background(palette.surface)
            .border(1.dp, palette.border, DebugCardShape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "Enhanced Debug Mode is off",
            color = palette.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = "Enable it to inspect which songs are caching in real time, when extension HTTP requests go out, and exact millisecond response timers.",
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
                .padding(horizontal = 14.dp, vertical = 7.dp),
        ) {
            Text(
                text = "Enable Debug Mode",
                color = palette.onAccent,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}
