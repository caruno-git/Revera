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
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Loop
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAbLoopState
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopReverbPreset
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.formatDurationMs
import java.util.Locale
import kotlin.math.roundToInt

private val SleepTimerMinutePresets = listOf(5, 15, 30, 45, 60)

@Composable
internal fun DesktopDspSection(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalReveraPalette.current
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = title, color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        content()
    }
}

@Composable
internal fun DesktopDspChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(7.dp)
    val bg = when {
        !enabled -> palette.surfaceRaised.copy(alpha = 0.5f)
        selected -> palette.accent.copy(alpha = 0.18f)
        hovered -> palette.surfaceHover
        else -> palette.surfaceRaised
    }
    val border = if (!enabled) palette.border.copy(alpha = 0.5f) else if (selected) palette.accent else palette.border
    val textColor = if (!enabled) palette.textMuted.copy(alpha = 0.5f) else if (selected) palette.accent else palette.textSecondary

    Surface(
        color = bg,
        shape = shape,
        border = BorderStroke(1.dp, border),
        modifier = modifier
            .clip(shape)
            .hoverable(interactionSource, enabled = enabled)
            .let { if (enabled) it.pointerHoverIcon(PointerIcon.Hand) else it }
            .clickable(interactionSource, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
        )
    }
}

@Composable
internal fun DesktopDspActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
    enabled: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(7.dp)
    val bg = when {
        !enabled -> palette.surfaceRaised.copy(alpha = 0.5f)
        emphasized && hovered -> palette.accent.copy(alpha = 0.88f)
        emphasized -> palette.accent
        hovered -> palette.surfaceHover
        else -> palette.surfaceRaised
    }
    val fg = if (!enabled) palette.textMuted.copy(alpha = 0.5f) else if (emphasized) palette.onAccent else palette.textPrimary

    Surface(
        color = bg,
        shape = shape,
        border = if (emphasized && enabled) null else BorderStroke(1.dp, palette.border),
        modifier = modifier
            .clip(shape)
            .hoverable(interactionSource, enabled = enabled)
            .let { if (enabled) it.pointerHoverIcon(PointerIcon.Hand) else it }
            .clickable(interactionSource, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

@Composable
internal fun DesktopSleepTimerCard(
    remainingMs: Long?,
    endOfTrack: Boolean,
    onSelectMinutes: (Int?) -> Unit,
    onToggleEndOfTrack: (Boolean) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val active = remainingMs != null || endOfTrack
    val statusText = when {
        remainingMs != null -> formatDurationMs(remainingMs)
        endOfTrack -> "End of Track"
        else -> "Off"
    }

    Surface(
        color = palette.surfaceRaised.copy(alpha = 0.72f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (active) palette.accent.copy(alpha = 0.55f) else palette.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Bedtime,
                        contentDescription = null,
                        tint = if (active) palette.accent else palette.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text("Sleep Timer", color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Text(
                    text = statusText,
                    color = if (active) palette.accent else palette.textMuted,
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DesktopDspChip(
                    label = "Off",
                    selected = !active,
                    onClick = {
                        onToggleEndOfTrack(false)
                        onSelectMinutes(null)
                    },
                )
                SleepTimerMinutePresets.forEach { minutes ->
                    val isSelected = remainingMs != null && !endOfTrack &&
                        ((remainingMs + 59_999L) / 60_000L).toInt() == minutes
                    DesktopDspChip(label = "${minutes}m", selected = isSelected, onClick = { onSelectMinutes(minutes) })
                }
                DesktopDspChip(label = "End of Track", selected = endOfTrack, onClick = { onToggleEndOfTrack(!endOfTrack) })
            }
        }
    }
}

@Composable
internal fun DesktopAbLoopCard(
    abLoop: DesktopAbLoopState,
    hasTrack: Boolean,
    onSetA: () -> Unit,
    onSetB: () -> Unit,
    onClear: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val pointA = abLoop.pointAMs
    val pointB = abLoop.pointBMs
    val statusText = when {
        pointA != null && pointB != null -> "${formatDurationMs(pointA)} -> ${formatDurationMs(pointB)}"
        pointA != null -> "A: ${formatDurationMs(pointA)} -> --:--"
        pointB != null -> "--:-- -> B: ${formatDurationMs(pointB)}"
        else -> "Off"
    }

    Surface(
        color = palette.surfaceRaised.copy(alpha = 0.72f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (abLoop.active) palette.accent.copy(alpha = 0.55f) else palette.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Loop,
                        contentDescription = null,
                        tint = if (abLoop.active) palette.accent else palette.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text("A-B Loop", color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Text(
                    text = statusText,
                    color = if (abLoop.active) palette.accent else palette.textMuted,
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DesktopDspActionButton(
                    label = if (pointA != null) "Set A (${formatDurationMs(pointA)})" else "Set A",
                    emphasized = pointA != null && !abLoop.active,
                    enabled = hasTrack,
                    onClick = onSetA,
                )
                DesktopDspActionButton(
                    label = if (pointB != null) "Set B (${formatDurationMs(pointB)})" else "Set B",
                    emphasized = abLoop.active,
                    enabled = hasTrack,
                    onClick = onSetB,
                )
                DesktopDspActionButton(label = "Clear", enabled = pointA != null || pointB != null, onClick = onClear)
            }
        }
    }
}

@Composable
internal fun DesktopSpatialReverbSection(
    dsp: DesktopDspConfig,
    onUpdateDsp: ((DesktopDspConfig) -> DesktopDspConfig) -> Unit,
) {
    val palette = LocalReveraPalette.current
    DesktopDspSection(title = "Spatial and Reverb") {
        DesktopSectionToggleRow(
            title = "Spatial Stereo Widening",
            subtitle = "Expands stereo soundstage using mid-side processing",
            checked = dsp.spatialEnabled,
            onCheckedChange = { enabled -> onUpdateDsp { it.copy(spatialEnabled = enabled) } },
        )
        DesktopLabeledSlider(
            label = "Stereo Width",
            valueText = String.format(Locale.ROOT, "%.2fx", dsp.spatialWidth),
            value = dsp.spatialWidth,
            valueRange = 1.1f..2.5f,
            enabled = dsp.spatialEnabled,
            onValueChange = { width -> onUpdateDsp { it.copy(spatialEnabled = true, spatialWidth = width) } },
        )
        Spacer(Modifier.height(4.dp))
        HorizontalDivider(color = palette.border.copy(alpha = 0.6f), thickness = 1.dp)
        Spacer(Modifier.height(2.dp))
        DesktopSectionToggleRow(
            title = "Reverb",
            subtitle = "Freeverb room acoustic simulation",
            checked = dsp.reverbEnabled,
            onCheckedChange = { enabled ->
                onUpdateDsp { cur ->
                    val nextPreset = if (enabled && cur.reverbPreset == DesktopReverbPreset.OFF) {
                        DesktopReverbPreset.ROOM
                    } else {
                        cur.reverbPreset
                    }
                    val nextMix = if (enabled && cur.reverbMix <= 0.001f) nextPreset.mix else cur.reverbMix
                    cur.copy(reverbEnabled = enabled, reverbPreset = nextPreset, reverbMix = nextMix)
                }
            },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            DesktopReverbPreset.entries.forEach { preset ->
                val isSelected = if (preset == DesktopReverbPreset.OFF) {
                    !dsp.reverbEnabled || dsp.reverbPreset == DesktopReverbPreset.OFF
                } else {
                    dsp.reverbEnabled && dsp.reverbPreset == preset
                }
                DesktopDspChip(
                    label = preset.displayName,
                    selected = isSelected,
                    onClick = {
                        onUpdateDsp { cur ->
                            when (preset) {
                                DesktopReverbPreset.OFF -> cur.copy(
                                    reverbEnabled = false,
                                    reverbPreset = DesktopReverbPreset.OFF,
                                    reverbMix = 0f,
                                )

                                DesktopReverbPreset.CUSTOM -> cur.copy(
                                    reverbEnabled = true,
                                    reverbPreset = DesktopReverbPreset.CUSTOM,
                                    reverbMix = if (cur.reverbMix <= 0.01f) preset.mix else cur.reverbMix,
                                )

                                else -> cur.copy(
                                    reverbEnabled = true,
                                    reverbPreset = preset,
                                    reverbMix = preset.mix,
                                    reverbRoomSize = preset.roomSize,
                                    reverbDamping = preset.damping,
                                )
                            }
                        }
                    },
                )
            }
        }
        DesktopLabeledSlider(
            label = "Mix",
            valueText = "${(dsp.reverbMix * 100f).roundToInt()}%",
            value = dsp.reverbMix,
            valueRange = 0f..1f,
            enabled = dsp.reverbEnabled,
            onValueChange = { mix ->
                onUpdateDsp { it.copy(reverbEnabled = true, reverbPreset = DesktopReverbPreset.CUSTOM, reverbMix = mix) }
            },
        )
        DesktopLabeledSlider(
            label = "Room Size",
            valueText = "${(dsp.reverbRoomSize * 100f).roundToInt()}%",
            value = dsp.reverbRoomSize,
            valueRange = 0f..1f,
            enabled = dsp.reverbEnabled,
            onValueChange = { room ->
                onUpdateDsp {
                    it.copy(reverbEnabled = true, reverbPreset = DesktopReverbPreset.CUSTOM, reverbRoomSize = room)
                }
            },
        )
        DesktopLabeledSlider(
            label = "Damping",
            valueText = "${(dsp.reverbDamping * 100f).roundToInt()}%",
            value = dsp.reverbDamping,
            valueRange = 0f..1f,
            enabled = dsp.reverbEnabled,
            onValueChange = { damping ->
                onUpdateDsp {
                    it.copy(reverbEnabled = true, reverbPreset = DesktopReverbPreset.CUSTOM, reverbDamping = damping)
                }
            },
        )
    }
}

@Composable
internal fun DesktopSpeedPitchSection(
    dsp: DesktopDspConfig,
    onUpdateDsp: ((DesktopDspConfig) -> DesktopDspConfig) -> Unit,
) {
    DesktopDspSection(title = "Speed, Pitch, and Tape Slowdown") {
        DesktopLabeledSlider(
            label = "Playback Speed",
            valueText = String.format(Locale.ROOT, "%.2fx", dsp.speed),
            value = dsp.speed,
            valueRange = 0.5f..2.0f,
            onValueChange = { speed ->
                val snapped = (speed * 20f).roundToInt() / 20f
                onUpdateDsp { cur -> cur.copy(speed = snapped, pitch = if (cur.linkPitchToSpeed) snapped else cur.pitch) }
            },
        )
        DesktopLabeledSlider(
            label = if (dsp.linkPitchToSpeed) "Pitch (linked to speed)" else "Pitch",
            valueText = String.format(Locale.ROOT, "%.2fx", if (dsp.linkPitchToSpeed) dsp.speed else dsp.pitch),
            value = if (dsp.linkPitchToSpeed) dsp.speed else dsp.pitch,
            valueRange = 0.5f..2.0f,
            enabled = !dsp.linkPitchToSpeed,
            onValueChange = { pitch -> onUpdateDsp { it.copy(pitch = (pitch * 20f).roundToInt() / 20f) } },
        )
        DesktopSectionToggleRow(
            title = "Tape Mode (Link pitch to speed)",
            subtitle = "Resamples rate and pitch together like analog tape",
            checked = dsp.linkPitchToSpeed,
            onCheckedChange = { linked ->
                onUpdateDsp { cur -> cur.copy(linkPitchToSpeed = linked, pitch = if (linked) cur.speed else cur.pitch) }
            },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DesktopDspActionButton(
                label = "Slowed + Reverb",
                emphasized = dsp.linkPitchToSpeed && dsp.reverbEnabled && dsp.reverbPreset == DesktopReverbPreset.SLOWED,
                onClick = {
                    val preset = DesktopReverbPreset.SLOWED
                    onUpdateDsp { cur ->
                        cur.copy(
                            speed = 0.85f,
                            pitch = 0.85f,
                            linkPitchToSpeed = true,
                            reverbEnabled = true,
                            reverbPreset = preset,
                            reverbMix = preset.mix,
                            reverbRoomSize = preset.roomSize,
                            reverbDamping = preset.damping,
                        )
                    }
                },
            )
            DesktopDspActionButton(
                label = "Reset Speed/Pitch",
                onClick = { onUpdateDsp { cur -> cur.copy(speed = 1.0f, pitch = 1.0f, linkPitchToSpeed = false) } },
            )
        }
    }
}

@Composable
internal fun DesktopNormalizationTransitionsSection(
    dsp: DesktopDspConfig,
    onUpdateDsp: ((DesktopDspConfig) -> DesktopDspConfig) -> Unit,
) {
    DesktopDspSection(title = "Normalization and Transitions") {
        DesktopSectionToggleRow(
            title = "Volume Normalization",
            subtitle = "Applies ReplayGain and loudness leveling toward target LUFS",
            checked = dsp.normalizeVolume,
            onCheckedChange = { enabled -> onUpdateDsp { it.copy(normalizeVolume = enabled) } },
        )
        DesktopLabeledSlider(
            label = "Target Loudness",
            valueText = String.format(Locale.ROOT, "%.1f LUFS", dsp.normalizeTargetLufs),
            value = dsp.normalizeTargetLufs,
            valueRange = -18f..-10f,
            enabled = dsp.normalizeVolume,
            onValueChange = { lufs ->
                val snapped = (lufs * 2f).roundToInt() / 2f
                onUpdateDsp { it.copy(normalizeVolume = true, normalizeTargetLufs = snapped) }
            },
        )
        DesktopLabeledSlider(
            label = "Crossfade",
            valueText = if (dsp.crossfadeSeconds == 0) "Off" else "${dsp.crossfadeSeconds} s",
            value = dsp.crossfadeSeconds.toFloat(),
            valueRange = 0f..12f,
            steps = 11,
            onValueChange = { secs ->
                onUpdateDsp { it.copy(crossfadeSeconds = secs.roundToInt().coerceIn(0, 12)) }
            },
        )
        DesktopSectionToggleRow(
            title = "AutoMix",
            subtitle = "Beat-aware seamless transitions between compatible queue tracks",
            checked = dsp.autoMixEnabled,
            onCheckedChange = { enabled -> onUpdateDsp { it.copy(autoMixEnabled = enabled) } },
        )
    }
}
