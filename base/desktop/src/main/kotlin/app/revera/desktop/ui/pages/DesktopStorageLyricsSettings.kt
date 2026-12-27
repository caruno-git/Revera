/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DataSaverOn
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioQuality
import app.revera.desktop.contracts.DesktopDownloadQuality
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.DesktopAppLanguage
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun AudioAndLyricsSettingsSection(
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    showAudio: Boolean = true,
    showLyrics: Boolean = true,
    showAdvancedAudio: Boolean = true,
    forceExpandAdvanced: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val dsp by services.playback.dsp.collectAsState()
    val slimChromium by services.auth.slimChromiumStatus.collectAsState()
    val effectiveAppLangNative = remember(settings.language) {
        DesktopAppLanguage.nativeName(DesktopAppLanguage.resolveLocaleTag(settings.language))
    }

    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (showAudio) {
            SettingsGroup(title = "Audio & Playback") {
                SettingsControlBlock(
                    title = "Streaming Quality",
                    description = "Preferred bitrate for cloud playback.",
                    icon = DesktopReveraIcons.Lossless,
                    iconTint = palette.accent,
                ) {
                    SettingsSegmentedPills(
                        options = DesktopAudioQuality.entries,
                        selected = settings.audioQuality,
                        labelOf = ::audioQualityLabel,
                        onSelect = { quality ->
                            scope.launch { services.settings.update { it.copy(audioQuality = quality) } }
                        },
                    )
                }

                SettingsRowDivider()
                SettingsToggleRow(
                    title = "AutoMix Transitions",
                    description = "Beat-match and blend consecutive tracks smoothly.",
                    icon = Icons.Rounded.AutoAwesome,
                    iconTint = Color(0xFF8B5CF6),
                    checked = dsp.autoMixEnabled,
                    onCheckedChange = { enabled ->
                        scope.launch { services.playback.updateDsp { it.copy(autoMixEnabled = enabled) } }
                    },
                )

                SettingsRowDivider()
                SettingsControlBlock(
                    title = "Crossfade",
                    description = "Overlap the end and start of queued tracks.",
                    icon = Icons.Rounded.GraphicEq,
                    iconTint = Color(0xFF3B82F6),
                ) {
                    SettingsSegmentedPills(
                        options = listOf(0, 3, 6, 9, 12),
                        selected = dsp.crossfadeSeconds,
                        labelOf = { seconds -> if (seconds == 0) "Off" else "${seconds}s" },
                        onSelect = { seconds ->
                            scope.launch { services.playback.updateDsp { it.copy(crossfadeSeconds = seconds) } }
                        },
                    )
                }

                SettingsRowDivider()
                val slimStatusDetail = when {
                    !settings.slimChromiumSpotifyAudio ->
                        "Runs Spotify TV (128 kbps AAC) headlessly with zero visible browser window and no Chrome required (uses built-in OS engine or auto-downloads)."
                    slimChromium.ready ->
                        "Active · Spotify TV (128 kbps AAC, headless via ${slimChromium.browserName.ifBlank { "Built-in Engine" }})."
                    slimChromium.downloadingRuntime ->
                        "Downloading self-contained Spotify TV engine (${slimChromium.downloadProgressPercent}%)…"
                    !slimChromium.pairingCode.isNullOrBlank() ->
                        "Approve code ${slimChromium.pairingCode} at spotify.com/pair in your browser to link Spotify TV."
                    slimChromium.starting ->
                        "Starting headless Spotify TV engine…"
                    !slimChromium.lastError.isNullOrBlank() ->
                        slimChromium.lastError ?: "Spotify TV engine unavailable"
                    else ->
                        "Enabled — connects automatically when signed in to a Spotify Free account."
                }
                SettingsToggleRow(
                    title = "Spotify TV Audio (Free · 128k AAC)",
                    description = slimStatusDetail,
                    icon = DesktopReveraIcons.Browser,
                    iconTint = if (slimChromium.ready) palette.accent else Color(0xFF10B981),
                    checked = settings.slimChromiumSpotifyAudio,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(slimChromiumSpotifyAudio = enabled) } }
                    },
                )
                if (settings.slimChromiumSpotifyAudio && !slimChromium.ready && !slimChromium.starting) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!slimChromium.pairingCode.isNullOrBlank()) {
                            DesktopSecondaryButton(
                                label = "Cancel Pairing",
                                icon = Icons.Rounded.Close,
                                onClick = { scope.launch { services.auth.cancelSpotifyTvPairing() } },
                            )
                        } else {
                            DesktopSecondaryButton(
                                label = "Pair Spotify TV",
                                icon = DesktopReveraIcons.Browser,
                                onClick = {
                                    scope.launch {
                                        val st = services.auth.startSpotifyTvPairing()
                                        st.pairingCode?.let { navigator.showStatus("Approve Spotify TV code $it in browser") }
                                    }
                                },
                            )
                        }
                    }
                }

                SettingsRowDivider()
                SettingsToggleRow(
                    title = "Autoplay Similar Tracks",
                    description = "Keep playing recommended music automatically when a playlist or queue ends.",
                    icon = DesktopReveraIcons.Radio,
                    iconTint = Color(0xFFEC4899),
                    checked = settings.autoplayEnabled,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(autoplayEnabled = enabled) } }
                    },
                )

                SettingsRowDivider()
                SettingsToggleRow(
                    title = "Listen Sync",
                    description = "Keep playback state and history synced with your account.",
                    icon = Icons.Rounded.Sync,
                    iconTint = Color(0xFF14B8A6),
                    checked = settings.listenSyncEnabled,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(listenSyncEnabled = enabled) } }
                    },
                )

                SettingsRowDivider()
                SettingsActionRow(
                    title = "Equalizer, AutoEQ & DSP",
                    description = "10-band EQ, headphone AutoEQ, spatial width, reverb, and speed.",
                    icon = Icons.Rounded.Tune,
                    iconTint = palette.accent,
                ) {
                    DesktopSecondaryButton(
                        label = "Open DSP",
                        icon = Icons.Rounded.Tune,
                        onClick = { navigator.openRightPanel(DesktopRightPanel.DSP) },
                    )
                }
            }
        }

        if (showLyrics) {
            SettingsGroup(title = "Lyrics") {
                SettingsToggleRow(
                    title = "Word-by-Word Karaoke Sync",
                    description = "Highlight words live when syllable timings exist.",
                    icon = Icons.Rounded.Lyrics,
                    iconTint = Color(0xFFFF4F7B),
                    checked = settings.wordSyncedLyrics,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(wordSyncedLyrics = enabled) } }
                    },
                )
                SettingsRowDivider()
                SettingsToggleRow(
                    title = "Show Translations",
                    description = "Display translated lines under original lyrics.",
                    icon = DesktopReveraIcons.TranslateLyrics,
                    iconTint = Color(0xFF38BDF8),
                    checked = settings.showLyricsTranslation,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(showLyricsTranslation = enabled) } }
                    },
                )
                SettingsRowDivider()
                SettingsActionRow(
                    title = strings.t("settings.lyrics_translate_lang_title"),
                    description = strings.t("settings.lyrics_translate_lang_desc"),
                    icon = DesktopReveraIcons.TranslateLyrics,
                    iconTint = Color(0xFF06B6D4),
                ) {
                    DesktopLanguagePickerButton(
                        selectedTag = settings.lyricsTranslateLanguage,
                        systemSubtitle = strings.tf("settings.language_system_desc", effectiveAppLangNative),
                        onSelect = { tag ->
                            scope.launch { services.settings.update { it.copy(lyricsTranslateLanguage = tag) } }
                        },
                    )
                }
                SettingsRowDivider()
                LyricsTranslatorSettingsRows(
                    settings = settings,
                    services = services,
                    navigator = navigator,
                )
                SettingsRowDivider()
                SettingsToggleRow(
                    title = "Show Romanization",
                    description = "Display phonetic Latin readings for non-Latin scripts.",
                    icon = Icons.Rounded.Subtitles,
                    iconTint = Color(0xFFF59E0B),
                    checked = settings.showLyricsRomanization,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(showLyricsRomanization = enabled) } }
                    },
                )
                SettingsRowDivider()
                SettingsToggleRow(
                    title = "Extra Lyric Sources",
                    description = "Query NetEase and Genius when primary providers miss.",
                    icon = Icons.Rounded.Public,
                    iconTint = Color(0xFF8B5CF6),
                    checked = settings.lyricsExtraSources,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(lyricsExtraSources = enabled) } }
                    },
                )
                SettingsRowDivider()
                SettingsControlBlock(
                    title = "Providers & Cache",
                    description = "Active priority: ${settings.lyricsOrder.take(4).joinToString(" -> ")}" +
                        if (settings.lyricsOrder.size > 4) " (+${settings.lyricsOrder.size - 4})" else "",
                    icon = Icons.Rounded.Extension,
                    iconTint = palette.textSecondary,
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DesktopSecondaryButton(
                            label = "Provider Priority",
                            icon = Icons.Rounded.Extension,
                            onClick = { navigator.navigate(DesktopRoute.Extensions) },
                        )
                        DesktopSecondaryButton(
                            label = "Clear Lyrics Cache",
                            icon = Icons.Rounded.DeleteOutline,
                            onClick = {
                                scope.launch {
                                    try {
                                        services.lyrics.clearCache()
                                        navigator.showStatus("Lyrics cache cleared")
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        navigator.showStatus(e.message ?: "Failed to clear lyrics cache")
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }

        if (showAdvancedAudio) {
            CollapsibleAdvancedSection(
                title = "Advanced Audio",
                subtitle = "Bit-perfect bypass, data saver, and queue prefetch depth",
                forceExpanded = forceExpandAdvanced,
            ) {
                SettingsToggleRow(
                    title = "Bit-Perfect DSP Bypass",
                    description = "Bypass DSP resampling whenever EQ, reverb, and rate effects are flat.",
                    icon = DesktopReveraIcons.Lossless,
                    iconTint = palette.accent,
                    checked = dsp.bitPerfectBypass,
                    onCheckedChange = { enabled ->
                        scope.launch { services.playback.updateDsp { it.copy(bitPerfectBypass = enabled) } }
                    },
                )
                SettingsRowDivider()
                SettingsToggleRow(
                    title = "Data Saver",
                    description = "Prefer lower bitrates and limit background pre-fetching.",
                    icon = Icons.Rounded.DataSaverOn,
                    iconTint = palette.warning,
                    checked = settings.dataSaverEnabled,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(dataSaverEnabled = enabled) } }
                    },
                )
                SettingsRowDivider()
                SettingsControlBlock(
                    title = "Queue Prefetch Depth",
                    description = "Upcoming tracks resolved ahead for gapless playback.",
                    icon = Icons.Rounded.Layers,
                    iconTint = palette.textSecondary,
                ) {
                    SettingsSegmentedPills(
                        options = listOf(1, 2, 3),
                        selected = settings.prefetchDepth,
                        labelOf = { depth -> if (depth == 1) "1 track" else "$depth tracks" },
                        onSelect = { depth ->
                            scope.launch { services.settings.update { it.copy(prefetchDepth = depth) } }
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun LibraryStorageSettingsSection(
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    showDownloads: Boolean = true,
    showLocalFolders: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val localLibrary by services.library.localLibrary.collectAsState()
    val activeDownloadDir = remember(settings.downloadDirectory, services.os.paths.downloadsDir) {
        settings.downloadDirectory.ifBlank { services.os.paths.downloadsDir.absolutePath }
    }

    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (showDownloads) {
            SettingsGroup(title = "Downloads") {
                SettingsControlBlock(
                    title = "Download Quality",
                    description = "Audio quality saved for offline tracks.",
                    icon = DesktopReveraIcons.Downloads,
                    iconTint = palette.accent,
                ) {
                    SettingsSegmentedPills(
                        options = DesktopDownloadQuality.entries,
                        selected = settings.downloadQuality,
                        labelOf = ::downloadQualityLabel,
                        onSelect = { quality ->
                            scope.launch { services.settings.update { it.copy(downloadQuality = quality) } }
                        },
                    )
                }

                SettingsRowDivider()

                SettingsControlBlock(
                    title = "Download Folder",
                    description = activeDownloadDir,
                    icon = Icons.Rounded.Folder,
                    iconTint = Color(0xFF3B82F6),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DesktopSecondaryButton(
                            label = "Choose Folder...",
                            icon = Icons.Rounded.Folder,
                            onClick = {
                                scope.launch {
                                    val picked = withContext(Dispatchers.IO) {
                                        services.os.pickDirectory("Select Download Folder", File(activeDownloadDir))
                                    }
                                    if (picked != null) {
                                        services.settings.update { it.copy(downloadDirectory = picked.absolutePath) }
                                        navigator.showStatus("Download folder updated")
                                    }
                                }
                            },
                        )
                        DesktopSecondaryButton(
                            label = "Open Folder",
                            icon = Icons.Rounded.FolderOpen,
                            onClick = {
                                scope.launch {
                                    val dir = File(activeDownloadDir).apply { if (!exists()) mkdirs() }
                                    withContext(Dispatchers.IO) { services.os.revealInFileManager(dir) }
                                }
                            },
                        )
                        if (settings.downloadDirectory.isNotBlank()) {
                            DesktopSecondaryButton(
                                label = "Use Default",
                                onClick = { scope.launch { services.settings.update { it.copy(downloadDirectory = "") } } },
                            )
                        }
                    }
                }
            }
        }

        if (showLocalFolders) {
            SettingsGroup(title = "Local Music Folders") {
                SettingsControlBlock(
                    title = "Indexed Audio Folders",
                    description = "Folders scanned into Local Files and search.",
                    icon = DesktopReveraIcons.LocalFiles,
                    iconTint = Color(0xFF14B8A6),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DesktopPrimaryButton(
                            label = "Add Folder...",
                            icon = Icons.Rounded.CreateNewFolder,
                            onClick = {
                                scope.launch {
                                    val picked = withContext(Dispatchers.IO) { services.os.pickDirectory("Select Music Folder") }
                                    if (picked != null) {
                                        try {
                                            services.library.addLocalFolder(picked.absolutePath)
                                            navigator.showStatus("Added ${picked.name}")
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            navigator.showStatus(e.message ?: "Failed to add folder")
                                        }
                                    }
                                }
                            },
                        )
                        DesktopSecondaryButton(
                            label = if (localLibrary.scanning) "Scanning..." else "Rescan",
                            icon = Icons.Rounded.Refresh,
                            enabled = !localLibrary.scanning && settings.localMusicDirectories.isNotEmpty(),
                            onClick = {
                                scope.launch {
                                    try {
                                        services.library.scanLocalFolders()
                                        navigator.showStatus("Local music scan finished")
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        navigator.showStatus(e.message ?: "Scan failed")
                                    }
                                }
                            },
                        )
                    }

                    if (settings.localMusicDirectories.isEmpty()) {
                        Text("No local folders configured yet.", color = palette.textMuted, fontSize = 12.sp)
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            settings.localMusicDirectories.forEach { dir ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color.White.copy(alpha = 0.06f))
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Rounded.Folder, contentDescription = null, tint = palette.accent, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = dir,
                                        color = palette.textPrimary,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    DesktopIconButton(
                                        icon = Icons.Rounded.FolderOpen,
                                        contentDescription = "Open folder",
                                        onClick = { scope.launch { withContext(Dispatchers.IO) { services.os.revealInFileManager(File(dir)) } } },
                                        size = 28.dp,
                                        iconSize = 15.dp,
                                    )
                                    DesktopIconButton(
                                        icon = Icons.Rounded.Close,
                                        contentDescription = "Remove folder",
                                        onClick = { scope.launch { services.library.removeLocalFolder(dir) } },
                                        size = 28.dp,
                                        iconSize = 15.dp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun audioQualityLabel(quality: DesktopAudioQuality): String = when (quality) {
    DesktopAudioQuality.AUTO -> "Auto"
    DesktopAudioQuality.LOW -> "Low"
    DesktopAudioQuality.NORMAL -> "Normal"
    DesktopAudioQuality.HIGH -> "High"
    DesktopAudioQuality.LOSSLESS -> "Lossless"
}

private fun downloadQualityLabel(quality: DesktopDownloadQuality): String = when (quality) {
    DesktopDownloadQuality.BEST -> "Best"
    DesktopDownloadQuality.LOSSLESS_ONLY -> "Lossless"
    DesktopDownloadQuality.HIGH_320 -> "320 kbps"
    DesktopDownloadQuality.COMPACT -> "Compact"
}
