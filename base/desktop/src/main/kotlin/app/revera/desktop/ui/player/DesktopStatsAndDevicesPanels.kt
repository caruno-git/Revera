/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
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
import app.revera.desktop.ui.look.DesktopListSkeleton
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
    val activeStages = remember(stats, s.isRussian) { formatActiveStages(stats, s.isRussian) }
    val idleLabel = if (s.isRussian) "\u041E\u0436\u0438\u0434\u0430\u043D\u0438\u0435" else "Idle"
    val automixStatus = when {
        stats.automixActive -> if (s.isRussian) "\u0410\u043A\u0442\u0438\u0432\u0435\u043D" else "Active"
        dsp.autoMixEnabled -> if (s.isRussian) "\u0413\u043E\u0442\u043E\u0432" else "Armed"
        else -> s.t("settings.off", default = if (s.isRussian) "\u0412\u044B\u043A\u043B" else "Off")
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent),
    ) {
        SidePanelHeader(
            title = s.t("panel.stats_title"),
            subtitle = stats.sourceLabel.ifBlank { idleLabel },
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
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val playbackError = playback.error
                if (!playbackError.isNullOrBlank()) {
                    SidePanelInlineErrorBanner(message = playbackError)
                }

                if (track != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = track.title,
                            color = palette.textSecondary,
                            fontSize = 12.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 10.dp),
                        )
                        SidePanelActionButton(
                            label = s.t("now_playing.show_credits"),
                            onClick = { navigator.openTrackCredits(track.uri, track.title) },
                        )
                    }
                } else if (playbackError.isNullOrBlank()) {
                    Text(
                        text = if (s.isRussian) {
                            "\u0412\u043E\u0441\u043F\u0440\u043E\u0438\u0437\u0432\u0435\u0434\u0435\u043D\u0438\u0435 \u043E\u0441\u0442\u0430\u043D\u043E\u0432\u043B\u0435\u043D\u043E. \u0412\u043A\u043B\u044E\u0447\u0438\u0442\u0435 \u0442\u0440\u0435\u043A, \u0447\u0442\u043E\u0431\u044B \u0443\u0432\u0438\u0434\u0435\u0442\u044C \u043F\u0430\u0440\u0430\u043C\u0435\u0442\u0440\u044B \u0441\u0438\u0433\u043D\u0430\u043B\u0430."
                        } else {
                            "Playback is idle. Play a track to inspect live audio telemetry."
                        },
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                    )
                }

                StatsGroup(title = if (s.isRussian) "\u0421\u0438\u0433\u043D\u0430\u043B" else "Signal") {
                    StatRow(if (s.isRussian) "\u0418\u0441\u0442\u043E\u0447\u043D\u0438\u043A" else "Source", stats.sourceLabel.ifBlank { idleLabel })
                    StatRow(
                        if (s.isRussian) "\u0427\u0430\u0441\u0442\u043E\u0442\u0430" else "Sample Rate",
                        if (stats.sampleRateHz > 0) formatSampleRate(stats.sampleRateHz) else "N/A",
                    )
                    StatRow(
                        if (s.isRussian) "\u0420\u0430\u0437\u0440\u044F\u0434\u043D\u043E\u0441\u0442\u044C" else "Bit Depth",
                        if (stats.bitDepth > 0) "${stats.bitDepth}-bit" else "N/A",
                    )
                    StatRow(
                        if (s.isRussian) "\u0411\u0438\u0442\u0440\u0435\u0439\u0442" else "Bitrate",
                        if (stats.bitrateKbps > 0) "${stats.bitrateKbps} kbps" else "N/A",
                    )
                    StatRow(
                        if (s.isRussian) "\u041A\u0430\u043D\u0430\u043B\u044B" else "Channels",
                        formatChannels(stats.channels, s.isRussian),
                    )
                    StatRow(
                        if (s.isRussian) "\u0423\u0441\u0442\u0440\u043E\u0439\u0441\u0442\u0432\u043E \u0432\u044B\u0432\u043E\u0434\u0430" else "Output Device",
                        stats.outputDevice.ifBlank { if (s.isRussian) "\u0421\u0438\u0441\u0442\u0435\u043C\u043D\u043E\u0435 \u043F\u043E \u0443\u043C\u043E\u043B\u0447\u0430\u043D\u0438\u044E" else "System Default" },
                    )
                }

                StatsGroup(title = if (s.isRussian) "\u0414\u0435\u043A\u043E\u0434\u0435\u0440" else "Decoder") {
                    StatRow(if (s.isRussian) "\u0414\u0432\u0438\u0436\u043E\u043A" else "Backend", stats.decoderBackend.ifBlank { idleLabel })
                    StatRow(if (s.isRussian) "\u041A\u043E\u0434\u0435\u043A" else "Codec", stats.codec.ifBlank { "N/A" })
                    StatRow(if (s.isRussian) "\u041A\u043E\u043D\u0442\u0435\u0439\u043D\u0435\u0440" else "Container", stats.container.ifBlank { "N/A" })
                }

                StatsGroup(title = if (s.isRussian) "\u041E\u0431\u0440\u0430\u0431\u043E\u0442\u043A\u0430 \u0437\u0432\u0443\u043A\u0430 (DSP)" else "DSP") {
                    StatRow(
                        label = if (s.isRussian) "\u041F\u0440\u044F\u043C\u043E\u0439 \u0432\u044B\u0432\u043E\u0434" else "Bypass",
                        value = if (stats.dspBypassActive) {
                            if (s.isRussian) "\u0410\u043A\u0442\u0438\u0432\u0435\u043D (Bit-Perfect)" else "Active (Bit-Perfect)"
                        } else if (s.isRussian) {
                            "\u041E\u0431\u0440\u0430\u0431\u043E\u0442\u043A\u0430"
                        } else {
                            "Processing"
                        },
                        valueColor = if (stats.dspBypassActive) palette.textPrimary else palette.accent,
                    )
                    StatRow(if (s.isRussian) "\u0410\u043A\u0442\u0438\u0432\u043D\u044B\u0435 \u044D\u0442\u0430\u043F\u044B" else "Active Stages", activeStages)
                    StatRow(
                        if (s.isRussian) "\u0422\u0435\u043C\u043F / \u0422\u043E\u043D" else "Speed / Pitch",
                        String.format(Locale.ROOT, "%.2fx / %.2fx", stats.speedFactor, stats.pitchFactor),
                    )
                    StatRow(
                        if (s.isRussian) "\u0412\u044B\u0440\u0430\u0432\u043D\u0438\u0432\u0430\u043D\u0438\u0435 \u0433\u0440\u043E\u043C\u043A\u043E\u0441\u0442\u0438" else "Normalization Gain",
                        String.format(Locale.ROOT, "%+.1f dB", stats.normalizationGainDb),
                    )
                }

                StatsGroup(title = if (s.isRussian) "\u0411\u0443\u0444\u0435\u0440" else "Buffer") {
                    StatRow(if (s.isRussian) "\u0417\u0430\u043F\u043E\u043B\u043D\u0435\u043D\u0438\u0435 \u0431\u0443\u0444\u0435\u0440\u0430" else "Buffer Filled", "${stats.bufferFilledMs} ms")
                    StatRow(
                        if (s.isRussian) "\u041F\u0440\u0435\u0434\u0437\u0430\u0433\u0440\u0443\u0436\u0435\u043D\u043E" else "Prefetched Queue",
                        if (stats.prefetchedCount == 1) s.t("hero.track_one") else s.tf("hero.track_many", stats.prefetchedCount),
                    )
                    StatRow(
                        label = if (s.isRussian) "\u041F\u0440\u043E\u043F\u0443\u0441\u043A\u0438 (Underruns)" else "Underruns",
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
                        StatRow(if (s.isRussian) "\u0417\u0430\u043C\u0435\u0442\u043A\u0430 AutoMix" else "AutoMix Note", note)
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
    val s = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val devices by services.playback.devices.collectAsState()
    val playback by services.playback.playback.collectAsState()
    val jam by services.playback.jam.collectAsState()
    val extensions by services.extensions.extensions.collectAsState()
    val settings by services.settings.settings.collectAsState()
    val authState by services.auth.state.collectAsState()
    val librespotStatus by services.auth.librespotStatus.collectAsState()
    val slimChromiumStatus by services.auth.slimChromiumStatus.collectAsState()
    val scrollState = rememberScrollState()

    var refreshing by remember { mutableStateOf(false) }
    var refreshError by remember { mutableStateOf<String?>(null) }
    var transferringDeviceId by remember { mutableStateOf<String?>(null) }
    var switchingSourceId by remember { mutableStateOf<String?>(null) }

    val refreshAll: () -> Unit = {
        scope.launch {
            refreshing = true
            refreshError = null
            try {
                services.playback.refreshDevices()
                services.playback.refreshJam()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                services.logger.warn("DevicesPanel", "Failed to refresh devices: ${e.message}")
                val msg = if (s.isRussian) {
                    "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043E\u0431\u043D\u043E\u0432\u0438\u0442\u044C \u0441\u043F\u0438\u0441\u043E\u043A \u0443\u0441\u0442\u0440\u043E\u0439\u0441\u0442\u0432"
                } else {
                    "Could not refresh devices"
                }
                refreshError = msg
                navigator.showStatus(msg)
            } finally {
                refreshing = false
            }
        }
    }

    val runJamAction: (String, suspend () -> Unit) -> Unit = { failureMessage, block ->
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                services.logger.warn("DevicesPanel", "$failureMessage: ${e.message}")
                navigator.showStatus(failureMessage)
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
        slimChromiumStatus,
        settings.slimChromiumSpotifyAudio,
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
                slimChromiumStatus = slimChromiumStatus,
                slimChromiumEnabled = settings.slimChromiumSpotifyAudio,
            )
        } else {
            emptyList()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent),
    ) {
        SidePanelHeader(
            title = s.t("panel.devices_title"),
            subtitle = currentTrack?.source?.badgeLabel ?: if (s.isRussian) "\u0412\u044B\u0432\u043E\u0434 \u043D\u0430 \u044D\u0442\u043E\u0442 \u043A\u043E\u043C\u043F\u044C\u044E\u0442\u0435\u0440" else "Local desktop output",
            showCloseButton = showCloseButton,
            onClose = { navigator.closeRightPanel() },
            actions = {
                if (refreshing) {
                    Box(
                        modifier = Modifier.size(34.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            color = palette.accent,
                            strokeWidth = 2.dp,
                            trackColor = sidePanelHairlineColor(palette),
                            gapSize = 0.dp,
                        )
                    }
                } else {
                    SidePanelIconButton(
                        icon = Icons.Rounded.Refresh,
                        contentDescription = s.t("common.refresh"),
                        onClick = refreshAll,
                        size = 34.dp,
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
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val activeRefreshError = refreshError
                if (!activeRefreshError.isNullOrBlank()) {
                    SidePanelInlineErrorBanner(
                        message = activeRefreshError,
                        actionLabel = s.t("common.retry"),
                        onAction = refreshAll,
                    )
                }

                DesktopJamCard(
                    jam = jam,
                    services = services,
                    busy = jam.busy,
                    onStartReveraRoom = { services.playback.startReveraRoom() },
                    onStartSpotifyJam = {
                        runJamAction(if (s.isRussian) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0437\u0430\u043F\u0443\u0441\u0442\u0438\u0442\u044C Jam" else "Could not start Jam") {
                            services.playback.startJam()
                        }
                    },
                    onJoinJam = { token ->
                        runJamAction(if (s.isRussian) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043F\u0440\u0438\u0441\u043E\u0435\u0434\u0438\u043D\u0438\u0442\u044C\u0441\u044F \u043A \u0441\u0435\u0441\u0441\u0438\u0438" else "Could not join session") {
                            services.playback.joinJam(token)
                        }
                    },
                    onLeaveJam = {
                        runJamAction(if (s.isRussian) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043F\u043E\u043A\u0438\u043D\u0443\u0442\u044C \u0441\u0435\u0441\u0441\u0438\u044E" else "Could not leave session") {
                            services.playback.leaveJam()
                        }
                    },
                    onEndJam = {
                        runJamAction(if (s.isRussian) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0437\u0430\u0432\u0435\u0440\u0448\u0438\u0442\u044C \u0441\u0435\u0441\u0441\u0438\u044E" else "Could not end session") {
                            services.playback.endJam()
                        }
                    },
                    onSetMirrorEnabled = { enabled -> services.playback.setJamMirrorEnabled(enabled) },
                    onSetGuestControl = { allow -> services.playback.setJamGuestControl(allow) },
                    onCopyInvite = { url ->
                        if (copyToDesktopClipboard(url)) {
                            navigator.showStatus(s.t("hero.invite_copied"))
                        } else {
                            navigator.showStatus(
                                if (s.isRussian) "\u0411\u0443\u0444\u0435\u0440 \u043E\u0431\u043C\u0435\u043D\u0430 \u043D\u0435\u0434\u043E\u0441\u0442\u0443\u043F\u0435\u043D" else "Clipboard is unavailable",
                            )
                        }
                    },
                )

                StatsGroup(title = if (s.isRussian) "\u0423\u0441\u0442\u0440\u043E\u0439\u0441\u0442\u0432\u0430 \u0432\u043E\u0441\u043F\u0440\u043E\u0438\u0437\u0432\u0435\u0434\u0435\u043D\u0438\u044F" else "Connect Devices") {
                    if (devices.isEmpty()) {
                        if (refreshing) {
                            DesktopListSkeleton(
                                rowCount = 3,
                                showLeadingArtwork = false,
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        } else {
                            Text(
                                text = if (s.isRussian) {
                                    "\u0414\u0440\u0443\u0433\u0438\u0435 \u0443\u0441\u0442\u0440\u043E\u0439\u0441\u0442\u0432\u0430 \u043D\u0435 \u043D\u0430\u0439\u0434\u0435\u043D\u044B. \u041C\u0443\u0437\u044B\u043A\u0430 \u0432\u043E\u0441\u043F\u0440\u043E\u0438\u0437\u0432\u043E\u0434\u0438\u0442\u0441\u044F \u043D\u0430 \u044D\u0442\u043E\u043C \u043A\u043E\u043C\u043F\u044C\u044E\u0442\u0435\u0440\u0435."
                                } else {
                                    "No remote Connect devices detected. Playback remains on this desktop."
                                },
                                color = palette.textMuted,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                            )
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                                                services.logger.warn("DevicesPanel", "Transfer to ${device.name} failed: ${e.message}")
                                                navigator.showStatus(
                                                    if (s.isRussian) {
                                                        "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043F\u0435\u0440\u0435\u043A\u043B\u044E\u0447\u0438\u0442\u044C \u043D\u0430 ${device.name}"
                                                    } else {
                                                        "Could not switch playback to ${device.name}"
                                                    },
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

                StatsGroup(title = if (s.isRussian) "\u0418\u0441\u0442\u043E\u0447\u043D\u0438\u043A \u0430\u0443\u0434\u0438\u043E \u0434\u043B\u044F \u0442\u0440\u0435\u043A\u0430" else "Active Track Audio Source") {
                    if (currentTrack == null) {
                        Text(
                            text = if (s.isRussian) {
                                "\u0412\u043A\u043B\u044E\u0447\u0438\u0442\u0435 \u0442\u0440\u0435\u043A, \u0447\u0442\u043E\u0431\u044B \u0432\u044B\u0431\u0438\u0440\u0430\u0442\u044C \u0438\u0441\u0442\u043E\u0447\u043D\u0438\u043A \u0430\u0443\u0434\u0438\u043E \u043D\u0430 \u043B\u0435\u0442\u0443."
                            } else {
                                "Play a track to switch its active audio source on the fly."
                            },
                            color = palette.textMuted,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                        )
                    } else if (sourceOptions.isEmpty()) {
                        Text(
                            text = if (s.isRussian) {
                                "\u041F\u0435\u0440\u0435\u043A\u043B\u044E\u0447\u0435\u043D\u0438\u0435 \u0438\u0441\u0442\u043E\u0447\u043D\u0438\u043A\u0430 \u043D\u0435\u0434\u043E\u0441\u0442\u0443\u043F\u043D\u043E \u0434\u043B\u044F \u043B\u043E\u043A\u0430\u043B\u044C\u043D\u044B\u0445 \u0444\u0430\u0439\u043B\u043E\u0432, \u0437\u0430\u0433\u0440\u0443\u0437\u043E\u043A \u0438 \u0440\u0430\u0434\u0438\u043E."
                            } else {
                                "Source switching is unavailable for local files, offline downloads, and live radio."
                            },
                            color = palette.textMuted,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                        )
                    } else {
                        Text(
                            text = if (s.isRussian) "\u0421\u0435\u0439\u0447\u0430\u0441 \u0438\u0433\u0440\u0430\u0435\u0442: ${currentTrack.title}" else "Now playing: ${currentTrack.title}",
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .padding(vertical = 8.dp, horizontal = 2.dp),
            )
        }
    }
}
