package com.music.spotui.data.preferences

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.automix.AutoMix
import com.music.spotui.di.AccountSync
import com.music.spotui.di.AppShuffle
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.tv.Tv
import com.music.spotui.video.MusicVideoController

internal object CrossfadeSettingsStorage {
    private const val KEY_CROSSFADE = "crossfade_seconds"

    fun getSeconds(c: Context): Int =
        settingsPrefs(c).getInt(KEY_CROSSFADE, 0).coerceIn(0, CrossfadePref.MAX)

    fun saveSeconds(c: Context, seconds: Int) {
        settingsPrefs(c).edit().putInt(KEY_CROSSFADE, seconds).apply()
    }

    fun apply(seconds: Int) {
        // The local player: its audio offload is allowed only without a crossfade, its fade timer follows.
        LocalPlayer.crossfadeChanged()
        val runtime = MyspotiRuntime
        if (!runtime.isStarted) return
        // AutoMix on: the crossfade length is only kept for later, the Spotify songs get a short fade.
        runtime.spotify.player.crossfadeSeconds =
            if (AutoMix.on) TransitionPref.SPOTIFY_FADE_SECONDS else seconds
    }
}

/** Best effort only: Android and the current audio route still control whether media is audible. */
object MusicDuringCallsPref {
    private val state = BooleanPrefStore("music_during_calls", default = false)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) {
        if (on == value) return
        state.set(c, value)
        SongPlayer.refreshCallPolicy()
    }
}

/** "When your music ends, keep playing similar songs" (on by default). Read by the player. */
object AutoplayPref {
    private val state = BooleanPrefStore("autoplay_similar", default = true)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) = state.set(c, value)
}

/** YTM's optional radio after a playlist, independent of single-track radio. */
object YtmPlaylistAutoplayPref {
    private val state = BooleanPrefStore("ytm_continue_after_playlist", default = false)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) = state.set(c, value)
}

/**
 * "Myspoti shuffle" (on by default: Spotify's replayed songs before the end of the list, reported):
 * with shuffle on, a list plays every one of its songs once, in an order Myspoti draws, before it
 * starts over, instead of Spotify's shuffle (see [AppShuffle]). Off: Spotify shuffles, as before.
 */
object AppShufflePref {
    private val state = BooleanPrefStore("myspoti_shuffle", default = true)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) {
        state.set(c, value)
        if (!value) AppShuffle.forget()
    }
}

/**
 * "Count extension plays on your music account": a song an extension streams live is played by the
 * chosen account provider's web player too ([AccountProviderPref]: Spotify's Web Player, YouTube
 * Music's web app), unheard, so the provider counts it (and Spotify Connect sees and controls it; see
 * [AccountSync]). Off: the extension's stream alone. Off for a new install; an install from before
 * this default keeps what it had (on, the earlier default, when never changed), and the value read
 * the first time is stored so a later update keeps it. Downloads are never synced (the earlier
 * "Sync downloaded songs with Spotify" key, `download_spotify_sync`, is no longer read).
 */
object ConnectMirrorPref {
    private const val KEY = "connect_mirror"
    var on by mutableStateOf(initial(Graph.app))
        private set

    private fun initial(c: Context): Boolean {
        val p = settingsPrefs(c)
        if (p.contains(KEY)) return p.getBoolean(KEY, false)
        // Never set: an update of an older install or a TV had it on by default, a new phone install starts off.
        val updated = Tv.isTv(c) ||
            runCatching {
                c.packageManager.getPackageInfo(c.packageName, 0).let { it.lastUpdateTime > it.firstInstallTime }
            }.getOrDefault(false)
        p.edit().putBoolean(KEY, updated).apply()
        return updated
    }

    fun set(c: Context, value: Boolean) {
        on = value
        settingsPrefs(c).edit().putBoolean(KEY, value).apply()
        AccountSync.listen.refresh()
    }
}

/**
 * Crossfade length in seconds, 0 = off (the default: nothing changes unless asked for).
 *
 * It is a fade, not an overlap: the page plays one media element, so the next song cannot
 * start before this one ends. The song fades out over its last N seconds, the next one fades
 * in. The value is Compose state, so the settings row redraws when it changes.
 */
object CrossfadePref {
    const val MAX = 12
    var seconds by mutableIntStateOf(CrossfadeSettingsStorage.getSeconds(Graph.app))
        private set

    /** Saves it and hands it to the player: the change applies to the song playing now. */
    fun set(c: Context, value: Int) {
        val v = value.coerceIn(0, MAX)
        seconds = v
        CrossfadeSettingsStorage.saveSeconds(c, v)
        applyCrossfade(v)
    }
}

/**
 * How the local player's songs follow each other: one choice over [CrossfadePref] and AutoMix,
 * which never run together (AutoMix on, the crossfade's length is kept for later but unused).
 * Spotify songs, which AutoMix cannot mix (the app never has the Web Player's audio), then change
 * with a short fade of [SPOTIFY_FADE_SECONDS] rather than with that kept length (up to 12 s).
 */
object TransitionPref {
    enum class Mode { OFF, CROSSFADE, AUTOMIX }

    /** The Spotify songs' fade while AutoMix is on, seconds. */
    const val SPOTIFY_FADE_SECONDS = 3

    val mode: Mode
        get() = when {
            AutoMix.on -> Mode.AUTOMIX
            CrossfadePref.seconds > 0 -> Mode.CROSSFADE
            else -> Mode.OFF
        }

    fun set(c: Context, mode: Mode) {
        val automix = mode == Mode.AUTOMIX
        if (automix != AutoMix.on) {
            AutoMix.set(automix)
            LocalPlayer.autoMixChanged(automix)
        }
        when (mode) {
            Mode.OFF -> CrossfadePref.set(c, 0)
            // Back to the crossfade: its last length, 6 s the first time.
            Mode.CROSSFADE -> if (CrossfadePref.seconds == 0) CrossfadePref.set(c, 6)
            Mode.AUTOMIX -> Unit
        }
    }
}

/**
 * "Music videos": the video button in the player, the lookup behind it and a clip that starts
 * by itself on the next song. On by default; off, the player is audio (and Canvas) only.
 */
object MusicVideoPref {
    private val state = BooleanPrefStore("music_video_enabled", default = true)
    val on: Boolean get() = state.value

    fun set(c: Context, value: Boolean) {
        state.set(c, value)
        if (!value) MusicVideoController.setOn(false)
    }
}
