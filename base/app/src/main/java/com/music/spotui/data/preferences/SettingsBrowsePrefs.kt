package com.music.spotui.data.preferences

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.myspoti.extensions.UiPart
import com.music.spotui.di.Graph
import com.music.spotui.extensions.ExtensionLook

internal object BrowseSettingsStorage {
    private const val KEY_LIBRARY_GRID = "library_grid_view"

    fun isLibraryGridView(c: Context): Boolean = settingsPrefs(c).getBoolean(KEY_LIBRARY_GRID, false)

    fun setLibraryGridView(c: Context, v: Boolean) {
        settingsPrefs(c).edit().putBoolean(KEY_LIBRARY_GRID, v).apply()
    }
}

/** The bottom bar: fading into the list (the default), or solid black. Read by the bar as state. */
object SolidNavBar {
    private val state = BooleanPrefStore("solid_nav_bar", default = false)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) = state.set(c, value)
}

/**
 * The automatic update check at launch (on by default: the app behaved that way before this
 * option existed). Off means no check when the app starts — a check asked for in Settings still
 * works, it reads the same release list.
 */
object AutoUpdateCheckPref {
    private val state = BooleanPrefStore("auto_update_check", default = true)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) = state.set(c, value)
}

/** Screen rotation: portrait (the default), automatic (follows the system), or landscape. */
object OrientationPref {
    private const val KEY = "screen_orientation"
    const val PORTRAIT = "portrait"
    const val AUTO = "auto"
    const val LANDSCAPE = "landscape"

    var mode by mutableStateOf(settingsPrefs(Graph.app).getString(KEY, PORTRAIT) ?: PORTRAIT)
        private set

    fun set(c: Context, value: String) {
        mode = value
        settingsPrefs(c).edit().putString(KEY, value).apply()
    }

    /** The [ActivityInfo] value for the chosen mode. */
    fun requested(): Int = when (mode) {
        AUTO -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
}

/**
 * "Hide the DJ" on Home (off by default): Spotify's DJ, which comes in the home feed as a
 * playlist card, leaves the shelves. Read by both Home screens as state.
 */
object HideDjPref {
    private val state = BooleanPrefStore("hide_dj", default = false)
    val on: Boolean get() = state.value

    /** Hidden here or by an extension's look (`home.dj`). */
    val hidden: Boolean get() = on || ExtensionLook.hides(UiPart.HOME_DJ)

    fun set(c: Context, value: Boolean) = state.set(c, value)
}

object HidePodcastsPref {
    private val state = BooleanPrefStore("hide_podcasts", default = false, safeRead = true)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) = state.set(c, value)
}

object HideAudiobooksPref {
    private val state = BooleanPrefStore("hide_audiobooks_home", default = false, safeRead = true)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) = state.set(c, value)
}
