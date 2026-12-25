/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Device
import app.myspoti.api.NowPlaying
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.myspoti.api.sync.ListenSyncHost
import app.myspoti.api.sync.LocalNow
import app.myspoti.api.sync.SyncTrack
import app.myspoti.extensions.TrackInfo
import app.revera.desktop.audio.DesktopAudioEngineImpl
import app.revera.desktop.contracts.DesktopAudioStats
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopDownloadManager
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopLibraryStore
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopLyricsResolver
import app.revera.desktop.contracts.DesktopLyricsState
import app.revera.desktop.contracts.DesktopMediaCommand
import app.revera.desktop.contracts.DesktopOsIntegration
import app.revera.desktop.contracts.DesktopPlaybackController
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.host.DesktopAuthSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

class DesktopPlaybackControllerImpl(
    private val settingsStore: DesktopSettingsStore,
    private val auth: DesktopAuthSession,
    private val library: DesktopLibraryStore,
    private val extensions: DesktopExtensionHost,
    private val downloads: DesktopDownloadManager,
    private val lyricsResolver: DesktopLyricsResolver,
    private val audioEngine: DesktopAudioEngineImpl,
    private val os: DesktopOsIntegration,
    private val logger: DesktopLogger,
    private val scope: CoroutineScope,
) : DesktopPlaybackController, Closeable {

    private val _playback = MutableStateFlow(audioEngine.state.value)
    override val playback: StateFlow<DesktopPlaybackState> = _playback.asStateFlow()

    override val dsp: StateFlow<DesktopDspConfig> = audioEngine.dspConfig

    private val _lyrics = MutableStateFlow<DesktopLyricsState>(DesktopLyricsState.Idle)
    override val lyrics: StateFlow<DesktopLyricsState> = _lyrics.asStateFlow()

    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    override val devices: StateFlow<List<Device>> = _devices.asStateFlow()

    private val usingRemoteSpotify = AtomicBoolean(false)
    private val routingToExtension = AtomicBoolean(false)
    private var lyricsJob: Job? = null
    private var lastLyricsTrackKey: String? = null

    init {
        attachListenSyncHost()
        observeAudioEngine()
        observeRemoteSpotify()
        observeOsCommands()
    }

    override suspend fun play(track: DesktopAudioTrack, contextTracks: List<DesktopAudioTrack>) {
        val enriched = enrichTrackWithDownload(track)
        val hasLocalOrStream = !enriched.localPath.isNullOrBlank() ||
            !enriched.streamUrl.isNullOrBlank() ||
            !enriched.dashManifest.isNullOrBlank()
        val hasAudioExtensions = extensions.audioSourceIds().isNotEmpty()
        val spotify = auth.spotifyApi.value

        if (!hasLocalOrStream && !hasAudioExtensions && spotify != null && spotify.ready.value &&
            enriched.uri.startsWith("spotify:")
        ) {
            usingRemoteSpotify.set(true)
            audioEngine.pause()
            try {
                spotify.player.play(enriched.uri, trackUri = enriched.uri)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(TAG, "Spotify CDP playback failed, falling back: ${e.message}", e)
                usingRemoteSpotify.set(false)
            }
        }

        usingRemoteSpotify.set(false)
        val queueList = if (contextTracks.isNotEmpty()) {
            contextTracks.map(::enrichTrackWithDownload)
        } else {
            listOf(enriched)
        }
        val startIndex = queueList.indexOfFirst { it.uri == enriched.uri && it.id == enriched.id }
            .takeIf { it >= 0 } ?: 0
        audioEngine.setQueue(queueList, startIndex = startIndex, play = true)
    }

    override suspend fun playContext(uri: Uri, startTrackUri: Uri?) {
        val spotify = auth.spotifyApi.value
        if (extensions.audioSourceIds().isEmpty() && spotify != null && spotify.ready.value &&
            uri.startsWith("spotify:")
        ) {
            usingRemoteSpotify.set(true)
            audioEngine.pause()
            try {
                spotify.player.play(uri, trackUri = startTrackUri)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(TAG, "Spotify context play failed, loading track list: ${e.message}", e)
                usingRemoteSpotify.set(false)
            }
        }

        val context = library.loadContext(uri)
        if (context.tracks.isEmpty()) return
        val startIdx = startTrackUri?.let { target ->
            context.tracks.indexOfFirst { it.uri == target }
        }?.takeIf { it >= 0 } ?: 0
        play(context.tracks[startIdx], context.tracks)
    }

    override suspend fun playWithSource(track: DesktopAudioTrack, sourceExtensionId: String?) {
        settingsStore.update { current ->
            val updated = if (sourceExtensionId.isNullOrBlank()) {
                current.perTrackSourceOverrides - track.id
            } else {
                current.perTrackSourceOverrides + (track.id to sourceExtensionId)
            }
            current.copy(perTrackSourceOverrides = updated)
        }
        val overridden = track.copy(
            sourceExtensionId = sourceExtensionId,
            streamUrl = null,
            dashManifest = null,
        )
        usingRemoteSpotify.set(false)
        audioEngine.playTrack(overridden, positionMs = 0L)
    }

    override suspend fun togglePlayPause() {
        if (usingRemoteSpotify.get()) {
            val sp = auth.spotifyApi.value
            if (sp != null) {
                if (_playback.value.isPlaying) sp.player.pause() else sp.player.resume()
                return
            }
        }
        audioEngine.togglePlayPause()
    }

    override suspend fun pause() {
        if (usingRemoteSpotify.get()) {
            auth.spotifyApi.value?.player?.pause()
            return
        }
        audioEngine.pause()
    }

    override suspend fun resume() {
        if (usingRemoteSpotify.get()) {
            auth.spotifyApi.value?.player?.resume()
            return
        }
        audioEngine.resume()
    }

    override suspend fun seekTo(positionMs: Long) {
        if (usingRemoteSpotify.get()) {
            auth.spotifyApi.value?.player?.seek(positionMs.coerceAtLeast(0L))
            return
        }
        audioEngine.seekTo(positionMs)
    }

    override suspend fun next() {
        if (usingRemoteSpotify.get()) {
            auth.spotifyApi.value?.player?.next()
            return
        }
        audioEngine.next()
    }

    override suspend fun previous() {
        if (usingRemoteSpotify.get()) {
            auth.spotifyApi.value?.player?.previous()
            return
        }
        audioEngine.previous()
    }

    override suspend fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        if (usingRemoteSpotify.get()) {
            runCatching { auth.spotifyApi.value?.player?.setVolume(clamped.toDouble()) }
        }
        audioEngine.setVolume(clamped)
    }

    override suspend fun setMuted(muted: Boolean) {
        if (usingRemoteSpotify.get()) {
            runCatching {
                val target = if (muted) 0.0 else _playback.value.volume.toDouble()
                auth.spotifyApi.value?.player?.setVolume(target)
            }
        }
        audioEngine.setMuted(muted)
    }

    override suspend fun setShuffle(enabled: Boolean) {
        if (usingRemoteSpotify.get()) {
            runCatching { auth.spotifyApi.value?.player?.setShuffle(enabled) }
        }
        audioEngine.setShuffle(enabled)
    }

    override suspend fun setRepeat(mode: Repeat) {
        if (usingRemoteSpotify.get()) {
            runCatching { auth.spotifyApi.value?.player?.setRepeat(mode) }
        }
        audioEngine.setRepeat(mode)
    }

    override suspend fun enqueue(track: DesktopAudioTrack, playNext: Boolean) {
        val enriched = enrichTrackWithDownload(track)
        if (usingRemoteSpotify.get() && enriched.uri.startsWith("spotify:track:")) {
            val sp = auth.spotifyApi.value
            if (sp != null) {
                if (playNext) sp.player.playNext(listOf(enriched.uri))
                else sp.player.addToQueue(listOf(enriched.uri))
                return
            }
        }
        audioEngine.enqueue(listOf(enriched), playNext = playNext)
    }

    override suspend fun skipToQueueIndex(index: Int) {
        if (!usingRemoteSpotify.get()) audioEngine.skipToIndex(index)
    }

    override suspend fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        if (!usingRemoteSpotify.get()) audioEngine.moveInQueue(fromIndex, toIndex)
    }

    override suspend fun removeQueueItem(index: Int) {
        if (!usingRemoteSpotify.get()) audioEngine.removeFromQueue(index)
    }

    override suspend fun clearQueue() {
        if (usingRemoteSpotify.get()) {
            runCatching { auth.spotifyApi.value?.player?.clearQueue() }
            return
        }
        audioEngine.clearQueue()
    }

    override suspend fun refreshDevices() {
        val sp = auth.spotifyApi.value ?: return
        runCatching {
            sp.devices.refresh()
            _devices.value = sp.devices.devices.value
        }
    }

    override suspend fun transferToDevice(deviceId: String) {
        val sp = auth.spotifyApi.value ?: return
        runCatching {
            sp.devices.transfer(deviceId, play = true)
            _devices.value = sp.devices.devices.value
        }
    }

    override suspend fun updateDsp(transform: (DesktopDspConfig) -> DesktopDspConfig) {
        val next = transform(audioEngine.dspConfig.value)
        audioEngine.updateDsp(next)
        settingsStore.update { current ->
            current.copy(dsp = DesktopPlaybackAdapters.toPersistedSettings(next, current.dsp))
        }
    }

    override suspend fun refreshLyrics(preferredProvider: String?, force: Boolean) {
        val track = _playback.value.currentTrack ?: run {
            _lyrics.value = DesktopLyricsState.Idle
            return
        }
        loadLyricsFor(track, preferredProvider = preferredProvider, forceRefresh = force)
    }

    suspend fun resolveStreamForEngine(track: DesktopAudioTrack, ahead: Boolean): DesktopAudioTrack {
        val downloaded = enrichTrackWithDownload(track)
        if (!downloaded.localPath.isNullOrBlank() ||
            !downloaded.streamUrl.isNullOrBlank() ||
            !downloaded.dashManifest.isNullOrBlank()
        ) {
            return downloaded
        }
        val preferredExt = track.sourceExtensionId
            ?: settingsStore.current().perTrackSourceOverrides[track.id]
        val trackInfo = TrackInfo(
            id = track.id,
            uri = track.uri,
            title = track.title,
            artist = track.artist,
            artists = track.artists,
            album = track.album,
            durationMs = track.durationMs,
            isrc = track.isrc,
            cover = track.coverUrl,
        )
        routingToExtension.set(true)
        return try {
            val stream = extensions.resolveAudio(trackInfo, ahead = ahead, preferredExtensionId = preferredExt)
                ?: return downloaded
            downloaded.copy(
                source = DesktopTrackSource.EXTENSION,
                sourceExtensionId = stream.providerId ?: preferredExt,
                streamUrl = stream.url.ifBlank { null },
                streamHeaders = stream.headers,
                dashManifest = stream.manifest,
                mimeType = stream.mimeType,
                codec = stream.codec ?: downloaded.codec,
                sampleRateHz = stream.sampleRate ?: downloaded.sampleRateHz,
                bitDepth = stream.bitDepth ?: downloaded.bitDepth,
                durationMs = stream.durationMs ?: downloaded.durationMs,
            )
        } finally {
            routingToExtension.set(false)
        }
    }

    override fun close() {
        lyricsJob?.cancel()
        (auth as? DesktopAuthSessionManager)?.listenSyncBridge?.detachHost()
    }

    private fun enrichTrackWithDownload(track: DesktopAudioTrack): DesktopAudioTrack {
        if (!track.localPath.isNullOrBlank()) return track
        val offline = downloads.downloadedTrack(track.id) ?: return track
        val path = offline.outputPath?.takeIf { it.isNotBlank() } ?: return track
        return track.copy(source = DesktopTrackSource.DOWNLOAD, localPath = path)
    }

    private fun observeAudioEngine() {
        scope.launch {
            audioEngine.state.collect { localState ->
                if (!usingRemoteSpotify.get()) {
                    _playback.value = localState
                    DesktopPlaybackAdapters.toOsMediaMetadata(localState, usingRemoteSpotify = false)
                        ?.let(os::updateMediaState)
                    maybeFetchLyrics(localState.currentTrack)
                    notifyListenSync(localState)
                }
            }
        }
    }

    private fun observeRemoteSpotify() {
        scope.launch {
            auth.spotifyApi.collectLatest { api ->
                if (api == null) {
                    _devices.value = emptyList()
                    return@collectLatest
                }
                launch { api.devices.devices.collect { _devices.value = it } }
                launch {
                    api.player.state.collect { remote ->
                        if (!usingRemoteSpotify.get() || remote == null) return@collect
                        val item = remote.item
                        val track = item?.let { np ->
                            DesktopAudioTrack(
                                id = np.uri.substringAfterLast(':'),
                                uri = np.uri,
                                title = np.name,
                                artist = np.artists.joinToString(", ") { it.name },
                                artists = np.artists.map { it.name },
                                album = np.album?.name.orEmpty(),
                                durationMs = np.durationMs,
                                coverUrl = np.imageUrl,
                                source = DesktopTrackSource.SPOTIFY_WEB,
                            )
                        }
                        val nextState = DesktopPlaybackState(
                            currentTrack = track,
                            isPlaying = !remote.isPaused,
                            isBuffering = remote.isBuffering,
                            positionMs = remote.positionAt(System.currentTimeMillis()),
                            durationMs = item?.durationMs ?: 0L,
                            volume = _playback.value.volume,
                            muted = _playback.value.muted,
                            shuffle = remote.shuffle,
                            repeat = remote.repeat,
                            stats = DesktopAudioStats(
                                sourceLabel = "Spotify Web Player",
                                codec = "Web Audio",
                                decoderBackend = "Chromium CDP",
                                outputDevice = "Browser Audio",
                                dspBypassActive = true,
                            ),
                        )
                        _playback.value = nextState
                        DesktopPlaybackAdapters.toOsMediaMetadata(nextState, usingRemoteSpotify = true)
                            ?.let(os::updateMediaState)
                        maybeFetchLyrics(track)
                    }
                }
            }
        }
    }

    private fun observeOsCommands() {
        scope.launch {
            os.commands.collect { cmd ->
                when (cmd) {
                    DesktopMediaCommand.PLAY -> resume()
                    DesktopMediaCommand.PAUSE -> pause()
                    DesktopMediaCommand.TOGGLE_PLAY_PAUSE -> togglePlayPause()
                    DesktopMediaCommand.NEXT -> next()
                    DesktopMediaCommand.PREVIOUS -> previous()
                    DesktopMediaCommand.STOP -> pause()
                    DesktopMediaCommand.SHOW_WINDOW,
                    DesktopMediaCommand.QUIT,
                    -> Unit
                }
            }
        }
        scope.launch { os.seekCommands.collect { posMs -> seekTo(posMs) } }
    }

    private fun attachListenSyncHost() {
        val manager = auth as? DesktopAuthSessionManager ?: return
        val host = object : ListenSyncHost {
            override fun local(): LocalNow? =
                DesktopPlaybackAdapters.toLocalNow(_playback.value, audioEngine.dspConfig.value.speed)

            override fun queued(): List<SyncTrack> {
                val state = _playback.value
                if (state.queueIndex < 0 || state.queueIndex + 1 >= state.queue.size) return emptyList()
                return state.queue.drop(state.queueIndex + 1).map(DesktopPlaybackAdapters::toSyncTrack)
            }

            override val localActive: Boolean
                get() = !usingRemoteSpotify.get() && _playback.value.currentTrack != null
            override val routing: Boolean
                get() = routingToExtension.get()
            override val enabled: Boolean
                get() = settingsStore.current().listenSyncEnabled
            override val dataSaver: Boolean
                get() = settingsStore.current().dataSaverEnabled
            override val engineIntended: Boolean
                get() = usingRemoteSpotify.get()

            override fun pause() { scope.launch { audioEngine.pause() } }
            override fun resume() { scope.launch { audioEngine.resume() } }
            override fun seekTo(ms: Long) { scope.launch { audioEngine.seekTo(ms) } }
            override fun next() { scope.launch { audioEngine.next() } }
            override fun previous() { scope.launch { audioEngine.previous() } }
            override fun stop() { scope.launch { audioEngine.pause() } }
            override fun playRemotePick(item: NowPlaying, contextUri: Uri?, positionMs: Long) {
                scope.launch {
                    val track = DesktopAudioTrack(
                        id = item.uri.substringAfterLast(':'),
                        uri = item.uri,
                        title = item.name,
                        artist = item.artists.joinToString(", ") { it.name },
                        album = item.album?.name.orEmpty(),
                        durationMs = item.durationMs,
                        coverUrl = item.imageUrl,
                        source = DesktopTrackSource.EXTENSION,
                    )
                    play(track)
                    if (positionMs > 0L) seekTo(positionMs)
                }
            }
            override fun playHereAgain() { scope.launch { audioEngine.resume() } }
            override fun syncRunning(on: Boolean) { logger.debug(TAG, "Listen sync active=$on") }
            override fun log(line: String) { logger.debug(TAG, "ListenSync: $line") }
        }
        manager.listenSyncBridge.attachHost(host)
    }

    private fun notifyListenSync(state: DesktopPlaybackState) {
        val manager = auth as? DesktopAuthSessionManager ?: return
        val localNow = DesktopPlaybackAdapters.toLocalNow(state, audioEngine.dspConfig.value.speed) ?: return
        manager.listenSyncBridge.onLocal(localNow)
    }

    private fun maybeFetchLyrics(track: DesktopAudioTrack?) {
        if (track == null) {
            lastLyricsTrackKey = null
            _lyrics.value = DesktopLyricsState.Idle
            return
        }
        val key = "${track.id}:${track.title}:${track.artist}"
        if (key == lastLyricsTrackKey) return
        lastLyricsTrackKey = key
        loadLyricsFor(track, preferredProvider = null, forceRefresh = false)
    }

    private fun loadLyricsFor(
        track: DesktopAudioTrack,
        preferredProvider: String?,
        forceRefresh: Boolean,
    ) {
        lyricsJob?.cancel()
        val key = "${track.id}:${track.title}:${track.artist}"
        _lyrics.value = DesktopLyricsState.Loading(key)
        lyricsJob = scope.launch {
            try {
                val found = lyricsResolver.resolve(track, preferredProvider, forceRefresh)
                _lyrics.value = if (found != null) {
                    DesktopLyricsState.Loaded(
                        lyrics = found,
                        availableProviders = lyricsResolver.availableProviders(),
                    )
                } else {
                    DesktopLyricsState.Unavailable(key, "No lyrics found across enabled providers")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _lyrics.value = DesktopLyricsState.Unavailable(key, e.message ?: "Lyrics lookup failed")
            }
        }
    }

    companion object {
        private const val TAG = "DesktopPlayback"
    }
}
