package com.music.spotui.data.preferences

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.di.Graph

// Shared settings store and top-level preference facade.
// Domain preference objects live in SettingsLyricsPrefs.kt, SettingsPlaybackPrefs.kt,
// SettingsPlayerUiPrefs.kt, and SettingsBrowsePrefs.kt in this same package.

internal const val SETTINGS_PREF_FILE = "settings_prefs"

internal fun settingsPrefs(c: Context): SharedPreferences =
    c.getSharedPreferences(SETTINGS_PREF_FILE, Context.MODE_PRIVATE)

internal class BooleanPrefStore(
    private val key: String,
    default: Boolean,
    safeRead: Boolean = false,
) {
    var value by mutableStateOf(
        if (safeRead) {
            runCatching { settingsPrefs(Graph.app).getBoolean(key, default) }.getOrDefault(default)
        } else {
            settingsPrefs(Graph.app).getBoolean(key, default)
        },
    )
        private set

    fun set(c: Context, next: Boolean) {
        value = next
        settingsPrefs(c).edit().putBoolean(key, next).apply()
    }
}

/** Extra lyrics sources (NetEase, Genius) when Spotify and LRCLIB have none. On by default: more songs have words. */
fun isLyricsExtraSources(c: Context): Boolean = LyricsSettingsStorage.isExtraSources(c)
fun setLyricsExtraSources(c: Context, v: Boolean) = LyricsSettingsStorage.setExtraSources(c, v)

/** The extra sources were turned off by hand (never touched: Genius is still the last resort). */
fun isLyricsExtraSourcesOff(c: Context): Boolean = LyricsSettingsStorage.isExtraSourcesOff(c)

/** Lyrics timed word by word first (karaoke); off: line by line, Spotify's first. */
fun isLyricsWordSync(c: Context): Boolean = LyricsSettingsStorage.isWordSync(c)
fun setLyricsWordSync(c: Context, v: Boolean) = LyricsSettingsStorage.setWordSync(c, v)

/** Library layout: false = rows (default), true = Spotify-style 3-column grid. */
fun isLibraryGridView(c: Context): Boolean = BrowseSettingsStorage.isLibraryGridView(c)
fun setLibraryGridView(c: Context, v: Boolean) = BrowseSettingsStorage.setLibraryGridView(c, v)

fun getCrossfadeSeconds(c: Context): Int = CrossfadeSettingsStorage.getSeconds(c)

/** Gives the saved length to the player (at start, and at every change); 0 stops a fade at once. */
fun applyCrossfade(seconds: Int) = CrossfadeSettingsStorage.apply(seconds)

fun getLyricTranslateLang(c: Context): String = LyricsSettingsStorage.getTranslateLang(c)

fun setLyricTranslateLang(c: Context, code: String) = LyricsSettingsStorage.setTranslateLang(c, code)
