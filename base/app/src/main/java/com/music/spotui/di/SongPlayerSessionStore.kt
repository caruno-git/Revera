/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import app.myspoti.host.android.Covers
import app.myspoti.host.android.NowPlayingInfo
import app.myspoti.host.android.PlaybackService
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.LastSession
import com.music.spotui.data.preferences.YtmAudioSourcePref

/**
 * Persists and restores the last playback session, repeat mode, and podcast speed.
 * All SharedPreferences file names, keys, and value encodings are kept strictly unchanged.
 */
internal class SongPlayerSessionStore(private val core: SongPlayerState) {

    private companion object {
        const val LAST_TRACK_PREFS = "myspoti_last_track"
        const val APP_PREFS = "myspoti_prefs"
        const val PODCAST_SPEED_PREF = "podcast_speed"
        const val POSITION_SAVE_MS = 10_000L
        /** How often the position save looks for a song playing while none does. */
        const val POSITION_IDLE_MS = 30_000L
    }

    private fun lastTrackPrefs(): SharedPreferences =
        Graph.app.getSharedPreferences(LAST_TRACK_PREFS, Context.MODE_PRIVATE)

    private var savedLast = ""
    // Who played the saved session and when it was saved: Spotify's state at launch is older than a
    // local-player (extension / download) session saved after it, and must not replace it.
    var savedSource: String = LastSession.SOURCE_SPOTIFY
        private set
    var savedAtMs: Long = 0L
        private set
    /** A local-player session was put back paused at launch: play restarts it there, not through Spotify. */
    var restoredLocal: Boolean = false
    @Volatile var resumeWhenReady: Boolean = false

    /**
     * The saved session's position kept current while a song plays (every [POSITION_SAVE_MS]): saved on
     * track changes and play/pause only, an app closed mid-song resumed it from its start.
     */
    private val savePosition = object : Runnable {
        override fun run() {
            // Nothing plays: a look now and then for a song that started, not a wake every ten seconds.
            val on = core.playing || LocalPlayer.isPlaying()
            core.main.postDelayed(this, if (on) POSITION_SAVE_MS else POSITION_IDLE_MS)
            if (!on) return
            val p = lastTrackPrefs()
            val uri = p.getString("uri", "").orEmpty()
            val now = if (LocalPlayer.active.value) {
                SongPlayer.localBackend.localSpotifyUri(LocalPlayer.current())
            } else {
                core.nowPlayingState.value.uri
            }
            if (uri.isBlank() || uri != now) return
            p.edit().putLong("position", SongPlayer.getCurrentPosition()).apply()
        }
    }

    fun startPositionSaver() {
        core.main.postDelayed(savePosition, POSITION_SAVE_MS)
    }

    fun restoreLastTrack(state: CurrentSongState) {
        if (state.title.value.isNotBlank() || (!core.acceptsSessionUpdates() && !YtmAudioSourcePref.on)) return
        val p = lastTrackPrefs()
        val uri = p.getString("uri", "").orEmpty()
        val title = p.getString("title", "").orEmpty()
        if (uri.isBlank() || title.isBlank()) return
        if (uri.startsWith("ytmusic:") && !YtmAudioSourcePref.on) return
        if (uri.startsWith("spotify:") && !core.accountPlays) return
        val id = core.trackIdOf(uri)
        core.currentTrackId = id
        savedSource = p.getString("source", null) ?: LastSession.SOURCE_SPOTIFY
        savedAtMs = p.getLong("savedAt", 0L)
        restoredLocal = savedSource == LastSession.SOURCE_LOCAL
        core.durationMs = p.getLong("duration", 0L)
        core.positionMs = p.getLong("position", 0L)
        core.positionAt = SystemClock.elapsedRealtime()
        core.playing = false
        // The list it was played in, with its name and queue: a resume through the extensions plays
        // the song in it (alone, the list was lost at every launch).
        val contextUri = p.getString("contextUri", "").orEmpty()
        val contextName = p.getString("contextName", "").orEmpty()
        SongPlayer.contextRegistry.registerContextName(contextUri, contextName)
        core.currentContextUri = contextUri
        core.nowPlayingState.value = SongPlayer.NowPlaying(uri = uri, contextUri = contextUri, contextName = contextName)
        state.updateSongState(
            coverUri = Covers.large(p.getString("cover", "").orEmpty()),
            title = title,
            singer = p.getString("singer", "").orEmpty(),
            playingState = false,
            songId = core.songIdFor(id, uri),
            songIndex = 0,
            album = p.getString("album", "").orEmpty(),
        )
        state.likeState.value = p.getBoolean("liked", false)
        // The media session has the last song, paused, before anything plays: a car or a Bluetooth
        // stereo that binds first (after the app was killed too) shows it and can resume it (#142).
        PlaybackService.update(
            Graph.app,
            NowPlayingInfo(
                id = uri,
                title = title,
                artist = p.getString("singer", "").orEmpty(),
                album = p.getString("album", "").orEmpty(),
                coverUrl = p.getString("cover", "").orEmpty().ifBlank { null },
                durationMs = core.durationMs,
                positionMs = core.positionMs,
                playing = false,
                liked = state.likeState.value,
                shuffle = state.shuffle.value == true,
                episode = core.isEpisodeUri(uri),
                repeat = SongPlayer.playbackModes.repeatMode.value,
            ),
        )
        // Spotify's own queue too: the page's replaces it once it reports.
        val rest = LastSession.decodeQueue(p.getString("queue", null))
        if (rest.isNotEmpty()) {
            SongPlayer.queueManager.setRestoredQueue(
                SongPlayer.EngineQueue(
                    current = rest.first(),
                    nextUp = rest.drop(1).map {
                        val itemUri = if (uri.startsWith("ytmusic:")) {
                            it.url.removePrefix("catalog:")
                        } else {
                            SongPlayerConst.SPOTIFY_TRACK_PREFIX + it.spotifyTrackId
                        }
                        SongPlayer.QueueItem(it, itemUri, "", "")
                    },
                ),
            )
        }
    }

    /** Saved on track change and on play/pause (not on every state). */
    fun saveLastTrack(
        song: SongsModel,
        uri: String,
        liked: Boolean,
        contextUri: String,
        contextName: String,
        source: String = LastSession.SOURCE_SPOTIFY,
        queue: List<SongsModel>? = null,
    ) {
        val key = "$uri|${core.playing}|$liked|$source|$contextUri"
        if (uri.isBlank() || key == savedLast) return
        savedLast = key
        savedSource = source
        savedAtMs = System.currentTimeMillis()
        restoredLocal = false
        val p = lastTrackPrefs()
        // No queue known yet for this song: the one saved with it stays (a pause, a like), another song's goes.
        val kept = if (queue.isNullOrEmpty() && p.getString("uri", "") == uri) p.getString("queue", "").orEmpty() else null
        p.edit()
            .putString("source", source)
            .putLong("savedAt", savedAtMs)
            .putString("queue", kept ?: queue?.let(LastSession::encodeQueue).orEmpty())
            .putString("contextUri", contextUri)
            .putString("contextName", contextName)
            .putString("uri", uri)
            .putString("title", song.title)
            .putString("singer", song.singer)
            .putString("album", song.album)
            .putString("cover", song.coverUri)
            .putLong("duration", core.durationMs)
            .putLong("position", SongPlayer.getCurrentPosition())
            .putBoolean("liked", liked)
            .apply()
    }

    /** The queue arrives after the song's state: it is saved with the song once it is there. */
    fun saveSpotifyQueue() {
        val uri = core.nowPlayingState.value.uri
        val queue = SongPlayer.queueManager.spotifyQueueOf(core.trackIdOf(uri)).ifEmpty { return }
        val p = lastTrackPrefs()
        if (savedSource != LastSession.SOURCE_SPOTIFY || p.getString("uri", "") != uri) return
        val encoded = LastSession.encodeQueue(queue)
        if (p.getString("queue", "") != encoded) p.edit().putString("queue", encoded).apply()
    }

    fun loadSavedRepeat(): Int? {
        val p = lastTrackPrefs()
        if (!p.contains("repeat")) return null
        return p.getInt("repeat", 0).coerceIn(0, 3)
    }

    fun saveRepeat(mode: Int) {
        lastTrackPrefs().edit().putInt("repeat", mode.coerceIn(0, 3)).apply()
    }

    fun loadSavedPodcastSpeed(): Double =
        runCatching {
            Graph.app.getSharedPreferences(APP_PREFS, Context.MODE_PRIVATE)
                .getFloat(PODCAST_SPEED_PREF, 1f)
                .toDouble()
                .coerceIn(0.5, 3.5)
        }.getOrDefault(1.0)

    fun savePodcastSpeed(clampedSpeed: Double) {
        runCatching {
            Graph.app.getSharedPreferences(APP_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putFloat(PODCAST_SPEED_PREF, clampedSpeed.toFloat())
                .apply()
        }
    }

    fun clearSession() {
        lastTrackPrefs().edit().clear().apply()
        savedLast = ""
        resumeWhenReady = false
        savedSource = LastSession.SOURCE_SPOTIFY
        savedAtMs = 0L
        restoredLocal = false
    }
}
