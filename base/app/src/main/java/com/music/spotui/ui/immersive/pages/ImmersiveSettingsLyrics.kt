package com.music.spotui.ui.immersive.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.myspoti.engine.R
import com.music.spotui.data.AppLanguage
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.preferences.GeniusPref
import com.music.spotui.data.preferences.Look
import com.music.spotui.data.preferences.LookPref
import com.music.spotui.data.preferences.LyricsBlurPref
import com.music.spotui.data.preferences.LyricsKeepAwakePref
import com.music.spotui.data.preferences.LyricsRomanizationPref
import com.music.spotui.data.preferences.LyricsTranslateButtonPref
import com.music.spotui.data.preferences.PlayerLyricsCardPref
import com.music.spotui.data.preferences.PlayerLyricsPreviewLinesPref
import com.music.spotui.data.preferences.getLyricTranslateLang
import com.music.spotui.data.preferences.isLyricsExtraSources
import com.music.spotui.data.preferences.isLyricsWordSync
import com.music.spotui.data.preferences.setLyricTranslateLang
import com.music.spotui.data.preferences.setLyricsExtraSources
import com.music.spotui.data.preferences.setLyricsWordSync
import com.music.spotui.ui.components.LyricsAppearanceControls

internal fun settingsLanguageLabel(tag: String, autoLabel: String): String =
    if (tag == AppLanguage.SYSTEM) autoLabel else AppLanguage.nativeName(tag)

/** Lyrics: their sources, word by word or by line, the screen kept on, romanization and translation. */
@Composable
internal fun LyricsPage(open: (SettingsPage) -> Unit, back: () -> Unit) {
    val ctx = LocalContext.current
    var wordSync by remember { mutableStateOf(isLyricsWordSync(ctx)) }
    var lyricsExtra by remember { mutableStateOf(isLyricsExtraSources(ctx)) }
    ImmersivePage(title = stringResource(R.string.settings_section_lyrics), onBack = back) {
        immersiveGroup("lyrics-appearance", headerRes = R.string.settings_group_lyrics_appearance) {
            row { LyricsAppearanceControls() }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_lyrics_blur_title),
                    checked = LyricsBlurPref.on,
                    onChecked = { LyricsBlurPref.set(ctx, it) },
                    detail = stringResource(R.string.settings_lyrics_blur_detail),
                )
            }
            // Lyrics: word by word (karaoke) first, or line by line with Spotify's first.
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.lyrics_word_sync_title),
                    checked = wordSync,
                    onChecked = {
                        wordSync = it
                        setLyricsWordSync(ctx, it)
                        LyricsApi.wordSync = it
                        LyricsApi.forgetAll()
                    },
                    detail = stringResource(if (wordSync) R.string.lyrics_word_sync_on else R.string.lyrics_word_sync_off),
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_player_lyrics_card_title),
                    checked = PlayerLyricsCardPref.on,
                    onChecked = { PlayerLyricsCardPref.set(ctx, it) },
                    detail = stringResource(R.string.settings_player_lyrics_card_detail),
                )
            }
            if (LookPref.look == Look.IMMERSIVE && PlayerLyricsCardPref.on) {
                row {
                    val previewLines = PlayerLyricsPreviewLinesPref.lines
                    val valueRes = when (previewLines) {
                        2 -> R.string.settings_player_lyrics_lines_2
                        3 -> R.string.settings_player_lyrics_lines_3
                        else -> R.string.settings_player_lyrics_lines_1
                    }
                    ImmersiveGroupRow(
                        title = stringResource(R.string.settings_player_lyrics_two_lines_title),
                        detail = stringResource(R.string.settings_player_lyrics_two_lines_detail),
                        value = stringResource(valueRes),
                        onClick = {
                            val next = if (previewLines >= 3) 1 else previewLines + 1
                            PlayerLyricsPreviewLinesPref.set(ctx, next)
                        },
                    )
                }
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_lyrics_keep_awake_title),
                    checked = LyricsKeepAwakePref.on,
                    onChecked = { LyricsKeepAwakePref.set(ctx, it) },
                    detail = stringResource(R.string.settings_lyrics_keep_awake_detail),
                )
            }
        }
        immersiveGroup("lyrics-sources", headerRes = R.string.settings_group_lyrics_sources) {
            // NetEase and Genius after Spotify and LRCLIB (also in the lyrics' own menu).
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.lyrics_extra_title),
                    checked = lyricsExtra,
                    onChecked = {
                        lyricsExtra = it
                        setLyricsExtraSources(ctx, it)
                        LyricsApi.extraSources = it
                        LyricsApi.extraSourcesOff = !it
                        LyricsApi.forgetAll()
                    },
                    detail = stringResource(R.string.lyrics_extra_summary),
                )
            }
            // Genius: the meaning of songs and the notes on their lines, and its lyrics as a last resort.
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_genius_title),
                    checked = GeniusPref.on,
                    onChecked = { GeniusPref.set(ctx, it) },
                    detail = stringResource(R.string.settings_genius_detail),
                )
            }
        }
        immersiveGroup("lyrics-translation", headerRes = R.string.settings_group_lyrics_translation) {
            // The song in Latin letters under its lines, when the lyrics carry one (as in the lyrics' menu).
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.lyrics_romanization),
                    checked = LyricsRomanizationPref.on,
                    onChecked = { LyricsRomanizationPref.set(ctx, it) },
                    detail = stringResource(R.string.settings_lyrics_romanization_detail),
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.lyrics_show_translate_button),
                    checked = LyricsTranslateButtonPref.on,
                    onChecked = { LyricsTranslateButtonPref.set(ctx, it) },
                    detail = stringResource(R.string.lyrics_button_detail),
                )
            }
            row {
                val translateTo = getLyricTranslateLang(ctx)
                ImmersiveGroupRow(
                    stringResource(R.string.lyrics_translation_title),
                    detail = stringResource(R.string.lyrics_translation_detail),
                    value = if (translateTo.isEmpty()) stringResource(R.string.language_auto)
                    else AppLanguage.nativeName(translateTo),
                    chevron = true,
                    onClick = { open(SettingsPage.LyricsLanguage) },
                )
            }
        }
    }
}

/** "Translation language" of the lyrics: the app's languages (as "App language"); Automatic is the phone's. */
@Composable
internal fun LyricsLanguagePage(back: () -> Unit) {
    val ctx = LocalContext.current
    var current by remember { mutableStateOf(getLyricTranslateLang(ctx)) }
    val auto = stringResource(R.string.language_auto)
    ImmersivePage(title = stringResource(R.string.lyrics_translation_title), onBack = back) {
        immersiveGroup("choices", footerRes = R.string.lyrics_translation_detail) {
            AppLanguage.AVAILABLE.forEach { tag ->
                row {
                    ImmersiveChoiceRow(
                        settingsLanguageLabel(tag, auto),
                        selected = tag == current,
                        onClick = { current = tag; setLyricTranslateLang(ctx, tag) },
                    )
                }
            }
        }
    }
}
