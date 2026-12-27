/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.audio.DesktopEqBands
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAutoEqProfile
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopEqPreset
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopThinSlider
import java.util.Locale
import kotlin.math.roundToInt

private val EQ_BAND_LABELS = listOf(
    "31 Hz",
    "62 Hz",
    "125 Hz",
    "250 Hz",
    "500 Hz",
    "1 kHz",
    "2 kHz",
    "4 kHz",
    "8 kHz",
    "16 kHz",
)

@Composable
internal fun DesktopEqualizerAutoEqSection(
    services: DesktopAppServices,
    dsp: DesktopDspConfig,
    browserExpanded: Boolean,
    onToggleBrowser: () -> Unit,
    onOpenImport: () -> Unit,
    onUpdateDsp: ((DesktopDspConfig) -> DesktopDspConfig) -> Unit,
    onSelectAutoEq: (DesktopAutoEqProfile) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val bands = remember(dsp.bandGainsDb) {
        List(DesktopEqBands.COUNT) { idx -> dsp.bandGainsDb.getOrElse(idx) { 0f } }
    }

    DesktopDspSection(title = "Equalizer and AutoEQ") {
        DesktopSectionToggleRow(
            title = "10-Band Equalizer",
            subtitle = if (dsp.autoEqEnabled && !dsp.autoEqName.isNullOrBlank()) {
                "Driven by AutoEQ profile: ${dsp.autoEqName}"
            } else {
                "Preset: ${dsp.eqPreset.displayName}"
            },
            checked = dsp.eqEnabled,
            onCheckedChange = { enabled ->
                onUpdateDsp { cur ->
                    cur.copy(
                        eqEnabled = enabled,
                        autoEqEnabled = if (!enabled) false else cur.autoEqEnabled,
                    )
                }
            },
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DesktopEqPreset.entries.forEach { preset ->
                val selected = dsp.eqEnabled && !dsp.autoEqEnabled && dsp.eqPreset == preset
                DesktopDspChip(
                    label = preset.displayName,
                    selected = selected,
                    onClick = {
                        onUpdateDsp { cur ->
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
                        }
                    },
                )
            }
        }

        DesktopLabeledSlider(
            label = "Preamp",
            valueText = String.format(Locale.ROOT, "%+.1f dB", dsp.preampDb),
            value = dsp.preampDb,
            valueRange = DesktopEqBands.PREAMP_MIN_DB..DesktopEqBands.PREAMP_MAX_DB,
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
        )

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (idx in 0 until DesktopEqBands.COUNT) {
                val gain = bands[idx]
                EqBandSliderRow(
                    freqLabel = EQ_BAND_LABELS[idx],
                    gainDb = gain,
                    enabled = dsp.eqEnabled,
                    onGainChange = { nextDb ->
                        val snapped = (nextDb * 2f).roundToInt() / 2f
                        onUpdateDsp { cur ->
                            val updated = List(DesktopEqBands.COUNT) { i ->
                                if (i == idx) snapped else cur.bandGainsDb.getOrElse(i) { 0f }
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

        Spacer(Modifier.height(4.dp))
        HorizontalDivider(color = palette.border.copy(alpha = 0.6f), thickness = 1.dp)
        Spacer(Modifier.height(2.dp))

        DesktopSectionToggleRow(
            title = "AutoEQ Headphone Compensation",
            subtitle = dsp.autoEqName ?: "No headphone profile selected",
            checked = dsp.autoEqEnabled,
            onCheckedChange = { enabled ->
                if (enabled && dsp.autoEqName.isNullOrBlank()) {
                    if (!browserExpanded) {
                        onToggleBrowser()
                    }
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
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Headphones,
                contentDescription = null,
                tint = if (dsp.autoEqEnabled) palette.accent else palette.textMuted,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = dsp.autoEqName ?: "Select or import a headphone curve",
                color = if (dsp.autoEqEnabled) palette.textPrimary else palette.textMuted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DesktopDspActionButton(
                label = if (browserExpanded) "Hide Profiles" else "Browse Headphone Profiles",
                onClick = onToggleBrowser,
            )
            DesktopDspActionButton(
                label = "Import GraphicEQ",
                onClick = onOpenImport,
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

@Composable
private fun EqBandSliderRow(
    freqLabel: String,
    gainDb: Float,
    enabled: Boolean,
    onGainChange: (Float) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val minDb = DesktopEqBands.MIN_DB
    val maxDb = DesktopEqBands.MAX_DB
    val span = (maxDb - minDb).takeIf { it > 0f } ?: 24f
    val clamped = gainDb.coerceIn(minDb, maxDb)
    val fraction = ((clamped - minDb) / span).coerceIn(0f, 1f)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(26.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = freqLabel,
            color = if (enabled) palette.textSecondary else palette.textMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.width(44.dp),
        )
        DesktopThinSlider(
            value = fraction,
            onValueChange = { f ->
                val mapped = (minDb + f.coerceIn(0f, 1f) * span).coerceIn(minDb, maxDb)
                onGainChange(mapped)
            },
            enabled = enabled,
            idleHeight = 4.dp,
            activeHeight = 7.dp,
            activeColor = when {
                !enabled -> palette.textMuted.copy(alpha = 0.35f)
                palette.isImmersive -> Color.White
                else -> palette.accent
            },
            inactiveColor = Color.White.copy(alpha = if (enabled) 0.18f else 0.08f),
            showThumbOnHover = true,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = String.format(Locale.ROOT, "%+.1f", gainDb),
            color = if (enabled) palette.textPrimary else palette.textMuted,
            style = TextStyle(
                fontSize = 11.sp,
                textAlign = TextAlign.End,
                fontFeatureSettings = "tnum",
            ),
            modifier = Modifier.width(38.dp),
        )
    }
}
