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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopTrackCredits
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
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

    Column(modifier = modifier.fillMaxSize().background(if (showCloseButton) palette.surface else Color.Transparent)) {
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
                        shape = RoundedCornerShape(8.dp),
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
    val scrollState = rememberScrollState()

    var refreshing by remember { mutableStateOf(false) }
    var jamBusy by remember { mutableStateOf(false) }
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
            jamBusy = true
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                navigator.showStatus("$failurePrefix: ${e.message ?: "unknown error"}")
            } finally {
                jamBusy = false
            }
        }
    }

    LaunchedEffect(Unit) { refreshAll() }

    val currentTrack = playback.currentTrack
    val audioSourceIds = remember(extensions) { services.extensions.audioSourceIds() }
    val extensionNames = remember(extensions) { extensions.associate { it.id to it.name } }
    val activeSourceOverride = currentTrack?.sourceExtensionId
        ?: currentTrack?.let { settings.perTrackSourceOverrides[it.id] }

    Column(modifier = modifier.fillMaxSize().background(palette.surface)) {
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
                SpotifyJamCard(
                    jam = jam,
                    services = services,
                    busy = jamBusy,
                    onStartJam = { runJamAction("Could not start Jam") { services.playback.startJam() } },
                    onJoinJam = { token -> runJamAction("Could not join Jam") { services.playback.joinJam(token) } },
                    onLeaveJam = { runJamAction("Could not leave Jam") { services.playback.leaveJam() } },
                    onEndJam = { runJamAction("Could not end Jam") { services.playback.endJam() } },
                    onCopyInvite = { url ->
                        if (copyPlayerTextToClipboard(url)) {
                            navigator.showStatus("Copied Jam invite link")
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
                                            navigator.showStatus("Failed to switch source: ${e.message ?: "unknown error"}")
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
                                                navigator.showStatus("Failed to play with $displayName: ${e.message ?: "unknown error"}")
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
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 8.dp, horizontal = 2.dp),
            )
        }
    }
}

@Composable
internal fun DesktopTrackCreditsContent(
    track: DesktopAudioTrack?,
    services: DesktopAppServices,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    var loading by remember(track?.uri) { mutableStateOf(false) }
    var credits by remember(track?.uri) { mutableStateOf<DesktopTrackCredits?>(null) }
    var error by remember(track?.uri) { mutableStateOf<String?>(null) }

    LaunchedEffect(track?.uri) {
        if (track == null) {
            credits = null
            error = null
            loading = false
            return@LaunchedEffect
        }
        loading = true
        error = null
        try {
            credits = services.library.loadTrackCredits(track.uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Could not load track credits."
        } finally {
            loading = false
        }
    }

    val scrollState = rememberScrollState()
    Column(modifier = modifier.fillMaxSize()) {
        DesktopDrawerHeader(title = s.t("now_playing.credits"), subtitle = track?.title, showCloseButton = false)
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val resolved = credits
            when {
                track == null -> CreditsEmptyMessage("No active track", "Start playing a track to view song credits.")
                loading -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(28.dp),
                        color = palette.accent,
                        strokeWidth = 2.5.dp,
                        trackColor = Color.White.copy(alpha = 0.16f),
                        gapSize = 0.dp,
                    )
                }

                error != null -> CreditsEmptyMessage("Credits unavailable", error.orEmpty())
                resolved == null || resolved.roles.isEmpty() -> CreditsEmptyMessage(
                    "No credits available",
                    "Songwriter and production credits were not returned for this track.",
                )

                else -> {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(scrollState).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        resolved.roles.forEach { (roleName, contributors) ->
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(roleName, color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    contributors.forEach { person ->
                                        Surface(
                                            color = Color.White.copy(alpha = 0.10f),
                                            shape = RoundedCornerShape(8.dp),
                                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                                        ) {
                                            Text(person, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
                                        }
                                    }
                                }
                            }
                        }
                        val sourceText = resolved.source?.takeIf { it.isNotBlank() }
                        if (sourceText != null) {
                            Spacer(Modifier.height(4.dp))
                            Text("Source: $sourceText", color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp)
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
    }
}

@Composable
private fun CreditsEmptyMessage(title: String, body: String) {
    Column(
        modifier = Modifier.fillMaxSize().padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(body, color = Color.White.copy(alpha = 0.68f), fontSize = 13.sp, textAlign = TextAlign.Center, lineHeight = 19.sp)
    }
}
