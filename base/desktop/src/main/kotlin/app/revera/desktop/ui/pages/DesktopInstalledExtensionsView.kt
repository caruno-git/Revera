/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.desktopScrollbarStyle

@Composable
internal fun InstalledExtensionsView(
    extensions: List<DesktopExtensionRecord>,
    ready: Boolean,
    onInstallZip: () -> Unit,
    onToggleEnabled: (DesktopExtensionRecord, Boolean) -> Unit,
    onViewLogs: (String) -> Unit,
    onUninstall: (DesktopExtensionRecord) -> Unit,
) {
    val palette = LocalReveraPalette.current
    if (!ready && extensions.isEmpty()) {
        DesktopLoadingState(
            label = "Loading extensions...",
            detail = "Verifying built-in and installed packages",
        )
        return
    }
    if (extensions.isEmpty()) {
        DesktopEmptyState(
            title = "No extensions installed",
            detail = "Install a signed .zip extension package to add audio sources, download resolvers, or lyrics providers.",
            actionLabel = "Install .zip...",
            onAction = onInstallZip,
            icon = Icons.Rounded.Extension,
        )
        return
    }

    val listState = rememberLazyListState()
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(end = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(items = extensions, key = { "ext:${it.id}" }) { ext ->
                ExtensionRecordCard(
                    record = ext,
                    onToggleEnabled = { onToggleEnabled(ext, it) },
                    onViewLogs = { onViewLogs(ext.id) },
                    onUninstall = { onUninstall(ext) },
                )
            }
        }
        VerticalScrollbar(
            adapter = rememberScrollbarAdapter(listState),
            style = desktopScrollbarStyle(palette),
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
        )
    }
}

@Composable
private fun ExtensionRecordCard(
    record: DesktopExtensionRecord,
    onToggleEnabled: (Boolean) -> Unit,
    onViewLogs: () -> Unit,
    onUninstall: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(palette.surface)
            .border(
                width = 1.dp,
                color = if (record.lastError != null) palette.destructive.copy(alpha = 0.45f) else palette.border,
                shape = RoundedCornerShape(6.dp),
            )
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = record.name,
                        color = palette.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "v${record.version}",
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                    )
                    DesktopStatusTag(
                        label = if (record.builtin) "Built-in" else "Installed",
                        color = if (record.builtin) palette.accent else palette.textSecondary,
                    )
                }
                if (record.author.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "By ${record.author} · ${record.id}",
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = record.enabled,
                onCheckedChange = onToggleEnabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = palette.onAccent,
                    checkedTrackColor = palette.accent,
                    checkedBorderColor = palette.accent,
                    uncheckedThumbColor = palette.textSecondary,
                    uncheckedTrackColor = palette.surfaceRaised,
                    uncheckedBorderColor = palette.border,
                ),
            )
        }

        if (record.description.isNotBlank()) {
            Text(
                text = record.description,
                color = palette.textSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
        }

        val lastError = record.lastError
        if (!lastError.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .background(palette.destructive.copy(alpha = 0.12f))
                    .border(1.dp, palette.destructive.copy(alpha = 0.35f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = palette.destructive,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = lastError,
                    color = palette.textPrimary,
                    fontSize = 12.sp,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                record.actions.forEach { action ->
                    DesktopStatusTag(label = action, color = palette.textSecondary)
                }
            }
            Spacer(Modifier.width(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DesktopSecondaryButton(
                    label = if (record.logsCount > 0) "View Logs (${record.logsCount})" else "View Logs",
                    icon = Icons.Rounded.Description,
                    onClick = onViewLogs,
                )
                if (!record.builtin) {
                    DesktopSecondaryButton(
                        label = "Uninstall",
                        icon = Icons.Rounded.DeleteOutline,
                        destructive = true,
                        onClick = onUninstall,
                    )
                }
            }
        }
    }
}
