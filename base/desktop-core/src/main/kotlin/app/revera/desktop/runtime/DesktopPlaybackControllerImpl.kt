/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Device
import app.myspoti.api.Player
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.revera.desktop.audio.DesktopAudioEngineImpl
import app.revera.desktop.contracts.DesktopAbLoopState
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopDownloadManager
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopJamSnapshot
import app.revera.desktop.contracts.DesktopLibraryStore
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopLyricsResolver
import app.revera.desktop.contracts.DesktopLyricsState
import app.revera.desktop.contracts.DesktopMediaCommand
import app.revera.desktop.contracts.DesktopOsIntegration
import app.revera.desktop.contracts.DesktopPlaybackController
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopRadioStation
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.host.DesktopAuthSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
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

    private val sleepTimer = DesktopSleepTimerController(
        scope = scope,
        fadeSecondsProvider = { settingsStore.current().sleepTimerFadeSeconds },
        currentVolumeProvider = { _playback.value.volume },
        isPlayingProvider = { _playback.value.isPlaying },
        setVolumeAction = { level -> setVolume(level) },
        pauseAction = { pause() },
    )
    private val abLoopController = DesktopAbLoopController()
    private val jamCoordinator = DesktopJamCoordinator(auth = auth, logger = logger, scope = scope)
    private val localPlayTracker = DesktopLocalPlayTracker()
    private val remoteVolumeSync = DesktopRemoteVolumeSync(scope = scope) { level ->
        mirrorToRemote { it.setVolume(level) }
    }
    private val remoteClock = DesktopRemotePlaybackClock()

    override val sleepTimerRemainingMs: StateFlow<Long?> = sleepTimer.remainingMs
    override val sleepTimerEndOfTrack: StateFlow<Boolean> = sleepTimer.endOfTrack
    override val abLoop: StateFlow<DesktopAbLoopState> = abLoopController.state
    override val jam: StateFlow<DesktopJamSnapshot> = jamCoordinator.jam

    private val usingRemoteSpotify = AtomicBoolean(false)
    private val routingToExtension = AtomicBoolean(false)
    @Volatile
    private var windowVisible: Boolean = true
    private var lyricsJob: Job? = null
    private var lastLyricsTrackKey: String? = null

    fun setWindowVisible(visible: Boolean) {
        windowVisible = visible
    }

    init {
        attachListenSyncHost()
        observeAudioEngine()
        observeRemoteSpotify()
        observeOsCommands()
        jamCoordinator.startObserving()
    }

    override suspend fun play(track: DesktopAudioTrack, contextTracks: List<DesktopAudioTrack>) {
        val enriched = enrichTrackWithDownload(track)
        localPlayTracker.onExplicitPlayStarting(enriched)?.let(::recordLocalPlayAsync)
        if (_playback.value.currentTrack?.uri != enriched.uri) abLoopController.clear()
        val hasLocalOrStream = !enriched.localPath.isNullOrBlank() || !enriched.streamUrl.isNullOrBlank() || !enriched.dashManifest.isNullOrBlank()
        if (!hasLocalOrStream) {
            val remoteOrder = contextTracks.mapNotNull { t ->
                t.uri.takeIf { it.startsWith("spotify:track:") || it.startsWith("spotify:episode:") }
            }.distinct().takeIf { it.size > 1 && enriched.uri in it }
            val startTrack = if (remoteOrder != null) enriched.uri else null
            if (tryPlayRemoteSpotify(enriched.uri, startTrack, "Spotify CDP playback", remoteOrder)) return
        }
        usingRemoteSpotify.set(false)
        val queueList = if (contextTracks.isNotEmpty()) contextTracks.map(::enrichTrackWithDownload) else listOf(enriched)
        val startIndex = queueList.indexOfFirst { it.uri == enriched.uri && it.id == enriched.id }.takeIf { it >= 0 } ?: 0
        audioEngine.setQueue(queueList, startIndex = startIndex, play = true)
    }

    override suspend fun playContext(uri: Uri, startTrackUri: Uri?, order: List<Uri>?) {
        if (tryPlayRemoteSpotify(uri, startTrackUri, "Spotify context play", order)) return
        val context = library.loadContext(uri)
        if (context.tracks.isEmpty()) return
        val startIdx = startTrackUri?.let { target -> context.tracks.indexOfFirst { it.uri == target } }?.takeIf { it >= 0 } ?: 0
        play(context.tracks[startIdx], context.tracks)
    }

    override suspend fun playWithSource(track: DesktopAudioTrack, sourceExtensionId: String?) {
        settingsStore.update { current ->
            val updated = if (sourceExtensionId.isNullOrBlank()) current.perTrackSourceOverrides - track.id
            else current.perTrackSourceOverrides + (track.id to sourceExtensionId)
            current.copy(perTrackSourceOverrides = updated)
        }
        val overridden = track.copy(sourceExtensionId = sourceExtensionId, streamUrl = null, dashManifest = null)
        localPlayTracker.onExplicitPlayStarting(overridden)?.let(::recordLocalPlayAsync)
        if (_playback.value.currentTrack?.uri != overridden.uri) abLoopController.clear()
        usingRemoteSpotify.set(false)
        audioEngine.playTrack(overridden, positionMs = 0L)
    }

    override suspend fun playRadioStation(station: DesktopRadioStation) {
        if (usingRemoteSpotify.getAndSet(false)) mirrorToRemote { it.pause() }
        clearLyricsToIdle()
        abLoopController.clear()
        val baseTrack = station.toAudioTrack()
        val track = if (station.hls && baseTrack.mimeType.isNullOrBlank()) baseTrack.copy(mimeType = HLS_MIME_TYPE) else baseTrack
        localPlayTracker.onExplicitPlayStarting(track)?.let(::recordLocalPlayAsync)
        audioEngine.setQueue(listOf(track), startIndex = 0, play = true)
    }

    override suspend fun togglePlayPause() = routePlayer(
        remote = { player ->
            val st = player.state.value
            when {
                st?.item == null -> currentSpotifyTrackUri()?.let { player.play(it) }
                !st.isPaused -> player.pause()
                else -> player.resume()
            }
        },
        local = { audioEngine.togglePlayPause() },
    )

    override suspend fun pause() = routePlayer(
        remote = { if (it.state.value?.item != null) it.pause() },
        local = { audioEngine.pause() },
    )

    override suspend fun resume() = routePlayer(
        remote = { player ->
            if (player.state.value?.item == null) currentSpotifyTrackUri()?.let { player.play(it) }
            else player.resume()
        },
        local = { audioEngine.resume() },
    )

    override suspend fun seekTo(positionMs: Long) = routePlayer(
        remote = { player ->
            if (player.state.value?.item == null) return@routePlayer
            val duration = _playback.value.durationMs
            val clamped = if (duration > 0L) positionMs.coerceIn(0L, duration) else positionMs.coerceAtLeast(0L)
            remoteClock.onLocalSeek(clamped)
            _playback.value = _playback.value.copy(positionMs = clamped)
            player.seek(clamped)
        },
        local = { audioEngine.seekTo(positionMs) },
    )

    override suspend fun next() = routePlayer(
        remote = { if (it.state.value?.item != null) it.next() else currentSpotifyTrackUri()?.let { uri -> it.play(uri) } },
        local = { audioEngine.next() },
    )

    override suspend fun previous() = routePlayer(
        remote = { if (it.state.value?.item != null) it.previous() else currentSpotifyTrackUri()?.let { uri -> it.play(uri) } },
        local = { audioEngine.previous() },
    )

    override suspend fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        remoteVolumeSync.markLocalWrite()
        audioEngine.setVolume(clamped)
        if (clamped > 0f && (_playback.value.muted || audioEngine.state.value.muted)) {
            audioEngine.setMuted(false)
        }
        if (shouldMirrorVolumeToSpotify()) {
            val nextMuted = if (clamped > 0f) false else _playback.value.muted
            _playback.value = _playback.value.copy(volume = clamped, muted = nextMuted)
            remoteVolumeSync.enqueueOutbound(clamped.toDouble())
        }
    }

    override suspend fun setMuted(muted: Boolean) {
        remoteVolumeSync.markLocalWrite()
        audioEngine.setMuted(muted)
        if (shouldMirrorVolumeToSpotify()) {
            _playback.value = _playback.value.copy(muted = muted)
            val target = if (muted) 0.0 else _playback.value.volume.toDouble()
            remoteVolumeSync.enqueueOutbound(target)
        }
    }

    private fun shouldMirrorVolumeToSpotify(): Boolean {
        if (usingRemoteSpotify.get()) return true
        val sp = auth.spotifyApi.value ?: return false
        return sp.ready.value && extensions.audioSourceIds().isEmpty() && audioEngine.state.value.currentTrack == null
    }

    override suspend fun setShuffle(enabled: Boolean) {
        if (usingRemoteSpotify.get()) mirrorToRemote { it.setShuffle(enabled) }
        audioEngine.setShuffle(enabled)
    }

    override suspend fun setRepeat(mode: Repeat) {
        if (usingRemoteSpotify.get()) mirrorToRemote { it.setRepeat(mode) }
        audioEngine.setRepeat(mode)
    }

    override suspend fun enqueue(track: DesktopAudioTrack, playNext: Boolean) {
        val enriched = enrichTrackWithDownload(track)
        if (usingRemoteSpotify.get() && enriched.uri.startsWith("spotify:track:")) {
            val sp = auth.spotifyApi.value
            if (sp != null) {
                mirrorToRemote { player ->
                    if (playNext) player.playNext(listOf(enriched.uri))
                    else player.addToQueue(listOf(enriched.uri))
                }
                return
            }
        }
        audioEngine.enqueue(listOf(enriched), playNext = playNext)
    }

    override suspend fun skipToQueueIndex(index: Int) { if (!usingRemoteSpotify.get()) audioEngine.skipToIndex(index) }
    override suspend fun moveQueueItem(fromIndex: Int, toIndex: Int) { if (!usingRemoteSpotify.get()) audioEngine.moveInQueue(fromIndex, toIndex) }
    override suspend fun removeQueueItem(index: Int) { if (!usingRemoteSpotify.get()) audioEngine.removeFromQueue(index) }

    override suspend fun clearQueue() {
        if (usingRemoteSpotify.get()) {
            mirrorToRemote { it.clearQueue() }
            return
        }
        audioEngine.clearQueue()
    }

    override suspend fun refreshDevices() {
        val sp = auth.spotifyApi.value ?: return
        try { sp.devices.refresh(); _devices.value = sp.devices.devices.value }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { logger.debug(TAG, "Device refresh failed: ${e.message}") }
    }

    override suspend fun transferToDevice(deviceId: String) {
        val sp = auth.spotifyApi.value ?: return
        try { sp.devices.transfer(deviceId, play = true); _devices.value = sp.devices.devices.value }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { logger.debug(TAG, "Device transfer failed: ${e.message}") }
    }

    override suspend fun updateDsp(transform: (DesktopDspConfig) -> DesktopDspConfig) {
        val next = transform(audioEngine.dspConfig.value)
        audioEngine.updateDsp(next)
        settingsStore.update { it.copy(dsp = DesktopPlaybackAdapters.toPersistedSettings(next, it.dsp)) }
        applyRemotePlaybackRate(next)
    }

    private suspend fun applyRemotePlaybackRate(cfg: DesktopDspConfig) {
        val speed = cfg.speed.coerceIn(0.5f, 2.0f)
        val preservesPitch = !cfg.linkPitchToSpeed
        auth.applySpotifyPlaybackRate(speed, preservesPitch)
        if (usingRemoteSpotify.get()) {
            val pitch = if (cfg.linkPitchToSpeed) speed else 1.0f
            _playback.value = _playback.value.copy(stats = _playback.value.stats.copy(speedFactor = speed, pitchFactor = pitch))
        }
    }

    private fun activeRemoteSpeedFactor(): Float = audioEngine.dspConfig.value.speed.coerceIn(0.5f, 2.0f)

    override suspend fun refreshLyrics(preferredProvider: String?, force: Boolean) {
        val track = _playback.value.currentTrack
        if (track == null || track.isLive || track.source == DesktopTrackSource.LIVE_RADIO) {
            clearLyricsToIdle()
            return
        }
        loadLyricsFor(track, preferredProvider = preferredProvider, forceRefresh = force)
    }

    override suspend fun setSleepTimerMinutes(minutes: Int?) = sleepTimer.setMinutes(minutes)
    override suspend fun setSleepTimerEndOfTrack(enabled: Boolean) =
        sleepTimer.setEndOfTrack(enabled, _playback.value.currentTrack?.uri)
    override fun setAbLoopPointA() { abLoopController.setPointA(_playback.value.currentTrack?.uri, _playback.value.positionMs) }
    override fun setAbLoopPointB() { abLoopController.setPointB(_playback.value.currentTrack?.uri, _playback.value.positionMs) }
    override fun clearAbLoop() = abLoopController.clear()
    override suspend fun refreshJam() = jamCoordinator.refreshJam()
    override suspend fun startJam() = jamCoordinator.startJam()
    override suspend fun joinJam(token: String) = jamCoordinator.joinJam(token)
    override suspend fun leaveJam() = jamCoordinator.leaveJam()
    override suspend fun endJam() = jamCoordinator.endJam()

    suspend fun resolveStreamForEngine(track: DesktopAudioTrack, ahead: Boolean): DesktopAudioTrack =
        DesktopPlaybackAdapters.resolveStreamForEngine(
            track = track,
            ahead = ahead,
            downloads = downloads,
            settingsStore = settingsStore,
            extensions = extensions,
            routingToExtension = routingToExtension,
        )

    override fun close() {
        lyricsJob?.cancel()
        remoteVolumeSync.close()
        sleepTimer.close()
        jamCoordinator.close()
        (auth as? DesktopAuthSessionManager)?.listenSyncBridge?.detachHost()
    }

    private suspend fun tryPlayRemoteSpotify(contextUri: Uri, trackUri: Uri?, label: String, order: List<Uri>? = null): Boolean {
        val spotify = auth.spotifyApi.value ?: return false
        if (extensions.audioSourceIds().isNotEmpty() || !spotify.ready.value || !contextUri.startsWith("spotify:")) return false
        usingRemoteSpotify.set(true)
        audioEngine.pause()
        return try {
            spotify.player.play(contextUri, trackUri = trackUri, order = order); true
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            logger.warn(TAG, "$label failed, falling back: ${e.message}", e)
            usingRemoteSpotify.set(false); false
        }
    }

    private fun currentSpotifyTrackUri(): Uri? =
        _playback.value.currentTrack?.uri?.takeIf { it.startsWith("spotify:") }

    private suspend fun routePlayer(remote: suspend (Player) -> Unit, local: suspend () -> Unit) {
        if (usingRemoteSpotify.get()) {
            val sp = auth.spotifyApi.value
            if (sp != null) {
                try {
                    remote(sp.player)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn(TAG, "Remote Spotify player action failed: ${e.message}", e)
                    if (sp.player.state.value == null && (_playback.value.isPlaying || _playback.value.isBuffering)) {
                        _playback.value = _playback.value.copy(isPlaying = false, isBuffering = false)
                    }
                }
                return
            }
        }
        local()
    }

    private suspend fun mirrorToRemote(action: suspend (Player) -> Unit) {
        val player = auth.spotifyApi.value?.player ?: return
        try {
            action(player)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(TAG, "Remote Spotify mirror command ignored: ${e.message}")
        }
    }

    private fun clearLyricsToIdle() {
        lyricsJob?.cancel()
        lastLyricsTrackKey = null
        _lyrics.value = DesktopLyricsState.Idle
    }

    private fun enrichTrackWithDownload(track: DesktopAudioTrack): DesktopAudioTrack =
        DesktopPlaybackAdapters.enrichTrackWithDownload(track, downloads)

    private fun observeAudioEngine() {
        scope.launch {
            audioEngine.state.collect { localState ->
                if (!usingRemoteSpotify.get()) {
                    publishPlaybackState(localState, usingRemote = false)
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
                    api.ready.collectLatest { isReady ->
                        if (!isReady) { remoteVolumeSync.resetInboundSession(); return@collectLatest }
                        applyRemotePlaybackRate(audioEngine.dspConfig.value)
                        while (true) {
                            if (remoteVolumeSync.shouldPollInbound(api.player.state.value)) syncRemoteSpotifyVolume(api.player)
                            delay(remoteVolumeSync.nextPollIntervalMs(api.player.state.value))
                        }
                    }
                }
                launch {
                    combine(api.player.state, api.player.stalled) { remote, stalled ->
                        remote to stalled
                    }.collectLatest { (remote, stalled) ->
                        if (remote == null) {
                            if (usingRemoteSpotify.get() && (_playback.value.isPlaying || _playback.value.isBuffering)) {
                                publishPlaybackState(_playback.value.copy(isPlaying = false, isBuffering = false), usingRemote = true, updateOs = true)
                            }
                            return@collectLatest
                        }
                        if (!usingRemoteSpotify.get()) {
                            val localEmpty = audioEngine.state.value.currentTrack == null &&
                                !audioEngine.state.value.isPlaying
                            if (localEmpty && extensions.audioSourceIds().isEmpty() && remote.item != null) {
                                usingRemoteSpotify.set(true)
                            } else {
                                return@collectLatest
                            }
                        }
                        remoteClock.onRemoteState(remote)
                        val mappedBase = mapRemoteSpotifyPlaybackState(remote, _playback.value.volume, _playback.value.muted)
                        val curDsp = audioEngine.dspConfig.value
                        val rSpeed = curDsp.speed.coerceIn(0.5f, 2.0f)
                        val mapped = mappedBase.copy(stats = mappedBase.stats.copy(speedFactor = rSpeed, pitchFactor = if (curDsp.linkPitchToSpeed) rSpeed else 1.0f))
                        val effective = if (remoteClock.isHoldingSeek()) mapped.copy(positionMs = _playback.value.positionMs) else mapped
                        publishPlaybackState(effective, usingRemote = true, updateOs = true)
                        remoteClock.runForState(
                            remote = remote, stalled = stalled, isStillRemote = { usingRemoteSpotify.get() },
                            onTick = { livePos, syncOs -> publishPlaybackState(_playback.value.copy(positionMs = livePos), usingRemote = true, updateOs = syncOs) },
                            onRefreshState = {
                                try { api.player.refreshState() }
                                catch (e: CancellationException) { throw e }
                                catch (e: Exception) { logger.debug(TAG, "Spotify state resync skipped: ${e.message}") }
                            },
                            isWindowVisible = { windowVisible },
                            speedProvider = { activeRemoteSpeedFactor() },
                        )
                    }
                }
            }
        }
    }

    private suspend fun publishPlaybackState(
        state: DesktopPlaybackState,
        usingRemote: Boolean,
        updateOs: Boolean = true,
    ) {
        _playback.value = state
        if (updateOs) {
            DesktopPlaybackAdapters.toOsMediaMetadata(state, usingRemoteSpotify = usingRemote)?.let(os::updateMediaState)
        }
        maybeFetchLyrics(state.currentTrack)
        localPlayTracker.onPlaybackObserved(state)?.let(::recordLocalPlayAsync)
        if (sleepTimer.onPlaybackObserved(state)) {
            pause()
            return
        }
        val loopSeekMs = abLoopController.onPlaybackObserved(state.currentTrack?.uri, state.positionMs, state.isPlaying)
        if (loopSeekMs != null) seekTo(loopSeekMs)
    }

    private fun recordLocalPlayAsync(track: DesktopAudioTrack) {
        scope.launch {
            try {
                library.recordLocalPlay(track)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(TAG, "Failed to record local play for '${track.title}': ${e.message}", e)
            }
        }
    }

    private fun observeOsCommands() {
        scope.launch {
            os.commands.collect { cmd ->
                try {
                    when (cmd) {
                        DesktopMediaCommand.PLAY -> resume()
                        DesktopMediaCommand.PAUSE, DesktopMediaCommand.STOP -> pause()
                        DesktopMediaCommand.TOGGLE_PLAY_PAUSE -> togglePlayPause()
                        DesktopMediaCommand.NEXT -> next()
                        DesktopMediaCommand.PREVIOUS -> previous()
                        DesktopMediaCommand.SHOW_WINDOW, DesktopMediaCommand.QUIT -> Unit
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn(TAG, "OS media command $cmd failed: ${e.message}", e)
                }
            }
        }
        scope.launch {
            os.seekCommands.collect { posMs ->
                try { seekTo(posMs) } catch (e: CancellationException) { throw e }
                catch (e: Exception) { logger.warn(TAG, "OS media seek failed: ${e.message}", e) }
            }
        }
    }

    private fun attachListenSyncHost() {
        val manager = auth as? DesktopAuthSessionManager ?: return
        manager.listenSyncBridge.attachHost(
            DesktopPlaybackAdapters.createListenSyncHost(
                scope, audioEngine, settingsStore, logger, TAG,
                playbackProvider = { _playback.value }, usingRemoteSpotify = { usingRemoteSpotify.get() },
                routingToExtension = { routingToExtension.get() },
                onPlayRemotePick = { track, posMs -> play(track); if (posMs > 0L) seekTo(posMs) },
            ),
        )
    }

    private fun notifyListenSync(state: DesktopPlaybackState) {
        val manager = auth as? DesktopAuthSessionManager ?: return
        DesktopPlaybackAdapters.toLocalNow(state, audioEngine.dspConfig.value.speed)?.let(manager.listenSyncBridge::onLocal)
    }

    private fun maybeFetchLyrics(track: DesktopAudioTrack?) {
        if (track == null || track.isLive || track.source == DesktopTrackSource.LIVE_RADIO) { clearLyricsToIdle(); return }
        val key = "${track.id}:${track.title}:${track.artist}"
        if (key == lastLyricsTrackKey) return
        lastLyricsTrackKey = key
        loadLyricsFor(track, preferredProvider = null, forceRefresh = false)
    }

    private fun loadLyricsFor(track: DesktopAudioTrack, preferredProvider: String?, forceRefresh: Boolean) {
        lyricsJob?.cancel()
        val key = "${track.id}:${track.title}:${track.artist}"
        _lyrics.value = DesktopLyricsState.Loading(key)
        lyricsJob = scope.launch {
            try {
                val found = lyricsResolver.resolve(track, preferredProvider, forceRefresh)
                _lyrics.value = if (found != null) DesktopLyricsState.Loaded(found, lyricsResolver.availableProviders())
                else DesktopLyricsState.Unavailable(key, "No lyrics found across enabled providers")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { _lyrics.value = DesktopLyricsState.Unavailable(key, e.message ?: "Lyrics lookup failed") }
        }
    }

    private suspend fun syncRemoteSpotifyVolume(player: Player) {
        if (!shouldMirrorVolumeToSpotify()) return
        val current = _playback.value
        val (nextVol, remoteMuted) = remoteVolumeSync.pollInbound(player, current.volume, current.muted) ?: return
        audioEngine.setVolume(nextVol)
        audioEngine.setMuted(remoteMuted)
        _playback.value = _playback.value.copy(volume = nextVol, muted = remoteMuted)
    }

    companion object {
        private const val TAG = "DesktopPlayback"
        private const val HLS_MIME_TYPE = "application/vnd.apple.mpegurl"
    }
}
