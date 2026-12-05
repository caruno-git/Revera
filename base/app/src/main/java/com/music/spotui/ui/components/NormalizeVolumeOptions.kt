package com.music.spotui.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import app.myspoti.engine.VolumeLevel
import com.music.spotui.ui.theme.AppMuted

internal val normalizeVolumeChoices: Map<VolumeLevel?, Int> = mapOf(
    null to R.string.settings_volume_level_off,
    VolumeLevel.LOUD to R.string.settings_volume_level_high,
    VolumeLevel.NORMAL to R.string.settings_volume_level_medium,
    VolumeLevel.QUIET to R.string.settings_volume_level_low,
)

@Composable
internal fun NormalizeVolumeOptions(level: VolumeLevel?, onSelect: (VolumeLevel?) -> Unit) {
    Column(Modifier.selectableGroup()) {
        for ((choice, label) in normalizeVolumeChoices) {
            val selected = level == choice
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelect(choice) })
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Text(stringResource(label), color = AppMuted, fontSize = 16.sp, modifier = Modifier.weight(1f))
                if (selected) Icon(Icons.Filled.Check, contentDescription = null, tint = AppMuted)
            }
        }
    }
    Text(
        stringResource(R.string.settings_normalize_volume_detail),
        color = AppMuted,
        fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
    )
}
