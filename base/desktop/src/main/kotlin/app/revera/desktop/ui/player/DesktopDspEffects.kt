/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopReverbPreset
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.ReveraEaseOut
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val DefaultEffectsConfig = DesktopDspConfig()

private fun localizedReverbPresetName(preset: DesktopReverbPreset, isRussian: Boolean): String {
    if (!isRussian) return preset.displayName
    return when (preset) {
        DesktopReverbPreset.OFF -> "\u0412\u044B\u043A\u043B"
        DesktopReverbPreset.ROOM -> "\u041A\u043E\u043C\u043D\u0430\u0442\u0430"
        DesktopReverbPreset.HALL -> "\u041A\u043E\u043D\u0446\u0435\u0440\u0442\u043D\u044B\u0439 \u0437\u0430\u043B"
        DesktopReverbPreset.SLOWED -> "Slowed"
        DesktopReverbPreset.CUSTOM -> "\u0421\u0432\u043E\u0439"
    }
}

@Composable
internal fun DesktopDspSection(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalReveraPalette.current
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(text = title, color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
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
    val focused by interactionSource.collectIsFocusedAsState()
    val bg = when {
        !enabled -> dspTonalFill(palette).copy(alpha = 0.5f)
        selected -> dspActiveSegmentFill(palette)
        hovered -> dspTonalHoverFill(palette)
        else -> dspTonalFill(palette)
    }
    val textColor = when {
        !enabled -> palette.textMuted.copy(alpha = 0.55f)
        selected -> palette.textPrimary
        hovered -> palette.textPrimary
        else -> palette.textSecondary
    }

    Box(
        modifier = modifier
            .height(34.dp)
            .clip(DspControlShape)
            .background(bg)
            .then(if (selected) Modifier.border(1.dp, palette.accent.copy(alpha = 0.55f), DspControlShape) else Modifier)
            .dspFocusRing(focused, DspControlShape, dspFocusRingColor(palette))
            .focusable(enabled = enabled, interactionSource = interactionSource)
            .hoverable(interactionSource, enabled = enabled)
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .clickable(interactionSource, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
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
    val focused by interactionSource.collectIsFocusedAsState()
    val bg = when {
        !enabled -> dspTonalFill(palette).copy(alpha = 0.5f)
        emphasized && hovered -> palette.accent.copy(alpha = 0.88f)
        emphasized -> palette.accent
        hovered -> dspTonalHoverFill(palette)
        else -> dspTonalFill(palette)
    }
    val fg = when {
        !enabled -> palette.textMuted.copy(alpha = 0.55f)
        emphasized -> palette.onAccent
        hovered -> palette.textPrimary
        else -> palette.textPrimary.copy(alpha = 0.92f)
    }

    Box(
        modifier = modifier
            .height(34.dp)
            .clip(DspControlShape)
            .background(bg)
            .dspFocusRing(focused, DspControlShape, dspFocusRingColor(palette))
            .focusable(enabled = enabled, interactionSource = interactionSource)
            .hoverable(interactionSource, enabled = enabled)
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .clickable(interactionSource, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun DesktopListeningComfortSection(
    dsp: DesktopDspConfig,
    onUpdateDsp: ((DesktopDspConfig) -> DesktopDspConfig) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val animMs = if (palette.liteGpuMode) 0 else 180

    DesktopDspSection(title = if (s.isRussian) "\u041A\u043E\u043C\u0444\u043E\u0440\u0442\u043D\u043E\u0435 \u043F\u0440\u043E\u0441\u043B\u0443\u0448\u0438\u0432\u0430\u043D\u0438\u0435" else "Listening Comfort") {
        DspResettableSliderRow(
            label = if (s.isRussian) "\u041F\u043B\u0430\u0432\u043D\u044B\u0439 \u043F\u0435\u0440\u0435\u0445\u043E\u0434 (Crossfade)" else "Crossfade",
            valueText = if (dsp.crossfadeSeconds == 0) {
                s.t("settings.off", default = if (s.isRussian) "\u0412\u044B\u043A\u043B" else "Off")
            } else if (s.isRussian) {
                "${dsp.crossfadeSeconds} \u0441"
            } else {
                "${dsp.crossfadeSeconds} s"
            },
            value = dsp.crossfadeSeconds.toFloat(),
            valueRange = 0f..12f,
            defaultValue = 0f,
            steps = 11,
            onValueChange = { secs -> onUpdateDsp { it.copy(crossfadeSeconds = secs.roundToInt().coerceIn(0, 12)) } },
            onReset = { onUpdateDsp { it.copy(crossfadeSeconds = 0) } },
        )
        DspToggleRow(
            title = "AutoMix",
            subtitle = if (s.isRussian) {
                "\u041F\u043B\u0430\u0432\u043D\u044B\u0435 \u043F\u0435\u0440\u0435\u0445\u043E\u0434\u044B \u0432 \u0440\u0438\u0442\u043C \u043C\u0435\u0436\u0434\u0443 \u043F\u043E\u0434\u0445\u043E\u0434\u044F\u0449\u0438\u043C\u0438 \u0442\u0440\u0435\u043A\u0430\u043C\u0438"
            } else {
                "Smooth beat-matched transitions between compatible tracks"
            },
            checked = dsp.autoMixEnabled,
            onCheckedChange = { enabled -> onUpdateDsp { it.copy(autoMixEnabled = enabled) } },
        )
        DspToggleRow(
            title = if (s.isRussian) "\u0420\u043E\u0432\u043D\u0430\u044F \u0433\u0440\u043E\u043C\u043A\u043E\u0441\u0442\u044C" else "Consistent Volume",
            subtitle = if (s.isRussian) {
                "\u0412\u044B\u0440\u0430\u0432\u043D\u0438\u0432\u0430\u0435\u0442 \u0442\u0438\u0445\u0438\u0435 \u0438 \u0433\u0440\u043E\u043C\u043A\u0438\u0435 \u0442\u0440\u0435\u043A\u0438 \u0434\u043E \u043A\u043E\u043C\u0444\u043E\u0440\u0442\u043D\u043E\u0433\u043E \u0443\u0440\u043E\u0432\u043D\u044F"
            } else {
                "Balances quiet and loud tracks to a comfortable listening level"
            },
            checked = dsp.normalizeVolume,
            onCheckedChange = { enabled -> onUpdateDsp { it.copy(normalizeVolume = enabled) } },
        )
        AnimatedVisibility(
            visible = dsp.normalizeVolume,
            enter = expandVertically(tween(animMs, easing = ReveraEaseOut)) + fadeIn(tween(animMs)),
            exit = shrinkVertically(tween(animMs)) + fadeOut(tween(animMs)),
        ) {
            DspResettableSliderRow(
                label = if (s.isRussian) "\u0426\u0435\u043B\u0435\u0432\u043E\u0439 \u0443\u0440\u043E\u0432\u0435\u043D\u044C" else "Target Loudness",
                valueText = String.format(Locale.ROOT, "%.1f LUFS", dsp.normalizeTargetLufs),
                value = dsp.normalizeTargetLufs,
                valueRange = -18f..-10f,
                defaultValue = DefaultEffectsConfig.normalizeTargetLufs,
                enabled = dsp.normalizeVolume,
                onValueChange = { lufs ->
                    val snapped = (lufs * 2f).roundToInt() / 2f
                    onUpdateDsp { it.copy(normalizeVolume = true, normalizeTargetLufs = snapped) }
                },
                onReset = { onUpdateDsp { it.copy(normalizeTargetLufs = DefaultEffectsConfig.normalizeTargetLufs) } },
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
internal fun DesktopSpatialReverbSection(
    dsp: DesktopDspConfig,
    onUpdateDsp: ((DesktopDspConfig) -> DesktopDspConfig) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val animMs = if (palette.liteGpuMode) 0 else 180
    var reverbMenuExpanded by remember { mutableStateOf(false) }
    val activeReverbLabel = if (!dsp.reverbEnabled) {
        localizedReverbPresetName(DesktopReverbPreset.OFF, s.isRussian)
    } else {
        localizedReverbPresetName(dsp.reverbPreset, s.isRussian)
    }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = if (s.isRussian) "\u041F\u0440\u043E\u0441\u0442\u0440\u0430\u043D\u0441\u0442\u0432\u043E \u0438 \u0442\u0435\u043C\u043F" else "Sound Space & Tempo",
            color = palette.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DspToggleRow(
                title = if (s.isRussian) "\u041F\u0440\u043E\u0441\u0442\u0440\u0430\u043D\u0441\u0442\u0432\u0435\u043D\u043D\u044B\u0439 \u0437\u0432\u0443\u043A" else "Spatial Soundstage",
                subtitle = if (s.isRussian) {
                    "\u0414\u0435\u043B\u0430\u0435\u0442 \u0441\u0442\u0435\u0440\u0435\u043E\u0441\u0446\u0435\u043D\u0443 \u0448\u0438\u0440\u0435 \u0438 \u043E\u0431\u044A\u0451\u043C\u043D\u0435\u0435"
                } else {
                    "Opens up stereo width for a wider, room-filling sound"
                },
                checked = dsp.spatialEnabled,
                onCheckedChange = { enabled -> onUpdateDsp { it.copy(spatialEnabled = enabled) } },
            )
            AnimatedVisibility(
                visible = dsp.spatialEnabled,
                enter = expandVertically(tween(animMs, easing = ReveraEaseOut)) + fadeIn(tween(animMs)),
                exit = shrinkVertically(tween(animMs)) + fadeOut(tween(animMs)),
            ) {
                DspResettableSliderRow(
                    label = if (s.isRussian) "\u0428\u0438\u0440\u0438\u043D\u0430 \u0441\u0446\u0435\u043D\u044B" else "Soundstage Width",
                    valueText = String.format(Locale.ROOT, "%.2fx", dsp.spatialWidth),
                    value = dsp.spatialWidth,
                    valueRange = 1.1f..2.5f,
                    defaultValue = DefaultEffectsConfig.spatialWidth,
                    enabled = dsp.spatialEnabled,
                    onValueChange = { width -> onUpdateDsp { it.copy(spatialEnabled = true, spatialWidth = width) } },
                    onReset = { onUpdateDsp { it.copy(spatialWidth = DefaultEffectsConfig.spatialWidth) } },
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (s.isRussian) "\u0410\u043A\u0443\u0441\u0442\u0438\u043A\u0430 \u043F\u043E\u043C\u0435\u0449\u0435\u043D\u0438\u044F" else "Room Acoustics",
                        color = palette.textPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (s.isRussian) {
                            "\u041C\u044F\u0433\u043A\u043E\u0435 \u044D\u0445\u043E \u043A\u043E\u043C\u043D\u0430\u0442\u044B \u0438\u043B\u0438 \u043A\u043E\u043D\u0446\u0435\u0440\u0442\u043D\u043E\u0433\u043E \u0437\u0430\u043B\u0430"
                        } else {
                            "Adds subtle room or concert hall ambiance"
                        },
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                    )
                }
                Box {
                    DspPresetDropdownTrigger(
                        label = activeReverbLabel,
                        expanded = reverbMenuExpanded,
                        contentDescription = if (s.isRussian) {
                            "\u0420\u0435\u0436\u0438\u043C \u0430\u043A\u0443\u0441\u0442\u0438\u043A\u0438: $activeReverbLabel"
                        } else {
                            "Room acoustics preset: $activeReverbLabel"
                        },
                        onClick = { reverbMenuExpanded = true },
                    )
                    DropdownMenu(
                        expanded = reverbMenuExpanded,
                        onDismissRequest = { reverbMenuExpanded = false },
                        containerColor = if (palette.isImmersive) palette.glassFill.copy(alpha = 0.94f) else palette.surfaceRaised,
                        shape = DspMenuShape,
                        border = BorderStroke(0.5.dp, if (palette.isImmersive) palette.glassEdge else palette.border),
                    ) {
                        Column(
                            modifier = Modifier.width(172.dp).padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            DesktopReverbPreset.entries.forEach { preset ->
                                val isSelected = if (preset == DesktopReverbPreset.OFF) {
                                    !dsp.reverbEnabled || dsp.reverbPreset == DesktopReverbPreset.OFF
                                } else {
                                    dsp.reverbEnabled && dsp.reverbPreset == preset
                                }
                                DspPresetMenuRow(
                                    label = localizedReverbPresetName(preset, s.isRussian),
                                    selected = isSelected,
                                    onClick = {
                                        reverbMenuExpanded = false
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
                    }
                }
                DspCompactSwitch(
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
                    contentDescription = if (s.isRussian) "\u0412\u043A\u043B\u044E\u0447\u0438\u0442\u044C \u0430\u043A\u0443\u0441\u0442\u0438\u043A\u0443 \u043F\u043E\u043C\u0435\u0449\u0435\u043D\u0438\u044F" else "Toggle room acoustics",
                )
            }

            AnimatedVisibility(
                visible = dsp.reverbEnabled,
                enter = expandVertically(tween(animMs, easing = ReveraEaseOut)) + fadeIn(tween(animMs)),
                exit = shrinkVertically(tween(animMs)) + fadeOut(tween(animMs)),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DspResettableSliderRow(
                        label = if (s.isRussian) "\u0423\u0440\u043E\u0432\u0435\u043D\u044C \u044D\u0445\u0430" else "Mix",
                        valueText = "${(dsp.reverbMix * 100f).roundToInt()}%",
                        value = dsp.reverbMix,
                        valueRange = 0f..1f,
                        defaultValue = DefaultEffectsConfig.reverbMix,
                        enabled = dsp.reverbEnabled,
                        onValueChange = { mix ->
                            onUpdateDsp { it.copy(reverbEnabled = true, reverbPreset = DesktopReverbPreset.CUSTOM, reverbMix = mix) }
                        },
                        onReset = {
                            onUpdateDsp { it.copy(reverbPreset = DesktopReverbPreset.CUSTOM, reverbMix = DefaultEffectsConfig.reverbMix) }
                        },
                    )
                    DspResettableSliderRow(
                        label = if (s.isRussian) "\u0420\u0430\u0437\u043C\u0435\u0440 \u043F\u043E\u043C\u0435\u0449\u0435\u043D\u0438\u044F" else "Room Size",
                        valueText = "${(dsp.reverbRoomSize * 100f).roundToInt()}%",
                        value = dsp.reverbRoomSize,
                        valueRange = 0f..1f,
                        defaultValue = DefaultEffectsConfig.reverbRoomSize,
                        enabled = dsp.reverbEnabled,
                        onValueChange = { room ->
                            onUpdateDsp { it.copy(reverbEnabled = true, reverbPreset = DesktopReverbPreset.CUSTOM, reverbRoomSize = room) }
                        },
                        onReset = {
                            onUpdateDsp { it.copy(reverbPreset = DesktopReverbPreset.CUSTOM, reverbRoomSize = DefaultEffectsConfig.reverbRoomSize) }
                        },
                    )
                    DspResettableSliderRow(
                        label = if (s.isRussian) "\u041C\u044F\u0433\u043A\u043E\u0441\u0442\u044C (Damping)" else "Damping",
                        valueText = "${(dsp.reverbDamping * 100f).roundToInt()}%",
                        value = dsp.reverbDamping,
                        valueRange = 0f..1f,
                        defaultValue = DefaultEffectsConfig.reverbDamping,
                        enabled = dsp.reverbEnabled,
                        onValueChange = { damping ->
                            onUpdateDsp { it.copy(reverbEnabled = true, reverbPreset = DesktopReverbPreset.CUSTOM, reverbDamping = damping) }
                        },
                        onReset = {
                            onUpdateDsp { it.copy(reverbPreset = DesktopReverbPreset.CUSTOM, reverbDamping = DefaultEffectsConfig.reverbDamping) }
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun DesktopSpeedPitchSection(
    dsp: DesktopDspConfig,
    onUpdateDsp: ((DesktopDspConfig) -> DesktopDspConfig) -> Unit,
) {
    val s = LocalReveraStrings.current
    val slowedActive = dsp.linkPitchToSpeed && dsp.reverbEnabled && dsp.reverbPreset == DesktopReverbPreset.SLOWED
    val canReset = abs(dsp.speed - 1.0f) > 0.005f || abs(dsp.pitch - 1.0f) > 0.005f || dsp.linkPitchToSpeed

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        DspResettableSliderRow(
            label = if (s.isRussian) "\u0421\u043A\u043E\u0440\u043E\u0441\u0442\u044C \u0432\u043E\u0441\u043F\u0440\u043E\u0438\u0437\u0432\u0435\u0434\u0435\u043D\u0438\u044F" else "Playback Speed",
            valueText = String.format(Locale.ROOT, "%.2fx", dsp.speed),
            value = dsp.speed,
            valueRange = 0.5f..2.0f,
            defaultValue = 1.0f,
            onValueChange = { speed ->
                val snapped = (speed * 20f).roundToInt() / 20f
                onUpdateDsp { cur -> cur.copy(speed = snapped, pitch = if (cur.linkPitchToSpeed) snapped else cur.pitch) }
            },
            onReset = {
                onUpdateDsp { cur -> cur.copy(speed = 1.0f, pitch = if (cur.linkPitchToSpeed) 1.0f else cur.pitch) }
            },
        )
        DspResettableSliderRow(
            label = when {
                dsp.linkPitchToSpeed && s.isRussian -> "\u0422\u043E\u043D\u0430\u043B\u044C\u043D\u043E\u0441\u0442\u044C (\u0441\u0432\u044F\u0437\u0430\u043D\u0430 \u0441\u043E \u0441\u043A\u043E\u0440\u043E\u0441\u0442\u044C\u044E)"
                dsp.linkPitchToSpeed -> "Pitch (linked to speed)"
                s.isRussian -> "\u0422\u043E\u043D\u0430\u043B\u044C\u043D\u043E\u0441\u0442\u044C"
                else -> "Pitch"
            },
            valueText = String.format(Locale.ROOT, "%.2fx", if (dsp.linkPitchToSpeed) dsp.speed else dsp.pitch),
            value = if (dsp.linkPitchToSpeed) dsp.speed else dsp.pitch,
            valueRange = 0.5f..2.0f,
            defaultValue = 1.0f,
            enabled = !dsp.linkPitchToSpeed,
            onValueChange = { pitch -> onUpdateDsp { it.copy(pitch = (pitch * 20f).roundToInt() / 20f) } },
            onReset = { onUpdateDsp { it.copy(pitch = 1.0f) } },
        )
        DspToggleRow(
            title = if (s.isRussian) "\u0420\u0435\u0436\u0438\u043C \u043F\u043B\u0451\u043D\u043A\u0438 (Tape)" else "Tape Mode",
            subtitle = if (s.isRussian) {
                "\u041C\u0435\u043D\u044F\u0435\u0442 \u0441\u043A\u043E\u0440\u043E\u0441\u0442\u044C \u0438 \u0442\u043E\u043D\u0430\u043B\u044C\u043D\u043E\u0441\u0442\u044C \u0432\u043C\u0435\u0441\u0442\u0435, \u043A\u0430\u043A \u043D\u0430 \u0432\u0438\u043D\u0438\u043B\u0435 \u0438\u043B\u0438 \u043A\u0430\u0441\u0441\u0435\u0442\u0435"
            } else {
                "Changes speed and pitch together like analog tape"
            },
            checked = dsp.linkPitchToSpeed,
            onCheckedChange = { linked ->
                onUpdateDsp { cur -> cur.copy(linkPitchToSpeed = linked, pitch = if (linked) cur.speed else cur.pitch) }
            },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DesktopDspActionButton(
                label = "Slowed + Reverb",
                emphasized = slowedActive,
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
                modifier = Modifier.weight(1f),
            )
            DesktopDspActionButton(
                label = s.t("common.reset"),
                enabled = canReset,
                onClick = { onUpdateDsp { cur -> cur.copy(speed = 1.0f, pitch = 1.0f, linkPitchToSpeed = false) } },
                modifier = Modifier.weight(0.65f),
            )
        }
    }
}
