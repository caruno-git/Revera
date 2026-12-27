package com.music.spotui.data.preferences

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import app.myspoti.extensions.UiPart
import com.music.spotui.data.api.GeniusMeaning
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.di.Graph
import com.music.spotui.extensions.BuiltinExtensions
import com.music.spotui.extensions.ExtensionLook
import com.music.spotui.extensions.Extensions

internal object LyricsSettingsStorage {
    private const val KEY_LYRICS_EXTRA = "lyrics_extra_sources"
    private const val KEY_LYRICS_WORD_SYNC = "lyrics_word_sync"
    private const val KEY_LYRIC_TRANSLATE_LANG = "lyric_translate_lang"

    fun isExtraSources(c: Context): Boolean = settingsPrefs(c).getBoolean(KEY_LYRICS_EXTRA, true)

    fun setExtraSources(c: Context, v: Boolean) {
        settingsPrefs(c).edit().putBoolean(KEY_LYRICS_EXTRA, v).apply()
    }

    fun isExtraSourcesOff(c: Context): Boolean =
        settingsPrefs(c).let { it.contains(KEY_LYRICS_EXTRA) && !it.getBoolean(KEY_LYRICS_EXTRA, false) }

    fun isWordSync(c: Context): Boolean = settingsPrefs(c).getBoolean(KEY_LYRICS_WORD_SYNC, true)

    fun setWordSync(c: Context, v: Boolean) {
        settingsPrefs(c).edit().putBoolean(KEY_LYRICS_WORD_SYNC, v).apply()
    }

    fun getTranslateLang(c: Context): String =
        settingsPrefs(c).getString(KEY_LYRIC_TRANSLATE_LANG, "").orEmpty()

    fun setTranslateLang(c: Context, code: String) {
        settingsPrefs(c).edit().putString(KEY_LYRIC_TRANSLATE_LANG, code.trim()).apply()
    }
}

/**
 * Genius (on by default): what a song means and the notes on its lines, and Genius's plain-text
 * lyrics as a last resort. Off: nothing is asked of genius.com and the Genius parts (the light
 * bulb, the underlined lines, the "Meaning" row, Genius among the lyrics sources) are gone. Read as
 * state by both looks; read off the main thread by GeniusMeaning and LyricsApi (true before the
 * app is set up, in tests).
 */
object GeniusPref {
    private val state = BooleanPrefStore("genius", default = true, safeRead = true)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) {
        state.set(c, value)
        if (Extensions.isReady && BuiltinExtensions.enabled("genius") != value) {
            Extensions.setEnabled(BuiltinExtensions.id("genius"), value)
        }
        if (!value) GeniusMeaning.forget()
        // Lyrics read from Genius before are not kept: the song is read again from the others.
        LyricsApi.forgetAll()
    }
}

/**
 * "Show romanization" under the lyrics' lines (the song in Latin letters), offered when the lyrics
 * carry one. Off by default; read as state by both looks, so the menu and the lines agree.
 */
object LyricsRomanizationPref {
    private val state = BooleanPrefStore("lyrics_romanization", default = false)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) = state.set(c, value)
}

/** Blur inactive lyrics in the Immersive player. Read as state so changes apply immediately. */
object LyricsBlurPref {
    private val state = BooleanPrefStore("lyrics_blur", default = true)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) = state.set(c, value)
}

object LyricsTranslateButtonPref {
    private val state = BooleanPrefStore("lyrics_translate_button_visible", default = true)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) = state.set(c, value)
}

/**
 * "Lyrics preview in the player" (Settings > Display, Classic look): the lyrics card under the
 * player. On by default; off, the lyrics still open with a flick up on the cover.
 */
object PlayerLyricsCardPref {
    private val state = BooleanPrefStore("player_lyrics_card", default = true)
    val on: Boolean get() = state.value

    /** Shown: on here and not hidden by an extension's look (`player.lyrics-card`). */
    val shown: Boolean get() = on && !ExtensionLook.hides(UiPart.PLAYER_LYRICS_CARD)

    fun set(c: Context, value: Boolean) = state.set(c, value)
}

object PlayerLyricsPreviewLinesPref {
    private const val KEY = "player_lyrics_preview_lines"
    var lines by mutableIntStateOf(
        settingsPrefs(Graph.app).getInt(KEY, 1).coerceIn(1, 3),
    )
        private set

    fun set(c: Context, value: Int) {
        val clamped = value.coerceIn(1, 3)
        lines = clamped
        settingsPrefs(c).edit().putInt(KEY, clamped).apply()
    }
}

/**
 * "Keep the screen on with lyrics" (Settings > Playback, both looks): while the lyrics are open
 * the screen does not go dark, so the lines can be followed, for 10 minutes after the last touch
 * (no limit while charging). On by default. Read as state by the lyrics of both looks.
 */
object LyricsKeepAwakePref {
    private val state = BooleanPrefStore("lyrics_keep_screen_on", default = true)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) = state.set(c, value)
}
