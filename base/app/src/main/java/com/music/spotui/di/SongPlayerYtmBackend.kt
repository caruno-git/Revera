/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.os.SystemClock
import app.myspoti.engine.R
import app.myspoti.extensions.Action
import app.myspoti.host.android.Covers
import app.myspoti.host.android.PlaybackService
import app.myspoti.web.PageState
import app.myspoti.ytmusic.YtmActions
import com.music.spotui.data.DataSaver
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.LocalPlayPlan
import com.music.spotui.data.offline.OfflineSongKey
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.YtmAudioSourcePref
import com.music.spotui.extensions.ACCOUNT_SOURCE
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.extensions.Extensions

/**
 * [SongPlayerPlaybackBackend] backed by [YtmWebPlayback] (YouTube Music web player, YTM track
 * dispatch, and YTM web-source fallback handling).
 */
internal class SongPlayerYtmBackend(
    private val core: SongPlayerState,
) : SongPlayerPlaybackBackend {

    override val id: SongPlayerBackendId = SongPlayerBackendId.YTM_WEB

    var webSpotifyDue: String? = null
    var webSpotifyFallback: Boolean = false
    /** A paused native YTM recording keeps its transport paused until the user resumes. */
    var nativeSourceDue: String? = null

    override fun isActive(): Boolean = YtmWebPlayback.active

    override fun isPlaying(): Boolean = core.playing

    override fun durationMs(): Long = core.durationMs

    override fun positionMs(): Long = core.extrapolatedPositionMs(SongPlayer.playbackModes.speed.value)

    override fun positionMoving(): Boolean = core.playing && !core.bufferingState.value

    override fun resume(by: String) {
        val due = webSpotifyDue
        webSpotifyDue = null
        if (YtmWebPlayback.isSource &&
            due == core.nowPlayingState.value.uri &&
            (webSpotifyFallback || Extensions.sourceLine(Action.AUDIO_SOURCE).firstOrNull() == ACCOUNT_SOURCE)
        ) {
            val np = core.nowPlayingState.value
            val ctx = np.contextUri.ifBlank { null }
            val at = SongPlayer.getCurrentPosition()
            YtmWebPlayback.stop()
            SongPlayer.playSong(
                np.uri,
                contextUri = ctx,
                positionMs = at,
                askExtensions = false,
                alone = ctx == null,
            )
        } else {
            YtmWebPlayback.resume()
        }
    }

    override fun pause(send: Boolean) {
        YtmWebPlayback.pause()
    }

    override fun next(by: String) {
        YtmWebPlayback.step(true)
    }

    override fun previous(by: String) {
        YtmWebPlayback.step(false)
    }

    override fun swipePrevious() {
        YtmWebPlayback.step(false, restartAllowed = false)
    }

    override fun seekTo(ms: Long) {
        YtmWebPlayback.seek(ms)
    }

    override fun setShuffle(on: Boolean) {
        core.boundState?.shuffle?.value = on
        YtmWebPlayback.setShuffle(on)
        SongPlayer.serviceBridge.pushNotification(null, false)
    }

    override fun setRepeatMode(mode: Int) {
        SongPlayer.playbackModes.setRepeatModeValue(mode)
        YtmWebPlayback.setRepeat(mode)
        SongPlayer.serviceBridge.pushNotification(null, false)
    }

    override fun clearQueue() {
        YtmWebPlayback.clearQueued()
    }

    override fun describe(): String = "spotify"

    fun handlesColdYtmStep(): Boolean =
        YtmWebPlayback.active || (!LocalPlayer.active.value && core.nowPlayingState.value.uri.startsWith("ytmusic:track:"))

    fun tryResumeNativeSourceDue(): Boolean {
        if (nativeSourceDue != core.nowPlayingState.value.uri) return false
        nativeSourceDue = null
        val np = core.nowPlayingState.value
        val ctx = np.contextUri.ifBlank { null }
        val q = SongPlayer.queueManager.engineQueue.value
        SongPlayer.playSong(
            np.uri,
            songs = listOfNotNull(q.current) + (q.queued + q.nextUp).map { it.song },
            contextUri = ctx,
            positionMs = SongPlayer.getCurrentPosition(),
            alone = ctx == null,
            spotifyFirst = false,
        )
        return true
    }

    fun tryResumeColdYtmTrack(): Boolean {
        if (YtmWebPlayback.active || LocalPlayer.active.value || !core.nowPlayingState.value.uri.startsWith("ytmusic:track:")) {
            return false
        }
        val np = core.nowPlayingState.value
        val q = SongPlayer.queueManager.engineQueue.value
        val songs = listOfNotNull(q.current) + q.nextUp.map { it.song }
        SongPlayer.playSong(np.uri, songs = songs, contextUri = np.contextUri, positionMs = SongPlayer.getCurrentPosition())
        return true
    }

    fun playYtmTrack(
        song: String,
        ytmKey: String,
        contextUri: String?,
        positionMs: Long?,
        songs: List<SongsModel>?,
        askExtensions: Boolean,
    ) {
        val store = OfflineStore
        val key = OfflineSongKey.ytmKey(ytmKey)
        val saved = store.tracks[key]
        val rows = songs?.takeIf { list -> list.any { it.url.removePrefix("catalog:") == ytmKey } }
            ?: listOfNotNull(saved?.let(store::toSong))
        val ids = LocalPlayPlan.localIds(
            rows.map(OfflineSongKey::of),
            key,
            complete = rows.isNotEmpty(),
            offline = !store.isOnline(Graph.app),
            dataSaver = DataSaver.active,
            isDownloaded = store::isDownloaded,
        )
        val ctx = contextUri.orEmpty()
        val ctxName = SongPlayer.contextRegistry.knownContextName(ctx)
        if (ids != null) {
            val tracks = ids.mapNotNull { store.tracks[it] }.map(store::toLocalTrack)
            LocalPlayer.play(
                tracks,
                ids.indexOf(key).coerceAtLeast(0),
                shuffle = SongPlayer.playbackModes.isShuffleOn(),
                context = ctxName,
                contextUri = ctx,
                startMs = positionMs ?: 0L,
            )
        } else if (askExtensions && !DataSaver.active) {
            SongPlayer.extensionRouter.playThroughExtensions(
                trackId = key,
                song = rows.firstOrNull { OfflineSongKey.of(it) == key },
                contextName = ctxName,
                fallback = { SongPlayer.extensionRouter.audioSourcesUnavailable() },
                songs = songs,
                contextUri = ctx,
                spotifyFirst = false,
            ) { isLatest, shown ->
                ExtensionAudio.playYtm(key, songs, ctxName, ctx, isLatest, shown, positionMs ?: 0L)
            }
        } else if (YtmAudioSourcePref.on) {
            YtmWebPlayback.start(song, songs, ctx, ctxName, positionMs ?: 0L, askExtensions = false)
        } else {
            SongPlayer.extensionRouter.audioSourcesUnavailable()
        }
    }

    fun prepareYtmPlayback() {
        SongPlayer.extensionRouter.invalidateHandoff()
        SongPlayer.extensionRouter.cancelRouting()
        SongPlayer.skipController.cancelBurst()
        LocalPlayer.stop()
        SongPlayer.connectController.clearActiveDevice()
        PlaybackService.setPlaybackDevice(false, SongPlayer.connectController.remoteVolume)
        core.adState.value = false
        core.soundStalled = false
        core.pendingTrackId = null
        core.playing = false
        core.bufferingState.value = true
    }

    fun onYtmPlayback(
        song: SongsModel,
        context: String,
        name: String,
        state: PageState?,
        isPlaying: Boolean,
        loading: Boolean,
        previous: SongsModel?,
        next: SongsModel?,
        upcoming: List<SongsModel>,
    ) {
        if (!YtmWebPlayback.active || SongPlayer.extensionRouter.hasRoutingState()) return
        val shown = song.copy(coverUri = Covers.large(song.coverUri))
        val uri = if (song.spotifyTrackId.isNotBlank()) {
            SongPlayerConst.SPOTIFY_TRACK_PREFIX + song.spotifyTrackId
        } else {
            song.url.removePrefix("catalog:")
        }
        core.currentTrackId = song.spotifyTrackId
        core.adState.value = state?.ad == true
        core.playing = isPlaying
        core.positionMs = state?.positionAt(System.currentTimeMillis()) ?: 0L
        core.positionAt = SystemClock.elapsedRealtime()
        core.durationMs = state?.durationMs?.takeIf { it > 0 } ?: song.durationMs.toLong()
        core.bufferingState.value = loading
        core.nowPlayingState.value = SongPlayer.NowPlaying(context, name, "ytmusic", uri, song.explicit, song.albumId, previous, next)
        val ytmQueue = YtmWebPlayback.queueItems()
        SongPlayer.queueManager.setQueue(
            MixedPlaylistQueue.toEngineQueue() ?: SongPlayer.EngineQueue(
                song,
                queued = ytmQueue.first,
                nextUp = ytmQueue.second,
                nextUpLabel = YtmWebPlayback.radioSeedTitle.takeIf { it.isNotBlank() }
                    ?.let { Graph.app.getString(R.string.next_from, it) }.orEmpty(),
                loadingMore = YtmWebPlayback.loadingRadio,
                recommendationsFailed = YtmWebPlayback.failedRadio,
            ),
        )
        core.boundState?.let { st ->
            st.likeState.value = if (uri.startsWith("ytmusic:")) {
                YtmRuntime.account.actions.ratings.value[uri] == YtmActions.Rating.LIKE
            } else {
                SongPlayer.libraryStore.likedFor(uri, SongPlayer.libraryStore.library[uri] ?: false)
            }
            st.updateSongState(shown.coverUri, song.title, song.singer, isPlaying, song.id, 0, song.album)
        }
        val liked = core.boundState?.likeState?.value ?: false
        SongPlayer.serviceBridge.pushNotification(shown, liked)
        SongPlayer.sessionStore.saveLastTrack(shown, uri, liked, context, name, "ytmusic", listOf(song) + upcoming)
    }

    /** Native queue reached the web transport; copy before start stops the native player. */
    fun playWebSource(videoId: String): Boolean {
        val current = LocalPlayer.current() ?: return false
        val song = SongPlayer.localBackend.localSong(current)
        if (song.spotifyTrackId.isBlank()) return false
        val queue = listOf(song) + LocalPlayer.upcoming().map { SongPlayer.localBackend.localSong(it.second) }
        val context = LocalPlayer.contextUri
        val at = LocalPlayer.position()
        val paused = !LocalPlayer.playWhenReady()
        YtmWebPlayback.startSource(
            song,
            queue,
            videoId,
            context,
            SongPlayer.contextRegistry.knownContextName(context),
            at,
            paused = paused,
        )
        return true
    }

    fun webSourceFailed(song: SongsModel, songs: List<SongsModel>, context: String, position: Long, paused: Boolean) {
        if (!core.accountPlays) return
        ExtensionAudio.forgetAll()
        if (paused) {
            webSpotifyDue = SongPlayerConst.SPOTIFY_TRACK_PREFIX + song.spotifyTrackId
            webSpotifyFallback = true
        } else {
            YtmWebPlayback.stop()
            val ctx = context.ifBlank { null }
            SongPlayer.playSong(
                SongPlayerConst.SPOTIFY_TRACK_PREFIX + song.spotifyTrackId,
                contextUri = ctx,
                positionMs = position,
                askExtensions = false,
                alone = ctx == null,
            )
            SongPlayer.extensionRouter.recordSpotifyFallback(
                trackId = song.spotifyTrackId,
                rest = songs.dropWhile { it.spotifyTrackId != song.spotifyTrackId }.drop(1),
                contextName = SongPlayer.contextRegistry.knownContextName(context),
            )
            SongPlayer.sourceSwitcher.watchFallback(song.spotifyTrackId, song.title)
        }
    }

    fun onYtmQueueChanged() {
        if (!YtmWebPlayback.active || SongPlayer.extensionRouter.hasRoutingState()) return
        MixedPlaylistQueue.toEngineQueue()?.let {
            SongPlayer.queueManager.setQueue(it)
            return
        }
        val rows = YtmWebPlayback.queueItems()
        val current = SongPlayer.queueManager.engineQueue.value
        SongPlayer.queueManager.setQueue(
            current.copy(
                queued = rows.first,
                nextUp = rows.second,
                nextUpLabel = YtmWebPlayback.radioSeedTitle.takeIf { it.isNotBlank() }
                    ?.let { Graph.app.getString(R.string.next_from, it) }.orEmpty(),
                loadingMore = YtmWebPlayback.loadingRadio,
                recommendationsFailed = YtmWebPlayback.failedRadio,
            ),
        )
    }

    fun onYtmStopped() {
        core.positionMs = SongPlayer.getCurrentPosition()
        core.positionAt = SystemClock.elapsedRealtime()
        core.playing = false
        core.bufferingState.value = false
        SongPlayer.serviceBridge.pushNotification(null, false)
    }

    fun clearPendingSwitches() {
        nativeSourceDue = null
        webSpotifyDue = null
        webSpotifyFallback = false
    }
}
