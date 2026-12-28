/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DataSaverOn
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioQuality
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.DesktopAppLanguage
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import kotlinx.coroutines.launch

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
                SpotifyTvAudioSettingsRow(
                    settings = settings,
                    slimChromium = slimChromium,
                    services = services,
                    navigator = navigator,
                    icon = DesktopReveraIcons.Browser,
                    inactiveTint = Color(0xFF10B981),
                    disabledDescription = "Runs Spotify TV (128 kbps AAC) headlessly with zero visible browser window and no Chrome required (uses built-in OS engine or auto-downloads).",
                    idleDescription = "Enabled \u2014 connects automatically when signed in to a Spotify Free account.",
                    showPairingCodeTag = false,
                    usePrimaryPairButton = false,
                    cancelLabel = "Cancel Pairing",
                )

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
                    title = "Listen Sync (Spotify Wrapped & Algorithm)",
                    description = "Play Spotify muted in the background alongside Hi-Res Lossless and extensions so plays update your algorithm and Wrapped.",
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
                                    runTrackAction(navigator, "Failed to clear lyrics cache") {
                                        services.lyrics.clearCache()
                                        navigator.showStatus("Lyrics cache cleared")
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

private fun audioQualityLabel(quality: DesktopAudioQuality): String = when (quality) {
    DesktopAudioQuality.AUTO -> "Auto"
    DesktopAudioQuality.LOW -> "Low"
    DesktopAudioQuality.NORMAL -> "Normal"
    DesktopAudioQuality.HIGH -> "High"
    DesktopAudioQuality.LOSSLESS -> "Lossless"
}
