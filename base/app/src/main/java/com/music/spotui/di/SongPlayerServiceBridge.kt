/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import app.myspoti.engine.R
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.host.android.NowPlayingInfo
import app.myspoti.host.android.PhoneCall
import app.myspoti.host.android.PlaybackControls
import app.myspoti.host.android.PlaybackService
import app.myspoti.host.android.QueueEntry
import app.myspoti.host.android.Widevine
import com.music.spotui.cast.CastPlayback
import com.music.spotui.connect.RemoteAdMute
import com.music.spotui.data.NetworkStatus
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineSongKey
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.MusicDuringCallsPref
import com.music.spotui.data.preferences.isLyricsExtraSources
import com.music.spotui.data.preferences.isLyricsExtraSourcesOff
import com.music.spotui.data.preferences.isLyricsWordSync
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.ui.screens.SmartShuffle
import com.music.spotui.widget.NowPlayingWidget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Bridges [SongPlayer] with [PlaybackService], MediaSession [PlaybackControls], Android Auto queue
 * publishing, [NowPlayingWidget], phone-call focus policy, lyrics metadata, and engine collectors.
 */
internal class SongPlayerServiceBridge(private val core: SongPlayerState) {

    /** The rows the car's queue was last given, after the current song: the row with id n is carQueue[n - 1]. */
    private var carQueue: List<SongPlayer.QueueItem> = emptyList()
    private val carFallbackSongs = mutableStateOf<Pair<String, List<SongsModel>>?>(null)
    @Volatile private var lastPrewarmAt = 0L

    private val callPause = CallPause()
    // Read by the native player's thread. Do not change audio usage or request a call route.
    @Volatile var relaxCallFocus: Boolean = false
        private set

    /** System controls (notification, headset, car) land here. */
    private val controls = object : PlaybackControls {
        override fun play() {
            SongPlayer.play(by = "media session")
            pushNotification(null, core.boundState?.likeState?.value ?: false)
        }

        override fun pause() {
            SongPlayer.pause(by = "media session")
            pushNotification(null, core.boundState?.likeState?.value ?: false)
        }

        override fun ignoreSystemPause(): Boolean {
            if (!LocalPlayer.active.value || !SongPlayer.isPlaying() || !AccountSync.holdsSpotifyPage) return false
            return core.mirrorPauseGuard.echoes(SystemClock.elapsedRealtime())
        }

        override fun next() = SongPlayer.next(by = "media session")
        override fun previous() = SongPlayer.previous(by = "media session")
        override fun seekTo(ms: Long) = SongPlayer.seekTo(ms)
        override fun setLiked(liked: Boolean) = SongPlayer.setLiked(liked)
        override fun playFromMediaId(mediaId: String) = AutoBrowser.play(mediaId)
        override fun playFromSearch(query: String, extras: Bundle?) {
            core.scope.launch { AutoBrowser.playFromSearch(query, extras) }
        }
        override fun setRemoteVolume(volume: Int) = SongPlayer.setRemoteVolume(volume)
        override fun setShuffle(on: Boolean) = SongPlayer.setShuffle(on)
        override fun startRadio() {
            val uri = core.nowPlayingState.value.uri
            if (uri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX)) AutoBrowser.play("radio|$uri|$uri")
        }
        override fun cycleRepeat() {
            SongPlayer.cycleRepeat()
            pushNotification(null, core.boundState?.likeState?.value ?: false)
        }
        override val isEpisode: Boolean get() = SongPlayer.isEpisode
        override fun skipBy(deltaMs: Long) {
            val duration = SongPlayer.getDuration()
            if (deltaMs > 0 && duration > 0 && SongPlayer.getCurrentPosition() + deltaMs >= duration) {
                SongPlayer.next(by = "media session")
            } else {
                SongPlayer.skipBy(deltaMs)
            }
        }
        override fun skipToQueueItem(id: Long) {
            carQueue.getOrNull(id.toInt() - 1)?.let(SongPlayer::skipTo)
        }
        override fun prepare() = prewarm()
    }

    fun updateCarFallbackSongs(contextUri: String, songs: List<SongsModel>) {
        if (contextUri.isBlank() || songs.isEmpty()) return
        if (carFallbackSongs.value?.first == contextUri) {
            carFallbackSongs.value = contextUri to songs
        }
    }

    fun setCarFallbackSongs(value: Pair<String, List<SongsModel>>?) {
        carFallbackSongs.value = value
    }

    fun carFallbackPair(): Pair<String, List<SongsModel>>? = carFallbackSongs.value

    fun carFallbackList(): List<SongsModel>? = carFallbackSongs.value?.second

    fun prewarm() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPrewarmAt < 4_000L) return
        lastPrewarmAt = now
        AppLog.d("prewarm: waking player for Android Auto")
        core.refreshWake.trySend(Unit)
        core.scope.launch {
            runCatching {
                if (NetworkStatus.checking) {
                    withTimeoutOrNull(650L) { NetworkStatus.awaitOnline() }
                }
            }.onFailure { if (it is CancellationException) throw it }
            val q = SongPlayer.queueManager.engineQueue.value
            val ws = (listOfNotNull(q.current) + q.nextUp.take(2).map { it.song })
                .ifEmpty { carFallbackSongs.value?.second?.take(2).orEmpty() }
            if (ws.isNotEmpty()) {
                runCatching { ExtensionAudio.warm(ws) }
                    .onFailure { if (it is CancellationException) throw it }
            }
        }
    }

    /** Wires the API's flows into the UI's now-playing state. Call once, on the main thread. */
    fun attachEngine(state: CurrentSongState) {
        core.boundState = state
        PhoneCall.listener = ::phoneCall
        if (PhoneCall.busy) refreshCallPolicy()
        LyricsApi.extraSources = isLyricsExtraSources(Graph.app)
        LyricsApi.extraSourcesOff = isLyricsExtraSourcesOff(Graph.app)
        LyricsApi.wordSync = isLyricsWordSync(Graph.app)
        SongPlayer.sessionStore.restoreLastTrack(state)
        SongPlayer.playbackModes.restoreRepeat(state)

        core.scope.launch {
            core.api.player.state.collect { s ->
                if (!AccountSync.holdsSpotifyPage) {
                    core.mirrorPauseGuard.cleared()
                } else if (s != null && LocalPlayer.active.value) {
                    core.mirrorPauseGuard.pageState(s.item?.uri, !s.isPaused, SystemClock.elapsedRealtime())
                }
                if (core.acceptsSessionUpdates()) SongPlayer.stateApplier.applyState(s)
            }
        }
        AccountSync.attach()
        NativeAudio.attach()
        attachRefreshLoop()
        core.scope.launch {
            core.api.player.queue.collect { q ->
                if (core.acceptsSessionUpdates()) SongPlayer.queueManager.applyQueue(q)
            }
        }
        core.scope.launch {
            snapshotFlow {
                Pair(
                    Triple(
                        SongPlayer.queueManager.engineQueue.value,
                        core.nowPlayingState.value.contextName,
                        carFallbackSongs.value,
                    ),
                    Pair(core.nowPlayingState.value.uri, core.nowPlayingState.value.contextUri),
                )
            }.collectLatest { (triple, _) ->
                val (q, name, fallback) = triple
                delay(SongPlayerConst.CAR_QUEUE_SETTLE_MS)
                publishCarQueue(q, name, fallback)
            }
        }
        attachNetworkAndAuxCollectors()
        attachDiagnosticToastCollectors()
        PlaybackService.controls = controls
    }

    private fun attachRefreshLoop() {
        core.scope.launch {
            snapshotFlow { SongPlayer.connectController.activeDevice.value }.collect {
                core.refreshWake.trySend(Unit)
            }
        }
        core.scope.launch {
            var lastRead = 0L
            while (true) {
                if (SongPlayer.connectController.activeDevice.value == null &&
                    !PlaybackService.isRunning &&
                    !core.playing &&
                    !core.bufferingState.value
                ) {
                    withTimeoutOrNull(SongPlayerConst.IDLE_WAKE_MS) { core.refreshWake.receive() }
                    continue
                }
                delay(SongPlayerConst.REMOTE_REFRESH_MS)
                val remote = SongPlayer.connectController.activeDevice.value != null
                if (!remote && !PlaybackService.isRunning) continue
                if (!MyspotiRuntime.spotify.ready.value) continue
                val now = SystemClock.elapsedRealtime()
                val overdue = core.playing && !core.bufferingState.value && core.durationMs > 0 &&
                    core.positionMs + (now - core.positionAt) > core.durationMs + SongPlayerConst.SONG_END_GRACE_MS
                val every = when {
                    !remote -> SongPlayerConst.LOCAL_REFRESH_MS
                    AppForeground.inForeground -> SongPlayerConst.REMOTE_REFRESH_MS
                    else -> SongPlayerConst.REMOTE_BACKGROUND_REFRESH_MS
                }
                if (!overdue && now - lastRead < every) continue
                lastRead = now
                runCatching { MyspotiRuntime.spotify.player.refreshState() }
                    .onFailure { if (it is CancellationException) throw it }
            }
        }
    }

    private fun attachNetworkAndAuxCollectors() {
        core.scope.launch {
            var wasOffline = false
            NetworkStatus.available.collect { online ->
                when (online) {
                    false -> wasOffline = true
                    true -> if (wasOffline) {
                        wasOffline = false
                        if (!LocalPlayer.active.value && !YtmWebPlayback.active &&
                            (core.playing || core.bufferingState.value) &&
                            core.nowPlayingState.value.uri.isNotBlank()
                        ) {
                            delay(500L)
                            if (!LocalPlayer.active.value && !YtmWebPlayback.active &&
                                (core.playing || core.bufferingState.value)
                            ) {
                                AppLog.d("network recovered: resuming stalled playback")
                                core.refreshWake.trySend(Unit)
                                SongPlayer.play(by = "network recovery")
                            }
                        }
                    }
                    null -> Unit
                }
            }
        }
        core.scope.launch {
            MyspotiRuntime.spotify.player.stalled.collect { on ->
                SongPlayer.stateApplier.onSoundStalled(on)
            }
        }
        RemoteAdMute.start()
        core.scope.launch {
            var was = SmartShuffle.on.value
            snapshotFlow { SmartShuffle.on.value }.collect { now ->
                val ended = was.takeIf { now == null }
                was = now
                if (ended != null) SongPlayer.playbackModes.endSmartShuffle(ended)
            }
        }
        core.scope.launch {
            core.api.library.changes.collect { SongPlayer.libraryStore.refreshCurrentLiked() }
        }
        core.scope.launch {
            core.api.ready.collect { ready ->
                if (!ready) return@collect
                SongPlayer.localBackend.onPageReady()
                SongPlayer.libraryStore.onApiReady()
            }
        }
        core.scope.launch {
            combine(
                MyspotiRuntime.spotify.player.adPlaying,
                snapshotFlow { LocalPlayer.active.value },
            ) { ad, local -> ad && !local }
                .distinctUntilChanged()
                .collectLatest { on ->
                    if (on) {
                        delay(SongPlayerConst.AD_SHOW_AFTER_MS)
                        while (MyspotiRuntime.host.licenseLimited() || MyspotiRuntime.spotify.player.licencesHeld) {
                            delay(1_000)
                        }
                    }
                    SongPlayer.stateApplier.onAdPlaying(on)
                }
        }
    }

    private fun attachDiagnosticToastCollectors() {
        core.scope.launch {
            MyspotiRuntime.spotify.player.refused.collect {
                val message = if (MyspotiRuntime.spotify.player.drmMissing.value) R.string.drm_missing else R.string.play_refused
                Toast.makeText(Graph.app, message, Toast.LENGTH_LONG).show()
            }
        }
        core.scope.launch {
            MyspotiRuntime.spotify.player.refusedAll.collect {
                Toast.makeText(Graph.app, R.string.play_refused_all, Toast.LENGTH_LONG).show()
            }
        }
        core.scope.launch {
            MyspotiRuntime.spotify.player.skipChained.collect {
                Toast.makeText(Graph.app, R.string.songs_skipped_by_spotify, Toast.LENGTH_LONG).show()
            }
        }
        core.scope.launch {
            MyspotiRuntime.spotify.player.licencesRefused.collect {
                val drm = Widevine.version
                val text = if (Widevine.tooOld(drm)) {
                    Graph.app.getString(R.string.licences_refused_old_widevine, drm?.substringBefore('@'))
                } else {
                    Graph.app.getString(R.string.licences_refused_by_spotify)
                }
                Toast.makeText(Graph.app, text, Toast.LENGTH_LONG).show()
            }
        }
        core.scope.launch {
            MyspotiRuntime.spotify.player.drmMissing.first { it }
            Toast.makeText(Graph.app, R.string.drm_missing, Toast.LENGTH_LONG).show()
        }
        core.scope.launch {
            MyspotiRuntime.host.licenseLimitedUntil.collect { until ->
                if (until > SystemClock.elapsedRealtime()) {
                    core.main.post {
                        core.playing = false
                        core.boundState?.updatePlayingState(false)
                        Toast.makeText(Graph.app, R.string.spotify_limited, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun isRadioContext(u: String, n: String): Boolean =
        u.lowercase().let {
            it.startsWith("spotify:station:") || it.startsWith("spotify:playlist:37i9dqzf1e8") || ":radio:" in it
        } || n.trim().lowercase().let { it.endsWith(" radio") || it == "radio" }

    /** Notification, lock screen, Bluetooth and Android Auto. */
    fun pushNotification(song: SongsModel?, liked: Boolean) {
        core.refreshWake.trySend(Unit)
        val st = core.boundState
        val ad = core.adState.value
        val title = if (ad) Graph.app.getString(R.string.ad_playing) else song?.title ?: st?.title?.value.orEmpty()
        if (title.isBlank() && core.nowPlayingState.value.uri.isBlank() && !SongPlayer.routing) {
            PlaybackService.end()
            return
        }
        val artist = if (ad) "" else song?.singer ?: st?.singer?.value.orEmpty()
        val cover = if (ad) null else song?.coverUri ?: st?.coverUri?.value
        val rawAlbum = if (ad) "" else song?.album ?: st?.album?.value.orEmpty()
        val np = core.nowPlayingState.value
        val activeCtx = np.contextUri.ifBlank { carFallbackSongs.value?.first.orEmpty() }
        val isPlaylistCtx = activeCtx.startsWith("spotify:playlist:") || activeCtx == SongPlayerConst.LIKED_CONTEXT
        val playlistName = if (!ad && isPlaylistCtx) {
            np.contextName.ifBlank { SongPlayer.contextRegistry.knownContextName(activeCtx) }
        } else {
            ""
        }
        val displayAlbum = when {
            ad -> ""
            playlistName.isNotBlank() && rawAlbum.isNotBlank() && !rawAlbum.equals(playlistName, ignoreCase = true) ->
                "$playlistName • $rawAlbum"
            playlistName.isNotBlank() -> playlistName
            else -> rawAlbum
        }
        PlaybackService.update(
            Graph.app,
            NowPlayingInfo(
                id = if (ad) "spotify:ad" else np.uri,
                title = title,
                radio = !ad && isRadioContext(np.contextUri, np.contextName.ifBlank { SongPlayer.contextRegistry.knownContextName(np.contextUri) }),
                artist = artist,
                album = displayAlbum,
                coverUrl = cover,
                durationMs = if (ad) 0L else SongPlayer.getDuration(),
                positionMs = if (ad) 0L else SongPlayer.getCurrentPosition(),
                playing = SongPlayer.isPlaying() && !ad,
                buffering = core.bufferingState.value && !ad,
                liked = !ad && liked,
                shuffle = SongPlayer.playbackModes.isShuffleOn(),
                episode = !ad && core.isEpisode,
                streamed = SongPlayer.localBackend.streamedNow(),
                repeat = if (ad) 0 else SongPlayer.playbackModes.repeatMode.value,
                speed = when {
                    ad -> 1f
                    LocalPlayer.active.value && !SongPlayer.routing -> LocalPlayer.rate()
                    core.isEpisode -> SongPlayer.playbackModes.speed.value.toFloat().coerceIn(0.5f, 3.5f)
                    else -> 1f
                },
            ),
        )
        NowPlayingWidget.show(
            Graph.app,
            title = title,
            artist = artist,
            coverUrl = cover,
            playing = SongPlayer.isPlaying() && !ad,
        )
    }

    private fun sameTrack(a: SongsModel, b: SongsModel): Boolean {
        val aId = a.spotifyTrackId.ifBlank { a.url.removePrefix(SongPlayerConst.SPOTIFY_TRACK_PREFIX) }
        val bId = b.spotifyTrackId.ifBlank { b.url.removePrefix(SongPlayerConst.SPOTIFY_TRACK_PREFIX) }
        return (aId.isNotBlank() && aId == bId) || (a.url.isNotBlank() && a.url == b.url)
    }

    private fun carArtUri(s: SongsModel): String? {
        val store = OfflineStore
        val key = OfflineSongKey.of(s)
        val dl = store.tracks[key]?.takeIf { store.isDownloaded(key) }
        return (if (dl != null) ArtworkProvider.uriForDownloaded(dl) else ArtworkProvider.uriFor(s.coverUri))?.toString()
    }

    private fun publishCarQueue(
        q: SongPlayer.EngineQueue,
        contextName: String,
        fallback: Pair<String, List<SongsModel>>? = carFallbackSongs.value,
    ) {
        val activeCtx = core.nowPlayingState.value.contextUri
        val fb = if (fallback != null && activeCtx.isNotBlank() && activeCtx != fallback.first) {
            carFallbackSongs.value = null
            null
        } else {
            fallback
        }
        val activeUri = core.nowPlayingState.value.uri
        val qCurId = q.current?.let { it.spotifyTrackId.ifBlank { it.url.removePrefix(SongPlayerConst.SPOTIFY_TRACK_PREFIX) } }.orEmpty()
        val activeId = core.trackIdOf(activeUri)
        val queueStale = activeId.isNotBlank() && qCurId.isNotBlank() && qCurId != activeId
        val engineRows = if (queueStale) emptyList() else (q.queued + q.nextUp).take(SongPlayerConst.CAR_QUEUE_MAX)
        val fallbackRows = if (engineRows.isEmpty() && fb != null && fb.second.isNotEmpty()) {
            val cur = q.current?.takeIf { !queueStale }
            val startIndex = when {
                activeId.isNotBlank() -> fb.second.indexOfFirst { it.spotifyTrackId == activeId || it.url == activeUri }
                cur != null -> fb.second.indexOfFirst { sameTrack(it, cur) }
                else -> 0
            }
            val upcoming = when {
                startIndex >= 0 -> fb.second.drop(startIndex + 1)
                activeCtx.isBlank() || activeCtx == fb.first -> fb.second
                else -> emptyList()
            }
            upcoming.take(SongPlayerConst.CAR_QUEUE_MAX).map { s ->
                val uri = if (s.url.startsWith("spotify:")) s.url else SongPlayerConst.SPOTIFY_TRACK_PREFIX + s.spotifyTrackId
                SongPlayer.QueueItem(song = s, uri = uri, uid = fb.first, provider = SongPlayerConst.CONTEXT_FALLBACK_PROVIDER)
            }
        } else {
            emptyList()
        }
        val rows = if (engineRows.isNotEmpty()) engineRows else fallbackRows
        val activeSong = (if (queueStale) null else q.current)
            ?: fb?.second?.firstOrNull { activeId.isNotBlank() && (it.spotifyTrackId == activeId || it.url == activeUri) }
            ?: fb?.second?.firstOrNull()?.takeIf { fallbackRows.isNotEmpty() }
        carQueue = rows
        fun entry(id: Long, s: SongsModel) = QueueEntry(id, s.title, s.singer, carArtUri(s))
        val entries = listOfNotNull(activeSong?.let { entry(0L, it) }) + rows.mapIndexed { i, item -> entry(i + 1L, item.song) }
        val fallbackTitle = fb?.first?.let(SongPlayer.contextRegistry::knownContextName).orEmpty()
        PlaybackService.updateQueue(
            title = contextName.ifBlank { fallbackTitle }.ifBlank { Graph.app.getString(R.string.next_up) },
            items = entries,
            activeId = if (activeSong != null) 0L else null,
        )
    }

    fun onUserPlayOrPause(by: String) {
        if (by != SongPlayerConst.BY_CALL) callPause.userActed()
    }

    /** Apply a setting change on the main thread, including during a call. */
    fun refreshCallPolicy() = phoneCall(PhoneCall.busy)

    /** Updates app-managed audio focus, then handles the fallback call pause. Main thread. */
    private fun phoneCall(busy: Boolean) {
        if (busy) NativeAudio.invalidateRecovery()
        val allowMusic = MusicDuringCallsPref.on
        val relaxFocus = shouldRelaxCallFocus(optedIn = allowMusic, busy = busy)
        if (relaxFocus != relaxCallFocus) {
            relaxCallFocus = relaxFocus
            LocalPlayer.refreshAudioFocus()
            NativeAudio.refreshAudioFocus()
            AppLog.d("music during calls: ${if (relaxFocus) "call mode" else "normal focus"}")
        }
        if (LocalPlayer.holdsFocus || MyspotiRuntime.spotify.player.playsElsewhere.value || CastPlayback.active) {
            callPause.userActed()
            return
        }
        when (callPause.modeChanged(busy, SongPlayer.isPlaying(), SystemClock.elapsedRealtime(), allowMusic = allowMusic)) {
            CallPause.Action.PAUSE -> SongPlayer.pause(by = SongPlayerConst.BY_CALL)
            CallPause.Action.RESUME -> SongPlayer.play(by = SongPlayerConst.BY_CALL)
            CallPause.Action.NONE -> Unit
        }
    }

    fun lyricsTrack(s: SongsModel): LyricsApi.Track = LyricsApi.Track(
        trackId = s.spotifyTrackId,
        title = s.title,
        artist = s.singer,
        album = s.album,
        durationMs = s.durationMs.toLong().takeIf { it > 0 } ?: core.durationMs,
        coverUrl = s.coverUri,
        offlineKey = OfflineSongKey.of(s),
    )

    /** The lyrics request for what is playing now. */
    fun currentLyricsTrack(): LyricsApi.Track? {
        val st = core.boundState ?: return null
        val title = st.title.value
        if (title.isBlank()) return null
        return LyricsApi.Track(
            trackId = core.currentTrackId,
            title = title,
            artist = st.singer.value,
            album = st.album.value,
            durationMs = core.durationMs,
            coverUrl = st.coverUri.value,
            offlineKey = LocalPlayer.current()?.takeIf { LocalPlayer.active.value }
                ?.let { OfflineStore.byLocalId(it.id)?.trackId }
                ?: OfflineSongKey.ytmKey(core.nowPlayingState.value.uri).ifBlank { core.currentTrackId },
        )
    }

    /** A tap on a synced lyric line, for the diagnostic. */
    fun logLyricJump(targetMs: Long) {
        val log: (String) -> Unit = { AppLog.d(it) }
        val player = when {
            SongPlayer.routing -> "spotify, an extension being asked"
            LocalPlayer.active.value -> SongPlayer.localBackend.describe()
            SongPlayer.connectController.activeDevice.value != null -> "spotify connect"
            else -> "spotify"
        }
        log("lyrics: tap on the line at $targetMs ms, from ${SongPlayer.getCurrentPosition()} ms ($player)")
        for (afterMs in longArrayOf(300L, 2_000L)) {
            core.main.postDelayed({
                val status = if (SongPlayer.positionMoving()) ""
                else if (SongPlayer.isPlaying() || LocalPlayer.active.value && LocalPlayer.playWhenReady()) ", loading"
                else ", paused"
                log("lyrics: $afterMs ms after the tap to $targetMs ms: at ${SongPlayer.getCurrentPosition()} ms$status")
            }, afterMs)
        }
    }

    fun resetForAccountChange() {
        carQueue = emptyList()
        carFallbackSongs.value = null
    }

    fun clearSession() {
        carFallbackSongs.value = null
    }
}
