package com.music.spotui.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.di.YtmRuntime
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone

@Composable
internal fun RecProviderChipRowContent(
    selected: RecProvider,
    immersive: Boolean,
    onSelect: (RecProvider) -> Unit,
    modifier: Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val providers = if (YtmRuntime.chosen) listOf(RecProvider.YTMUSIC) else RecProvider.entries
        providers.forEach { provider ->
            val active = provider == selected || YtmRuntime.chosen
            DiscoveryPillChip(
                label = stringResource(provider.labelRes),
                selected = active,
                immersive = immersive,
                enabled = true,
                unselectedImmersiveBgAlpha = 0.12f,
                unselectedImmersiveTextAlpha = 0.9f,
                verticalPadding = 5.dp,
                fontSize = 11.sp,
                onClick = { onSelect(provider) },
            )
        }
    }
}

@Composable
internal fun QueueMoodChipStripContent(
    activeMood: QueueMood?,
    busy: Boolean,
    immersive: Boolean,
    onSelect: (QueueMood) -> Unit,
    modifier: Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        QueueMood.entries.forEach { mood ->
            DiscoveryPillChip(
                label = stringResource(mood.labelRes),
                selected = activeMood == mood,
                immersive = immersive,
                enabled = !busy,
                unselectedImmersiveBgAlpha = 0.14f,
                unselectedImmersiveTextAlpha = if (busy) 0.55f else 0.92f,
                unselectedClassicTextAlpha = if (busy) 0.55f else 1f,
                verticalPadding = 6.dp,
                fontSize = 12.sp,
                onClick = { onSelect(mood) },
            )
        }
    }
}

@Composable
private fun DiscoveryPillChip(
    label: String,
    selected: Boolean,
    immersive: Boolean,
    enabled: Boolean,
    unselectedImmersiveBgAlpha: Float,
    unselectedImmersiveTextAlpha: Float,
    unselectedClassicTextAlpha: Float = 1f,
    verticalPadding: Dp,
    fontSize: TextUnit,
    onClick: () -> Unit,
) {
    val bg = when {
        selected && immersive -> Color.White
        selected -> AppAccent
        immersive -> Color.White.copy(alpha = unselectedImmersiveBgAlpha)
        else -> tone(0xFF2A2A2A)
    }
    val fg = when {
        selected -> Color.Black
        immersive -> Color.White.copy(alpha = unselectedImmersiveTextAlpha)
        else -> AppText.copy(alpha = unselectedClassicTextAlpha)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(CircleShape)
            .background(bg)
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = verticalPadding),
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = fontSize,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
internal fun SaveQueueDialogContent(
    initialName: String,
    currentId: String?,
    queuedIds: List<String>,
    nextUpIds: List<String>,
    onDismiss: () -> Unit,
    onSave: (name: String, trackIds: List<String>) -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    var includeCurrent by remember { mutableStateOf(!currentId.isNullOrBlank()) }
    var includeNextUp by remember { mutableStateOf(true) }
    val selectedIds = remember(currentId, queuedIds, nextUpIds, includeCurrent, includeNextUp) {
        QueueDiscovery.buildSaveTrackIds(currentId, queuedIds, nextUpIds, includeCurrent, includeNextUp)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ClassicSheetBackground,
        title = { Text(stringResource(R.string.save_queue_as_playlist), color = AppText) },
        text = {
            Column {
                TextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = tone(0xFF3A3A3A),
                        unfocusedContainerColor = tone(0xFF3A3A3A),
                        focusedTextColor = AppText,
                        unfocusedTextColor = AppText,
                        cursorColor = AppAccent,
                        focusedIndicatorColor = AppAccent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                if (!currentId.isNullOrBlank()) {
                    SaveQueueCheckboxRow(
                        label = stringResource(R.string.save_queue_include_current),
                        checked = includeCurrent,
                        onCheckedChange = { includeCurrent = it },
                    )
                }
                if (nextUpIds.isNotEmpty()) {
                    SaveQueueCheckboxRow(
                        label = stringResource(R.string.save_queue_include_upcoming),
                        checked = includeNextUp,
                        onCheckedChange = { includeNextUp = it },
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.save_queue_track_count, selectedIds.size),
                    fontSize = 12.sp,
                    color = AppMuted,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && selectedIds.isNotEmpty(),
                onClick = { onSave(name.trim(), selectedIds) },
            ) {
                Text(stringResource(R.string.create_playlist_create_button), color = AppAccent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.add_to_playlist_button_cancel), color = AppText)
            }
        },
    )
}

@Composable
private fun SaveQueueCheckboxRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) },
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = CheckboxDefaults.colors(
                checkedColor = AppAccent,
                checkmarkColor = Color.Black,
                uncheckedColor = AppMuted,
            ),
        )
        Spacer(Modifier.width(4.dp))
        Text(label, color = AppText, fontSize = 13.sp)
    }
}
