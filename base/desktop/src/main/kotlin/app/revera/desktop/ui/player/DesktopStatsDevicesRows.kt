/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.Device
import app.revera.desktop.contracts.DesktopAudioStats
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun StatsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    val palette = LocalReveraPalette.current
    Surface(
        color = nowPlayingCardFill(palette),
        shape = NowPlayingCardShape,
        border = if (palette.isAmoled || palette.isImmersive) BorderStroke(0.5.dp, nowPlayingCardHairline(palette)) else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SidePanelSectionHeader(label = title)
            content()
        }
    }
}

@Composable
internal fun StatRow(label: String, value: String, valueColor: Color? = null) {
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
            color = palette.textMuted,
            fontSize = 12.sp,
            modifier = Modifier.padding(end = 12.dp),
        )
        Text(
            text = value,
            color = valueColor ?: palette.textPrimary,
            style = TextStyle(
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = DesktopTabularNumsFeature,
                textAlign = TextAlign.End,
            ),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

@Composable
internal fun ConnectDeviceRow(device: Device, transferring: Boolean, onSelect: () -> Unit) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val selectable = !device.active && !transferring

    val subtitleParts = buildList {
        if (device.type.isNotBlank()) add(device.type)
        if (device.local) add(if (s.isRussian) "\u042D\u0442\u043E \u0443\u0441\u0442\u0440\u043E\u0439\u0441\u0442\u0432\u043E" else "This device")
        device.volume?.let { v ->
            val pct = if (v <= 1.0) (v * 100.0).roundToInt() else v.roundToInt()
            add("${pct.coerceIn(0, 100)}%")
        }
    }

    val bgColor = when {
        device.active -> if (palette.isImmersive) Color.White.copy(alpha = 0.08f) else palette.surfaceRaised
        hovered || focused -> sidePanelHoverFill()
        else -> Color.Transparent
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SidePanelRowShape)
            .background(bgColor)
            .sidePanelFocusRing(focused, SidePanelRowShape, palette.accent)
            .hoverable(interactionSource, enabled = selectable)
            .let { if (selectable) it.pointerHoverIcon(PointerIcon.Hand) else it }
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = selectable,
                role = Role.Button,
                onClick = onSelect,
            )
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = deviceIconFor(device.type),
            contentDescription = null,
            tint = if (device.active) palette.textPrimary else palette.textSecondary,
            modifier = Modifier.size(18.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = device.name,
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = if (device.active) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitleParts.isNotEmpty()) {
                Text(
                    text = subtitleParts.joinToString(" · "),
                    color = palette.textMuted,
                    style = TextStyle(
                        fontSize = 11.5.sp,
                        fontFeatureSettings = DesktopTabularNumsFeature,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        when {
            transferring -> CircularProgressIndicator(
                modifier = Modifier.size(15.dp),
                color = palette.accent,
                strokeWidth = 2.dp,
                trackColor = sidePanelHairlineColor(palette),
                gapSize = 0.dp,
            )

            device.active -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(palette.accent),
                )
                Text(
                    text = if (s.isRussian) "\u0410\u043A\u0442\u0438\u0432\u043D\u043E" else "Active",
                    color = palette.textSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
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
    var focused by remember { mutableStateOf(false) }

    val bgColor = when {
        selected -> if (palette.isImmersive) Color.White.copy(alpha = 0.08f) else palette.surfaceRaised
        hovered || focused -> sidePanelHoverFill()
        else -> Color.Transparent
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SidePanelRowShape)
            .background(bgColor)
            .sidePanelFocusRing(focused, SidePanelRowShape, palette.accent)
            .hoverable(interactionSource, enabled = !loading)
            .let { if (!loading) it.pointerHoverIcon(PointerIcon.Hand) else it }
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = !loading,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                color = palette.accent,
                strokeWidth = 2.dp,
                trackColor = sidePanelHairlineColor(palette),
                gapSize = 0.dp,
            )
        } else {
            Icon(
                imageVector = if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (selected) palette.accent else palette.textMuted,
                modifier = Modifier.size(16.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = title,
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = palette.textMuted,
                    fontSize = 11.5.sp,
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
    val khz = if (hz % 1_000 == 0) "${hz / 1_000} kHz" else String.format(Locale.ROOT, "%.1f kHz", hz / 1_000.0)
    return "$hz Hz ($khz)"
}

internal fun formatChannels(channels: Int, isRussian: Boolean = false): String = when (channels) {
    0 -> "N/A"
    1 -> if (isRussian) "1 (\u041C\u043E\u043D\u043E)" else "1 (Mono)"
    2 -> if (isRussian) "2 (\u0421\u0442\u0435\u0440\u0435\u043E)" else "2 (Stereo)"
    else -> "$channels ch"
}

internal fun formatActiveStages(stats: DesktopAudioStats, isRussian: Boolean = false): String {
    if (stats.dspBypassActive) return if (isRussian) "\u0412\u044B\u043A\u043B (Bit-Perfect)" else "None (Bit-Perfect)"
    val stages = buildList {
        if (stats.eqActive) add("EQ")
        if (stats.spatialActive) add(if (isRussian) "\u041F\u0440\u043E\u0441\u0442\u0440\u0430\u043D\u0441\u0442\u0432\u043E" else "Spatial")
        if (stats.reverbActive) add(if (isRussian) "\u0420\u0435\u0432\u0435\u0440\u0431\u0435\u0440\u0430\u0446\u0438\u044F" else "Reverb")
        if (abs(stats.speedFactor - 1.0f) > 0.005f || abs(stats.pitchFactor - 1.0f) > 0.005f) {
            add(if (isRussian) "\u0422\u0435\u043C\u043F/\u0422\u043E\u043D" else "Speed/Pitch")
        }
        if (abs(stats.normalizationGainDb) > 0.05f) add(if (isRussian) "\u0413\u0440\u043E\u043C\u043A\u043E\u0441\u0442\u044C" else "Normalization")
    }
    return if (stages.isEmpty()) {
        if (isRussian) "\u0422\u043E\u043B\u044C\u043A\u043E \u043B\u0438\u043C\u0438\u0442\u0435\u0440" else "Limiter Only"
    } else {
        stages.joinToString(", ")
    }
}
