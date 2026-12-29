/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DataSaverOn
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioQuality
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.DesktopAppLanguage
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

private val ProviderChipShape = RoundedCornerShape(8.dp)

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
    val ru = strings.isRussian
    val scope = rememberCoroutineScope()
    val dsp by services.playback.dsp.collectAsState()
    val bypassActive by remember(services.playback) {
        services.playback.playback
            .map { it.stats.dspBypassActive }
            .distinctUntilChanged()
    }.collectAsState(initial = services.playback.playback.value.stats.dspBypassActive)
    val effectiveAppLangNative = remember(settings.language) {
        DesktopAppLanguage.nativeName(DesktopAppLanguage.resolveLocaleTag(settings.language))
    }
    val dspSummary = remember(dsp, bypassActive, ru) { formatDspSummary(dsp, bypassActive, ru) }

    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (showAudio) {
            SettingsGroup(title = if (ru) "\u041F\u043E\u0442\u043E\u043A \u0438 \u043F\u0435\u0440\u0435\u0445\u043E\u0434\u044B" else "Streaming & Transitions") {
                SettingsControlBlock(
                    title = if (ru) "\u041A\u0430\u0447\u0435\u0441\u0442\u0432\u043E \u043F\u043E\u0442\u043E\u043A\u0430" else "Streaming Quality",
                    description = if (ru) "\u041F\u0440\u0435\u0434\u043F\u043E\u0447\u0438\u0442\u0430\u0435\u043C\u043E\u0435 \u043A\u0430\u0447\u0435\u0441\u0442\u0432\u043E \u0434\u043B\u044F \u043E\u0431\u043B\u0430\u0447\u043D\u043E\u0433\u043E \u0432\u043E\u0441\u043F\u0440\u043E\u0438\u0437\u0432\u0435\u0434\u0435\u043D\u0438\u044F." else "Preferred quality for cloud playback.",
                    icon = DesktopReveraIcons.Lossless,
                    iconTint = palette.textSecondary,
                ) {
                    SettingsSegmentedPills(
                        options = DesktopAudioQuality.entries,
                        selected = settings.audioQuality,
                        labelOf = { audioQualityLabel(it, ru) },
                        onSelect = { quality ->
                            scope.launch { services.settings.update { it.copy(audioQuality = quality) } }
                        },
                    )
                }

                SettingsRowDivider()
                SettingsToggleRow(
                    title = if (ru) "\u041F\u043B\u0430\u0432\u043D\u044B\u0435 \u043F\u0435\u0440\u0435\u0445\u043E\u0434\u044B AutoMix" else "AutoMix Transitions",
                    description = if (ru) "\u041F\u043E\u0434\u0431\u0438\u0440\u0430\u0442\u044C \u0440\u0438\u0442\u043C \u0438 \u0441\u0432\u043E\u0434\u0438\u0442\u044C \u0441\u043E\u0441\u0435\u0434\u043D\u0438\u0435 \u0442\u0440\u0435\u043A\u0438 \u0432 \u043E\u0447\u0435\u0440\u0435\u0434\u0438." else "Beat-match and blend consecutive tracks in the queue.",
                    icon = Icons.Rounded.SwapHoriz,
                    iconTint = palette.textSecondary,
                    checked = dsp.autoMixEnabled,
                    onCheckedChange = { enabled ->
                        scope.launch { services.playback.updateDsp { it.copy(autoMixEnabled = enabled) } }
                    },
                )

                SettingsRowDivider()
                SettingsControlBlock(
                    title = if (ru) "\u041A\u0440\u043E\u0441\u0441\u0444\u0435\u0439\u0434" else "Crossfade",
                    description = if (ru) "\u041F\u043B\u0430\u0432\u043D\u043E\u0435 \u043D\u0430\u043B\u043E\u0436\u0435\u043D\u0438\u0435 \u043A\u043E\u043D\u0446\u0430 \u0438 \u043D\u0430\u0447\u0430\u043B\u0430 \u0442\u0440\u0435\u043A\u043E\u0432 \u0432 \u043E\u0447\u0435\u0440\u0435\u0434\u0438." else "Overlap the end and start of queued tracks.",
                    icon = Icons.Rounded.GraphicEq,
                    iconTint = palette.textSecondary,
                ) {
                    SettingsSegmentedPills(
                        options = listOf(0, 3, 6, 9, 12),
                        selected = dsp.crossfadeSeconds,
                        labelOf = { seconds ->
                            if (seconds == 0) {
                                strings.t("settings.off")
                            } else {
                                if (ru) "${seconds} \u0441" else "${seconds}s"
                            }
                        },
                        onSelect = { seconds ->
                            scope.launch { services.playback.updateDsp { it.copy(crossfadeSeconds = seconds) } }
                        },
                    )
                }

                SettingsRowDivider()
                SettingsActionRow(
                    title = if (ru) "\u042D\u043A\u0432\u0430\u043B\u0430\u0439\u0437\u0435\u0440 \u0438 \u0437\u0432\u0443\u043A" else "Equalizer & Sound",
                    description = dspSummary,
                    icon = Icons.Rounded.Tune,
                    iconTint = palette.textSecondary,
                ) {
                    DesktopSecondaryButton(
                        label = if (ru) "\u041E\u0442\u043A\u0440\u044B\u0442\u044C \u044D\u043A\u0432\u0430\u043B\u0430\u0439\u0437\u0435\u0440" else "Open Equalizer",
                        icon = Icons.Rounded.Tune,
                        onClick = { navigator.openRightPanel(DesktopRightPanel.DSP) },
                    )
                }
            }

            SettingsGroup(title = if (ru) "\u041E\u0447\u0435\u0440\u0435\u0434\u044C \u0438 \u044D\u043A\u043E\u043D\u043E\u043C\u0438\u044F \u0442\u0440\u0430\u0444\u0438\u043A\u0430" else "Playback & Discovery") {
                SettingsToggleRow(
                    title = if (ru) "\u0410\u0432\u0442\u043E\u043F\u043E\u0434\u0431\u043E\u0440 \u043F\u043E\u0445\u043E\u0436\u0438\u0445 \u0442\u0440\u0435\u043A\u043E\u0432" else "Autoplay Similar Tracks",
                    description = if (ru) "\u041F\u0440\u043E\u0434\u043E\u043B\u0436\u0430\u0442\u044C \u0432\u043E\u0441\u043F\u0440\u043E\u0438\u0437\u0432\u0435\u0434\u0435\u043D\u0438\u0435 \u043F\u043E\u0445\u043E\u0436\u0435\u0439 \u043C\u0443\u0437\u044B\u043A\u0438, \u043A\u043E\u0433\u0434\u0430 \u043E\u0447\u0435\u0440\u0435\u0434\u044C \u0437\u0430\u043A\u043E\u043D\u0447\u0438\u0442\u0441\u044F." else "Continue playing recommended tracks when a playlist or queue finishes.",
                    icon = DesktopReveraIcons.Radio,
                    iconTint = palette.textSecondary,
                    checked = settings.autoplayEnabled,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(autoplayEnabled = enabled) } }
                    },
                )

                SettingsRowDivider()
                SettingsToggleRow(
                    title = if (ru) "\u0421\u0438\u043D\u0445\u0440\u043E\u043D\u0438\u0437\u0430\u0446\u0438\u044F \u043F\u0440\u043E\u0441\u043B\u0443\u0448\u0438\u0432\u0430\u043D\u0438\u0439" else "Listen Sync",
                    description = if (ru) "\u0423\u0447\u0438\u0442\u044B\u0432\u0430\u0442\u044C \u043F\u0440\u043E\u0441\u043B\u0443\u0448\u0438\u0432\u0430\u043D\u0438\u044F \u0432 \u0440\u0435\u043A\u043E\u043C\u0435\u043D\u0434\u0430\u0446\u0438\u044F\u0445 \u0438 \u0438\u0442\u043E\u0433\u0430\u0445 \u0433\u043E\u0434\u0430 Spotify." else "Keep Spotify recommendations and Wrapped in sync while listening.",
                    icon = Icons.Rounded.Sync,
                    iconTint = palette.textSecondary,
                    checked = settings.listenSyncEnabled,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(listenSyncEnabled = enabled) } }
                    },
                )

                SettingsRowDivider()
                SettingsToggleRow(
                    title = if (ru) "\u042D\u043A\u043E\u043D\u043E\u043C\u0438\u044F \u0442\u0440\u0430\u0444\u0438\u043A\u0430" else "Data Saver",
                    description = if (ru) "\u0418\u0441\u043F\u043E\u043B\u044C\u0437\u043E\u0432\u0430\u0442\u044C \u0431\u043E\u043B\u0435\u0435 \u043A\u043E\u043C\u043F\u0430\u043A\u0442\u043D\u043E\u0435 \u043A\u0430\u0447\u0435\u0441\u0442\u0432\u043E \u0438 \u043E\u0433\u0440\u0430\u043D\u0438\u0447\u0438\u0442\u044C \u0444\u043E\u043D\u043E\u0432\u0443\u044E \u043F\u0440\u0435\u0434\u0437\u0430\u0433\u0440\u0443\u0437\u043A\u0443." else "Prefer lower bitrates and limit background pre-fetching.",
                    icon = Icons.Rounded.DataSaverOn,
                    iconTint = palette.textSecondary,
                    checked = settings.dataSaverEnabled,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(dataSaverEnabled = enabled) } }
                    },
                )
            }
        }

        if (showLyrics) {
            SettingsGroup(title = if (ru) "\u0421\u0438\u043D\u0445\u0440\u043E\u043D\u0438\u0437\u0430\u0446\u0438\u044F \u0438 \u0438\u0441\u0442\u043E\u0447\u043D\u0438\u043A\u0438" else "Sync & Sources") {
                SettingsToggleRow(
                    title = if (ru) "\u041F\u043E\u0441\u043B\u043E\u0432\u043D\u0430\u044F \u0441\u0438\u043D\u0445\u0440\u043E\u043D\u0438\u0437\u0430\u0446\u0438\u044F (\u041A\u0430\u0440\u0430\u043E\u043A\u0435)" else "Word-by-Word Karaoke Sync",
                    description = if (ru) "\u041F\u043E\u0434\u0441\u0432\u0435\u0447\u0438\u0432\u0430\u0442\u044C \u0441\u043B\u043E\u0432\u0430 \u0432 \u0440\u0435\u0430\u043B\u044C\u043D\u043E\u043C \u0432\u0440\u0435\u043C\u0435\u043D\u0438, \u043A\u043E\u0433\u0434\u0430 \u0434\u043E\u0441\u0442\u0443\u043F\u043D\u044B \u0442\u0430\u0439\u043C\u0438\u043D\u0433\u0438." else "Highlight words live when syllable timings exist.",
                    icon = Icons.Rounded.Lyrics,
                    iconTint = palette.textSecondary,
                    checked = settings.wordSyncedLyrics,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(wordSyncedLyrics = enabled) } }
                    },
                )
                SettingsRowDivider()
                SettingsToggleRow(
                    title = if (ru) "\u041F\u043E\u043A\u0430\u0437\u044B\u0432\u0430\u0442\u044C \u0442\u0440\u0430\u043D\u0441\u043A\u0440\u0438\u043F\u0446\u0438\u044E" else "Show Romanization",
                    description = if (ru) "\u041E\u0442\u043E\u0431\u0440\u0430\u0436\u0430\u0442\u044C \u043B\u0430\u0442\u0438\u043D\u0441\u043A\u043E\u0435 \u0447\u0442\u0435\u043D\u0438\u0435 \u0434\u043B\u044F \u0438\u0435\u0440\u043E\u0433\u043B\u0438\u0444\u043E\u0432 \u0438 \u0434\u0440\u0443\u0433\u0438\u0445 \u0430\u043B\u0444\u0430\u0432\u0438\u0442\u043E\u0432." else "Display phonetic Latin readings for non-Latin scripts.",
                    icon = Icons.Rounded.Subtitles,
                    iconTint = palette.textSecondary,
                    checked = settings.showLyricsRomanization,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(showLyricsRomanization = enabled) } }
                    },
                )
                SettingsRowDivider()
                SettingsToggleRow(
                    title = if (ru) "\u0414\u043E\u043F\u043E\u043B\u043D\u0438\u0442\u0435\u043B\u044C\u043D\u044B\u0435 \u0438\u0441\u0442\u043E\u0447\u043D\u0438\u043A\u0438 \u0442\u0435\u043A\u0441\u0442\u043E\u0432" else "Extra Lyric Sources",
                    description = if (ru) "\u0418\u0441\u043A\u0430\u0442\u044C \u0432 NetEase \u0438 Genius, \u0435\u0441\u043B\u0438 \u043E\u0441\u043D\u043E\u0432\u043D\u044B\u0435 \u0438\u0441\u0442\u043E\u0447\u043D\u0438\u043A\u0438 \u043D\u0435 \u043D\u0430\u0448\u043B\u0438 \u0442\u0435\u043A\u0441\u0442." else "Query NetEase and Genius when primary providers return no lyrics.",
                    icon = Icons.Rounded.Public,
                    iconTint = palette.textSecondary,
                    checked = settings.lyricsExtraSources,
                    onCheckedChange = { enabled ->
                        scope.launch { services.settings.update { it.copy(lyricsExtraSources = enabled) } }
                    },
                )
                SettingsRowDivider()
                SettingsControlBlock(
                    title = if (ru) "\u0418\u0441\u0442\u043E\u0447\u043D\u0438\u043A\u0438 \u0438 \u043A\u044D\u0448" else "Providers & Cache",
                    description = if (ru) "\u0418\u0441\u0442\u043E\u0447\u043D\u0438\u043A\u0438 \u043E\u043F\u0440\u0430\u0448\u0438\u0432\u0430\u044E\u0442\u0441\u044F \u043F\u043E \u043F\u043E\u0440\u044F\u0434\u043A\u0443 \u043E\u0442 \u043F\u0435\u0440\u0432\u043E\u0433\u043E \u043A \u043F\u043E\u0441\u043B\u0435\u0434\u043D\u0435\u043C\u0443." else "Providers are queried in priority order from first to last.",
                    icon = Icons.Rounded.Extension,
                    iconTint = palette.textSecondary,
                ) {
                    LyricsProviderOrderChips(order = settings.lyricsOrder)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DesktopSecondaryButton(
                            label = if (ru) "\u041F\u043E\u0440\u044F\u0434\u043E\u043A \u0438\u0441\u0442\u043E\u0447\u043D\u0438\u043A\u043E\u0432" else "Provider Priority",
                            icon = Icons.Rounded.Extension,
                            onClick = { navigator.navigate(DesktopRoute.Extensions) },
                        )
                        DesktopSecondaryButton(
                            label = if (ru) "\u041E\u0447\u0438\u0441\u0442\u0438\u0442\u044C \u043A\u044D\u0448 \u0442\u0435\u043A\u0441\u0442\u043E\u0432" else "Clear Lyrics Cache",
                            icon = Icons.Rounded.DeleteOutline,
                            onClick = {
                                scope.launch {
                                    runTrackAction(navigator, if (ru) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043E\u0447\u0438\u0441\u0442\u0438\u0442\u044C \u043A\u044D\u0448 \u0442\u0435\u043A\u0441\u0442\u043E\u0432" else "Failed to clear lyrics cache") {
                                        services.lyrics.clearCache()
                                        navigator.showStatus(if (ru) "\u041A\u044D\u0448 \u0442\u0435\u043A\u0441\u0442\u043E\u0432 \u043E\u0447\u0438\u0449\u0435\u043D" else "Lyrics cache cleared")
                                    }
                                }
                            },
                        )
                    }
                }
            }

            SettingsGroup(title = if (ru) "\u041F\u0435\u0440\u0435\u0432\u043E\u0434 \u0438 \u0418\u0418" else "Translation & AI") {
                SettingsToggleRow(
                    title = if (ru) "\u041F\u043E\u043A\u0430\u0437\u044B\u0432\u0430\u0442\u044C \u043F\u0435\u0440\u0435\u0432\u043E\u0434" else "Show Translations",
                    description = if (ru) "\u041E\u0442\u043E\u0431\u0440\u0430\u0436\u0430\u0442\u044C \u043F\u0435\u0440\u0435\u0432\u0435\u0434\u0451\u043D\u043D\u044B\u0435 \u0441\u0442\u0440\u043E\u043A\u0438 \u043F\u043E\u0434 \u043E\u0440\u0438\u0433\u0438\u043D\u0430\u043B\u044C\u043D\u044B\u043C \u0442\u0435\u043A\u0441\u0442\u043E\u043C." else "Display translated lines under original lyrics.",
                    icon = DesktopReveraIcons.TranslateLyrics,
                    iconTint = palette.textSecondary,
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
                    iconTint = palette.textSecondary,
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
            }
        }

        if (showAdvancedAudio) {
            SettingsAdvancedAccordion(
                title = if (ru) "\u0414\u043E\u043F\u043E\u043B\u043D\u0438\u0442\u0435\u043B\u044C\u043D\u043E \u00B7 \u0410\u0443\u0434\u0438\u043E\u0442\u0440\u0430\u043A\u0442" else "Advanced \u00B7 Audio Pipeline",
                subtitle = if (ru) "\u041E\u0431\u0445\u043E\u0434 DSP (Bit-Perfect) \u0438 \u0433\u043B\u0443\u0431\u0438\u043D\u0430 \u043F\u0440\u0435\u0434\u0437\u0430\u0433\u0440\u0443\u0437\u043A\u0438 \u043E\u0447\u0435\u0440\u0435\u0434\u0438" else "Bit-perfect bypass and queue prefetch depth",
                forceExpand = forceExpandAdvanced,
                icon = Icons.Rounded.Tune,
            ) {
                AudioPipelineAdvancedRows(
                    settings = settings,
                    dsp = dsp,
                    services = services,
                    scope = scope,
                    ru = ru,
                )
            }
        }
    }
}

@Composable
private fun AudioPipelineAdvancedRows(
    settings: DesktopSettings,
    dsp: DesktopDspConfig,
    services: DesktopAppServices,
    scope: CoroutineScope,
    ru: Boolean,
) {
    val palette = LocalReveraPalette.current
    SettingsToggleRow(
        title = if (ru) "\u041E\u0431\u0445\u043E\u0434 DSP (Bit-Perfect)" else "Bit-Perfect Bypass",
        description = if (ru) {
            "\u041F\u0440\u043E\u043F\u0443\u0441\u043A\u0430\u0442\u044C \u0440\u0435\u0441\u0435\u043C\u043F\u043B\u0438\u043D\u0433 DSP, \u043A\u043E\u0433\u0434\u0430 \u044D\u043A\u0432\u0430\u043B\u0430\u0439\u0437\u0435\u0440, \u0440\u0435\u0432\u0435\u0440\u0431\u0435\u0440\u0430\u0446\u0438\u044F \u0438 \u0441\u043A\u043E\u0440\u043E\u0441\u0442\u044C \u043D\u0435 \u0438\u0437\u043C\u0435\u043D\u0435\u043D\u044B."
        } else {
            "Bypass DSP resampling whenever EQ, reverb, and speed effects are flat."
        },
        icon = DesktopReveraIcons.Lossless,
        iconTint = palette.textSecondary,
        checked = dsp.bitPerfectBypass,
        onCheckedChange = { enabled ->
            scope.launch { services.playback.updateDsp { it.copy(bitPerfectBypass = enabled) } }
        },
    )
    SettingsRowDivider()
    SettingsControlBlock(
        title = if (ru) "\u041F\u0440\u0435\u0434\u0437\u0430\u0433\u0440\u0443\u0437\u043A\u0430 \u043E\u0447\u0435\u0440\u0435\u0434\u0438" else "Queue Prefetch Depth",
        description = if (ru) {
            "\u0421\u043A\u043E\u043B\u044C\u043A\u043E \u0441\u043B\u0435\u0434\u0443\u044E\u0449\u0438\u0445 \u0442\u0440\u0435\u043A\u043E\u0432 \u0433\u043E\u0442\u043E\u0432\u0438\u0442\u044C \u0437\u0430\u0440\u0430\u043D\u0435\u0435 \u0434\u043B\u044F \u0431\u0435\u0441\u0448\u043E\u0432\u043D\u043E\u0433\u043E \u0432\u043E\u0441\u043F\u0440\u043E\u0438\u0437\u0432\u0435\u0434\u0435\u043D\u0438\u044F."
        } else {
            "Upcoming tracks resolved ahead for gapless playback."
        },
        icon = Icons.Rounded.Layers,
        iconTint = palette.textSecondary,
    ) {
        SettingsSegmentedPills(
            options = listOf(1, 2, 3),
            selected = settings.prefetchDepth,
            labelOf = { depth ->
                if (ru) {
                    if (depth == 1) "1 \u0442\u0440\u0435\u043A" else "$depth \u0442\u0440\u0435\u043A\u0430"
                } else {
                    if (depth == 1) "1 track" else "$depth tracks"
                }
            },
            onSelect = { depth ->
                scope.launch { services.settings.update { it.copy(prefetchDepth = depth) } }
            },
        )
    }
}

@Composable
private fun LyricsProviderOrderChips(order: List<String>) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    if (order.isEmpty()) {
        Text(
            text = if (ru) "\u0418\u0441\u043F\u043E\u043B\u044C\u0437\u0443\u0435\u0442\u0441\u044F \u0441\u0442\u0430\u043D\u0434\u0430\u0440\u0442\u043D\u044B\u0439 \u043F\u043E\u0440\u044F\u0434\u043E\u043A \u0438\u0441\u0442\u043E\u0447\u043D\u0438\u043A\u043E\u0432." else "Using default lyrics provider order.",
            color = palette.textMuted,
            fontSize = 12.sp,
        )
        return
    }
    val visible = order.take(6)
    val overflow = order.size - visible.size
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        visible.forEachIndexed { index, id ->
            Row(
                modifier = Modifier
                    .clip(ProviderChipShape)
                    .background(palette.surfaceRaised)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "${index + 1}",
                    color = palette.textMuted,
                    style = TextStyle(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = DesktopTabularNumsFeature,
                    ),
                )
                Text(
                    text = lyricsProviderDisplayName(id),
                    color = palette.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
        if (overflow > 0) {
            Text(
                text = if (ru) "+$overflow \u0435\u0449\u0451" else "+$overflow more",
                color = palette.textMuted,
                style = TextStyle(fontSize = 12.sp, fontFeatureSettings = DesktopTabularNumsFeature),
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
            )
        }
    }
}

private fun formatDspSummary(dsp: DesktopDspConfig, bypassActive: Boolean, ru: Boolean): String {
    val active = buildList {
        when {
            dsp.autoEqEnabled && !dsp.autoEqName.isNullOrBlank() -> add("AutoEQ (${dsp.autoEqName})")
            dsp.eqEnabled -> add("EQ (${dsp.eqPreset.displayName})")
        }
        if (dsp.spatialEnabled) add(String.format(Locale.ROOT, if (ru) "\u041E\u0431\u044A\u0451\u043C %.1fx" else "Spatial %.1fx", dsp.spatialWidth))
        if (dsp.reverbEnabled) add(if (ru) "\u0420\u0435\u0432\u0435\u0440\u0431 (${dsp.reverbPreset.displayName})" else "Reverb (${dsp.reverbPreset.displayName})")
        if (abs(dsp.speed - 1.0f) > 0.005f) add(String.format(Locale.ROOT, if (ru) "\u0421\u043A\u043E\u0440\u043E\u0441\u0442\u044C %.2fx" else "Speed %.2fx", dsp.speed))
        if (dsp.normalizeVolume) add(if (ru) "\u041D\u043E\u0440\u043C\u0430\u043B\u0438\u0437\u0430\u0446\u0438\u044F" else "Normalize")
    }
    return when {
        active.isNotEmpty() -> if (ru) "\u0410\u043A\u0442\u0438\u0432\u043D\u043E: ${active.joinToString(" \u00B7 ")}" else "Active: ${active.joinToString(" \u00B7 ")}"
        bypassActive || dsp.bitPerfectBypass -> if (ru) {
            "\u0427\u0438\u0441\u0442\u044B\u0439 \u0441\u0438\u0433\u043D\u0430\u043B \u00B7 10-\u043F\u043E\u043B\u043E\u0441\u043D\u044B\u0439 \u044D\u043A\u0432\u0430\u043B\u0430\u0439\u0437\u0435\u0440, AutoEQ \u0438 \u044D\u0444\u0444\u0435\u043A\u0442\u044B \u0433\u043E\u0442\u043E\u0432\u044B."
        } else {
            "Clean signal \u00B7 10-band EQ, AutoEQ, spatial, and reverb ready."
        }
        else -> if (ru) {
            "\u0420\u043E\u0432\u043D\u0430\u044F \u0410\u0427\u0425 \u00B7 10-\u043F\u043E\u043B\u043E\u0441\u043D\u044B\u0439 \u044D\u043A\u0432\u0430\u043B\u0430\u0439\u0437\u0435\u0440, AutoEQ, \u043E\u0431\u044A\u0451\u043C \u0438 \u0441\u043A\u043E\u0440\u043E\u0441\u0442\u044C."
        } else {
            "Flat response \u00B7 10-band EQ, AutoEQ, spatial width, reverb, and speed."
        }
    }
}

private fun lyricsProviderDisplayName(id: String): String = when (id.lowercase(Locale.ROOT)) {
    "spotify" -> "Spotify Lyrics"
    "amll" -> "AMLL TTML DB"
    "betterlyrics" -> "BetterLyrics"
    "lyricsplus" -> "LyricsPlus"
    "lrcred" -> "LRCRed"
    "kugou" -> "KuGou"
    "lrclib" -> "LRCLIB"
    "netease" -> "NetEase"
    "genius" -> "Genius"
    else -> id
}

private fun audioQualityLabel(quality: DesktopAudioQuality, ru: Boolean): String = when (quality) {
    DesktopAudioQuality.AUTO -> if (ru) "\u0410\u0432\u0442\u043E" else "Auto"
    DesktopAudioQuality.LOW -> if (ru) "\u041D\u0438\u0437\u043A\u043E\u0435" else "Low"
    DesktopAudioQuality.NORMAL -> if (ru) "\u041E\u0431\u044B\u0447\u043D\u043E\u0435" else "Normal"
    DesktopAudioQuality.HIGH -> if (ru) "\u0412\u044B\u0441\u043E\u043A\u043E\u0435" else "High"
    DesktopAudioQuality.LOSSLESS -> "Lossless"
}
