package com.music.spotui.data.preferences

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.myspoti.extensions.UiPart
import com.music.spotui.di.Graph
import com.music.spotui.extensions.ExtensionLook
import com.music.spotui.ui.immersive.shell.backdrop.LiteGlassMode

/**
 * Liquid Glass in the Immersive look (Settings > Display, under Look): the floating bars refract
 * the page through a lens instead of only frosting it. On by default; it only takes effect on
 * Android 12+ and when the phone does not ask for less blur or motion (see
 * [com.music.spotui.ui.immersive.shell.rememberLiquidGlassActive]).
 */
object LiquidGlassPref {
    private val state = BooleanPrefStore("immersive_liquid_glass", default = true)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) = state.set(c, value)
}

/**
 * Lite Glass (reduced GPU effects) preference for the Immersive shell: AUTO by default, so
 * low-RAM hardware and devices hitting shader allocation failures drop heavy multi-pass effects.
 */
object LiteGlassPref {
    private const val KEY = "immersive_lite_glass_mode"
    var mode by mutableStateOf(
        LiteGlassMode.fromWire(settingsPrefs(Graph.app).getString(KEY, null)),
    )
        private set

    fun set(c: Context, value: LiteGlassMode) {
        mode = value
        settingsPrefs(c).edit().putString(KEY, value.wire).apply()
    }
}

object ArtworkLoopPref {
    private val state = BooleanPrefStore("artwork_loop", default = false)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) = state.set(c, value)
}

object ImmersiveChromePref {
    private val store get() = settingsPrefs(Graph.app)
    var handle by mutableStateOf(store.getBoolean("player_handle_visible", true))
        private set
    var stats by mutableStateOf(store.getBoolean("player_stats_shortcut", false))
        private set
    var canvas by mutableStateOf(store.getBoolean("player_canvas_focus", false))
        private set

    fun handle(value: Boolean) {
        handle = value
        store.edit().putBoolean("player_handle_visible", value).apply()
    }

    fun stats(value: Boolean) {
        stats = value
        store.edit().putBoolean("player_stats_shortcut", value).apply()
    }

    fun canvas(value: Boolean) {
        canvas = value
        store.edit().putBoolean("player_canvas_focus", value).apply()
    }
}

/** Contained cover size and the separate full-screen mode. Keeps the last chosen geometry. */
object ImmersivePlayerCoverPref {
    private const val SIZE = "immersive_player_cover_scale"
    private const val FULLSCREEN = "immersive_player_cover_fullscreen_v2"
    private const val LEGACY_SIZE = "immersive_player_cover_size"
    private val store get() = settingsPrefs(Graph.app)

    var size by mutableFloatStateOf(
        store.getFloat(
            SIZE,
            if (store.contains(LEGACY_SIZE)) {
                PlayerCoverSizing.migrateSize(store.getFloat(LEGACY_SIZE, 0f))
            } else {
                1f
            },
        ).coerceIn(0f, 1f),
    )
        private set

    var fullScreen by mutableStateOf(
        store.getBoolean(
            FULLSCREEN,
            if (store.contains(LEGACY_SIZE)) {
                store.getFloat(LEGACY_SIZE, 0f) >= 1f
            } else {
                store.getBoolean("immersive_player_fullscreen_cover", true)
            },
        ),
    )
        private set

    fun previewSize(value: Float) {
        size = value.coerceIn(0f, 1f)
    }

    fun saveSize(c: Context) {
        settingsPrefs(c).edit().putFloat(SIZE, size).apply()
    }

    fun setFullScreen(c: Context, value: Boolean) {
        fullScreen = value
        settingsPrefs(c).edit().putBoolean(FULLSCREEN, value).apply()
    }
}

/**
 * "Source and quality in the player" (Settings > Display, both looks): the line that says what
 * plays and how (under the title in the Immersive look, under the device in the Classic one). On
 * by default; off, the player's menu has the Sound quality row (and Stats for nerds) instead.
 */
object PlayerSourceLinePref {
    private val state = BooleanPrefStore("player_source_line", default = true)
    val on: Boolean get() = state.value

    /** Shown: on here and not hidden by an extension's look (`player.source`). */
    val shown: Boolean get() = on && !ExtensionLook.hides(UiPart.PLAYER_SOURCE)

    fun set(c: Context, value: Boolean) = state.set(c, value)
}

/**
 * "Capsule in the player" (Settings > Display, Immersive look): the capsule at the bottom of the
 * player (devices, with shuffle and repeat when [PlayerModesPref] is on). On by default; off, the
 * player's menu has a Listen on row for the devices.
 */
object PlayerCapsulePref {
    private val state = BooleanPrefStore("immersive_player_capsule", default = true)
    val on: Boolean get() = state.value

    /** Shown: on here and not hidden by an extension's look (`player.capsule`). */
    val shown: Boolean get() = on && !ExtensionLook.hides(UiPart.PLAYER_CAPSULE)

    fun set(c: Context, value: Boolean) = state.set(c, value)
}

/**
 * "Shuffle and repeat in the player" (Settings > Display, Immersive look): on, the player's
 * bottom capsule holds shuffle, repeat and devices (2.2); off, only devices, as in 2.1.0 (the
 * queue panel keeps shuffle and repeat). Off by default: the owner's call, and asked on Discord.
 */
object PlayerModesPref {
    private val state = BooleanPrefStore("immersive_player_modes", default = false)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) = state.set(c, value)
}

/**
 * "Volume bar in the player" (Settings > Display, Immersive look): the volume slider under the
 * transport. On by default; off, the phone's volume keys still do it, and the bottom row moves up
 * into its place while the cover and the other controls stay where they are (#186).
 */
object PlayerVolumePref {
    private val state = BooleanPrefStore("immersive_player_volume", default = true)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) = state.set(c, value)
}

/**
 * "Picture-in-picture" (Settings > Display, both looks): leaving the app while a song plays opens
 * a small window with its cover, the line being sung and previous, play/pause and next buttons
 * ([com.music.spotui.ui.components.SongPip]). Off by default: asked for on Discord, and "keep it
 * optional" there too. A music video keeps its own window whatever this says.
 */
object SongPipPref {
    private val state = BooleanPrefStore("song_pip", default = false)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) = state.set(c, value)
}
