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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

private const val AUTO_SOURCE_SENTINEL = "__auto__"

@Composable
fun DesktopStatsPanel(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
    showCloseButton: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val playback by services.playback.playback.collectAsState()
    val dsp by services.playback.dsp.collectAsState()
    val stats = playback.stats
    val scrollState = rememberScrollState()

    val activeStages = remember(stats) { formatActiveStages(stats) }
    val automixStatus = when {
        stats.automixActive -> "Active"
        dsp.autoMixEnabled -> "Armed"
        else -> "Off"
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.surface),
    ) {
        DesktopDrawerHeader(
            title = "Stats for Nerds",
            subtitle = stats.sourceLabel.ifBlank { "Idle" },
            showCloseButton = showCloseButton,
            onClose = { navigator.closeRightPanel() },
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
                val playbackError = playback.error
                if (!playbackError.isNullOrBlank()) {
                    Surface(
                        color = palette.destructive.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, palette.destructive.copy(alpha = 0.55f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = palette.destructive,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = playbackError,
                                color = palette.textPrimary,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                            )
                        }
                    }
                }

                StatsGroup(title = "Stream and Decoder") {
                    StatRow(label = "Source", value = stats.sourceLabel.ifBlank { "Idle" })
                    StatRow(label = "Decoder Backend", value = stats.decoderBackend.ifBlank { "Idle" })
                    StatRow(label = "Codec", value = stats.codec.ifBlank { "N/A" })
                    StatRow(label = "Container", value = stats.container.ifBlank { "N/A" })
                    StatRow(
                        label = "Sample Rate",
                        value = if (stats.sampleRateHz > 0) formatSampleRate(stats.sampleRateHz) else "N/A",
                    )
                    StatRow(
                        label = "Bit Depth",
                        value = if (stats.bitDepth > 0) "${stats.bitDepth}-bit" else "N/A",
                    )
                    StatRow(
                        label = "Bitrate",
                        value = if (stats.bitrateKbps > 0) "${stats.bitrateKbps} kbps" else "N/A",
                    )
                    StatRow(label = "Channels", value = formatChannels(stats.channels))
                    StatRow(label = "Output Device", value = stats.outputDevice.ifBlank { "System Default" })
                }

                HorizontalDivider(color = palette.border, thickness = 1.dp)

                StatsGroup(title = "DSP and Signal Path") {
                    StatRow(
                        label = "DSP Bypass",
                        value = if (stats.dspBypassActive) "Active (Bit-Perfect)" else "Processing",
                        valueColor = if (stats.dspBypassActive) palette.textPrimary else palette.accent,
                    )
                    StatRow(label = "Active Stages", value = activeStages)
                    StatRow(
                        label = "Speed / Pitch",
                        value = String.format(Locale.ROOT, "%.2fx / %.2fx", stats.speedFactor, stats.pitchFactor),
                    )
                    StatRow(
                        label = "Normalization Gain",
                        value = String.format(Locale.ROOT, "%+.1f dB", stats.normalizationGainDb),
                    )
                }

                HorizontalDivider(color = palette.border, thickness = 1.dp)

                StatsGroup(title = "Buffering and Transitions") {
                    StatRow(label = "Buffer Filled", value = "${stats.bufferFilledMs} ms")
                    StatRow(
                        label = "Prefetched Queue",
                        value = if (stats.prefetchedCount == 1) "1 track" else "${stats.prefetchedCount} tracks",
                    )
                    StatRow(
                        label = "Underruns",
                        value = stats.underrunCount.toString(),
                        valueColor = if (stats.underrunCount > 0) palette.warning else palette.textPrimary,
                    )
                    StatRow(
                        label = "AutoMix",
                        value = automixStatus,
                        valueColor = if (stats.automixActive) palette.accent else palette.textPrimary,
                    )
                    val note = stats.automixNote
                    if (!note.isNullOrBlank()) {
                        StatRow(label = "AutoMix Note", value = note)
                    }
                }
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
}

@Composable
fun DesktopDevicesPanel(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
    showCloseButton: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val devices by services.playback.devices.collectAsState()
    val playback by services.playback.playback.collectAsState()
    val extensions by services.extensions.extensions.collectAsState()
    val settings by services.settings.settings.collectAsState()
    val scrollState = rememberScrollState()

    var refreshing by remember { mutableStateOf(false) }
    var transferringDeviceId by remember { mutableStateOf<String?>(null) }
    var switchingSourceId by remember { mutableStateOf<String?>(null) }

    val refreshDevices: () -> Unit = {
        scope.launch {
            refreshing = true
            try {
                services.playback.refreshDevices()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                navigator.showStatus("Failed to refresh devices: ${e.message ?: "unknown error"}")
            } finally {
                refreshing = false
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshDevices()
    }

    val currentTrack = playback.currentTrack
    val audioSourceIds = remember(extensions) { services.extensions.audioSourceIds() }
    val extensionNames = remember(extensions) { extensions.associate { it.id to it.name } }
    val activeSourceOverride = currentTrack?.sourceExtensionId
        ?: currentTrack?.let { settings.perTrackSourceOverrides[it.id] }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.surface),
    ) {
        DesktopDrawerHeader(
            title = "Devices and Source",
            subtitle = currentTrack?.source?.badgeLabel ?: "Local desktop output",
            showCloseButton = showCloseButton,
            onClose = { navigator.closeRightPanel() },
            actions = {
                if (refreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = palette.accent,
                        strokeWidth = 2.dp,
                        trackColor = palette.border,
                        gapSize = 0.dp,
                    )
                } else {
                    DesktopIconButton(
                        icon = Icons.Rounded.Refresh,
                        contentDescription = "Refresh Connect devices",
                        onClick = refreshDevices,
                        size = 30.dp,
                        iconSize = 17.dp,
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
                StatsGroup(title = "Connect Devices") {
                    if (devices.isEmpty()) {
                        Text(
                            text = if (refreshing) {
                                "Scanning for available Connect devices..."
                            } else {
                                "No remote Connect devices detected. Playback remains on this desktop."
                            },
                            color = palette.textMuted,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            devices.forEach { device ->
                                ConnectDeviceRow(
                                    device = device,
                                    transferring = transferringDeviceId == device.id,
                                    onSelect = {
                                        if (device.active || transferringDeviceId != null) return@ConnectDeviceRow
                                        scope.launch {
                                            transferringDeviceId = device.id
                                            try {
                                                services.playback.transferToDevice(device.id)
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                navigator.showStatus(
                                                    "Could not transfer to ${device.name}: ${e.message ?: "unknown error"}",
                                                )
                                            } finally {
                                                transferringDeviceId = null
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = palette.border, thickness = 1.dp)

                StatsGroup(title = "Active Track Audio Source") {
                    if (currentTrack == null) {
                        Text(
                            text = "Play a track to switch its active audio source on the fly.",
                            color = palette.textMuted,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                        )
                    } else {
                        Text(
                            text = "Now playing: ${currentTrack.title}",
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            AudioSourceOptionRow(
                                title = "Automatic",
                                subtitle = "Use configured source priority order",
                                selected = activeSourceOverride.isNullOrBlank(),
                                loading = switchingSourceId == AUTO_SOURCE_SENTINEL,
                                onClick = {
                                    scope.launch {
                                        switchingSourceId = AUTO_SOURCE_SENTINEL
                                        try {
                                            services.playback.playWithSource(currentTrack, null)
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            navigator.showStatus(
                                                "Failed to switch source: ${e.message ?: "unknown error"}",
                                            )
                                        } finally {
                                            switchingSourceId = null
                                        }
                                    }
                                },
                            )
                            audioSourceIds.forEach { sourceId ->
                                val displayName = extensionNames[sourceId] ?: sourceId
                                AudioSourceOptionRow(
                                    title = displayName,
                                    subtitle = sourceId,
                                    selected = activeSourceOverride == sourceId,
                                    loading = switchingSourceId == sourceId,
                                    onClick = {
                                        scope.launch {
                                            switchingSourceId = sourceId
                                            try {
                                                services.playback.playWithSource(currentTrack, sourceId)
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                navigator.showStatus(
                                                    "Failed to play with $displayName: ${e.message ?: "unknown error"}",
                                                )
                                            } finally {
                                                switchingSourceId = null
                                            }
                                        }
                                    },
                                )
                            }
                            if (audioSourceIds.isEmpty()) {
                                Text(
                                    text = "No audio source extensions enabled. Enable extensions in the Extensions page to override sources.",
                                    color = palette.textMuted,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }
                }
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
}
