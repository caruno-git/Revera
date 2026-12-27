/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Device
import app.myspoti.api.Player
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.revera.desktop.audio.DesktopBuiltinAudioResolver
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.audio.DesktopLosslessAudioResolver
import app.revera.desktop.audio.DesktopSoundCloudAudioFallback
import app.revera.desktop.contracts.DesktopAbLoopState
import app.revera.desktop.contracts.DesktopAudioEngine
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
import app.revera.desktop.host.DesktopAuthSessionManager
import app.revera.desktop.host.DesktopSlimChromiumAudioHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Coordinates desktop playback exclusively through Revera Desktop's native Rust Symphonia +
 * 32-bit DSP [DesktopAudioEngine], with zero browser/Widevine player dependency.
 */
class DesktopPlaybackControllerImpl(
    private val settingsStore: DesktopSettingsStore,
    private val auth: DesktopAuthSession,
    private val library: DesktopLibraryStore,
    private val extensions: DesktopExtensionHost,
    private val downloads: DesktopDownloadManager,
    private val lyricsResolver: DesktopLyricsResolver,
    private val audioEngine: DesktopAudioEngine,
    private val os: DesktopOsIntegration,
    private val logger: DesktopLogger,
    private val scope: CoroutineScope,
    private val builtinAudioResolver: DesktopBuiltinAudioResolver? = null,
    private val librespotService: DesktopLibrespotService? = null,
    private val slimChromiumHost: DesktopSlimChromiumAudioHost? = null,
) : DesktopPlaybackController, Closeable {

    private val _playback = MutableStateFlow(audioEngine.state.value)
    override val playback: StateFlow<DesktopPlaybackState> = _playback.asStateFlow()

    override val dsp: StateFlow<DesktopDspConfig> = audioEngine.dspConfig

    private val lyricsController = DesktopLyricsStateController(
        settingsStore = settingsStore,
        lyricsResolver = lyricsResolver,
        logger = logger,
        scope = scope,
    )
    override val lyrics: StateFlow<DesktopLyricsState> = lyricsController.lyrics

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

    override val sleepTimerRemainingMs: StateFlow<Long?> = sleepTimer.remainingMs
    override val sleepTimerEndOfTrack: StateFlow<Boolean> = sleepTimer.endOfTrack
    override val abLoop: StateFlow<DesktopAbLoopState> = abLoopController.state
    override val jam: StateFlow<DesktopJamSnapshot> = jamCoordinator.jam

    private val routingToExtension = AtomicBoolean(false)
    private val activeContextUri = AtomicReference<String?>(null)
    @Volatile
    private var windowVisible: Boolean = true

    private val slimBridge = DesktopSlimChromiumPlaybackBridge(
        scope = scope,
        settingsStore = settingsStore,
        audioEngine = audioEngine,
        logger = logger,
        librespotService = librespotService,
        host = slimChromiumHost,
        playbackProvider = { _playback.value },
        isWindowVisible = { windowVisible },
        onPublishRemoteState = { state, updateOs -> publishPlaybackState(state, usingRemote = true, updateOs = updateOs) },
        onApplyRemoteVolumeUi = { v, m -> _playback.value = _playback.value.copy(volume = v, muted = m) },
    )

    fun setWindowVisible(visible: Boolean) {
        windowVisible = visible
    }

    fun currentContextUri(): String? = activeContextUri.get()

    init {
        attachListenSyncHost()
        observeAudioEngine()
        slimBridge.startObserving()
        observeSpotifyDevices()
        observeOsCommands()
        jamCoordinator.startObserving()
    }

    override suspend fun play(track: DesktopAudioTrack, contextTracks: List<DesktopAudioTrack>) {
        if (contextTracks.size <= 1) activeContextUri.set(null)
        val enriched = enrichTrackWithDownload(track)
        localPlayTracker.onExplicitPlayStarting(enriched)?.let(::recordLocalPlayAsync)
        if (_playback.value.currentTrack?.uri != enriched.uri) abLoopController.clear()
        if (slimBridge.shouldRouteTrack(enriched)) {
            val remoteOrder = contextTracks.map { it.uri }.filter { it.startsWith("spotify:") }.takeIf { it.size > 1 }
            val ctxUri = activeContextUri.get()?.takeIf { it.startsWith("spotify:") }
            if (slimBridge.tryPlay(ctxUri ?: enriched.uri, enriched.uri.takeIf { ctxUri != null }, remoteOrder)) return
        }
        slimBridge.deactivateAndPause()
        val queueList = if (contextTracks.isNotEmpty()) contextTracks.map(::enrichTrackWithDownload) else listOf(enriched)
        val startIndex = queueList.indexOfFirst { it.uri == enriched.uri && it.id == enriched.id }.takeIf { it >= 0 } ?: 0
        audioEngine.setQueue(queueList, startIndex = startIndex, play = true)
    }

    override suspend fun playContext(uri: Uri, startTrackUri: Uri?, order: List<Uri>?) {
        activeContextUri.set(uri)
        if (slimBridge.shouldRouteContext(uri, startTrackUri) && slimBridge.tryPlay(uri, startTrackUri, order)) return
        slimBridge.deactivateAndPause()
        val context = library.loadContext(uri)
        if (context.tracks.isEmpty()) return
        val orderedTracks = if (!order.isNullOrEmpty()) {
            val byUri = context.tracks.associateBy { it.uri }
            val mapped = order.mapNotNull { byUri[it] }
            mapped.ifEmpty { context.tracks }
        } else {
            context.tracks
        }
        val startIdx = startTrackUri?.let { target -> orderedTracks.indexOfFirst { it.uri == target } }?.takeIf { it >= 0 } ?: 0
        play(orderedTracks[startIdx], orderedTracks)
    }

    override suspend fun playWithSource(track: DesktopAudioTrack, sourceExtensionId: String?) {
        val resumePos = if (_playback.value.currentTrack?.id == track.id) {
            _playback.value.positionMs.coerceAtLeast(0L)
        } else {
            0L
        }
        val normalizedSourceId = sourceExtensionId?.takeIf { it.isNotBlank() }

        if (normalizedSourceId == DesktopSlimChromiumAudioHost.PROVIDER_ID) {
            if (!track.uri.startsWith("spotify:")) {
                throw IllegalStateException("Spotify TV only supports Spotify tracks")
            }
            if (!settingsStore.current().slimChromiumSpotifyAudio) {
                settingsStore.update { it.copy(slimChromiumSpotifyAudio = true) }
            }
            slimChromiumHost?.awaitReady(timeoutMs = 20_000L)
            val played = slimBridge.tryPlay(
                uri = track.uri,
                startTrackUri = null,
                order = null,
                positionMs = resumePos,
                waitTimeoutMs = 20_000L,
            )
            if (!played) {
                val st = slimChromiumHost?.status?.value
                val reason = st?.lastError?.takeIf { it.isNotBlank() }
                    ?: if (st?.pairingRequired == true) "Pair Spotify TV at spotify.com/pair first"
                    else "Spotify TV audio engine is not ready yet"
                throw IllegalStateException(reason)
            }
            settingsStore.update { current ->
                current.copy(perTrackSourceOverrides = current.perTrackSourceOverrides + (track.id to normalizedSourceId))
            }
            localPlayTracker.onExplicitPlayStarting(track)?.let(::recordLocalPlayAsync)
            if (_playback.value.currentTrack?.uri != track.uri) abLoopController.clear()
            return
        }

        if (normalizedSourceId == null) {
            settingsStore.update { current ->
                current.copy(perTrackSourceOverrides = current.perTrackSourceOverrides - track.id)
            }
            val clearedTrack = track.copy(sourceExtensionId = null)
            if (slimBridge.shouldRouteTrack(clearedTrack) &&
                slimBridge.tryPlay(track.uri, null, null, positionMs = resumePos)
            ) {
                localPlayTracker.onExplicitPlayStarting(clearedTrack)?.let(::recordLocalPlayAsync)
                if (_playback.value.currentTrack?.uri != track.uri) abLoopController.clear()
                return
            }
        }

        val overridden = track.copy(
            sourceExtensionId = normalizedSourceId,
            streamUrl = null,
            streamHeaders = emptyMap(),
            dashManifest = null,
            mimeType = null,
            codec = null,
            sampleRateHz = null,
            bitDepth = null,
            bitrateKbps = null,
        )
        val trackToPlay = if (normalizedSourceId != null && builtinAudioResolver != null) {
            val resolved = resolveStreamForEngine(overridden, ahead = false)
            val hasMedia = !resolved.localPath.isNullOrBlank() ||
                !resolved.streamUrl.isNullOrBlank() ||
                !resolved.dashManifest.isNullOrBlank()
            if (!hasMedia) {
                throw IllegalStateException("Track is not available on ${formatSourceLabel(normalizedSourceId)}")
            }
            resolved
        } else {
            overridden
        }

        slimBridge.deactivateAndPause()
        settingsStore.update { current ->
            val updated = if (normalizedSourceId == null) current.perTrackSourceOverrides - track.id
            else current.perTrackSourceOverrides + (track.id to normalizedSourceId)
            current.copy(perTrackSourceOverrides = updated)
        }
        localPlayTracker.onExplicitPlayStarting(trackToPlay)?.let(::recordLocalPlayAsync)
        if (_playback.value.currentTrack?.uri != trackToPlay.uri) abLoopController.clear()
        audioEngine.playTrack(trackToPlay, positionMs = resumePos)
    }

    private fun formatSourceLabel(sourceId: String): String = when (sourceId) {
        DesktopLibrespotService.PROVIDER_ID -> "Spotify Direct"
        DesktopSlimChromiumAudioHost.PROVIDER_ID -> "Spotify TV"
        DesktopLosslessAudioResolver.PROVIDER_ID -> "Hi-Fi Lossless"
        DesktopSoundCloudAudioFallback.PROVIDER_ID -> "SoundCloud"
        DesktopBuiltinAudioResolver.PROVIDER_ID -> "YouTube Music"
        else -> extensions.extensions.value.firstOrNull { it.id == sourceId }?.name?.ifBlank { sourceId } ?: sourceId
    }

    override suspend fun playRadioStation(station: DesktopRadioStation) {
        activeContextUri.set(null)
        slimBridge.deactivateAndPause()
        lyricsController.clearToIdle()
        abLoopController.clear()
        val baseTrack = station.toAudioTrack()
        val track = if (station.hls && baseTrack.mimeType.isNullOrBlank()) baseTrack.copy(mimeType = HLS_MIME_TYPE) else baseTrack
        localPlayTracker.onExplicitPlayStarting(track)?.let(::recordLocalPlayAsync)
        audioEngine.setQueue(listOf(track), startIndex = 0, play = true)
    }

    override suspend fun togglePlayPause() = routePlayer(
        remote = { p ->
            val st = p.state.value
            when {
                st?.item == null -> _playback.value.currentTrack?.uri?.takeIf { it.startsWith("spotify:") }?.let { p.play(it) }
                !st.isPaused -> p.pause()
                else -> p.resume()
            }
        },
        local = { audioEngine.togglePlayPause() },
    )

    override suspend fun pause() = routePlayer(
        remote = { if (it.state.value?.item != null) it.pause() },
        local = { audioEngine.pause() },
    )

    override suspend fun resume() = routePlayer(
        remote = { p ->
            if (p.state.value?.item == null) {
                _playback.value.currentTrack?.uri?.takeIf { it.startsWith("spotify:") }?.let { p.play(it) }
            } else {
                p.resume()
            }
        },
        local = { audioEngine.resume() },
    )

    override suspend fun seekTo(positionMs: Long) = routePlayer(
        remote = { p ->
            if (p.state.value?.item == null) return@routePlayer
            val dur = _playback.value.durationMs
            val clamped = if (dur > 0L) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
            slimBridge.markLocalSeek(clamped)
            _playback.value = _playback.value.copy(positionMs = clamped)
            p.seek(clamped)
        },
        local = { audioEngine.seekTo(positionMs) },
    )

    override suspend fun next() = routePlayer(
        remote = { p -> if (p.state.value?.item != null) p.next() },
        local = { audioEngine.next() },
    )

    override suspend fun previous() = routePlayer(
        remote = { p -> if (p.state.value?.item != null) p.previous() },
        local = { audioEngine.previous() },
    )

    override suspend fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        audioEngine.setVolume(clamped)
        if (clamped > 0f && (_playback.value.muted || audioEngine.state.value.muted)) {
            audioEngine.setMuted(false)
        }
        slimBridge.onLocalVolumeChanged(clamped)
    }

    override suspend fun setMuted(muted: Boolean) {
        audioEngine.setMuted(muted)
        slimBridge.onLocalMutedChanged(muted)
    }

    override suspend fun setShuffle(enabled: Boolean) = routePlayer(
        remote = { it.setShuffle(enabled) },
        local = { audioEngine.setShuffle(enabled) },
    )

    override suspend fun setRepeat(mode: Repeat) = routePlayer(
        remote = { it.setRepeat(mode) },
        local = { audioEngine.setRepeat(mode) },
    )

    override suspend fun enqueue(track: DesktopAudioTrack, playNext: Boolean) {
        val remote = slimBridge.readyRemotePlayer()
        if (remote != null && track.uri.startsWith("spotify:")) {
            runCatching { remote.addToQueue(listOf(track.uri)) }
            return
        }
        audioEngine.enqueue(listOf(enrichTrackWithDownload(track)), playNext = playNext)
    }

    override suspend fun skipToQueueIndex(index: Int) = audioEngine.skipToIndex(index)

    override suspend fun moveQueueItem(fromIndex: Int, toIndex: Int) = audioEngine.moveInQueue(fromIndex, toIndex)

    override suspend fun removeQueueItem(index: Int) = audioEngine.removeFromQueue(index)

    override suspend fun clearQueue() = audioEngine.clearQueue()

    override suspend fun refreshDevices() {
        val sp = auth.spotifyApi.value ?: return
        try {
            sp.devices.refresh()
            _devices.value = sp.devices.devices.value
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(TAG, "Device refresh failed: ${e.message}")
        }
    }

    override suspend fun transferToDevice(deviceId: String) {
        val sp = auth.spotifyApi.value ?: return
        try {
            sp.devices.transfer(deviceId, play = true)
            _devices.value = sp.devices.devices.value
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(TAG, "Device transfer failed: ${e.message}")
        }
    }

    override suspend fun updateDsp(transform: (DesktopDspConfig) -> DesktopDspConfig) {
        val next = transform(audioEngine.dspConfig.value)
        audioEngine.updateDsp(next)
        settingsStore.update { it.copy(dsp = DesktopPlaybackAdapters.toPersistedSettings(next, it.dsp)) }
        slimBridge.onDspChanged(next)
    }

    override suspend fun refreshLyrics(preferredProvider: String?, force: Boolean) {
        lyricsController.refresh(_playback.value.currentTrack, preferredProvider = preferredProvider, force = force)
    }

    override suspend fun setSleepTimerMinutes(minutes: Int?) = sleepTimer.setMinutes(minutes)

    override suspend fun setSleepTimerEndOfTrack(enabled: Boolean) =
        sleepTimer.setEndOfTrack(enabled, _playback.value.currentTrack?.uri)

    override fun setAbLoopPointA() {
        abLoopController.setPointA(_playback.value.currentTrack?.uri, _playback.value.positionMs)
    }

    override fun setAbLoopPointB() {
        abLoopController.setPointB(_playback.value.currentTrack?.uri, _playback.value.positionMs)
    }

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
            builtinAudioResolver = builtinAudioResolver,
            librespotService = librespotService,
        )

    override fun close() {
        slimBridge.close()
        lyricsController.close()
        sleepTimer.close()
        jamCoordinator.close()
        (auth as? DesktopAuthSessionManager)?.listenSyncBridge?.detachHost()
    }

    private fun enrichTrackWithDownload(track: DesktopAudioTrack): DesktopAudioTrack =
        DesktopPlaybackAdapters.enrichTrackWithDownload(track, downloads)

    private fun observeAudioEngine() {
        scope.launch {
            audioEngine.state.collect { localState ->
                if (!slimBridge.isUsingRemote) {
                    publishPlaybackState(localState, usingRemote = false)
                    notifyListenSync(localState)
                }
            }
        }
    }

    private suspend inline fun routePlayer(
        remote: suspend (Player) -> Unit,
        local: suspend () -> Unit,
    ) {
        val remotePlayer = slimBridge.readyRemotePlayer()
        if (remotePlayer != null) {
            try {
                remote(remotePlayer)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.debug(TAG, "Slim Chromium command failed: ${e.message}")
            }
        }
        local()
    }

    private fun observeSpotifyDevices() {
        scope.launch {
            auth.spotifyApi.collectLatest { api ->
                if (api == null) {
                    _devices.value = emptyList()
                    return@collectLatest
                }
                api.devices.devices.collect { _devices.value = it }
            }
        }
    }

    private suspend fun publishPlaybackState(
        state: DesktopPlaybackState,
        usingRemote: Boolean = false,
        updateOs: Boolean = true,
    ) {
        _playback.value = state
        if (updateOs) {
            DesktopPlaybackAdapters.toOsMediaMetadata(
                state = state,
                usingRemoteSpotify = usingRemote,
                canAutoplay = settingsStore.current().autoplayEnabled && state.currentTrack?.isLive != true,
            )?.let(os::updateMediaState)
        }
        lyricsController.onTrackChanged(state.currentTrack)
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
                try {
                    seekTo(posMs)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn(TAG, "OS media seek failed: ${e.message}", e)
                }
            }
        }
    }

    private fun attachListenSyncHost() {
        val manager = auth as? DesktopAuthSessionManager ?: return
        manager.listenSyncBridge.attachHost(
            DesktopPlaybackAdapters.createListenSyncHost(
                scope = scope,
                audioEngine = audioEngine,
                settingsStore = settingsStore,
                logger = logger,
                tag = TAG,
                playbackProvider = { _playback.value },
                usingRemoteSpotify = { slimBridge.isUsingRemote },
                routingToExtension = { routingToExtension.get() },
                onPlayRemotePick = { track, posMs -> play(track); if (posMs > 0L) seekTo(posMs) },
            ),
        )
    }

    private fun notifyListenSync(state: DesktopPlaybackState) {
        val manager = auth as? DesktopAuthSessionManager ?: return
        DesktopPlaybackAdapters.toLocalNow(state, audioEngine.dspConfig.value.speed)?.let(manager.listenSyncBridge::onLocal)
    }

    companion object {
        private const val TAG = "DesktopPlayback"
        private const val HLS_MIME_TYPE = "application/vnd.apple.mpegurl"
    }
}
