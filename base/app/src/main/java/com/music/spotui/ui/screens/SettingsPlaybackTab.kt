package com.music.spotui.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.myspoti.engine.R
import app.myspoti.engine.VolumeLevel
import app.myspoti.extensions.SettingSection
import app.myspoti.host.android.PlaybackService
import app.myspoti.power.BatteryExemption
import app.myspoti.power.EnergySettings
import com.music.spotui.data.DataSaver
import com.music.spotui.data.preferences.AppShufflePref
import com.music.spotui.data.preferences.AutoplayPref
import com.music.spotui.data.preferences.ExtensionStartupPref
import com.music.spotui.data.preferences.LosslessWifiPref
import com.music.spotui.data.preferences.MusicDuringCallsPref
import com.music.spotui.data.preferences.YtmPlaylistAutoplayPref
import com.music.spotui.di.NativeAudio
import com.music.spotui.di.VolumePlayback
import com.music.spotui.di.YtmRuntime
import com.music.spotui.extensions.Extensions
import com.music.spotui.ui.components.ClassicPrefetchSettings
import com.music.spotui.ui.components.StreamingQualityPicker
import com.music.spotui.ui.components.normalizeVolumeChoices
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText

@Composable
internal fun SettingsPlaybackTab(
    navController: NavController,
    normalizationLevel: VolumeLevel?,
    onOpenSub: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val energy by EnergySettings.state.collectAsStateWithLifecycle()
    val registry by Extensions.registry.collectAsStateWithLifecycle()
    val session by Extensions.sessionSource.collectAsStateWithLifecycle()

    Section(R.string.settings_section_playback)
    OptionRow(
        label = stringResource(R.string.volume_pause_zero_title),
        detail = stringResource(R.string.volume_pause_zero_detail),
        checked = VolumePlayback.pauseAtZero,
        onChecked = { VolumePlayback.setPause(it) },
    )
    OptionRow(
        label = stringResource(R.string.volume_resume_positive_title),
        detail = stringResource(R.string.volume_resume_positive_detail),
        checked = VolumePlayback.resumeAboveZero,
        onChecked = { VolumePlayback.setResume(it) },
    )
    OptionRow(
        label = stringResource(R.string.lossless_wifi_only_title),
        detail = stringResource(R.string.lossless_wifi_only_detail),
        checked = LosslessWifiPref.on,
        onChecked = { LosslessWifiPref.set(ctx, it) },
    )
    ClassicPrefetchSettings()
    OptionRow(
        label = stringResource(R.string.wait_extensions_title),
        detail = stringResource(R.string.wait_extensions_detail),
        checked = ExtensionStartupPref.waitForExtensions,
        onChecked = { ExtensionStartupPref.set(ctx, it) },
    )
    val ext = remember(registry, session) { Extensions.sectionPlacement(SettingSection.PLAYBACK) }
    ext?.let { ExtensionSectionSettings(it) }
    if (ext?.hidesAppQuality != true) {
        StreamingQualityPicker(title = R.string.quality_streaming_wifi_title)
        StreamingQualityPicker(cellular = true, title = R.string.quality_streaming_cell_title)
    }
    PlaybackSettingsLink(
        title = stringResource(R.string.settings_normalize_volume_title),
        detail = stringResource(R.string.settings_normalize_volume_detail),
        value = stringResource(normalizeVolumeChoices.getValue(normalizationLevel)),
        onOpen = { onOpenSub(SUB_NORMALIZE_VOLUME) },
    )
    OptionRow(
        label = stringResource(R.string.settings_autoplay_title),
        detail = stringResource(R.string.settings_autoplay_detail),
        checked = AutoplayPref.on,
        onChecked = { AutoplayPref.set(ctx, it) },
    )
    if (YtmRuntime.chosen) OptionRow(
        label = stringResource(R.string.ytm_continue_after_playlist_title),
        detail = stringResource(R.string.ytm_continue_after_playlist_detail),
        checked = YtmPlaylistAutoplayPref.on,
        onChecked = { YtmPlaylistAutoplayPref.set(ctx, it) },
    )
    OptionRow(
        label = stringResource(R.string.music_during_calls_title),
        detail = stringResource(R.string.music_during_calls_detail),
        checked = MusicDuringCallsPref.on,
        onChecked = { MusicDuringCallsPref.set(ctx, it) },
    )
    OptionRow(
        label = stringResource(R.string.myspoti_shuffle_title),
        detail = stringResource(R.string.myspoti_shuffle_detail),
        checked = AppShufflePref.on,
        onChecked = { AppShufflePref.set(ctx, it) },
    )
    TransitionsLink(onOpen = { onOpenSub(SUB_TRANSITIONS) })
    Column(
        Modifier.fillMaxWidth().clickable { navController.navigate(Routes.Equalizer.route) }
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.equalizer_title), color = AppText, fontSize = 16.sp)
        Text(stringResource(R.string.equalizer_settings_detail), color = AppMuted, fontSize = 12.sp)
    }

    Section(R.string.settings_section_controls)
    var nativeAudio by remember { mutableStateOf(NativeAudio.enabled) }
    OptionRow(
        label = stringResource(R.string.settings_native_audio_title),
        detail = stringResource(R.string.settings_native_audio_detail),
        checked = nativeAudio,
        onChecked = { nativeAudio = it; NativeAudio.set(ctx, it) },
    )
    var keepPlaying by remember { mutableStateOf(PlaybackService.keepsPlayingOnClose(ctx)) }
    OptionRow(
        label = stringResource(R.string.settings_keep_playing_title),
        detail = stringResource(R.string.settings_keep_playing_detail),
        checked = keepPlaying,
        onChecked = { keepPlaying = it; PlaybackService.setKeepsPlayingOnClose(ctx, it) },
    )
    var headsetSkip by remember { mutableStateOf(PlaybackService.skipsOnEpisodes(ctx)) }
    OptionRow(
        label = stringResource(R.string.settings_headset_skip_title),
        detail = stringResource(R.string.settings_headset_skip_detail),
        checked = headsetSkip,
        onChecked = { headsetSkip = it; PlaybackService.setSkipsOnEpisodes(ctx, it) },
    )

    Section(R.string.settings_section_data)
    OptionRow(
        label = stringResource(R.string.energy_saver_title),
        detail = stringResource(R.string.energy_saver_summary),
        checked = energy.manualSaver,
        onChecked = EnergySettings::setSaver,
    )
    OptionRow(
        label = stringResource(R.string.smooth_display_title),
        detail = stringResource(R.string.smooth_display_summary),
        checked = energy.smoothDisplay,
        onChecked = EnergySettings::setSmoothDisplay,
    )
    OptionRow(
        label = stringResource(R.string.thermal_guard_title),
        detail = stringResource(if (energy.policy.thermalLimited) R.string.thermal_guard_active else R.string.thermal_guard_summary),
        checked = energy.thermalGuard,
        onChecked = EnergySettings::setThermalGuard,
    )
    OptionRow(
        label = stringResource(R.string.data_saver_title),
        detail = stringResource(R.string.data_saver_summary),
        checked = DataSaver.enabled,
        onChecked = DataSaver::set,
    )
    var exempt by remember { mutableStateOf(BatteryExemption.isExempt(ctx)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        exempt = BatteryExemption.isExempt(ctx)
    }
    OptionRow(
        label = stringResource(R.string.background_playback_title),
        detail = stringResource(if (exempt) R.string.background_playback_on else R.string.background_playback_off),
        checked = exempt,
        onChecked = {
            if (exempt) ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            else BatteryExemption.request(ctx)
        },
    )
    if (BatteryExemption.isSamsung()) Column(
        Modifier.fillMaxWidth().clickable { BatteryExemption.openAppSettings(ctx) }
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.background_playback_open), color = AppText, fontSize = 16.sp)
        Text(stringResource(R.string.background_playback_samsung), color = AppMuted, fontSize = 12.sp)
    }
}
