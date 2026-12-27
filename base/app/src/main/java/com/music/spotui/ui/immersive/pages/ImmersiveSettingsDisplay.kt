package com.music.spotui.ui.immersive.pages

import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.myspoti.engine.R
import app.myspoti.power.EnergySettings
import com.music.spotui.data.AppLanguage
import com.music.spotui.data.api.SupportReminder
import com.music.spotui.data.preferences.AppFontPref
import com.music.spotui.data.preferences.ArtworkLoopPref
import com.music.spotui.data.preferences.DynamicColorPref
import com.music.spotui.data.preferences.HideAudiobooksPref
import com.music.spotui.data.preferences.HideDjPref
import com.music.spotui.data.preferences.HidePodcastsPref
import com.music.spotui.data.preferences.ImmersiveChromePref
import com.music.spotui.data.preferences.ImmersivePlayerCoverPref
import com.music.spotui.data.preferences.Look
import com.music.spotui.data.preferences.LookPref
import com.music.spotui.data.preferences.MusicVideoPref
import com.music.spotui.data.preferences.OrientationPref
import com.music.spotui.data.preferences.PlayerCapsulePref
import com.music.spotui.data.preferences.PlayerModesPref
import com.music.spotui.data.preferences.PlayerSourceLinePref
import com.music.spotui.data.preferences.PlayerVolumePref
import com.music.spotui.data.preferences.SongPipPref
import com.music.spotui.data.preferences.isCanvasWifiOnly
import com.music.spotui.data.preferences.setCanvasWifiOnly
import com.music.spotui.ui.components.HeaderFontControls
import com.music.spotui.ui.components.ImmersiveLiquidGlassRow
import com.music.spotui.ui.components.ImmersiveLiteGlassRow
import com.music.spotui.ui.components.themeValue
import com.music.spotui.ui.components.wallpaperValue
import com.music.spotui.ui.immersive.Immersive

@Composable
internal fun DisplayPage(open: (SettingsPage) -> Unit, back: () -> Unit) {
    val ctx = LocalContext.current
    var canvasWifiOnly by remember { mutableStateOf(isCanvasWifiOnly(ctx)) }
    val energy by EnergySettings.state.collectAsStateWithLifecycle()
    val look = LookPref.look
    val rotation = OrientationPref.mode
    val language = remember { AppLanguage.current(ctx) }
    val auto = stringResource(R.string.language_auto)
    ImmersivePage(title = stringResource(R.string.settings_section_display), onBack = back) {
        immersiveGroup("look", headerRes = R.string.settings_group_theme_appearance) {
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_look_title),
                    value = stringResource(if (look == Look.CLASSIC) R.string.look_classic else R.string.look_immersive),
                    chevron = true,
                    onClick = { open(SettingsPage.Look) },
                )
            }
            row { AccentRow(Look.IMMERSIVE) }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.wallpaper_title),
                    detail = stringResource(R.string.wallpaper_detail),
                    value = wallpaperValue(),
                    chevron = true,
                    onClick = { open(SettingsPage.Wallpaper) },
                )
            }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.themes_title),
                    detail = stringResource(R.string.themes_detail),
                    value = themeValue(),
                    chevron = true,
                    onClick = { open(SettingsPage.Themes) },
                )
            }
            row { HeaderFontControls(Immersive.Text, Immersive.TextSecondary) }
            // Material You is the Classic look's: this look's colours come from the playing cover.
            if (look == Look.CLASSIC && DynamicColorPref.available) row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_dynamic_color_title),
                    checked = DynamicColorPref.on,
                    onChecked = { DynamicColorPref.set(ctx, it) },
                    detail = stringResource(R.string.settings_dynamic_color_detail),
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_system_font_title),
                    checked = AppFontPref.system,
                    onChecked = { AppFontPref.set(ctx, it) },
                    detail = stringResource(R.string.settings_system_font_detail),
                )
            }
            if (look == Look.IMMERSIVE) {
                row { ImmersiveLiquidGlassRow() }
                row { ImmersiveLiteGlassRow() }
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_amoled_theme),
                    checked = energy.blackPreference,
                    onChecked = EnergySettings::setBlackBackground,
                    detail = stringResource(R.string.settings_amoled_theme_subtitle),
                )
            }
        }
        immersiveGroup("player-ui", headerRes = R.string.settings_group_player_ui) {
            if (look == Look.IMMERSIVE) {
                row {
                    ImmersiveSwitchRow(
                        stringResource(R.string.chrome_handle),
                        checked = ImmersiveChromePref.handle,
                        onChecked = { ImmersiveChromePref.handle(it) },
                        detail = stringResource(R.string.chrome_handle_detail),
                    )
                }
                row {
                    ImmersiveSwitchRow(
                        stringResource(R.string.chrome_stats),
                        checked = ImmersiveChromePref.stats,
                        onChecked = { ImmersiveChromePref.stats(it) },
                        detail = stringResource(R.string.chrome_stats_detail),
                    )
                }
                row {
                    ImmersiveSwitchRow(
                        stringResource(R.string.chrome_canvas),
                        checked = ImmersiveChromePref.canvas,
                        onChecked = { ImmersiveChromePref.canvas(it) },
                        detail = stringResource(R.string.chrome_canvas_detail),
                    )
                }
                row {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        val coverSize = ImmersivePlayerCoverPref.size
                        Text(stringResource(R.string.player_cover_size), style = Immersive.Body, color = Immersive.Text)
                        Text(stringResource(R.string.player_cover_size_detail), style = Immersive.Caption, color = Immersive.TextSecondary)
                        Slider(
                            value = coverSize,
                            onValueChange = { ImmersivePlayerCoverPref.previewSize(it) },
                            onValueChangeFinished = { ImmersivePlayerCoverPref.saveSize(ctx) },
                            enabled = !ImmersivePlayerCoverPref.fullScreen,
                            modifier = Modifier.semantics { contentDescription = ctx.getString(R.string.player_cover_size) },
                            colors = SliderDefaults.colors(
                                thumbColor = Immersive.Accent,
                                activeTrackColor = Immersive.Accent,
                            ),
                        )
                    }
                }
                row {
                    ImmersiveSwitchRow(
                        stringResource(R.string.player_cover_fullscreen),
                        checked = ImmersivePlayerCoverPref.fullScreen,
                        onChecked = { ImmersivePlayerCoverPref.setFullScreen(ctx, it) },
                        detail = stringResource(R.string.player_cover_fullscreen_detail),
                    )
                }
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_player_source_title),
                    checked = PlayerSourceLinePref.on,
                    onChecked = { PlayerSourceLinePref.set(ctx, it) },
                    detail = stringResource(R.string.settings_player_source_detail),
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.artwork_loop_title),
                    checked = ArtworkLoopPref.on,
                    onChecked = { ArtworkLoopPref.set(ctx, it) },
                    detail = stringResource(R.string.artwork_loop_detail),
                )
            }
            if (look == Look.IMMERSIVE) {
                row {
                    ImmersiveSwitchRow(
                        stringResource(R.string.settings_player_capsule_title),
                        checked = PlayerCapsulePref.on,
                        onChecked = { PlayerCapsulePref.set(ctx, it) },
                        detail = stringResource(R.string.settings_player_capsule_detail),
                    )
                }
                row {
                    ImmersiveSwitchRow(
                        stringResource(R.string.settings_player_modes_title),
                        checked = PlayerModesPref.on,
                        onChecked = { PlayerModesPref.set(ctx, it) },
                        detail = stringResource(R.string.settings_player_modes_detail),
                    )
                }
                row {
                    ImmersiveSwitchRow(
                        stringResource(R.string.settings_player_volume_title),
                        checked = PlayerVolumePref.on,
                        onChecked = { PlayerVolumePref.set(ctx, it) },
                        detail = stringResource(R.string.settings_player_volume_detail),
                    )
                }
            }
        }
        immersiveGroup("visuals", headerRes = R.string.settings_group_visuals_video) {
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_item_canvas_title),
                    checked = energy.canvasEnabled && !energy.policy.saverEnabled,
                    enabled = !energy.policy.saverEnabled,
                    onChecked = EnergySettings::setCanvasEnabled,
                    detail = stringResource(if (energy.policy.saverEnabled) R.string.energy_saver_summary else R.string.video_settings_canvas_subtitle),
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.canvas_wifi_only),
                    checked = canvasWifiOnly,
                    onChecked = { canvasWifiOnly = it; setCanvasWifiOnly(ctx, it) },
                    detail = stringResource(R.string.canvas_wifi_only_detail),
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_music_video_title),
                    checked = MusicVideoPref.on,
                    onChecked = { MusicVideoPref.set(ctx, it) },
                    detail = stringResource(R.string.settings_music_video_detail),
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_song_pip_title),
                    checked = SongPipPref.on,
                    onChecked = { SongPipPref.set(ctx, it) },
                    detail = stringResource(R.string.settings_song_pip_detail),
                )
            }
        }
        immersiveGroup("home-content", headerRes = R.string.settings_group_home_content) {
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_hide_dj_title),
                    checked = HideDjPref.on,
                    onChecked = { HideDjPref.set(ctx, it) },
                    detail = stringResource(R.string.settings_hide_dj_detail),
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_hide_podcasts_title),
                    checked = HidePodcastsPref.on,
                    onChecked = { HidePodcastsPref.set(ctx, it) },
                    detail = stringResource(R.string.settings_hide_podcasts_detail),
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_hide_audiobooks_title),
                    checked = HideAudiobooksPref.on,
                    onChecked = { HideAudiobooksPref.set(ctx, it) },
                    detail = stringResource(R.string.settings_hide_audiobooks_detail),
                )
            }
        }
        immersiveGroup("layout", headerRes = R.string.settings_section_display) {
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_rotation_title),
                    value = stringResource(rotationLabel(rotation)),
                    chevron = true,
                    onClick = { open(SettingsPage.Rotation) },
                )
            }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_item_app_language_title),
                    value = settingsLanguageLabel(language, auto),
                    chevron = true,
                    onClick = { open(SettingsPage.Language) },
                )
            }
        }
    }
}

private fun rotationLabel(mode: String): Int = when (mode) {
    OrientationPref.AUTO -> R.string.settings_rotation_auto
    OrientationPref.LANDSCAPE -> R.string.settings_rotation_landscape
    else -> R.string.settings_rotation_portrait
}

/** The accent colour of one look, for everyone (the same palette the supporter sheet uses). */
@Composable
private fun AccentRow(look: Look) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(stringResource(R.string.supporter_accent), style = Immersive.Body)
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 10.dp)) {
            for (a in SupportReminder.Accent.entries) {
                val selected = SupportReminder.accentOf(look) == a
                val name = stringResource(
                    when (a) {
                        SupportReminder.Accent.GREEN -> R.string.color_green
                        SupportReminder.Accent.BLUE -> R.string.color_blue
                        SupportReminder.Accent.PURPLE -> R.string.color_purple
                        SupportReminder.Accent.PINK -> R.string.color_pink
                        SupportReminder.Accent.ORANGE -> R.string.color_orange
                    },
                )
                Box(
                    Modifier.size(38.dp)
                        .semantics { contentDescription = name; role = Role.RadioButton }
                        .clip(CircleShape)
                        .background(a.color)
                        .then(if (selected) Modifier.border(3.dp, Immersive.Text, CircleShape) else Modifier)
                        .clickable { SupportReminder.setAccent(ctx, look, a) },
                )
            }
        }
    }
}

@Composable
internal fun LookPage(back: () -> Unit) {
    val ctx = LocalContext.current
    val current = LookPref.look
    ImmersivePage(title = stringResource(R.string.settings_look_title), onBack = back) {
        immersiveGroup("choices") {
            for (l in Look.entries) {
                val classic = l == Look.CLASSIC
                row {
                    ImmersiveChoiceRow(
                        stringResource(if (classic) R.string.look_classic else R.string.look_immersive),
                        selected = current == l,
                        detail = stringResource(if (classic) R.string.look_classic_detail else R.string.look_immersive_detail),
                        onClick = { LookPref.set(ctx, l) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun RotationPage(back: () -> Unit) {
    val ctx = LocalContext.current
    ImmersivePage(title = stringResource(R.string.settings_rotation_title), onBack = back) {
        immersiveGroup("choices") {
            for ((value, label) in listOf(
                OrientationPref.PORTRAIT to R.string.settings_rotation_portrait,
                OrientationPref.AUTO to R.string.settings_rotation_auto,
                OrientationPref.LANDSCAPE to R.string.settings_rotation_landscape,
            )) {
                row {
                    ImmersiveChoiceRow(
                        stringResource(label),
                        selected = OrientationPref.mode == value,
                        onClick = { OrientationPref.set(ctx, value) },
                    )
                }
            }
        }
    }
}

/** "App language": Automatic (French or English) or any language with Spotify's labels. */
@Composable
internal fun LanguagePage(back: () -> Unit) {
    val ctx = LocalContext.current
    val current = remember { AppLanguage.current(ctx) }
    val auto = stringResource(R.string.language_auto)
    ImmersivePage(title = stringResource(R.string.settings_item_app_language_title), onBack = back) {
        immersiveGroup("choices", footerRes = R.string.language_partial_note) {
            AppLanguage.AVAILABLE.forEach { tag ->
                row {
                    ImmersiveChoiceRow(
                        settingsLanguageLabel(tag, auto),
                        selected = tag == current,
                        detail = if (tag == AppLanguage.SYSTEM) stringResource(R.string.language_auto_detail) else null,
                        onClick = {
                            if (tag != current) {
                                AppLanguage.apply(ctx, tag)
                                // Screens take the new language when the activity is rebuilt.
                                generateSequence(ctx) { (it as? ContextWrapper)?.baseContext }
                                    .filterIsInstance<Activity>().firstOrNull()?.recreate()
                            }
                        },
                    )
                }
            }
        }
    }
}
