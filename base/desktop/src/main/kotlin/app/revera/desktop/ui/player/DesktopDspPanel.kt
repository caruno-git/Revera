/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.audio.DesktopEqBands
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAutoEqProfile
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopEqPreset
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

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
            .map { it.currentTrack to it.stats.dspBypassActive }
            .distinctUntilChanged()
    }.collectAsState(initial = services.playback.playback.value.let { it.currentTrack to it.stats.dspBypassActive })
    val sleepTimerRemainingMs by services.playback.sleepTimerRemainingMs.collectAsState()
    val sleepTimerEndOfTrack by services.playback.sleepTimerEndOfTrack.collectAsState()
    val abLoop by services.playback.abLoop.collectAsState()
    val scrollState = rememberScrollState()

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
