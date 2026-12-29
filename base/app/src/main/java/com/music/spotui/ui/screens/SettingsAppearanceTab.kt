package com.music.spotui.ui.screens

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.music.spotui.data.preferences.Look
import com.music.spotui.data.preferences.LookPref
import com.music.spotui.data.preferences.MusicVideoPref
import com.music.spotui.data.preferences.OrientationPref
import com.music.spotui.data.preferences.PlayerLyricsCardPref
import com.music.spotui.data.preferences.PlayerSourceLinePref
import com.music.spotui.data.preferences.SolidNavBar
import com.music.spotui.data.preferences.SongPipPref
import com.music.spotui.data.preferences.isCanvasWifiOnly
import com.music.spotui.data.preferences.setCanvasWifiOnly
import com.music.spotui.ui.components.ClassicLiteGlassSetting
import com.music.spotui.ui.components.HeaderFontControls
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone

@Composable
internal fun SettingsAppearanceTab(onOpenSub: (String) -> Unit) {
    val ctx = LocalContext.current
    val energy by EnergySettings.state.collectAsStateWithLifecycle()

    Section(R.string.settings_section_display)
    OptionRow(
        label = stringResource(R.string.settings_amoled_theme),
        detail = stringResource(R.string.settings_amoled_theme_subtitle),
        checked = energy.blackPreference,
        onChecked = EnergySettings::setBlackBackground,
    )
    OptionRow(
        label = stringResource(R.string.settings_item_canvas_title),
        detail = stringResource(if (energy.policy.saverEnabled) R.string.energy_saver_summary else R.string.video_settings_canvas_subtitle),
        checked = energy.canvasEnabled && !energy.policy.saverEnabled,
        enabled = !energy.policy.saverEnabled,
        onChecked = EnergySettings::setCanvasEnabled,
    )
    var canvasWifiOnly by remember { mutableStateOf(isCanvasWifiOnly(ctx)) }
    OptionRow(
        label = stringResource(R.string.canvas_wifi_only),
        detail = stringResource(R.string.canvas_wifi_only_detail),
        checked = canvasWifiOnly,
        onChecked = { canvasWifiOnly = it; setCanvasWifiOnly(ctx, it) },
    )
    OptionRow(
        label = stringResource(R.string.settings_music_video_title),
        detail = stringResource(R.string.settings_music_video_detail),
        checked = MusicVideoPref.on,
        onChecked = { MusicVideoPref.set(ctx, it) },
    )
    OptionRow(
        label = stringResource(R.string.settings_player_lyrics_card_title),
        detail = stringResource(R.string.settings_player_lyrics_card_detail),
        checked = PlayerLyricsCardPref.on,
        onChecked = { PlayerLyricsCardPref.set(ctx, it) },
    )
    OptionRow(
        label = stringResource(R.string.settings_player_source_title),
        detail = stringResource(R.string.settings_player_source_detail),
        checked = PlayerSourceLinePref.on,
        onChecked = { PlayerSourceLinePref.set(ctx, it) },
    )
    OptionRow(
        label = stringResource(R.string.artwork_loop_title),
        detail = stringResource(R.string.artwork_loop_detail),
        checked = ArtworkLoopPref.on,
        onChecked = { ArtworkLoopPref.set(ctx, it) },
    )
    OptionRow(
        label = stringResource(R.string.settings_solid_nav_title),
        detail = stringResource(R.string.settings_solid_nav_detail),
        checked = SolidNavBar.on,
        onChecked = { SolidNavBar.set(ctx, it) },
    )
    OptionRow(
        label = stringResource(R.string.settings_song_pip_title),
        detail = stringResource(R.string.settings_song_pip_detail),
        checked = SongPipPref.on,
        onChecked = { SongPipPref.set(ctx, it) },
    )
    OptionRow(
        label = stringResource(R.string.settings_hide_dj_title),
        detail = stringResource(R.string.settings_hide_dj_detail),
        checked = HideDjPref.on,
        onChecked = { HideDjPref.set(ctx, it) },
    )
    OptionRow(
        label = stringResource(R.string.settings_hide_podcasts_title),
        detail = stringResource(R.string.settings_hide_podcasts_detail),
        checked = HidePodcastsPref.on,
        onChecked = { HidePodcastsPref.set(ctx, it) },
    )
    OptionRow(
        label = stringResource(R.string.settings_hide_audiobooks_title),
        detail = stringResource(R.string.settings_hide_audiobooks_detail),
        checked = HideAudiobooksPref.on,
        onChecked = { HideAudiobooksPref.set(ctx, it) },
    )
    if (DynamicColorPref.available) OptionRow(
        label = stringResource(R.string.settings_dynamic_color_title),
        detail = stringResource(R.string.settings_dynamic_color_detail),
        checked = DynamicColorPref.on,
        onChecked = { DynamicColorPref.set(ctx, it) },
    )
    if (!DynamicColorPref.active) AccentRow(Look.CLASSIC)
    OptionRow(
        label = stringResource(R.string.settings_system_font_title),
        detail = stringResource(R.string.settings_system_font_detail),
        checked = AppFontPref.system,
        onChecked = { AppFontPref.set(ctx, it) },
    )
    HeaderFontControls(AppText, AppMuted)
    LookRow()
    ClassicLiteGlassSetting()
    WallpaperLink(onOpen = { onOpenSub(SUB_WALLPAPER) })
    ThemesLink(onOpen = { onOpenSub(SUB_THEMES) })
    OrientationRow()
    LanguageRow()
}

/** Classic or Immersive: the choice made in the onboarding, changeable here. */
@Composable
private fun LookRow() {
    val ctx = LocalContext.current
    val current = LookPref.look
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
        Text(stringResource(R.string.settings_look_title), color = AppText, fontSize = 16.sp)
        for (l in Look.entries) {
            val classic = l == Look.CLASSIC
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
                    .semantics { role = Role.RadioButton }
                    .clickable { LookPref.set(ctx, l) }
                    .padding(vertical = 8.dp),
            ) {
                RadioButton(selected = current == l, onClick = null)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(stringResource(if (classic) R.string.look_classic else R.string.look_immersive), color = AppText, fontSize = 15.sp)
                    Text(stringResource(if (classic) R.string.look_classic_detail else R.string.look_immersive_detail), color = AppMuted, fontSize = 12.sp)
                }
            }
        }
    }
}

/** The accent colour of one look, for everyone (the same palette the supporter sheet uses). */
@Composable
private fun AccentRow(look: Look) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
        Text(stringResource(R.string.supporter_accent), color = AppText, fontSize = 16.sp)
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
                    Modifier.size(40.dp)
                        .semantics { contentDescription = name; role = Role.RadioButton }
                        .clip(CircleShape).background(a.color)
                        .then(if (selected) Modifier.border(3.dp, AppText, CircleShape) else Modifier)
                        .clickable { SupportReminder.setAccent(ctx, look, a) },
                )
            }
        }
    }
}

/** Screen rotation: portrait (default), automatic or landscape. */
@Composable
private fun OrientationRow() {
    val ctx = LocalContext.current
    val pref = OrientationPref
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
        Text(stringResource(R.string.settings_rotation_title), color = AppText, fontSize = 16.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
            for ((value, label) in listOf(
                pref.PORTRAIT to R.string.settings_rotation_portrait,
                pref.AUTO to R.string.settings_rotation_auto,
                pref.LANDSCAPE to R.string.settings_rotation_landscape,
            )) {
                val selected = pref.mode == value
                Text(
                    stringResource(label),
                    color = if (selected) Color.Black else AppText,
                    fontSize = 14.sp,
                    modifier = Modifier.clip(RoundedCornerShape(50))
                        .background(if (selected) AppAccent else tone(0xFF2A2A2A))
                        .clickable { pref.set(ctx, value) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** "App language": follow the phone, or any language the app has strings for. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanguageRow() {
    val ctx = LocalContext.current
    val current = remember { AppLanguage.current(ctx) }
    var picking by remember { mutableStateOf(false) }
    val auto = stringResource(R.string.language_auto)
    fun label(tag: String) = if (tag == AppLanguage.SYSTEM) auto else AppLanguage.nativeName(tag)
    Column(
        Modifier.fillMaxWidth().clickable { picking = true }.padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.settings_item_app_language_title), color = AppText, fontSize = 16.sp)
        Text(label(current), color = AppMuted, fontSize = 12.sp)
    }
    if (picking) ModalBottomSheet(
        onDismissRequest = { picking = false },
        containerColor = tone(0xFF282828),
    ) {
        LazyColumn(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            item(key = "lang_header", contentType = "header") {
                Text(
                    stringResource(R.string.settings_item_app_language_title),
                    color = AppText,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                Text(
                    stringResource(R.string.language_partial_note),
                    color = AppMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
                )
            }
            items(
                count = AppLanguage.AVAILABLE.size,
                key = { i -> AppLanguage.AVAILABLE[i] },
                contentType = { "language_row" },
            ) { i ->
                val tag = AppLanguage.AVAILABLE[i]
                val selected = tag == current
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable {
                        picking = false
                        if (!selected) {
                            AppLanguage.apply(ctx, tag)
                            generateSequence(ctx) { (it as? ContextWrapper)?.baseContext }
                                .filterIsInstance<Activity>().firstOrNull()?.recreate()
                        }
                    }.padding(horizontal = 20.dp, vertical = 8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(label(tag), color = if (selected) AppAccent else AppText, fontSize = 16.sp)
                        if (tag == AppLanguage.SYSTEM) {
                            Text(stringResource(R.string.language_auto_detail), color = AppMuted, fontSize = 12.sp)
                        }
                    }
                    if (selected) Icon(Icons.Default.Check, null, tint = AppAccent)
                }
            }
        }
    }
}
