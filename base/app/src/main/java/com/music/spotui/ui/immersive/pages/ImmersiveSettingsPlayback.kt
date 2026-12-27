package com.music.spotui.ui.immersive.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.myspoti.engine.R
import app.myspoti.engine.VolumeLevel
import app.myspoti.extensions.Action
import app.myspoti.extensions.SettingSection
import app.myspoti.host.android.PlaybackService
import app.myspoti.spotify.AccountPlan
import com.music.spotui.data.DataSaver
import com.music.spotui.data.preferences.AppShufflePref
import com.music.spotui.data.preferences.AutoplayPref
import com.music.spotui.data.preferences.CrossfadePref
import com.music.spotui.data.preferences.EqualizerPref
import com.music.spotui.data.preferences.ExtensionStartupPref
import com.music.spotui.data.preferences.LosslessWifiPref
import com.music.spotui.data.preferences.MusicDuringCallsPref
import com.music.spotui.data.preferences.StreamingQuality
import com.music.spotui.data.preferences.YtmPlaylistAutoplayPref
import com.music.spotui.data.preferences.getOutputStreamingQuality
import com.music.spotui.data.preferences.getStreamingQuality
import com.music.spotui.data.preferences.setOutputStreamingQuality
import com.music.spotui.data.preferences.setStreamingQuality
import com.music.spotui.di.NativeAudio
import com.music.spotui.di.VolumePlayback
import com.music.spotui.di.YtmRuntime
import com.music.spotui.extensions.Extensions
import com.music.spotui.ui.components.AudioRoute
import com.music.spotui.ui.components.normalizeVolumeChoices
import com.music.spotui.ui.components.prefetchSummary
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.screens.eqPresetLabel

internal val StreamingChoices = listOf(
    Triple(StreamingQuality.AUTO, R.string.quality_streaming_auto, R.string.quality_streaming_auto_detail),
    Triple(StreamingQuality.LOW, R.string.quality_streaming_low, R.string.quality_streaming_low_detail),
    Triple(StreamingQuality.NORMAL, R.string.quality_streaming_normal, R.string.quality_streaming_normal_detail),
    Triple(StreamingQuality.HIGH, R.string.quality_streaming_high, R.string.quality_streaming_high_detail),
    // Offered with a Premium account only (see StreamingPage below).
    Triple(StreamingQuality.VERY_HIGH, R.string.quality_streaming_very_high, R.string.quality_streaming_very_high_detail),
)

private val OutputRouteRows = listOf(
    AudioRoute.Kind.USB_DAC to R.string.nerd_output_usb,
    AudioRoute.Kind.WIRED to R.string.nerd_output_wired,
    AudioRoute.Kind.BLUETOOTH to R.string.nerd_output_bluetooth,
    AudioRoute.Kind.SPEAKER to R.string.nerd_output_speaker,
)

@Composable
internal fun PlaybackPage(
    navController: NavController,
    open: (SettingsPage) -> Unit,
    back: () -> Unit,
    normalizationLevel: VolumeLevel?,
) {
    val ctx = LocalContext.current
    val wifi = getStreamingQuality(ctx, false)
    val cell = getStreamingQuality(ctx, true)
    val label = { q: StreamingQuality -> StreamingChoices.first { it.first == q }.second }
    var headsetSkip by remember { mutableStateOf(PlaybackService.skipsOnEpisodes(ctx)) }
    var keepPlaying by remember { mutableStateOf(PlaybackService.keepsPlayingOnClose(ctx)) }
    val crossfade = CrossfadePref.seconds
    // The first source of the audio order, when it is an extension announcing settings here:
    // they show, and Spotify's quality (kept, still used for what Spotify plays) leaves the screen.
    val registry by Extensions.registry.collectAsStateWithLifecycle()
    // A source picked in the player for this session leads too (SessionSource).
    val session by Extensions.sessionSource.collectAsStateWithLifecycle()
    val ext = remember(registry, session) { Extensions.sectionPlacement(SettingSection.PLAYBACK) }
    val extHeader = ext?.let { stringResource(R.string.ext_section_settings, it.name) }
    val premium by AccountPlan.premium.collectAsState()
    val cellular = DataSaver.metered
    var profileTick by remember { mutableIntStateOf(0) }
    val outputTiers = remember(premium) {
        buildList<StreamingQuality?> {
            add(null)
            add(StreamingQuality.LOW)
            add(StreamingQuality.NORMAL)
            add(StreamingQuality.HIGH)
            if (premium == true) add(StreamingQuality.VERY_HIGH)
        }
    }
    ImmersivePage(title = stringResource(R.string.settings_section_playback), onBack = back) {
        immersiveGroup("quality", headerRes = R.string.settings_group_streaming, footerRes = R.string.quality_streaming_detail) {
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.quality_streaming_wifi_title),
                    value = stringResource(label(wifi)),
                    chevron = true,
                    onClick = { open(SettingsPage.StreamingWifi) },
                )
            }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.quality_streaming_cell_title),
                    value = stringResource(label(cell)),
                    chevron = true,
                    onClick = { open(SettingsPage.StreamingCell) },
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.lossless_wifi_only_title),
                    checked = LosslessWifiPref.on,
                    onChecked = { LosslessWifiPref.set(ctx, it) },
                    detail = stringResource(R.string.lossless_wifi_only_detail),
                )
            }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_prefetch_title),
                    detail = stringResource(R.string.settings_prefetch_detail),
                    value = prefetchSummary(),
                    chevron = true,
                    onClick = { open(SettingsPage.Prefetch) },
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.wait_extensions_title),
                    checked = ExtensionStartupPref.waitForExtensions,
                    onChecked = { ExtensionStartupPref.set(ctx, it) },
                    detail = stringResource(R.string.wait_extensions_detail),
                )
            }
        }
        if (ext != null && extHeader != null) extensionSectionGroup(ext, extHeader)
        if (ext?.hidesAppQuality != true) {
            immersiveGroup("output_profiles", headerRes = R.string.output_profiles_title, footerRes = R.string.output_profiles_detail) {
                OutputRouteRows.forEach { (kind, titleRes) ->
                    row {
                        val current = remember(profileTick, cellular) {
                            getOutputStreamingQuality(ctx, kind, cellular)
                        }
                        val valueText = current?.let { stringResource(label(it)) } ?: stringResource(R.string.output_profile_default)
                        ImmersiveGroupRow(
                            title = stringResource(titleRes),
                            value = valueText,
                            onClick = {
                                val idx = outputTiers.indexOf(current)
                                val next = outputTiers[(idx + 1) % outputTiers.size]
                                setOutputStreamingQuality(ctx, kind, next, cellular)
                                profileTick++
                            },
                        )
                    }
                }
            }
        }
        immersiveGroup("playback", headerRes = R.string.settings_group_sound_behavior) {
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_autoplay_title),
                    checked = AutoplayPref.on,
                    onChecked = { AutoplayPref.set(ctx, it) },
                    detail = stringResource(R.string.settings_autoplay_detail),
                )
            }
            if (YtmRuntime.chosen) row {
                ImmersiveSwitchRow(
                    stringResource(R.string.ytm_continue_after_playlist_title),
                    checked = YtmPlaylistAutoplayPref.on,
                    onChecked = { YtmPlaylistAutoplayPref.set(ctx, it) },
                    detail = stringResource(R.string.ytm_continue_after_playlist_detail),
                )
            }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_normalize_volume_title),
                    detail = stringResource(R.string.settings_normalize_volume_detail),
                    value = stringResource(normalizeVolumeChoices.getValue(normalizationLevel)),
                    chevron = true,
                    onClick = { open(SettingsPage.NormalizeVolume) },
                )
            }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_transitions_title),
                    detail = stringResource(R.string.settings_transitions_detail),
                    value = transitionValue(crossfade),
                    chevron = true,
                    onClick = { open(SettingsPage.Crossfade) },
                )
            }
            // The local player's equalizer, speed and silence skipping (never Spotify's own songs).
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.equalizer_title),
                    detail = stringResource(R.string.equalizer_settings_detail),
                    value = EqualizerPref.takeIf { it.enabled }?.let { pref ->
                        pref.autoEqName.takeIf { pref.autoEqEnabled } ?: stringResource(eqPresetLabel(pref.preset))
                    },
                    chevron = true,
                    onClick = { navController.navigate(Routes.Equalizer.route) },
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.myspoti_shuffle_title),
                    checked = AppShufflePref.on,
                    onChecked = { AppShufflePref.set(ctx, it) },
                    detail = stringResource(R.string.myspoti_shuffle_detail),
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.music_during_calls_title),
                    checked = MusicDuringCallsPref.on,
                    onChecked = { MusicDuringCallsPref.set(ctx, it) },
                    detail = stringResource(R.string.music_during_calls_detail),
                )
            }
        }
        // What keeps the music going and what the headset/volume buttons do.
        immersiveGroup("controls", headerRes = R.string.settings_section_controls) {
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.volume_pause_zero_title),
                    detail = stringResource(R.string.volume_pause_zero_detail),
                    checked = VolumePlayback.pauseAtZero,
                    onChecked = { VolumePlayback.setPause(it) },
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.volume_resume_positive_title),
                    detail = stringResource(R.string.volume_resume_positive_detail),
                    checked = VolumePlayback.resumeAboveZero,
                    onChecked = { VolumePlayback.setResume(it) },
                )
            }
            row {
                var nativeAudio by remember { mutableStateOf(NativeAudio.enabled) }
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_native_audio_title),
                    checked = nativeAudio,
                    onChecked = { nativeAudio = it; NativeAudio.set(ctx, it) },
                    detail = stringResource(R.string.settings_native_audio_detail),
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_keep_playing_title),
                    checked = keepPlaying,
                    onChecked = { keepPlaying = it; PlaybackService.setKeepsPlayingOnClose(ctx, it) },
                    detail = stringResource(R.string.settings_keep_playing_detail),
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_headset_skip_title),
                    checked = headsetSkip,
                    onChecked = { headsetSkip = it; PlaybackService.setSkipsOnEpisodes(ctx, it) },
                    detail = stringResource(R.string.settings_headset_skip_detail),
                )
            }
        }
        sourcesLink(Action.AUDIO_SOURCE, open)
    }
}

@Composable
internal fun StreamingPage(cellular: Boolean, back: () -> Unit) {
    val ctx = LocalContext.current
    var current by remember(cellular) { mutableStateOf(getStreamingQuality(ctx, cellular)) }
    // Very high is the Web Player's Premium level: offered with a Premium account, kept while chosen.
    val premium by AccountPlan.premium.collectAsState()
    val choices = StreamingChoices.filter { it.first != StreamingQuality.VERY_HIGH || premium == true || current == StreamingQuality.VERY_HIGH }
    ImmersivePage(
        title = stringResource(if (cellular) R.string.quality_streaming_cell_title else R.string.quality_streaming_wifi_title),
        onBack = back,
    ) {
        immersiveGroup("choices", footerRes = R.string.quality_streaming_detail) {
            choices.forEach { (value, label, detail) ->
                row {
                    ImmersiveChoiceRow(
                        stringResource(label),
                        selected = current == value,
                        detail = stringResource(detail),
                        onClick = { current = value; setStreamingQuality(ctx, value, cellular) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun NormalizeVolumePage(level: VolumeLevel?, back: () -> Unit, onSelect: (VolumeLevel?) -> Unit) {
    ImmersivePage(title = stringResource(R.string.settings_normalize_volume_title), onBack = back) {
        immersiveGroup("mode", footerRes = R.string.settings_normalize_volume_detail) {
            for ((choice, label) in normalizeVolumeChoices) {
                row {
                    ImmersiveChoiceRow(stringResource(label), selected = level == choice, onClick = { onSelect(choice) })
                }
            }
        }
    }
}
