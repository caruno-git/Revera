/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.Device
import app.revera.desktop.contracts.DesktopAudioStats
import app.revera.desktop.ui.LocalReveraPalette
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun StatsGroup(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalReveraPalette.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            color = palette.textPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
        content()
    }
}

@Composable
internal fun StatRow(
    label: String,
    value: String,
    valueColor: Color? = null,
) {
    val palette = LocalReveraPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            color = palette.textSecondary,
            fontSize = 12.sp,
            modifier = Modifier.padding(end = 12.dp),
        )
        Text(
            text = value,
            color = valueColor ?: palette.textPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun ConnectDeviceRow(
    device: Device,
    transferring: Boolean,
    onSelect: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(8.dp)

    val subtitleParts = buildList {
        if (device.type.isNotBlank()) add(device.type)
        if (device.local) add("This device")
        device.volume?.let { v ->
            val pct = if (v <= 1.0) (v * 100.0).roundToInt() else v.roundToInt()
            add("${pct.coerceIn(0, 100)}%")
        }
    }

    Surface(
        color = when {
            device.active -> palette.accent.copy(alpha = 0.14f)
            hovered -> palette.surfaceHover
            else -> palette.surfaceRaised
        },
        shape = shape,
        border = BorderStroke(
            1.dp,
            if (device.active) palette.accent.copy(alpha = 0.65f) else palette.border,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .hoverable(interactionSource)
            .let { if (!device.active) it.pointerHoverIcon(PointerIcon.Hand) else it }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = !device.active && !transferring,
                role = Role.Button,
                onClick = onSelect,
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = deviceIconFor(device.type),
                contentDescription = null,
                tint = if (device.active) palette.accent else palette.textSecondary,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.name,
                    color = if (device.active) palette.accent else palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = if (device.active) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitleParts.isNotEmpty()) {
                    Text(
                        text = subtitleParts.joinToString(" | "),
                        color = palette.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            when {
                transferring -> CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = palette.accent,
                    strokeWidth = 2.dp,
                    trackColor = palette.border,
                    gapSize = 0.dp,
                )

                device.active -> Text(
                    text = "Active",
                    color = palette.accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
internal fun AudioSourceOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    loading: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(8.dp)

    Surface(
        color = when {
            selected -> palette.accent.copy(alpha = 0.14f)
            hovered -> palette.surfaceHover
            else -> palette.surfaceRaised
        },
        shape = shape,
        border = BorderStroke(
            1.dp,
            if (selected) palette.accent.copy(alpha = 0.65f) else palette.border,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = !loading,
                role = Role.RadioButton,
                onClick = onClick,
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = palette.accent,
                    strokeWidth = 2.dp,
                    trackColor = palette.border,
                    gapSize = 0.dp,
                )
            } else {
                Icon(
                    imageVector = if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = if (selected) palette.accent else palette.textMuted,
                    modifier = Modifier.size(17.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = if (selected) palette.accent else palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

internal fun deviceIconFor(type: String): ImageVector = when (type.lowercase(Locale.ROOT)) {
    "computer", "desktop", "laptop" -> Icons.Rounded.Computer
    "smartphone", "phone", "tablet" -> Icons.Rounded.Smartphone
    "speaker", "avr", "cast_audio" -> Icons.Rounded.Speaker
    "tv", "cast_video" -> Icons.Rounded.Tv
    else -> Icons.Rounded.Devices
}

internal fun formatSampleRate(hz: Int): String {
    val khz = if (hz % 1_000 == 0) {
        "${hz / 1_000} kHz"
    } else {
        String.format(Locale.ROOT, "%.1f kHz", hz / 1_000.0)
    }
    return "$hz Hz ($khz)"
}

internal fun formatChannels(channels: Int): String = when (channels) {
    0 -> "N/A"
    1 -> "1 (Mono)"
    2 -> "2 (Stereo)"
    else -> "$channels ch"
}

internal fun formatActiveStages(stats: DesktopAudioStats): String {
    if (stats.dspBypassActive) return "None (Bit-Perfect Bypass)"
    val stages = buildList {
        if (stats.eqActive) add("EQ")
        if (stats.spatialActive) add("Spatial")
        if (stats.reverbActive) add("Reverb")
        if (abs(stats.speedFactor - 1.0f) > 0.005f || abs(stats.pitchFactor - 1.0f) > 0.005f) {
            add("Pitch/Speed")
        }
        if (abs(stats.normalizationGainDb) > 0.05f) add("Normalization")
    }
    return if (stages.isEmpty()) "Limiter Only" else stages.joinToString(", ")
}
