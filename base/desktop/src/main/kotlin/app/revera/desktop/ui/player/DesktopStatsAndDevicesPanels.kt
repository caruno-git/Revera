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
import androidx.compose.material.icons.rounded.Close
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.copyToDesktopClipboard
import app.revera.desktop.ui.desktopScrollbarStyle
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
    val s = LocalReveraStrings.current
    val playback by services.playback.playback.collectAsState()
    val dsp by services.playback.dsp.collectAsState()
    val stats = playback.stats
    val track = playback.currentTrack
    val scrollState = rememberScrollState()
    val activeStages = remember(stats) { formatActiveStages(stats) }
    val automixStatus = when {
        stats.automixActive -> "Active"
        dsp.autoMixEnabled -> "Armed"
        else -> "Off"
    }

    Column(modifier = modifier.fillMaxSize().background(Color.Transparent)) {
        DesktopDrawerHeader(
            title = s.t("panel.stats_title"),
            subtitle = stats.sourceLabel.ifBlank { "Idle" },
            showCloseButton = false,
            actions = {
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

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(scrollState).padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val playbackError = playback.error
                if (!playbackError.isNullOrBlank()) {
                    Surface(
                        color = palette.destructive.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(1.dp, palette.destructive.copy(alpha = 0.55f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = palette.destructive, modifier = Modifier.size(16.dp))
                            Text(playbackError, color = palette.textPrimary, fontSize = 12.sp, lineHeight = 17.sp)
                        }
                    }
                }

                if (track != null) {
                    DesktopDspActionButton(
                        label = s.t("now_playing.show_credits"),
                        onClick = { navigator.openTrackCredits(track.uri, track.title) },
                    )
                }

                StatsGroup(title = "Stream and Decoder") {
                    StatRow("Source", stats.sourceLabel.ifBlank { "Idle" })
                    StatRow("Decoder Backend", stats.decoderBackend.ifBlank { "Idle" })
                    StatRow("Codec", stats.codec.ifBlank { "N/A" })
                    StatRow("Container", stats.container.ifBlank { "N/A" })
                    StatRow("Sample Rate", if (stats.sampleRateHz > 0) formatSampleRate(stats.sampleRateHz) else "N/A")
                    StatRow("Bit Depth", if (stats.bitDepth > 0) "${stats.bitDepth}-bit" else "N/A")
                    StatRow("Bitrate", if (stats.bitrateKbps > 0) "${stats.bitrateKbps} kbps" else "N/A")
                    StatRow("Channels", formatChannels(stats.channels))
                    StatRow("Output Device", stats.outputDevice.ifBlank { "System Default" })
                }

                HorizontalDivider(color = palette.border, thickness = 1.dp)

                StatsGroup(title = "DSP and Signal Path") {
                    StatRow(
                        label = "DSP Bypass",
                        value = if (stats.dspBypassActive) "Active (Bit-Perfect)" else "Processing",
                        valueColor = if (stats.dspBypassActive) palette.textPrimary else palette.accent,
                    )
                    StatRow("Active Stages", activeStages)
                    StatRow("Speed / Pitch", String.format(Locale.ROOT, "%.2fx / %.2fx", stats.speedFactor, stats.pitchFactor))
                    StatRow("Normalization Gain", String.format(Locale.ROOT, "%+.1f dB", stats.normalizationGainDb))
                }

                HorizontalDivider(color = palette.border, thickness = 1.dp)

                StatsGroup(title = "Buffering and Transitions") {
                    StatRow("Buffer Filled", "${stats.bufferFilledMs} ms")
                    StatRow("Prefetched Queue", if (stats.prefetchedCount == 1) "1 track" else "${stats.prefetchedCount} tracks")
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
                        StatRow("AutoMix Note", note)
                    }
                }
            }

            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(scrollState),
                style = desktopScrollbarStyle(palette),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 8.dp, horizontal = 2.dp),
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
    val s = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val devices by services.playback.devices.collectAsState()
    val playback by services.playback.playback.collectAsState()
    val jam by services.playback.jam.collectAsState()
    val extensions by services.extensions.extensions.collectAsState()
    val settings by services.settings.settings.collectAsState()
    val authState by services.auth.state.collectAsState()
    val librespotStatus by services.auth.librespotStatus.collectAsState()
    val scrollState = rememberScrollState()

    var refreshing by remember { mutableStateOf(false) }
    var transferringDeviceId by remember { mutableStateOf<String?>(null) }
    var switchingSourceId by remember { mutableStateOf<String?>(null) }

    val refreshAll: () -> Unit = {
        scope.launch {
            refreshing = true
            try {
                services.playback.refreshDevices()
                services.playback.refreshJam()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                navigator.showStatus("Failed to refresh devices: ${e.message ?: "unknown error"}")
            } finally {
                refreshing = false
            }
        }
    }

    val runJamAction: (String, suspend () -> Unit) -> Unit = { failurePrefix, block ->
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                navigator.showStatus("$failurePrefix: ${e.message ?: "unknown error"}")
            }
        }
    }

    LaunchedEffect(Unit) { refreshAll() }

    val currentTrack = playback.currentTrack
    val audioSourceIds = remember(extensions) { services.extensions.audioSourceIds() }
    val activeSourceOverride = currentTrack?.let { normalizeTrackSourceId(settings.perTrackSourceOverrides[it.id]) }
    val activeSourceName = remember(currentTrack, extensions) {
        currentTrack?.let { resolveActiveSourceShortName(it, extensions) }
    }
    val sourceOptions = remember(
        currentTrack?.uri,
        currentTrack?.id,
        currentTrack?.localPath,
        currentTrack?.isLive,
        authState,
        librespotStatus,
        extensions,
        audioSourceIds,
        activeSourceOverride,
        activeSourceName,
    ) {
        if (currentTrack != null && canSwitchTrackSource(currentTrack)) {
            buildTrackSourceOptions(
                track = currentTrack,
                authState = authState,
                librespotStatus = librespotStatus,
                extensions = extensions,
                audioSourceIds = audioSourceIds,
                currentOverrideId = activeSourceOverride,
                activeSourceName = activeSourceName,
            )
        } else {
            emptyList()
        }
    }

    Column(modifier = modifier.fillMaxSize().background(Color.Transparent)) {
        DesktopDrawerHeader(
            title = s.t("panel.devices_title"),
            subtitle = currentTrack?.source?.badgeLabel ?: "Local desktop output",
            showCloseButton = false,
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
                        contentDescription = s.t("common.refresh"),
                        onClick = refreshAll,
                        size = 30.dp,
                        iconSize = 17.dp,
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

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(scrollState).padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                DesktopJamCard(
                    jam = jam,
                    services = services,
                    busy = jam.busy,
                    onStartReveraRoom = { services.playback.startReveraRoom() },
                    onStartSpotifyJam = { runJamAction("Could not start Jam") { services.playback.startJam() } },
                    onJoinJam = { token -> runJamAction("Could not join session") { services.playback.joinJam(token) } },
                    onLeaveJam = { runJamAction("Could not leave session") { services.playback.leaveJam() } },
                    onEndJam = { runJamAction("Could not end session") { services.playback.endJam() } },
                    onSetMirrorEnabled = { enabled -> services.playback.setJamMirrorEnabled(enabled) },
                    onSetGuestControl = { allow -> services.playback.setJamGuestControl(allow) },
                    onCopyInvite = { url ->
                        if (copyToDesktopClipboard(url)) {
                            navigator.showStatus("Copied invite link")
                        } else {
                            navigator.showStatus("Clipboard is unavailable on this display")
                        }
                    },
                )

                HorizontalDivider(color = palette.border, thickness = 1.dp)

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
                                                navigator.showStatus("Could not transfer to ${device.name}: ${e.message ?: "unknown error"}")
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
                    } else if (sourceOptions.isEmpty()) {
                        Text(
                            text = "Source switching is unavailable for local files, offline downloads, and live radio.",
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
                            sourceOptions.forEach { option ->
                                val key = option.sourceId ?: AUTO_SOURCE_SENTINEL
                                val isSelected = normalizeTrackSourceId(option.sourceId) == activeSourceOverride
                                AudioSourceOptionRow(
                                    title = option.title,
                                    subtitle = option.subtitle.orEmpty(),
                                    selected = isSelected,
                                    loading = switchingSourceId == key || option.isAuthorizing,
                                    onClick = {
                                        scope.launch {
                                            switchingSourceId = key
                                            try {
                                                executeTrackSourceSelection(currentTrack, option, services, navigator)
                                            } finally {
                                                switchingSourceId = null
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(scrollState),
                style = desktopScrollbarStyle(palette),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 8.dp, horizontal = 2.dp),
            )
        }
    }
}
