/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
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
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopThinSlider
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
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
fun DesktopDspPanel(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
    showCloseButton: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val dsp by services.playback.dsp.collectAsState()
    val playbackSlice by remember(services.playback) {
        services.playback.playback
            .map { Triple(it.currentTrack, it.stats.dspBypassActive, it.currentTrack?.source) }
            .distinctUntilChanged()
    }.collectAsState(initial = services.playback.playback.value.let { Triple(it.currentTrack, it.stats.dspBypassActive, it.currentTrack?.source) })
    val extensions by services.extensions.extensions.collectAsState()
    val sleepTimerRemainingMs by services.playback.sleepTimerRemainingMs.collectAsState()
    val sleepTimerEndOfTrack by services.playback.sleepTimerEndOfTrack.collectAsState()
    val abLoop by services.playback.abLoop.collectAsState()
    val scrollState = rememberScrollState()
    val hasAudioExtension = remember(extensions) { services.extensions.audioSourceIds().isNotEmpty() }
    val isSpotifyWebDrm = playbackSlice.third == DesktopTrackSource.SPOTIFY_WEB && !hasAudioExtension

    var autoEqBrowserExpanded by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }

    val updateDsp: ((DesktopDspConfig) -> DesktopDspConfig) -> Unit = { transform ->
        scope.launch { services.playback.updateDsp(transform) }
    }
    val applyAutoEqProfile: (DesktopAutoEqProfile) -> Unit = { profile ->
        updateDsp { cur ->
            cur.copy(
                eqEnabled = true,
                eqPreset = DesktopEqPreset.CUSTOM,
                bandGainsDb = profile.gainsDb.take(DesktopEqBands.COUNT).let { list ->
                    if (list.size == DesktopEqBands.COUNT) {
                        list
                    } else {
                        List(DesktopEqBands.COUNT) { list.getOrElse(it) { 0f } }
                    }
                },
                preampDb = profile.preampDb.coerceIn(DesktopEqBands.PREAMP_MIN_DB, DesktopEqBands.PREAMP_MAX_DB),
                fixedBands = profile.fixedBands,
                autoEqName = profile.name,
                autoEqEnabled = true,
            )
        }
    }

    val bypassActive = playbackSlice.second
    val panelBackground = Color.Transparent

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(panelBackground),
    ) {
        DesktopDrawerHeader(
            title = s.t("panel.dsp_title"),
            subtitle = if (bypassActive) "Bit-Perfect Bypass" else "DSP Active",
            showCloseButton = false,
            actions = {
                TextButton(
                    onClick = { updateDsp { DesktopDspConfig() } },
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.RestartAlt,
                        contentDescription = null,
                        tint = palette.textSecondary,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = s.t("common.reset"),
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (showCloseButton) {
                    DesktopIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = s.t("panel.close"),
                        onClick = { navigator.closeRightPanel() },
                        size = 30.dp,
                        iconSize = 18.dp,
                    )
                }
            },
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (isSpotifyWebDrm) {
                    SpotifyDrmDspNotice(
                        onOpenExtensions = { navigator.navigate(DesktopRoute.Extensions) },
                    )
                }

                DspStatusAndBypassBlock(
                    dsp = dsp,
                    bypassActive = bypassActive,
                    onToggleBypass = { enabled ->
                        updateDsp { it.copy(bitPerfectBypass = enabled) }
                    },
                )

                DesktopSleepTimerCard(
                    remainingMs = sleepTimerRemainingMs,
                    endOfTrack = sleepTimerEndOfTrack,
                    onSelectMinutes = { minutes ->
                        scope.launch { services.playback.setSleepTimerMinutes(minutes) }
                    },
                    onToggleEndOfTrack = { enabled ->
                        scope.launch { services.playback.setSleepTimerEndOfTrack(enabled) }
                    },
                )

                DesktopAbLoopCard(
                    abLoop = abLoop,
                    hasTrack = playbackSlice.first != null,
                    onSetA = { services.playback.setAbLoopPointA() },
                    onSetB = { services.playback.setAbLoopPointB() },
                    onClear = { services.playback.clearAbLoop() },
                )

                HorizontalDivider(color = palette.border, thickness = 1.dp)

                DesktopEqualizerAutoEqSection(
                    services = services,
                    dsp = dsp,
                    browserExpanded = autoEqBrowserExpanded,
                    onToggleBrowser = { autoEqBrowserExpanded = !autoEqBrowserExpanded },
                    onOpenImport = { showImportDialog = true },
                    onUpdateDsp = updateDsp,
                    onSelectAutoEq = { profile ->
                        applyAutoEqProfile(profile)
                        autoEqBrowserExpanded = false
                    },
                )

                HorizontalDivider(color = palette.border, thickness = 1.dp)

                DesktopSpatialReverbSection(dsp = dsp, onUpdateDsp = updateDsp)

                HorizontalDivider(color = palette.border, thickness = 1.dp)

                DesktopSpeedPitchSection(dsp = dsp, onUpdateDsp = updateDsp)

                HorizontalDivider(color = palette.border, thickness = 1.dp)

                DesktopNormalizationTransitionsSection(dsp = dsp, onUpdateDsp = updateDsp)

                Spacer(Modifier.height(12.dp))
            }

            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(scrollState),
                style = desktopScrollbarStyle(palette),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .padding(vertical = 8.dp, horizontal = 2.dp),
            )
        }
    }

    if (showImportDialog) {
        DesktopGraphicEqImportDialog(
            services = services,
            onDismiss = { showImportDialog = false },
            onImport = applyAutoEqProfile,
        )
    }
}

@Composable
private fun SpotifyDrmDspNotice(onOpenExtensions: () -> Unit) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    Surface(
        color = palette.warning.copy(alpha = 0.12f),
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, palette.warning.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(s.t("panel.dsp_spotify_drm_title"), color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(s.t("panel.dsp_spotify_drm_body"), color = palette.textSecondary, fontSize = 11.sp, lineHeight = 16.sp)
            DesktopDspActionButton(label = s.t("panel.dsp_open_extensions"), emphasized = true, onClick = onOpenExtensions)
        }
    }
}

@Composable
private fun DspStatusAndBypassBlock(
    dsp: DesktopDspConfig,
    bypassActive: Boolean,
    onToggleBypass: (Boolean) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val badgeShape = RoundedCornerShape(6.dp)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            color = if (bypassActive) palette.surfaceRaised else palette.accent.copy(alpha = 0.12f),
            shape = badgeShape,
            border = BorderStroke(
                1.dp,
                if (bypassActive) palette.border else palette.accent.copy(alpha = 0.55f),
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (bypassActive) palette.textSecondary else palette.accent),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (bypassActive) "Bit-Perfect Bypass" else "DSP Active",
                        color = if (bypassActive) palette.textPrimary else palette.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (bypassActive) {
                            "Zero-copy float PCM path with no signal modification."
                        } else {
                            "Real-time 32-bit float DSP chain with peak safety limiter."
                        },
                        color = palette.textSecondary,
                        fontSize = 11.sp,
                    )
                }
            }
        }

        DesktopSectionToggleRow(
            title = "Bit-Perfect Bypass",
            subtitle = if (dsp.bitPerfectBypass && !dsp.isBypassEligible) {
                "Waiting for active EQ, effects, or speed stages to return flat"
            } else {
                "Bypass DSP pipeline automatically when all stages are flat"
            },
            checked = dsp.bitPerfectBypass,
            onCheckedChange = onToggleBypass,
        )
    }
}

@Composable
private fun DesktopEqualizerAutoEqSection(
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
