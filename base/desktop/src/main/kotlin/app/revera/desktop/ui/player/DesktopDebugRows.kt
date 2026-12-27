/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopDebugCacheItem
import app.revera.desktop.contracts.DesktopDebugCacheState
import app.revera.desktop.contracts.DesktopDebugEvent
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback

internal val DebugCardShape = RoundedCornerShape(6.dp)
internal val DebugBadgeShape = RoundedCornerShape(4.dp)

internal val DebugColorGreen = Color(0xFF22C55E)
internal val DebugColorAmber = Color(0xFFF59E0B)
internal val DebugColorSky = Color(0xFF38BDF8)
internal val DebugColorViolet = Color(0xFFA78BFA)

@Composable
internal fun DebugCacheBoard(items: List<DesktopDebugCacheItem>, compact: Boolean) {
    val palette = LocalReveraPalette.current
    val visible = remember(items, compact) { items.take(if (compact) 4 else 8) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DebugCardShape)
            .background(palette.surface)
            .border(1.dp, palette.border, DebugCardShape)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "Song Cache & Prefetch (${items.size})",
            color = palette.textSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
        visible.forEachIndexed { idx, item ->
            if (idx > 0) HorizontalDivider(color = palette.separator, thickness = 0.5.dp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DebugBadge(
                    label = cacheStateLabel(item.state),
                    color = cacheStateColor(item.state, palette.destructive, palette.textMuted),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (item.artist.isNotBlank()) "${item.title} — ${item.artist}" else item.title,
                        color = palette.textPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = buildString {
                        append(DesktopDebugMonitorImpl.formatTime(item.updatedAtMs))
                        append(" · ")
                        append(item.source)
                        item.bytes?.takeIf { it > 0L }?.let { append(" · ${DesktopDebugMonitorImpl.formatBytes(it)}") }
                        if (item.note.isNotBlank()) append(" · ${item.note}")
                    }
                    Text(
                        text = meta,
                        color = palette.textMuted,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val durationMs = item.durationMs
                val timingText = durationMs?.let { "$it ms" } ?: "live"
                val timingColor = when {
                    durationMs == null -> DebugColorAmber
                    item.state == DesktopDebugCacheState.FAILED -> palette.destructive
                    else -> debugLatencyColor(durationMs, palette.destructive)
                }
                Text(
                    text = timingText,
                    color = timingColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

@Composable
internal fun DebugEventRow(event: DesktopDebugEvent, compact: Boolean) {
    val palette = LocalReveraPalette.current
    val kindTint = when (event.kind) {
        DesktopDebugEventKind.CACHE -> DebugColorSky
        DesktopDebugEventKind.HTTP -> DebugColorViolet
        DesktopDebugEventKind.HOOK -> palette.accent
        DesktopDebugEventKind.ADBLOCK -> DebugColorGreen
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DebugBadgeShape)
            .background(palette.surfaceRaised.copy(alpha = 0.65f))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = DesktopDebugMonitorImpl.formatTime(event.timestampMs),
                color = palette.textMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
            )
            DebugBadge(label = debugKindLabel(event.kind), color = kindTint)
            Text(
                text = event.source,
                color = palette.textSecondary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            DebugTimingPill(event = event)
        }
        Text(
            text = event.summary,
            color = palette.textPrimary,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = if (compact) 2 else 3,
            overflow = TextOverflow.Ellipsis,
        )
        val detailLine = buildString {
            if (event.detail.isNotBlank()) append(event.detail)
            event.bytes?.takeIf { it > 0L }?.let { b ->
                if (isNotEmpty()) append(" · ")
                append(DesktopDebugMonitorImpl.formatBytes(b))
            }
        }
        if (detailLine.isNotBlank()) {
            Text(
                text = detailLine,
                color = if (event.status == DesktopDebugEventStatus.ERROR) palette.destructive else palette.textMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun DebugFilterChip(
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg = when {
        selected -> Color.White
        hovered -> Color.White.copy(alpha = 0.14f)
        else -> Color.White.copy(alpha = 0.08f)
    }
    val fg = if (selected) Color(0xFF0A0A0D) else palette.textPrimary
    Row(
        modifier = Modifier
            .clip(DebugBadgeShape)
            .background(bg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(text = label, color = fg, fontSize = 11.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
        if (count > 0) {
            Text(
                text = count.toString(),
                color = if (selected) fg.copy(alpha = 0.72f) else palette.textMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

@Composable
internal fun DebugSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val trackFocus = rememberDesktopTextInputFocusCallback()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp)
            .clip(DebugBadgeShape)
            .background(palette.surfaceRaised)
            .border(1.dp, palette.border, DebugBadgeShape)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Rounded.Search, null, tint = palette.textMuted, modifier = Modifier.size(14.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    text = "Filter by extension, song, or host...",
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(
                    fontFamily = LocalTextStyle.current.fontFamily,
                    color = palette.textPrimary,
                    fontSize = 11.sp,
                ),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { trackFocus(it.isFocused) },
            )
        }
        if (query.isNotEmpty()) {
            DesktopIconButton(DesktopReveraIcons.Close, "Clear filter", onClear, size = 22.dp, iconSize = 13.dp)
        }
    }
}

@Composable
private fun DebugTimingPill(event: DesktopDebugEvent) {
    val palette = LocalReveraPalette.current
    val (label, color) = when (event.status) {
        DesktopDebugEventStatus.PENDING -> "IN-FLIGHT" to DebugColorAmber
        DesktopDebugEventStatus.CACHE_HIT -> "${event.durationMs ?: 0} ms HIT" to DebugColorGreen
        DesktopDebugEventStatus.CANCELLED -> "${event.durationMs ?: 0} ms CANCEL" to palette.textMuted
        DesktopDebugEventStatus.ERROR -> "${event.durationMs ?: 0} ms ERR" to palette.destructive
        DesktopDebugEventStatus.OK -> {
            val ms = event.durationMs ?: 0L
            "$ms ms" to debugLatencyColor(ms, palette.destructive)
        }
    }
    DebugBadge(label = label, color = color)
}

@Composable
private fun DebugBadge(label: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(DebugBadgeShape)
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 5.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
        )
    }
}

internal fun debugKindLabel(kind: DesktopDebugEventKind): String = when (kind) {
    DesktopDebugEventKind.CACHE -> "CACHE"
    DesktopDebugEventKind.HTTP -> "HTTP"
    DesktopDebugEventKind.HOOK -> "HOOK"
    DesktopDebugEventKind.ADBLOCK -> "AD"
}

private fun cacheStateLabel(state: DesktopDebugCacheState): String = when (state) {
    DesktopDebugCacheState.RESOLVING -> "RESOLVING"
    DesktopDebugCacheState.CACHING -> "CACHING"
    DesktopDebugCacheState.CACHED -> "CACHED"
    DesktopDebugCacheState.CANCELLED -> "CANCEL"
    DesktopDebugCacheState.FAILED -> "FAILED"
}

private fun cacheStateColor(state: DesktopDebugCacheState, destructive: Color, muted: Color): Color = when (state) {
    DesktopDebugCacheState.RESOLVING -> DebugColorSky
    DesktopDebugCacheState.CACHING -> DebugColorAmber
    DesktopDebugCacheState.CACHED -> DebugColorGreen
    DesktopDebugCacheState.CANCELLED -> muted
    DesktopDebugCacheState.FAILED -> destructive
}

private fun debugLatencyColor(ms: Long, destructive: Color): Color = when {
    ms < 200L -> DebugColorGreen
    ms < 1000L -> DebugColorAmber
    else -> destructive
}
