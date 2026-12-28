/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.os.SystemClock
import android.widget.Toast
import app.myspoti.engine.R
import app.myspoti.extensions.AudioStream
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.cast.CastPlayback
import com.music.spotui.data.DataSaver
import com.music.spotui.data.catalog.CatalogRuntime
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.OfflineSongKey
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.AutoplayPref
import com.music.spotui.data.preferences.YtmAudioSourcePref
import com.music.spotui.extensions.ACCOUNT_SOURCE
import com.music.spotui.extensions.AudioRoute
import com.music.spotui.extensions.BuiltinAudioSources
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.SessionSource
import com.music.spotui.extensions.TrackSourceOverrides
import com.music.spotui.extensions.spotifySourceLookup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Handles interactive quality-sheet audio-source switching, paused source handoffs,
 * extension-to-Spotify fallback playback, and fallback startup watchdogs.
 */
internal class SongPlayerSourceSwitcher(private val core: SongPlayerState) {

    private companion object {
        /** How long a song sent to Spotify for want of the extensions may take to start there. */
        const val FALLBACK_START_MS = 10_000L
        const val FALLBACK_LOOK_MS = 500L
        const val MAX_FALLBACK_FAILURES = 3
    }

    /**
     * The song an extension streams that Spotify was picked for while it was paused: the user's
     * next play plays it on Spotify from where it is, the local player stays on it paused until then.
     */
    private var spotifyDue: String? = null
    private var fallbackWatch: Job? = null
    /** Songs skipped in a row because neither the extensions nor Spotify played them. */
    private var fallbackFailures = 0

    fun clearSpotifyDue() {
        spotifyDue = null
    }

    /**
     * A song of the local queue an extension streams had no audio there, or would not play: Spotify
     * plays it from [positionMs], in the list it came from, and goes on with that list.
     */
    fun playUnavailableOnSpotify(t: LocalTrack, positionMs: Long): Boolean {
        val uri = SongPlayer.localBackend.localSpotifyUri(t)
        if (uri?.startsWith("ytmusic:track:") == true && YtmAudioSourcePref.on) {
            val song = SongPlayer.localBackend.localSong(t)
            YtmWebPlayback.start(
                uri,
                listOf(song),
                LocalPlayer.contextUri,
                LocalPlayer.contextName,
                positionMs,
                askExtensions = false,
            )
            return true
        }
        return playLocalOnSpotify(t, positionMs, "not available from extensions")
    }

    private fun playLocalOnSpotify(t: LocalTrack, positionMs: Long, why: String): Boolean {
        val id = SongPlayer.localBackend.streamedTrackId(t)
        if (id.isBlank() || DataSaver.active || !core.accountPlays) return false
        AppLog.d("local: ${t.title} $why, Spotify plays it")
        val rest = LocalPlayer.upcoming().map { (_, u) ->
            SongPlayer.localBackend.localSong(u).copy(spotifyTrackId = LocalPlayer.spotifyIdOf(u))
        }
        SongPlayer.extensionRouter.recordSpotifyFallback(id, rest, LocalPlayer.contextName)
        val ctx = LocalPlayer.contextUri.ifBlank { null }
        SongPlayer.playSong(
            core.buildSpotifyPlayQuery(id, t.title, t.artist),
            contextUri = ctx,
            positionMs = positionMs.takeIf { it > 0 },
            askExtensions = false,
            alone = ctx == null,
        )
        watchFallback(id, t.title)
        return true
    }

    /**
     * A song of the local queue sent to Spotify for want of the extensions must be playing there
     * within [FALLBACK_START_MS]; else the queue moves on to its next song.
     */
    fun watchFallback(id: String, title: String) {
        fallbackWatch?.cancel()
        val armedAt = SystemClock.elapsedRealtime()
        val before = core.trackIdOf(core.nowPlayingState.value.uri)
        fallbackWatch = core.scope.launch {
            while (true) {
                delay(FALLBACK_LOOK_MS)
                if (SongPlayer.extensionRouter.spotifyFallbackId != id || LocalPlayer.active.value) return@launch
                val now = core.trackIdOf(core.nowPlayingState.value.uri)
                if (core.playing && now == id) {
                    fallbackFailures = 0
                    return@launch
                }
                if (core.userActedAt > armedAt) return@launch
                if (now.isNotBlank() && now != id && now != before) return@launch
                if (SystemClock.elapsedRealtime() - armedAt >= FALLBACK_START_MS) break
            }
            fallbackFailed(id, title)
        }
    }

    private fun fallbackFailed(id: String, title: String) {
        val rest = SongPlayer.extensionRouter.fallbackRest?.takeIf { it.first == id }
        val songs = rest?.second?.filter { it.spotifyTrackId.isNotBlank() && it.spotifyTrackId != id }.orEmpty()
        val next = songs.firstOrNull()
        fallbackFailures++
        if (rest == null || next == null || fallbackFailures > MAX_FALLBACK_FAILURES) {
            AppLog.d("local: Spotify did not play $title either, ${if (next == null) "no song after it" else "$fallbackFailures songs failed in a row"}: stopped")
            fallbackFailures = 0
            SongPlayer.extensionRouter.spotifyFallbackId = null
            SongPlayer.extensionRouter.fallbackRest = null
            Toast.makeText(Graph.app, Graph.app.getString(R.string.song_unavailable, title), Toast.LENGTH_LONG).show()
            return
        }
        AppLog.d("local: Spotify did not play $title within ${FALLBACK_START_MS / 1000} s: the queue goes on with ${next.title}")
        Toast.makeText(Graph.app, Graph.app.getString(R.string.song_unavailable_skipped, title), Toast.LENGTH_SHORT).show()
        val name = rest.third
        SongPlayer.extensionRouter.playThroughExtensions(
            trackId = next.spotifyTrackId,
            song = next,
            contextName = name,
            spotifyFirst = false,
            fallback = {
                SongPlayer.extensionRouter.spotifyPlayed.add(next.spotifyTrackId)
                SongPlayer.extensionRouter.fallbackRest = Triple(next.spotifyTrackId, songs.drop(1), name)
                SongPlayer.playSong(
                    core.buildSpotifyPlayQuery(next.spotifyTrackId, next.title, next.singer),
                    positionMs = null,
                    askExtensions = false,
                    alone = true,
                )
                watchFallback(next.spotifyTrackId, next.title)
            },
        ) { isLatest, _ ->
            ExtensionAudio.playList(songs, next, name, shuffle = false, isLatest = isLatest)
                .also { if (it) fallbackFailures = 0 }
        }
    }

    private fun switchNativeYtmSource(
        id: String,
        trackOnly: Boolean = false,
        done: (SongPlayer.SourceSwitch) -> Unit,
    ) {
        val original = core.nowPlayingState.value.uri
        val q = SongPlayer.queueManager.engineQueue.value
        val song = q.current ?: run {
            if (!trackOnly) Extensions.setSessionSource(id)
            done(SongPlayer.SourceSwitch.NEXT_SONG)
            return
        }
        val songs = listOf(song) + (q.queued + q.nextUp).map { it.song }
        val request = SongPlayer.extensionRouter.handoffGeneration.get()
        core.scope.launch {
            val key = OfflineSongKey.of(song)
            var answer: AudioStream? = null
            val found = try {
                if (id == ACCOUNT_SOURCE) {
                    spotifySourceLookup(
                        ready = MyspotiRuntime.spotify.ready,
                        start = { MyspotiRuntime.loadOnDemand() },
                        lookup = { CatalogRuntime.spotifyTrackFor(original) },
                    ) != null
                } else {
                    answer = Extensions.audioFrom(
                        id,
                        Extensions.trackInfo(
                            key,
                            song.title,
                            song.singer,
                            song.album,
                            song.durationMs.toLong(),
                            song.coverUri,
                            uri = original,
                        ),
                    )
                    answer != null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (request != SongPlayer.extensionRouter.handoffGeneration.get() || core.nowPlayingState.value.uri != original) {
                done(SongPlayer.SourceSwitch.NEXT_SONG)
                return@launch
            }
            if (!found) {
                done(SongPlayer.SourceSwitch.MISSING)
                return@launch
            }
            if (trackOnly) {
                TrackSourceOverrides.setAudioSource(Graph.app, key, id, song.title, song.singer)
            } else {
                Extensions.setSessionSource(id)
            }
            answer?.let { ExtensionAudio.use(key, it) }
            if (!SongPlayer.isPlaying()) {
                SongPlayer.ytmBackend.nativeSourceDue = original
            } else {
                val np = core.nowPlayingState.value
                val ctx = np.contextUri.ifBlank { null }
                SongPlayer.playSong(
                    original,
                    songs = songs,
                    contextUri = ctx,
                    positionMs = SongPlayer.getCurrentPosition(),
                    alone = ctx == null,
                    spotifyFirst = false,
                )
            }
            done(SongPlayer.SourceSwitch.PLAYING)
        }
    }

    /**
     * The audio source [id] (an extension, or [ACCOUNT_SOURCE]) picked in the quality sheet.
     * [done] is invoked on the main thread.
     */
    fun switchSource(id: String, trackOnly: Boolean = false, done: (SongPlayer.SourceSwitch) -> Unit) {
        SongPlayer.extensionRouter.invalidateHandoff()
        spotifyDue = null
        val local = LocalPlayer.active.value
        val t = if (local) LocalPlayer.current() else null
        val streamed = t?.let(SongPlayer.localBackend::streamedTrackId).orEmpty()
        val downloadedOffline = if (local && t != null && streamed.isBlank()) OfflineStore.byLocalId(t.id) else null
        val trackId = when {
            !local -> core.trackIdOf(core.nowPlayingState.value.uri)
            streamed.isNotBlank() -> streamed
            else -> downloadedOffline?.trackId.orEmpty()
        }
        val elsewhere = SongPlayer.connectController.activeDevice.value != null ||
            SongPlayer.routing ||
            DataSaver.active ||
            CastPlayback.active

        fun applyPick(targetKey: String, title: String = "", artist: String = "") {
            if (trackOnly && targetKey.isNotBlank()) {
                TrackSourceOverrides.setAudioSource(Graph.app, targetKey, id, title, artist)
                if (Extensions.downloadChoices().any { it.id == id }) {
                    TrackSourceOverrides.setDownloadSource(Graph.app, targetKey, id, title, artist)
                }
            } else if (!trackOnly) {
                Extensions.setSessionSource(id)
            }
        }

        SongPlayer.ytmBackend.clearPendingSwitches()
        if (core.nowPlayingState.value.uri.startsWith("ytmusic:") && !elsewhere) {
            val ytmKey = OfflineSongKey.ytmKey(core.nowPlayingState.value.uri)
            if (local && t?.uri?.scheme != ExtensionAudio.SCHEME) {
                applyPick(ytmKey, t?.title.orEmpty(), t?.artist.orEmpty())
                done(SongPlayer.SourceSwitch.NEXT_SONG)
            } else if (YtmWebPlayback.active && id == BuiltinAudioSources.YTM) {
                applyPick(ytmKey, Graph.currentSongState.title.value, Graph.currentSongState.singer.value)
                done(SongPlayer.SourceSwitch.PLAYING)
            } else {
                switchNativeYtmSource(id, trackOnly = trackOnly, done = done)
            }
            return
        }
        if (YtmWebPlayback.isSource && id == ACCOUNT_SOURCE) {
            applyPick(trackId, Graph.currentSongState.title.value, Graph.currentSongState.singer.value)
            if (!YtmWebPlayback.playWhenReady) {
                SongPlayer.ytmBackend.webSpotifyDue = core.nowPlayingState.value.uri
                done(SongPlayer.SourceSwitch.PLAYING)
            } else {
                val np = core.nowPlayingState.value
                val ctx = np.contextUri.ifBlank { null }
                val at = SongPlayer.getCurrentPosition()
                YtmWebPlayback.stop()
                SongPlayer.playSong(np.uri, contextUri = ctx, positionMs = at, askExtensions = false, alone = ctx == null)
                done(SongPlayer.SourceSwitch.PLAYING)
            }
            return
        }
        if (YtmWebPlayback.isSource && id == BuiltinAudioSources.YTM) {
            applyPick(trackId, Graph.currentSongState.title.value, Graph.currentSongState.singer.value)
            done(SongPlayer.SourceSwitch.PLAYING)
            return
        }
        if (id == ACCOUNT_SOURCE) {
            applyPick(
                trackId,
                t?.title ?: Graph.currentSongState.title.value,
                t?.artist ?: Graph.currentSongState.singer.value,
            )
            done(
                when {
                    !local -> SongPlayer.SourceSwitch.PLAYING
                    t == null || streamed.isBlank() || elsewhere -> SongPlayer.SourceSwitch.NEXT_SONG
                    !LocalPlayer.playWhenReady() -> {
                        spotifyDue = streamed
                        AppLog.d("local: ${t.title} paused, Spotify plays it at the next play")
                        SongPlayer.SourceSwitch.PLAYING
                    }
                    playLocalOnSpotify(t, LocalPlayer.position(), "picked in the player") -> SongPlayer.SourceSwitch.PLAYING
                    else -> SongPlayer.SourceSwitch.NEXT_SONG
                },
            )
            return
        }
        if (local && streamed.isNotBlank() && ExtensionAudio.providerOf(streamed) == id) {
            applyPick(streamed, t?.title.orEmpty(), t?.artist.orEmpty())
            done(SongPlayer.SourceSwitch.PLAYING)
            return
        }
        val song = when {
            trackId.isBlank() || elsewhere -> null
            t != null -> SongPlayer.localBackend.localSong(t)
            else -> SongPlayer.queueManager.engineQueue.value.current?.takeIf { it.spotifyTrackId == trackId }
        }
        if (song == null) {
            applyPick(trackId)
            done(SongPlayer.SourceSwitch.NEXT_SONG)
            return
        }
        AppLog.d("audio: ${song.title} asked to $id, picked in the player${if (trackOnly) " (this track)" else ""}")
        core.scope.launch {
            val stream = runCatching {
                Extensions.audioFrom(
                    id,
                    Extensions.trackInfo(trackId, song.title, song.singer, song.album, song.durationMs.toLong(), song.coverUri),
                )
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            core.main.post {
                if (stream == null) {
                    done(SongPlayer.SourceSwitch.MISSING)
                    return@post
                }
                applyPick(trackId, song.title, song.singer)
                val nowLocal = LocalPlayer.active.value
                val nowId = if (nowLocal) {
                    LocalPlayer.current()?.let(SongPlayer.localBackend::streamedTrackId).orEmpty()
                } else {
                    core.trackIdOf(core.nowPlayingState.value.uri)
                }
                if (nowId != trackId || SongPlayer.routing) {
                    done(SongPlayer.SourceSwitch.NEXT_SONG)
                    return@post
                }
                ExtensionAudio.use(trackId, stream)
                if (nowLocal) {
                    val web = stream.webVideoId
                    if (web != null) {
                        if (!LocalPlayer.playWhenReady()) {
                            val list = listOfNotNull(LocalPlayer.current()?.let(SongPlayer.localBackend::localSong)) +
                                LocalPlayer.upcoming().map { SongPlayer.localBackend.localSong(it.second) }
                            putPausedOnExtension(trackId, list.ifEmpty { listOf(song) }, done)
                        } else {
                            done(
                                if (SongPlayer.ytmBackend.playWebSource(web)) SongPlayer.SourceSwitch.PLAYING
                                else SongPlayer.SourceSwitch.NEXT_SONG,
                            )
                        }
                    } else {
                        done(if (LocalPlayer.reopen()) SongPlayer.SourceSwitch.PLAYING else SongPlayer.SourceSwitch.NEXT_SONG)
                    }
                    return@post
                }
                val np = core.nowPlayingState.value
                val q = SongPlayer.queueManager.engineQueue.value
                val songs = (listOfNotNull(q.current) + (q.queued + q.nextUp).map { it.song })
                    .takeIf { l -> l.any { it.spotifyTrackId == trackId } }
                if (if (YtmWebPlayback.active) !YtmWebPlayback.playWhenReady else !SongPlayer.isPlaying()) {
                    putPausedOnExtension(trackId, songs ?: listOf(song), done)
                    return@post
                }
                val ctx = np.contextUri.ifBlank { null }
                SongPlayer.playSong(
                    np.uri,
                    contextUri = ctx,
                    positionMs = SongPlayer.getCurrentPosition(),
                    songs = songs,
                    alone = ctx == null,
                    spotifyFirst = false,
                )
                done(SongPlayer.SourceSwitch.PLAYING)
            }
        }
    }

    private fun putPausedOnExtension(
        trackId: String,
        songs: List<SongsModel>,
        done: (SongPlayer.SourceSwitch) -> Unit,
    ) {
        if (SongPlayer.connectController.activeDevice.value != null) {
            done(SongPlayer.SourceSwitch.NEXT_SONG)
            return
        }
        val np = core.nowPlayingState.value
        val picked = songs.first { it.spotifyTrackId == trackId }
        val ctx = np.contextUri
        val at = SongPlayer.getCurrentPosition()
        AppLog.d("audio: ${picked.title} paused, put on the extension at $at ms, still paused")
        val web = ExtensionAudio.streamOf(trackId)?.webVideoId
        if (web != null) {
            YtmWebPlayback.startSource(picked, songs, web, ctx, SongPlayer.contextRegistry.knownContextName(ctx), at, paused = true)
            done(SongPlayer.SourceSwitch.PLAYING)
            return
        }
        YtmWebPlayback.stop()
        val (list, index) = AudioRoute.queue(songs, picked)
        LocalPlayer.play(
            list.map(ExtensionAudio::localTrack),
            index,
            shuffle = SongPlayer.playbackModes.isShuffleOn(),
            context = SongPlayer.contextRegistry.knownContextName(ctx),
            contextUri = ctx,
            startMs = at,
            continues = true,
            paused = true,
        )
        done(SongPlayer.SourceSwitch.PLAYING)
    }

    /** The user's play on the song [spotifyDue] names: Spotify plays it from where it is. False: the local player resumes as usual. */
    fun playDueOnSpotify(): Boolean {
        val due = spotifyDue.also { spotifyDue = null } ?: return false
        val t = LocalPlayer.current() ?: return false
        val first = Extensions.audioOrderFor(due).firstOrNull()
        if (!SessionSource.spotifyDue(due, SongPlayer.localBackend.streamedTrackId(t), first)) return false
        if (SongPlayer.connectController.activeDevice.value != null || SongPlayer.routing || CastPlayback.active) return false
        return playLocalOnSpotify(t, LocalPlayer.position(), "picked in the player while paused")
    }

    /**
     * The local queue the extensions played ended with no song radio to go on with: Spotify goes
     * on after its last song [t] ([trackId]) as after a song played alone (its autoplay).
     */
    fun continueOnSpotify(t: LocalTrack, trackId: String) {
        if (!AutoplayPref.on || trackId.isBlank() || DataSaver.active) return
        AppLog.d("local: queue ended, Spotify continues")
        SongPlayer.extensionRouter.spotifyFallbackId = trackId
        val end = (t.durationMs.takeIf { it > 0 } ?: LocalPlayer.duration()) - SongPlayerConst.END_LEAD_MS
        SongPlayer.playSong(
            core.buildSpotifyPlayQuery(trackId, t.title, t.artist),
            contextUri = SongPlayerConst.SPOTIFY_TRACK_PREFIX + trackId,
            positionMs = end.takeIf { it > 0 },
            askExtensions = false,
            alone = true,
        )
    }

    fun resetForAccountChange() {
        fallbackWatch?.cancel()
        fallbackWatch = null
    }
}
