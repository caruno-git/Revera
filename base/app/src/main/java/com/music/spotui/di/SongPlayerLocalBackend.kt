/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import app.myspoti.api.PlayerState
import app.myspoti.host.android.Covers
import app.myspoti.ytmusic.YtmActions
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.OfflineSongKey
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.LastSession
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.extensions.Extensions

/**
 * [SongPlayerPlaybackBackend] backed by [LocalPlayer] (AutoMix engine, downloads, device files,
 * and audio-source extension streams).
 */
internal class SongPlayerLocalBackend(
    private val core: SongPlayerState,
) : SongPlayerPlaybackBackend {

    override val id: SongPlayerBackendId = SongPlayerBackendId.LOCAL

    private val fadingOutState = mutableStateOf<SongPlayer.FadingSong?>(null)
    /**
     * Set while the local player's crossfade overlaps two songs (none for Spotify's own fades,
     * which do not overlap): the players blend this one into the current song.
     */
    val fadingOut: State<SongPlayer.FadingSong?> get() = fadingOutState

    private var localStartedAt = 0L
    /** When the Spotify page last reported ready ([app.myspoti.api.MyspotiApi.ready]): its first states after a reload are not takeovers. */
    @Volatile private var pageReadyAt = 0L
    /** What the engine played when the local file started (to tell a pause that did not take from a takeover). */
    private var engineUriBeforeLocal = ""
    private var engineRepaused = false

    override fun isActive(): Boolean = LocalPlayer.active.value && !SongPlayer.routing

    override fun isPlaying(): Boolean = LocalPlayer.isPlaying()

    override fun durationMs(): Long = LocalPlayer.duration()

    override fun positionMs(): Long = LocalPlayer.position()

    override fun positionMoving(): Boolean = LocalPlayer.isPlaying()

    override fun resume(by: String) {
        Haptics.click()
        if (!SongPlayer.sourceSwitcher.playDueOnSpotify()) LocalPlayer.resume()
    }

    override fun pause(send: Boolean) {
        YtmDownloadRadio.pause()
        LocalPlayer.pause()
    }

    override fun next(by: String) {
        LocalPlayer.next()
    }

    override fun previous(by: String) {
        LocalPlayer.previous()
    }

    override fun swipePrevious() {
        LocalPlayer.previousItem()
    }

    override fun seekTo(ms: Long) {
        LocalPlayer.seekTo(ms)
    }

    override fun setShuffle(on: Boolean) {
        Haptics.toggle(on)
        LocalPlayer.setShuffle(on)
        SongPlayer.serviceBridge.pushNotification(null, core.boundState?.likeState?.value ?: false)
    }

    override fun setRepeatMode(mode: Int) {
        SongPlayer.playbackModes.setRepeatModeValue(mode)
        LocalPlayer.setRepeatMode(mode)
        SongPlayer.sessionStore.saveRepeat(mode)
    }

    override fun clearQueue() {
        LocalPlayer.clearQueued()
    }

    override fun describe(): String = "local, ${LocalPlayer.describe()}"

    fun onPageReady() {
        pageReadyAt = SystemClock.elapsedRealtime()
    }

    /** Back from the local player: the page is heard again if a mirror (an extension's, or the listen sync) had muted it. */
    fun unmuteMirror() {
        Extensions.mirrorReset("the local player stopped")
        // The listen sync unmutes the page itself, after pausing the song it played there.
        if (!AccountSync.listen.stop("the local player stopped")) unmuteMirrorNow()
    }

    /** The page heard again, unless the listen sync holds it (an extension's mirror ending must not unmute it then). */
    fun unmuteMirrorNow() {
        if (core.api.player.localMute && !AccountSync.holdsSpotifyPage) {
            SongPlayer.spotifyWebBackend.command { core.api.player.setLocalMute(false) }
        }
    }

    /** The local player's state for the mirror guard: playing, track uri, duration. */
    fun localSnapshot3(): Triple<Boolean, String?, Long> = Triple(
        LocalPlayer.active.value && core.playing,
        core.nowPlayingState.value.uri.takeIf { LocalPlayer.active.value },
        core.durationMs,
    )

    fun localSnapshot(): Pair<Boolean, String?> = localSnapshot3().let { it.first to it.second }

    /**
     * What plays comes over the network as it plays (the service's Wi-Fi lock is for that): the
     * account's page, an extension's stream, a radio; not a file of the phone nor a download.
     */
    fun streamedNow(): Boolean {
        if (!LocalPlayer.active.value) return true
        val scheme = LocalPlayer.current()?.uri?.scheme ?: return false
        return scheme == ExtensionAudio.SCHEME || scheme == "http" || scheme == "https"
    }

    /** A local file starts: Spotify pauses (wherever it plays). */
    fun pauseEngineForLocal() {
        YtmWebPlayback.stop()
        SongPlayer.extensionRouter.invalidateHandoff()
        SongPlayer.extensionRouter.clearRoutingStateOnly()
        localStartedAt = SystemClock.elapsedRealtime()
        engineUriBeforeLocal = core.lastPageUri
        engineRepaused = false
        if ((core.playing || core.api.player.state.value?.isPaused == false) && !AccountSync.holdsSpotify) {
            SongPlayer.spotifyWebBackend.command { core.api.player.pause() }
        }
        core.playing = false
        SpeakerKeepAlive.set(false)
    }

    /**
     * The engine reports playing while a local file plays. Two streams must never play at once:
     * a pause that did not take is sent once more; anything else is Spotify taking over and the
     * local player yields (with listen sync on, the local player follows those commands instead).
     * True when the state is to be ignored.
     */
    fun engineWhileLocal(s: PlayerState): Boolean {
        if (AccountSync.holdsSpotify) {
            if (AccountSync.holdsSpotifyPage) AccountSync.listen.onProviderState(s)
            return true
        }
        if (s.isPaused) return true
        if (core.api.player.localMute) return true
        if (SystemClock.elapsedRealtime() - localStartedAt < SongPlayerConst.LOCAL_GRACE_MS) return true
        if (SongPlayer.connectController.activeDevice.value == null &&
            SystemClock.elapsedRealtime() - pageReadyAt < SongPlayerConst.PAGE_TAKEOVER_GRACE_MS
        ) {
            Log.i(SongPlayerConst.TAG, "page just loaded: pausing it again under the local file")
            SongPlayer.spotifyWebBackend.command { core.api.player.pause() }
            return true
        }
        if (s.item?.uri == engineUriBeforeLocal && !engineRepaused) {
            engineRepaused = true
            Log.i(SongPlayerConst.TAG, "engine still playing under a local file: pausing it again")
            SongPlayer.spotifyWebBackend.command { core.api.player.pause() }
            return true
        }
        Log.i(SongPlayerConst.TAG, "engine started playing: the local player yields")
        LocalPlayer.stop()
        return false
    }

    /** The local player's track / state, shown like any other (player, mini player, notification). */
    fun onLocalState(t: LocalTrack, isPlaying: Boolean, pos: Long, dur: Long) {
        core.main.post {
            if (SongPlayer.routing || LocalPlayer.current() !== t) return@post
            val trackId = streamedTrackId(t)
            core.currentTrackId = trackId.ifBlank { localSpotifyUri(t)?.let(core::trackIdOf).orEmpty() }
            core.playing = isPlaying
            core.positionMs = pos
            core.positionAt = SystemClock.elapsedRealtime()
            core.durationMs = dur
            if (isPlaying) SongPlayer.sourceSwitcher.clearSpotifyDue()
            core.bufferingState.value = false
            val uri = if (trackId.isNotBlank()) {
                SongPlayerConst.SPOTIFY_TRACK_PREFIX + trackId
            } else {
                localSpotifyUri(t)?.takeIf { t.catalogKey.isNotBlank() || it.startsWith("ytmusic:") } ?: "local:${t.id}"
            }
            val songChanged = core.nowPlayingState.value.uri != uri
            if (songChanged) SongPlayer.timers.onTrackUriObserved(uri)
            val shown = SongPlayer.NowPlaying(
                uri = uri,
                contextUri = LocalPlayer.contextUri,
                contextName = LocalPlayer.contextName,
                provider = if (LocalPlayer.fromQueue()) "queue" else "",
            )
            if (core.nowPlayingState.value.let {
                    it.uri != uri || it.contextUri != shown.contextUri ||
                        it.contextName != shown.contextName || it.provider != shown.provider
                }
            ) {
                core.nowPlayingState.value = shown
            }
            val song = localSong(t, dur)
            val likeUri = localSpotifyUri(t)
            val liked = if (likeUri?.startsWith("ytmusic:") == true) {
                YtmRuntime.account.actions.ratings.value[likeUri] == YtmActions.Rating.LIKE
            } else {
                likeUri?.let {
                    SongPlayer.libraryStore.likedFor(it, SongPlayer.libraryStore.library[it] ?: false)
                } ?: false
            }
            val cover = Covers.large(song.coverUri)
            core.boundState?.let { st ->
                st.likeState.value = liked
                st.updateSongState(cover, song.title, song.singer, isPlaying, song.id, 0, song.album)
            }
            SongPlayer.serviceBridge.pushNotification(song.copy(coverUri = cover), liked)
            if (songChanged) SongPlayer.libraryStore.refreshCurrentLiked()
            Extensions.mirrorTick(isPlaying, uri)
            AccountSync.onLocal(t, isPlaying, pos, dur)
            val source = if (t.uri.scheme == "file") ListenHistory.Source.DOWNLOAD else ListenHistory.Source.LOCAL
            SongPlayer.playbackModes.trackListen("local:${t.id}", song, source, isPlaying)
            if (LocalPlayer.active.value) {
                MobileAutoplay.onPlaybackObserved(song, isPlaying, LocalPlayer.isBuffering(), pos, dur)
            }
            if (likeUri != null) {
                val rest = LocalPlayer.upcoming()
                    .map { localSong(it.second) }
                    .filter { OfflineSongKey.of(it).isNotBlank() }
                SongPlayer.sessionStore.saveLastTrack(
                    song.copy(coverUri = cover),
                    likeUri,
                    liked,
                    LocalPlayer.contextUri,
                    LocalPlayer.contextName,
                    LastSession.SOURCE_LOCAL,
                    listOf(song) + rest,
                )
            }
        }
    }

    /**
     * Play on a session put back at launch: a download plays from its file, a song an extension
     * streamed is asked again by [SongPlayerExtensionRouter.resumeThroughExtensions].
     */
    fun resumeRestoredLocal(): Boolean {
        if (!SongPlayer.sessionStore.restoredLocal) return false
        SongPlayer.sessionStore.restoredLocal = false
        val q = SongPlayer.queueManager.engineQueue.value
        val songs = listOfNotNull(q.current) + q.nextUp.map { it.song }
        val store = OfflineStore
        val downloads = store.list().associateBy { it.trackId }
        if (songs.firstOrNull()?.spotifyTrackId?.let(downloads::containsKey) != true) return false
        val list = songs.mapNotNull { downloads[it.spotifyTrackId] }.map(store::toLocalTrack)
        val np = core.nowPlayingState.value
        LocalPlayer.play(
            list,
            0,
            startMs = SongPlayer.getCurrentPosition(),
            context = np.contextName.ifBlank { null },
            contextUri = np.contextUri,
        )
        return true
    }

    /** The Spotify uri of what the local player plays: a song an extension streams or a download; null for a file of the device. */
    fun localSpotifyUri(t: LocalTrack?): String? {
        t ?: return null
        t.catalogKey.takeIf { it.isNotBlank() }?.let { key ->
            OfflineSongKey.ytmUri(key)?.let { return it }
            return SongPlayerConst.SPOTIFY_TRACK_PREFIX + key
        }
        OfflineStore.byLocalId(t.id)?.let { offline ->
            OfflineSongKey.ytmUri(offline.trackId)?.let { return it }
        }
        t.uri.takeIf { it.scheme == ExtensionAudio.SCHEME }?.lastPathSegment
            ?.let(OfflineSongKey::ytmUri)?.let { return it }
        return LocalPlayer.spotifyIdOf(t).takeIf { it.isNotBlank() }?.let { SongPlayerConst.SPOTIFY_TRACK_PREFIX + it }
    }

    /** The Spotify id of a song an extension streams (audio-source), "" for files. */
    fun streamedTrackId(t: LocalTrack): String =
        t.uri.takeIf { it.scheme == ExtensionAudio.SCHEME }?.lastPathSegment.orEmpty()
            .takeUnless { OfflineSongKey.ytmUri(it) != null }.orEmpty()

    fun localSong(t: LocalTrack, dur: Long = t.durationMs): SongsModel {
        OfflineStore.byLocalId(t.id)?.let { return OfflineStore.toSong(it).copy(durationMs = dur.toInt()) }
        val ytmUri = localSpotifyUri(t)?.takeIf { it.startsWith("ytmusic:track:") }
        val trackId = streamedTrackId(t)
        return SongsModel(
            id = if (trackId.isNotBlank()) core.songIdFor(trackId, "") else ("local:" + t.id).hashCode() and 0x7fffffff,
            title = t.title,
            album = t.album,
            singer = t.artist,
            coverUri = t.artUri.toString(),
            url = ytmUri?.let { "catalog:$it" } ?: "local:${t.uri}",
            durationMs = dur.toInt(),
            spotifyTrackId = trackId,
        )
    }

    /**
     * The local player's queue: [upcoming] are the songs after [current], with their list index as
     * uid; its first [queuedCount] are the ones the user queued ("Next in queue"), the rest the list's.
     */
    fun onLocalQueue(current: LocalTrack, upcoming: List<Pair<Int, LocalTrack>>, queuedCount: Int = 0) {
        core.main.post {
            if (!LocalPlayer.active.value) return@post
            if (MixedPlaylistQueue.active) {
                MixedPlaylistQueue.toEngineQueue()?.let(SongPlayer.queueManager::setQueue)
                return@post
            }
            val items = upcoming.map { (i, t) ->
                SongPlayer.QueueItem(localSong(t), "local:${t.id}", i.toString(), SongPlayer.LOCAL)
            }
            YtmDownloadRadio.refresh()
            SongPlayer.queueManager.setQueue(
                YtmDownloadRadio.queue(
                    SongPlayer.EngineQueue(
                        current = localSong(current),
                        queued = items.take(queuedCount),
                        nextUp = items.drop(queuedCount),
                    ),
                ),
            )
        }
    }

    /** [LocalPlayer]'s fade starts (just after its switch to the next song) or ends. */
    fun onLocalFade(on: Boolean, track: LocalTrack? = null) {
        fadingOutState.value = if (!on) null else core.boundState?.let {
            SongPlayer.FadingSong(it.title.value, it.singer.value, it.coverUri.value, core.durationMs, track)
        }
    }
}
