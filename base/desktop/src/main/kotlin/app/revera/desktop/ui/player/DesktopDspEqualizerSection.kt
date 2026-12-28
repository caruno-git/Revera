/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.audio.DesktopEqBands
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAutoEqProfile
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopEqPreset
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val DefaultEqConfig = DesktopDspConfig()

private data class QuickEqPresetItem(
    val preset: DesktopEqPreset,
    val labelEn: String,
    val labelRu: String,
)

private val QuickEqPresetsRow1 = listOf(
    QuickEqPresetItem(DesktopEqPreset.FLAT, "Flat", "\u0420\u043E\u0432\u043D\u044B\u0439"),
    QuickEqPresetItem(DesktopEqPreset.BASS_BOOST, "Bass Boost", "\u0411\u0430\u0441"),
    QuickEqPresetItem(DesktopEqPreset.VOCAL, "Vocal", "\u0412\u043E\u043A\u0430\u043B"),
)

private val QuickEqPresetsRow2 = listOf(
    QuickEqPresetItem(DesktopEqPreset.ACOUSTIC, "Acoustic", "\u0410\u043A\u0443\u0441\u0442\u0438\u043A\u0430"),
    QuickEqPresetItem(DesktopEqPreset.BASS_CUT, "Late Night", "\u041D\u043E\u0447\u043D\u043E\u0439"),
    QuickEqPresetItem(DesktopEqPreset.ELECTRONIC, "Electronic", "\u042D\u043B\u0435\u043A\u0442\u0440\u043E"),
)

internal fun localizedEqPresetName(preset: DesktopEqPreset, isRussian: Boolean): String {
    if (!isRussian) return preset.displayName
    return when (preset) {
        DesktopEqPreset.FLAT -> "\u0420\u043E\u0432\u043D\u044B\u0439"
        DesktopEqPreset.BASS_BOOST -> "\u0423\u0441\u0438\u043B\u0435\u043D\u0438\u0435 \u0431\u0430\u0441\u0430"
        DesktopEqPreset.BASS_CUT -> "\u041D\u043E\u0447\u043D\u043E\u0439 (\u043C\u0435\u043D\u044C\u0448\u0435 \u0431\u0430\u0441\u0430)"
        DesktopEqPreset.TREBLE_BOOST -> "\u042F\u0440\u043A\u0438\u0435 \u0432\u044B\u0441\u043E\u043A\u0438\u0435"
        DesktopEqPreset.TREBLE_CUT -> "\u041C\u044F\u0433\u043A\u0438\u0435 \u0432\u044B\u0441\u043E\u043A\u0438\u0435"
        DesktopEqPreset.VOCAL -> "\u0412\u043E\u043A\u0430\u043B"
        DesktopEqPreset.ROCK -> "\u0420\u043E\u043A"
        DesktopEqPreset.POP -> "\u041F\u043E\u043F"
        DesktopEqPreset.JAZZ -> "\u0414\u0436\u0430\u0437"
        DesktopEqPreset.CLASSICAL -> "\u041A\u043B\u0430\u0441\u0441\u0438\u043A\u0430"
        DesktopEqPreset.ELECTRONIC -> "\u042D\u043B\u0435\u043A\u0442\u0440\u043E\u043D\u0438\u043A\u0430"
        DesktopEqPreset.HIP_HOP -> "\u0425\u0438\u043F-\u0445\u043E\u043F"
        DesktopEqPreset.ACOUSTIC -> "\u0410\u043A\u0443\u0441\u0442\u0438\u043A\u0430"
        DesktopEqPreset.SPOKEN_WORD -> "\u041F\u043E\u0434\u043A\u0430\u0441\u0442\u044B \u0438 \u0440\u0435\u0447\u044C"
        DesktopEqPreset.CUSTOM -> "\u0421\u0432\u043E\u0439"
    }
}

private fun applyEqPreset(cur: DesktopDspConfig, preset: DesktopEqPreset): DesktopDspConfig =
    if (preset == DesktopEqPreset.CUSTOM) {
        cur.copy(
            eqEnabled = true,
            eqPreset = DesktopEqPreset.CUSTOM,
            autoEqEnabled = false,
            fixedBands = false,
        )
    } else {
        cur.copy(
            eqEnabled = true,
            eqPreset = preset,
            bandGainsDb = preset.gainsDb.toList(),
            preampDb = preset.preampDb,
            autoEqEnabled = false,
            fixedBands = false,
        )
    }

@Composable
internal fun DesktopSoundPresetsAndEqSection(
    dsp: DesktopDspConfig,
    onUpdateDsp: ((DesktopDspConfig) -> DesktopDspConfig) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val bands = remember(dsp.bandGainsDb) {
        List(DesktopEqBands.COUNT) { idx -> dsp.bandGainsDb.getOrElse(idx) { 0f } }
    }
    var presetMenuExpanded by remember { mutableStateOf(false) }

    val activePresetLabel = if (dsp.autoEqEnabled && !dsp.autoEqName.isNullOrBlank()) {
        "AutoEQ"
    } else {
        localizedEqPresetName(dsp.eqPreset, s.isRussian)
    }
    val canResetEq = remember(dsp.bandGainsDb, dsp.preampDb, dsp.autoEqEnabled, dsp.eqPreset) {
        dsp.autoEqEnabled ||
            abs(dsp.preampDb) > 0.05f ||
            dsp.bandGainsDb.any { abs(it) > 0.05f } ||
            dsp.eqPreset != DefaultEqConfig.eqPreset
    }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. Sound Presets at the very top: 6 quick chips + full preset dropdown + master EQ toggle.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = if (s.isRussian) "\u041F\u0440\u0435\u0441\u0435\u0442\u044B \u0437\u0432\u0443\u0447\u0430\u043D\u0438\u044F" else "Sound Presets",
                color = palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )

            Box {
                DspPresetDropdownTrigger(
                    label = activePresetLabel,
                    expanded = presetMenuExpanded,
                    contentDescription = if (s.isRussian) {
                        "\u041F\u0440\u0435\u0441\u0435\u0442 \u044D\u043A\u0432\u0430\u043B\u0430\u0439\u0437\u0435\u0440\u0430: $activePresetLabel"
                    } else {
                        "Equalizer preset: $activePresetLabel"
                    },
                    onClick = { presetMenuExpanded = true },
                )
                DropdownMenu(
                    expanded = presetMenuExpanded,
                    onDismissRequest = { presetMenuExpanded = false },
                    containerColor = if (palette.isImmersive) palette.glassFill.copy(alpha = 0.94f) else palette.surfaceRaised,
                    shape = DspMenuShape,
                    border = BorderStroke(0.5.dp, if (palette.isImmersive) palette.glassEdge else palette.border),
                ) {
                    Column(
                        modifier = Modifier
                            .width(196.dp)
                            .heightIn(max = 280.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        DesktopEqPreset.entries.forEach { preset ->
                            val selected = dsp.eqEnabled && !dsp.autoEqEnabled && dsp.eqPreset == preset
                            DspPresetMenuRow(
                                label = localizedEqPresetName(preset, s.isRussian),
                                selected = selected,
                                onClick = {
                                    presetMenuExpanded = false
                                    onUpdateDsp { cur -> applyEqPreset(cur, preset) }
                                },
                            )
                        }
                    }
                }
            }

            DspCompactSwitch(
                checked = dsp.eqEnabled,
                onCheckedChange = { enabled ->
                    onUpdateDsp { cur ->
                        cur.copy(
                            eqEnabled = enabled,
                            autoEqEnabled = if (!enabled) false else cur.autoEqEnabled,
                        )
                    }
                },
                contentDescription = if (s.isRussian) "\u0412\u043A\u043B\u044E\u0447\u0438\u0442\u044C \u044D\u043A\u0432\u0430\u043B\u0430\u0439\u0437\u0435\u0440" else "Toggle equalizer",
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(QuickEqPresetsRow1, QuickEqPresetsRow2).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    rowItems.forEach { item ->
                        val isSelected = dsp.eqEnabled && !dsp.autoEqEnabled && dsp.eqPreset == item.preset
                        DesktopDspChip(
                            label = if (s.isRussian) item.labelRu else item.labelEn,
                            selected = isSelected,
                            onClick = { onUpdateDsp { cur -> applyEqPreset(cur, item.preset) } },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        DspHairline(modifier = Modifier.padding(vertical = 2.dp))

        // 2. 10-Band Equalizer spline canvas + 34.dp Reset EQ action.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (s.isRussian) "10-\u043F\u043E\u043B\u043E\u0441\u043D\u044B\u0439 \u044D\u043A\u0432\u0430\u043B\u0430\u0439\u0437\u0435\u0440" else "10-Band Equalizer",
                color = palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            EqFlatTextAction(
                label = if (s.isRussian) "\u0421\u0431\u0440\u043E\u0441\u0438\u0442\u044C EQ" else "Reset EQ",
                enabled = canResetEq,
                onClick = {
                    onUpdateDsp { cur ->
                        cur.copy(
                            eqPreset = DefaultEqConfig.eqPreset,
                            bandGainsDb = List(DesktopEqBands.COUNT) { 0f },
                            preampDb = 0f,
                            autoEqEnabled = false,
                            fixedBands = false,
                        )
                    }
                },
            )
        }

        DesktopDspGraphicEqCanvas(
            bands = bands,
            enabled = dsp.eqEnabled,
            activeSourceLabel = if (dsp.autoEqEnabled && !dsp.autoEqName.isNullOrBlank()) {
                "AutoEQ: ${dsp.autoEqName}"
            } else {
                ""
            },
            onBandChange = { bandIdx, nextDb ->
                val snapped = (nextDb * 2f).roundToInt() / 2f
                onUpdateDsp { cur ->
                    val updated = List(DesktopEqBands.COUNT) { i ->
                        if (i == bandIdx) snapped else cur.bandGainsDb.getOrElse(i) { 0f }
                    }
                    cur.copy(
                        eqEnabled = true,
                        eqPreset = DesktopEqPreset.CUSTOM,
                        bandGainsDb = updated,
                        autoEqEnabled = false,
                        fixedBands = false,
                    )
                }
            },
        )
    }
}

@Composable
internal fun DesktopAutoEqAdvancedSection(
    services: DesktopAppServices,
    dsp: DesktopDspConfig,
    browserExpanded: Boolean,
    onToggleBrowser: () -> Unit,
    onOpenImport: () -> Unit,
    onUpdateDsp: ((DesktopDspConfig) -> DesktopDspConfig) -> Unit,
    onSelectAutoEq: (DesktopAutoEqProfile) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DspResettableSliderRow(
            label = if (s.isRussian) "\u041F\u0440\u0435\u0434\u0443\u0441\u0438\u043B\u0438\u0442\u0435\u043B\u044C (Preamp)" else "Preamp Gain",
            valueText = String.format(Locale.ROOT, "%+.1f dB", dsp.preampDb),
            value = dsp.preampDb,
            valueRange = DesktopEqBands.PREAMP_MIN_DB..DesktopEqBands.PREAMP_MAX_DB,
            defaultValue = 0f,
            enabled = dsp.eqEnabled,
            onValueChange = { preamp ->
                val snapped = (preamp * 2f).roundToInt() / 2f
                onUpdateDsp { cur ->
                    cur.copy(
                        eqEnabled = true,
                        eqPreset = DesktopEqPreset.CUSTOM,
                        preampDb = snapped,
                        autoEqEnabled = false,
                        fixedBands = false,
                    )
                }
            },
            onReset = {
                onUpdateDsp { cur ->
                    cur.copy(eqPreset = DesktopEqPreset.CUSTOM, preampDb = 0f, autoEqEnabled = false, fixedBands = false)
                }
            },
        )

        DspHairline()

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DspToggleRow(
                title = if (s.isRussian) "\u041F\u0440\u043E\u0444\u0438\u043B\u0438 \u043D\u0430\u0443\u0448\u043D\u0438\u043A\u043E\u0432 AutoEQ" else "AutoEQ Headphone Profiles",
                subtitle = if (s.isRussian) {
                    "\u041A\u043E\u0440\u0440\u0435\u043A\u0446\u0438\u044F \u0410\u0427\u0425 \u043F\u043E\u0434 \u043A\u043E\u043D\u043A\u0440\u0435\u0442\u043D\u0443\u044E \u043C\u043E\u0434\u0435\u043B\u044C \u043D\u0430\u0443\u0448\u043D\u0438\u043A\u043E\u0432"
                } else {
                    "Frequency compensation matched to your headphone model"
                },
                checked = dsp.autoEqEnabled,
                onCheckedChange = { enabled ->
                    if (enabled && dsp.autoEqName.isNullOrBlank()) {
                        if (!browserExpanded) onToggleBrowser()
                    } else {
                        onUpdateDsp { cur ->
                            cur.copy(
                                autoEqEnabled = enabled,
                                eqEnabled = if (enabled) true else cur.eqEnabled,
                                fixedBands = if (enabled) cur.fixedBands else false,
                            )
                        }
                    }
                },
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Headphones,
                    contentDescription = null,
                    tint = if (dsp.autoEqEnabled) palette.accent else palette.textMuted,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = dsp.autoEqName ?: if (s.isRussian) {
                        "\u041F\u0440\u043E\u0444\u0438\u043B\u044C \u043D\u0430\u0443\u0448\u043D\u0438\u043A\u043E\u0432 \u043D\u0435 \u0432\u044B\u0431\u0440\u0430\u043D"
                    } else {
                        "No headphone profile selected"
                    },
                    color = if (dsp.autoEqEnabled) palette.textPrimary else palette.textMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DesktopDspActionButton(
                    label = when {
                        browserExpanded && s.isRussian -> "\u0421\u043A\u0440\u044B\u0442\u044C \u0441\u043F\u0438\u0441\u043E\u043A"
                        browserExpanded -> "Hide Profiles"
                        s.isRussian -> "\u0412\u044B\u0431\u0440\u0430\u0442\u044C \u043F\u0440\u043E\u0444\u0438\u043B\u044C"
                        else -> "Browse Profiles"
                    },
                    onClick = onToggleBrowser,
                    modifier = Modifier.weight(1f),
                )
                DesktopDspActionButton(
                    label = if (s.isRussian) "\u0418\u043C\u043F\u043E\u0440\u0442 .txt" else "Import .txt",
                    onClick = onOpenImport,
                    modifier = Modifier.weight(1f),
                )
            }

            if (browserExpanded) {
                AutoEqBrowserSection(
                    services = services,
                    activeProfileName = dsp.autoEqName,
                    onSelectProfile = onSelectAutoEq,
                )
            }
        }
    }
}

@Composable
internal fun DspPresetDropdownTrigger(
    label: String,
    expanded: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    Row(
        modifier = modifier
            .height(34.dp)
            .widthIn(max = 128.dp)
            .clip(DspControlShape)
            .background(if (expanded || hovered) dspTonalHoverFill(palette) else dspTonalFill(palette))
            .dspFocusRing(focused, DspControlShape, dspFocusRingColor(palette))
            .focusable(interactionSource = interactionSource)
            .hoverable(interactionSource = interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .semantics { this.contentDescription = contentDescription }
            .clickable(interactionSource, indication = null, role = Role.Button, onClick = onClick)
            .padding(start = 10.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            color = palette.textPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(
            imageVector = Icons.Rounded.ExpandMore,
            contentDescription = null,
            tint = palette.textSecondary,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
internal fun DspPresetMenuRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DspControlShape)
            .background(
                when {
                    selected -> dspActiveSegmentFill(palette)
                    hovered -> dspTonalHoverFill(palette)
                    else -> Color.Transparent
                },
            )
            .dspFocusRing(focused, DspControlShape, dspFocusRingColor(palette))
            .focusable(interactionSource = interactionSource)
            .hoverable(interactionSource = interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else palette.textPrimary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@Composable
private fun EqFlatTextAction(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    Box(
        modifier = Modifier
            .height(34.dp)
            .clip(DspControlShape)
            .background(if (enabled && hovered) dspTonalHoverFill(palette) else Color.Transparent)
            .dspFocusRing(focused, DspControlShape, dspFocusRingColor(palette))
            .focusable(enabled = enabled, interactionSource = interactionSource)
            .hoverable(interactionSource = interactionSource, enabled = enabled)
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .clickable(interactionSource, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = when {
                !enabled -> palette.textMuted.copy(alpha = 0.50f)
                hovered -> palette.textPrimary
                else -> palette.textSecondary
            },
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}
