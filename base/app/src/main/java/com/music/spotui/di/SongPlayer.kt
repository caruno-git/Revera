/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.State
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.SimpleCache
import app.myspoti.api.NowPlaying as ApiNowPlaying
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.host.android.PlaybackService
import app.myspoti.web.PageState
import com.music.spotui.data.AppStorage
import com.music.spotui.data.MediaCacheStartup
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalTrack
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The UI's player facade over the four playback backends:
 * - [SongPlayerLocalBackend] ([LocalPlayer]: AutoMix engine, downloads, device files, extensions)
 * - [SongPlayerNativeDrmBackend] ([NativeAudio]: native DRM Spotify engine)
 * - [SongPlayerYtmBackend] ([YtmWebPlayback]: YouTube Music web player)
 * - [SongPlayerSpotifyWebBackend] ([app.myspoti.api.MyspotiApi.player]: Spotify Web Player / Connect)
 *
 * Delegates queue management, playback modes, timers, session persistence, MediaSession/Auto
 * bridging, Connect transfers, library state, and extension routing to internal sibling modules.
 */
object SongPlayer {

    /** Queue items of the local player (downloads, Local Files). */
    const val LOCAL = "local"

    /** Spotify's real queue. */
    data class QueueItem(val song: SongsModel, val uri: String, val uid: String, val provider: String)
    data class EngineQueue(
        val current: SongsModel? = null,
        val queued: List<QueueItem> = emptyList(),
        val nextUp: List<QueueItem> = emptyList(),
        val nextUpLabel: String = "",
        val loadingMore: Boolean = false,
        val recommendationsFailed: Boolean = false,
    )

    /** What the now-playing screen needs beyond the track itself. */
    data class NowPlaying(
        val contextUri: String = "",
        val contextName: String = "",
        val provider: String = "",
        val uri: String = "",
        val explicit: Boolean = false,
        val albumUri: String = "",
        val prev: SongsModel? = null,
        val next: SongsModel? = null,
    )

    /** What picking an audio source in the quality sheet did to the song playing ([switchSource]). */
    enum class SourceSwitch {
        /** The song plays from it, from where it was (or already did). */
        PLAYING,
        /** It does not have the song (or cannot answer now): the song goes on where it played, the order is the one before. */
        MISSING,
        /** The song goes on as it plays (its download, another device, a cast, the song changed): the songs after it come from it. */
        NEXT_SONG,
    }

    // -- Spotify Connect --
    data class ConnectDevice(val id: String, val name: String, val type: String, val isSelf: Boolean, val isActive: Boolean)

    // -- A-B loop --
    data class AbLoopState(val trackUri: String = "", val aMs: Long? = null, val bMs: Long? = null) {
        val active: Boolean get() = aMs != null && bMs != null && bMs > aMs
    }

    /** The song a real crossfade fades out, as the screens showed it when the fade began. */
    data class FadingSong(
        val title: String,
        val artist: String,
        val coverUri: String,
        val durationMs: Long,
        val track: LocalTrack? = null,
    )

    // -- Internal collaborators (initialized in dependency order before init block) --
    internal val core = SongPlayerState()
    internal val localBackend = SongPlayerLocalBackend(core)
    internal val nativeDrmBackend = SongPlayerNativeDrmBackend(core)
    internal val ytmBackend = SongPlayerYtmBackend(core)
    internal val spotifyWebBackend = SongPlayerSpotifyWebBackend(core)
    internal val stateApplier = SongPlayerStateApplier(core)
    internal val skipController = SongPlayerSkipController(core)
    internal val contextRegistry = SongPlayerContextRegistry(core)
    internal val queueManager = SongPlayerQueueManager(core)
    internal val playbackModes = SongPlayerPlaybackModes(core)
    internal val timers = SongPlayerTimers(core)
    internal val sessionStore = SongPlayerSessionStore(core)
    internal val serviceBridge = SongPlayerServiceBridge(core)
    internal val handoff = SongPlayerSpotifyFirstHandoff(core)
    internal val extensionRouter = SongPlayerExtensionRouter(core)
    internal val sourceSwitcher = SongPlayerSourceSwitcher(core)
    internal val libraryStore = SongPlayerLibraryStore(core)
    internal val connectController = SongPlayerConnectController(core)
    internal val playCoordinator = SongPlayerPlayCoordinator(core)

    private val backends: List<SongPlayerPlaybackBackend> = listOf(
        localBackend,
        ytmBackend,
        nativeDrmBackend,
        spotifyWebBackend,
    )

    init {
        sessionStore.startPositionSaver()
        libraryStore.startYtmRatingsCollector()
    }

    internal fun activePlaybackBackend(): SongPlayerPlaybackBackend =
        backends.firstOrNull { it.isActive() } ?: spotifyWebBackend

    internal fun activeTransportBackend(): SongPlayerPlaybackBackend = when {
        YtmWebPlayback.active -> ytmBackend
        LocalPlayer.active.value -> localBackend
        nativeDrmBackend.isActive() -> nativeDrmBackend
        else -> spotifyWebBackend
    }

    internal fun activeQueueBackend(): SongPlayerPlaybackBackend = when {
        YtmWebPlayback.active -> ytmBackend
        LocalPlayer.active.value -> localBackend
        else -> spotifyWebBackend
    }

    // -- Observable player state --
    val isBuffering: Boolean get() = core.bufferingState.value
    val adPlaying: Boolean get() = core.adState.value
    val currentTrackId: String get() = core.currentTrackId
    val currentContextUri: String get() = core.currentContextUri
    val nowPlaying: State<NowPlaying> get() = core.nowPlayingState
    val engineQueue: State<EngineQueue> get() = queueManager.engineQueue
    val routing: Boolean get() = extensionRouter.routing
    val accountPlays: Boolean get() = core.accountPlays
    internal val relaxCallFocus: Boolean get() = serviceBridge.relaxCallFocus
    val repeatMode: State<Int> get() = playbackModes.repeatMode
    val speed: State<Double> get() = playbackModes.speed
    val isEpisode: Boolean get() = core.isEpisode
    val library: SnapshotStateMap<String, Boolean> get() = libraryStore.library
    val likedChanges: MutableStateFlow<Int> get() = libraryStore.likedChanges
    val likedTaps: MutableSharedFlow<Pair<String, Boolean>> get() = libraryStore.likedTaps
    val activeDevice: State<ConnectDevice?> get() = connectController.activeDevice
    val chosenRemoteId: String? get() = connectController.chosenRemoteId
    val remoteVolume: Int get() = connectController.remoteVolume
    val sleepEndsAt: State<Long?> get() = timers.sleepEndsAt
    val abLoop: State<AbLoopState> get() = timers.abLoop
    val canLike: Boolean get() = libraryStore.canLike
    val fadingOut: State<FadingSong?> get() = localBackend.fadingOut

    // -- Lifecycle & session reset --

    fun engineIntended(): Boolean = spotifyWebBackend.engineIntended()

    internal fun updateCarFallbackSongs(contextUri: String, songs: List<SongsModel>) =
        serviceBridge.updateCarFallbackSongs(contextUri, songs)

    fun prewarm() = serviceBridge.prewarm()

    fun attachEngine(state: CurrentSongState) = serviceBridge.attachEngine(state)

    /** Switching the music account starts with no current song, queue or resumable session. */
    fun resetForAccountChange() {
        userActed()
        if (MyspotiRuntime.isStarted) MyspotiRuntime.spotify.player.resetPlayback()
        MixedPlaylistQueue.clear()
        YtmWebPlayback.stop()
        LocalPlayer.stop()
        NativeAudio.resetPlayback()
        clearSession()
        playbackModes.resetForAccountChange()
        extensionRouter.resetForAccountChange()
        ytmBackend.clearPendingSwitches()
        sourceSwitcher.resetForAccountChange()
        skipController.resetForAccountChange()
        serviceBridge.resetForAccountChange()
        core.soundStalled = false
        SpeakerKeepAlive.set(false)
        PlaybackService.end()
        sessionStore.startPositionSaver()
        AppLog.d("music account changed: playback and queue reset")
    }

    /** Call on the main thread before navigating to logout. */
    fun clearSession() {
        playbackModes.flushListen()
        core.main.removeCallbacksAndMessages(null)
        extensionRouter.clearSession()
        spotifyWebBackend.clearSession()
        core.clearCoreState()
        contextRegistry.clearSession()
        queueManager.clearSession()
        libraryStore.clearSession()
        serviceBridge.clearSession()
        sessionStore.clearSession()
        connectController.clearSession()
        timers.clearSession()
        MobileAutoplay.clearSession()
        core.boundState?.let { state ->
            state.updateQueue(emptyList())
            state.updateSongState("", "", "", false, 0, 0, "")
            state.likeState.value = false
        }
    }

    internal fun userActed() {
        NativeAudio.invalidateRecovery()
        core.waitingForNetwork?.cancel()
        core.waitingForNetwork = null
        VolumePlayback.cancelResume()
        core.userActedAt = SystemClock.elapsedRealtime()
        if (MyspotiRuntime.isStarted) runCatching { MyspotiRuntime.spotify.player.noteUserAction() }
        extensionRouter.invalidateHandoff()
    }

    // -- Primary playback entry points --

    fun playSong(
        song: String,
        context: Context? = null,
        contextUri: String? = null,
        order: List<String>? = null,
        positionMs: Long? = null,
        songs: List<SongsModel>? = null,
        askExtensions: Boolean = true,
        alone: Boolean = false,
        spotifyFirst: Boolean = true,
        skipNetworkWait: Boolean = false,
    ) = playCoordinator.playSong(
        song, context, contextUri, order, positionMs, songs, askExtensions, alone, spotifyFirst, skipNetworkWait,
    )

    fun play(by: String = "user") {
        AppLog.d("play asked by $by")
        serviceBridge.onUserPlayOrPause(by)
        userActed()
        if (ytmBackend.tryResumeNativeSourceDue()) return
        if (ytmBackend.tryResumeColdYtmTrack()) return
        if (YtmWebPlayback.active) {
            ytmBackend.resume(by)
            return
        }
        if (routing) return
        if (LocalPlayer.active.value) {
            localBackend.resume(by)
            return
        }
        val wasLocal = sessionStore.restoredLocal
        if (localBackend.resumeRestoredLocal()) {
            Haptics.click()
            return
        }
        if (extensionRouter.resumeThroughExtensions(wasLocal)) {
            Haptics.click()
            return
        }
        if (playbackModes.tryRestorePlainOrderDue()) return
        if (AppShuffle.resume()) {
            Haptics.click()
            return
        }
        spotifyWebBackend.resume(by)
    }

    fun pause(by: String = "user") {
        serviceBridge.onUserPlayOrPause(by)
        AppLog.d("pause asked by $by")
        skipController.cancelWebAutoplay()
        userActed()
        extensionRouter.cancelRouting()
        Haptics.click()
        skipController.cancelBurst()
        pauseSilentlyInternal()
        PlaybackService.pausedOnPurpose()
    }

    internal fun pauseSilentlyInternal(send: Boolean = true) {
        if (YtmWebPlayback.active) {
            ytmBackend.pause(send)
            return
        }
        extensionRouter.invalidateHandoff()
        if (LocalPlayer.active.value) {
            localBackend.pause(send)
            return
        }
        spotifyWebBackend.pause(send)
    }

    fun stop() = pause()

    fun next(by: String = "user") {
        Log.d(SongPlayerConst.TAG, "next tapped")
        AppLog.d("next asked by $by")
        queueManager.engineQueue.value.current?.let { cur ->
            MobileAutoplay.onManualSkip(cur, getCurrentPosition(), getDuration())
        }
        userActed()
        Haptics.click()
        if (MixedPlaylistQueue.active) {
            MixedPlaylistQueue.step(forward = true)
            return
        }
        if (ytmBackend.handlesColdYtmStep()) {
            ytmBackend.next(by)
            return
        }
        if (extensionRouter.stepWhileRoutingOrCold(forward = true)) return
        if (LocalPlayer.active.value) {
            localBackend.next(by)
            return
        }
        spotifyWebBackend.next(by)
    }

    fun previous(by: String = "user") {
        AppLog.d("previous asked by $by")
        userActed()
        Haptics.click()
        if (MixedPlaylistQueue.active) {
            if (getCurrentPosition() > 3_000L) seekTo(0L) else MixedPlaylistQueue.step(forward = false)
            return
        }
        if (ytmBackend.handlesColdYtmStep()) {
            ytmBackend.previous(by)
            return
        }
        if (extensionRouter.stepWhileRoutingOrCold(forward = false)) return
        if (LocalPlayer.active.value) {
            localBackend.previous(by)
            return
        }
        spotifyWebBackend.previous(by)
    }

    fun swipeNext() = next()

    fun swipePrevious() {
        userActed()
        Haptics.click()
        if (ytmBackend.handlesColdYtmStep()) {
            ytmBackend.swipePrevious()
            return
        }
        if (extensionRouter.stepWhileRoutingOrCold(forward = false, restartAllowed = false)) return
        if (LocalPlayer.active.value) {
            localBackend.swipePrevious()
            return
        }
        spotifyWebBackend.swipePrevious()
    }

    fun seekTo(ms: Long) {
        if (YtmWebPlayback.active) {
            ytmBackend.seekTo(ms)
            return
        }
        extensionRouter.invalidateHandoff()
        if (LocalPlayer.active.value) {
            localBackend.seekTo(ms)
            return
        }
        spotifyWebBackend.seekTo(ms)
    }

    // -- Delegated playback state queries --

    fun isPlaying(): Boolean = activePlaybackBackend().isPlaying()
    fun getDuration(): Long = activePlaybackBackend().durationMs()
    fun getCurrentPosition(): Long = activePlaybackBackend().positionMs()
    fun positionMoving(): Boolean = activePlaybackBackend().positionMoving()

    // -- Delegated facade methods --

    internal fun songOf(n: ApiNowPlaying): SongsModel = core.songOf(n)
    fun hideSong(song: SongsModel) = playbackModes.hideSong(song)
    fun refreshLikedIfStale() = libraryStore.refreshLikedIfStale()
    fun unmuteMirror() = localBackend.unmuteMirror()
    fun unmuteMirrorNow() = localBackend.unmuteMirrorNow()
    fun localSnapshot3(): Triple<Boolean, String?, Long> = localBackend.localSnapshot3()
    fun localSnapshot(): Pair<Boolean, String?> = localBackend.localSnapshot()
    internal fun publishMixedQueue() = queueManager.publishMixedQueue()
    fun restoreEngineQueue() = queueManager.restoreEngineQueue()
    fun registerContext(urls: List<String>, contextUri: String) = contextRegistry.registerContext(urls, contextUri)
    fun registerContextName(contextUri: String, name: String) = contextRegistry.registerContextName(contextUri, name)
    fun knownContextName(contextUri: String): String = contextRegistry.knownContextName(contextUri)
    fun isPlayingContext(contextUri: String): Boolean = contextRegistry.isPlayingContext(contextUri)
    fun registerLikedSongs(urls: List<String>) = contextRegistry.registerLikedSongs(urls)

    fun playThroughExtensions(
        trackId: String,
        song: SongsModel?,
        contextName: String,
        fallback: () -> Unit,
        songs: List<SongsModel>? = null,
        contextUri: String = "",
        spotifyFirst: Boolean = true,
        spotifySkip: Boolean = false,
        play: suspend (isLatest: () -> Boolean, shown: (SongsModel) -> Unit) -> Boolean,
    ) = extensionRouter.playThroughExtensions(
        trackId, song, contextName, fallback, songs, contextUri, spotifyFirst, spotifySkip, play,
    )

    internal fun playColdResumeFromNative() = nativeDrmBackend.playColdResumeFromNative()
    internal fun hasSongAfter(): Boolean = queueManager.hasSongAfter()
    internal fun hasNonAutoplaySongAfter(): Boolean = queueManager.hasNonAutoplaySongAfter()
    internal fun playColdStepFromNative(forward: Boolean) = nativeDrmBackend.playColdStepFromNative(forward)
    fun playUnavailableOnSpotify(t: LocalTrack, positionMs: Long): Boolean = sourceSwitcher.playUnavailableOnSpotify(t, positionMs)
    fun switchSource(id: String, trackOnly: Boolean = false, done: (SourceSwitch) -> Unit) =
        sourceSwitcher.switchSource(id, trackOnly, done)
    fun continueOnSpotify(t: LocalTrack, trackId: String) = sourceSwitcher.continueOnSpotify(t, trackId)
    fun audioSourcesChanged(added: List<String>, any: Boolean) = extensionRouter.audioSourcesChanged(added, any)
    fun followRemotePlay(item: ApiNowPlaying, contextUri: String?, positionMs: Long) =
        extensionRouter.followRemotePlay(item, contextUri, positionMs)
    fun backThroughExtensions() = extensionRouter.backThroughExtensions()

    internal fun prepareYtmPlayback() = ytmBackend.prepareYtmPlayback()
    internal fun onYtmPlayback(
        song: SongsModel,
        context: String,
        name: String,
        state: PageState?,
        isPlaying: Boolean,
        loading: Boolean,
        previous: SongsModel?,
        next: SongsModel?,
        upcoming: List<SongsModel>,
    ) = ytmBackend.onYtmPlayback(song, context, name, state, isPlaying, loading, previous, next, upcoming)
    internal fun playWebSource(videoId: String): Boolean = ytmBackend.playWebSource(videoId)
    internal fun webSourceFailed(song: SongsModel, songs: List<SongsModel>, context: String, position: Long, paused: Boolean) =
        ytmBackend.webSourceFailed(song, songs, context, position, paused)
    internal fun onYtmQueueChanged() = ytmBackend.onYtmQueueChanged()
    internal fun onYtmStopped() = ytmBackend.onYtmStopped()

    internal fun refreshCallPolicy() = serviceBridge.refreshCallPolicy()
    fun shufflePlay(songs: List<SongsModel>, askExtensions: Boolean = true) = playbackModes.shufflePlay(songs, askExtensions)
    fun isShuffleOn(): Boolean = playbackModes.isShuffleOn()
    fun setShuffle(on: Boolean) = playbackModes.setShuffle(on)
    internal fun setPageShuffle(on: Boolean) = playbackModes.setPageShuffle(on)
    fun setRepeat(on: Boolean) = playbackModes.setRepeat(on)
    fun setRepeatMode(mode: Int) = playbackModes.setRepeatMode(mode)
    fun cycleRepeat() = playbackModes.cycleRepeat()
    fun setSpeed(speed: Double) = playbackModes.setSpeed(speed)
    fun skipBy(deltaMs: Long) = playbackModes.skipBy(deltaMs)
    fun addEpisodeToQueue(url: String) = queueManager.addEpisodeToQueue(url)
    fun lyricsTrack(s: SongsModel): LyricsApi.Track = serviceBridge.lyricsTrack(s)
    fun currentLyricsTrack(): LyricsApi.Track? = serviceBridge.currentLyricsTrack()
    fun setLiked(on: Boolean) = libraryStore.setLiked(on)
    fun requestSaved(uri: String) = libraryStore.requestSaved(uri)
    suspend fun libraryContains(uris: List<String>): Set<String> = libraryStore.libraryContains(uris)
    fun setTrackSaved(trackId: String, on: Boolean) = libraryStore.setTrackSaved(trackId, on)
    fun setSaved(uri: String, on: Boolean) = libraryStore.setSaved(uri, on)
    fun startLibraryOutbox(context: Context) = libraryStore.startLibraryOutbox(context)
    suspend fun devices(): List<ConnectDevice> = connectController.devices()
    fun transferTo(device: ConnectDevice) = connectController.transferTo(device)
    fun knownRemoteVolume(deviceId: String): Int? = connectController.knownRemoteVolume(deviceId)
    fun setRemoteVolume(volume: Int) = connectController.setRemoteVolume(volume)
    fun setSleepTimer(minutes: Int?) = timers.setSleepTimer(minutes)
    fun setAbLoopA(ms: Long = getCurrentPosition()) = timers.setAbLoopA(ms)
    fun setAbLoopB(ms: Long = getCurrentPosition()) = timers.setAbLoopB(ms)
    fun nudgeAbLoopA(deltaMs: Long) = timers.nudgeAbLoopA(deltaMs)
    fun nudgeAbLoopB(deltaMs: Long) = timers.nudgeAbLoopB(deltaMs)
    fun clearAbLoop() = timers.clearAbLoop()

    fun playNext(trackId: String) = queueManager.playNext(trackId)
    fun addToQueue(trackId: String) = queueManager.addToQueue(trackId)
    fun queueSongs(songs: List<SongsModel>, next: Boolean, done: (Int) -> Unit) = queueManager.queueSongs(songs, next, done)
    fun skipTo(item: QueueItem) = queueManager.skipTo(item)
    fun clearQueue() = queueManager.clearQueue()
    fun showQueueOrder(queued: List<QueueItem>, nextUp: List<QueueItem>) = queueManager.showQueueOrder(queued, nextUp)
    internal fun showProbeQueue(q: EngineQueue) = queueManager.showProbeQueue(q)
    fun reorder(item: QueueItem, target: QueueItem, after: Boolean) = queueManager.reorder(item, target, after)
    fun moveToQueueFront(item: QueueItem) = queueManager.moveToQueueFront(item)
    fun moveIntoQueue(item: QueueItem, target: QueueItem?, after: Boolean) = queueManager.moveIntoQueue(item, target, after)
    fun removeFromQueue(item: QueueItem) = queueManager.removeFromQueue(item)

    fun logLyricJump(targetMs: Long) = serviceBridge.logLyricJump(targetMs)
    fun pauseEngineForLocal() = localBackend.pauseEngineForLocal()
    fun onLocalState(t: LocalTrack, isPlaying: Boolean, pos: Long, dur: Long) = localBackend.onLocalState(t, isPlaying, pos, dur)
    internal fun localSong(t: LocalTrack, dur: Long = t.durationMs): SongsModel = localBackend.localSong(t, dur)
    fun onLocalQueue(current: LocalTrack, upcoming: List<Pair<Int, LocalTrack>>, queuedCount: Int = 0) =
        localBackend.onLocalQueue(current, upcoming, queuedCount)
    fun onLocalFade(on: Boolean, track: LocalTrack? = null) = localBackend.onLocalFade(on, track)
    fun release() {
        // Retained as a public lifecycle hook for callers expecting SongPlayer.release().
    }
    fun buildSpotifyPlayQuery(spotifyTrackId: String, title: String, artist: String): String =
        core.buildSpotifyPlayQuery(spotifyTrackId, title, artist)

    // Media cache for the looping Canvas video on the now-playing screen, sized as Settings > Storage says (at its first use).
    @Volatile private var mediaCache: SimpleCache? = null

    @OptIn(UnstableApi::class)
    internal fun mediaCache(context: Context): SimpleCache =
        mediaCache ?: synchronized(this) {
            mediaCache ?: MediaCacheStartup.open(
                context,
                MediaCacheStartup.clearPreviousSession,
                AppStorage.mediaCacheLimit(),
            ).also { mediaCache = it }
        }

    @OptIn(UnstableApi::class)
    internal fun releaseMediaCacheForTest() {
        synchronized(this) {
            mediaCache?.let { runCatching { it.release() } }
            mediaCache = null
        }
    }
}
