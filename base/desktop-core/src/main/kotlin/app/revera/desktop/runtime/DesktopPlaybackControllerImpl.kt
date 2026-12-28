/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Device
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.myspoti.api.sync.LocalNow
import app.revera.desktop.audio.DesktopBuiltinAudioResolver
import app.revera.desktop.audio.DesktopLibrespotService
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
import app.revera.desktop.jam.DesktopJamController
import app.revera.desktop.jam.ReveraJamMessageTypes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Coordinates desktop playback exclusively through Revera Desktop's native Rust Symphonia +
 * 32-bit DSP [DesktopAudioEngine], with opt-in Slim Chromium Spotify TV fallback and Jam sync.
 */
class DesktopPlaybackControllerImpl internal constructor(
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
    autoplayRecommender: DesktopAutoplayRecommender? = null,
    private val autoplaySession: DesktopAutoplaySessionState? = null,
    remoteTvTransport: RemoteSpotifyTvTransport? = null,
    spotifyTvRecommendOverride: SpotifyTvRecommendFn? = null,
    private val listenSyncObserver: ((LocalNow) -> Unit)? = null,
    httpClient: OkHttpClient = OkHttpClient(),
    adStallRecoveryDelayMs: Long = DesktopSlimChromiumPlaybackBridge.DEFAULT_AD_STALL_RECOVERY_DELAY_MS,
    trackStallRecoveryDelayMs: Long = DesktopSlimChromiumPlaybackBridge.DEFAULT_TRACK_STALL_RECOVERY_DELAY_MS,
    widevineCooldownMs: Long = DesktopSlimChromiumPlaybackBridge.DEFAULT_WIDEVINE_COOLDOWN_MS,
    clockMs: () -> Long = System::currentTimeMillis,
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
    private val localPlayTracker = DesktopLocalPlayTracker()

    private val routingToExtension = AtomicBoolean(false)
    private val activeContextUri = AtomicReference<String?>(null)
    private val jamControllerHolder = AtomicReference<DesktopJamController?>(null)
    private val observerJobs = ArrayList<Job>(4)
    @Volatile private var windowVisible: Boolean = true
    @Volatile private var listenSyncSuppressed: Boolean = false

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
        autoplayRecommender = autoplayRecommender,
        autoplaySession = autoplaySession,
        remoteTransport = remoteTvTransport,
        recommendOverride = spotifyTvRecommendOverride,
        autoplaySuppressedProvider = { listenSyncSuppressed || jamControllerHolder.get()?.isGuestSyncActive() == true },
        onStalledTrackFallback = ::fallbackFromStalledSpotifyTv,
        onDrmError = { err ->
            (auth as? DesktopAuthSessionManager)?.listenSyncBridge?.recordLicenceFailure(err.status, err.reason)
        },
        onBeforeRemotePlay = {
            (auth as? DesktopAuthSessionManager)?.listenSyncBridge?.stopSync(
                reason = "switching to Spotify TV",
                pauseRemote = false,
            )
        },
        adStallRecoveryDelayMs = adStallRecoveryDelayMs,
        trackStallRecoveryDelayMs = trackStallRecoveryDelayMs,
        widevineCooldownMs = widevineCooldownMs,
        clockMs = clockMs,
    )

    private val directTransport = DesktopDirectPlaybackTransport(
        audioEngine = audioEngine,
        slimBridge = slimBridge,
        logger = logger,
        playbackProvider = { _playback.value },
        updatePlaybackPosition = { clamped -> _playback.value = _playback.value.copy(positionMs = clamped) },
        enrichTrack = ::enrichTrackWithDownload,
        autoplaySession = autoplaySession,
    )

    internal val jamPlaybackBridge: CloseableDesktopJamPlaybackBridge = buildDesktopJamPlaybackBridge(
        scope = scope,
        directTransport = directTransport,
        audioEngine = audioEngine,
        slimBridge = slimBridge,
        logger = logger,
        enrichTrack = ::enrichTrackWithDownload,
        autoplaySession = autoplaySession,
        onClearAbLoopIfTrackChanged = { uri -> if (_playback.value.currentTrack?.uri != uri) abLoopController.clear() },
        onSetActiveContext = { activeContextUri.set(it) },
        onSetListenSyncSuppressed = { listenSyncSuppressed = it },
    )
    private val jamCoordinator = DesktopJamController(
        auth = auth,
        scope = scope,
        logger = logger,
        playbackBridge = jamPlaybackBridge,
        httpClient = httpClient,
    ).also(jamControllerHolder::set)

    override val sleepTimerRemainingMs: StateFlow<Long?> = sleepTimer.remainingMs
    override val sleepTimerEndOfTrack: StateFlow<Boolean> = sleepTimer.endOfTrack
    override val abLoop: StateFlow<DesktopAbLoopState> = abLoopController.state
    override val jam: StateFlow<DesktopJamSnapshot> = jamCoordinator.state

    internal val isListenSyncSuppressed: Boolean get() = listenSyncSuppressed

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
        if (jamCoordinator.trySendGuestCommand(ReveraJamMessageTypes.CMD_PLAY, track = track)) return
        if (contextTracks.size <= 1) activeContextUri.set(null)
        val enriched = enrichTrackWithDownload(track)
        val anchorTracks = if (contextTracks.isNotEmpty()) contextTracks else listOf(enriched)
        val ctxUri = activeContextUri.get()
        onExplicitTrackStarting(enriched)
        if (slimBridge.shouldRouteTrack(enriched)) {
            val remoteOrder = contextTracks.map { it.uri }.filter { it.startsWith("spotify:") }.takeIf { it.size > 1 }
            val spotifyCtx = ctxUri?.takeIf { it.startsWith("spotify:") }
            if (slimBridge.tryPlay(
                    uri = spotifyCtx ?: enriched.uri,
                    startTrackUri = enriched.uri.takeIf { spotifyCtx != null },
                    order = remoteOrder,
                    seedTracks = anchorTracks,
                )
            ) {
                return
            }
        }
        slimBridge.deactivateAndPause()
        val queueList = if (contextTracks.isNotEmpty()) contextTracks.map(::enrichTrackWithDownload) else listOf(enriched)
        val startIndex = queueList.indexOfFirst { it.uri == enriched.uri && it.id == enriched.id }.takeIf { it >= 0 } ?: 0
        autoplaySession?.resetForContext(ctxUri, queueList, startIndex)
        audioEngine.setQueue(queueList, startIndex = startIndex, play = true)
    }

    override suspend fun playContext(uri: Uri, startTrackUri: Uri?, order: List<Uri>?) {
        activeContextUri.set(uri)
        val isSingleItemUri = uri.startsWith("spotify:track:") || uri.startsWith("spotify:episode:")
        val preloadedContext = if (!isSingleItemUri && !uri.startsWith("spotify:station:")) {
            runCatching { library.loadContext(uri) }.getOrNull()
        } else {
            null
        }
        val orderedTracks = if (preloadedContext != null && preloadedContext.tracks.isNotEmpty()) {
            if (!order.isNullOrEmpty()) {
                val byUri = preloadedContext.tracks.associateBy { it.uri }
                order.mapNotNull { byUri[it] }.ifEmpty { preloadedContext.tracks }
            } else {
                preloadedContext.tracks
            }
        } else {
            emptyList()
        }
        val startIdx = if (orderedTracks.isNotEmpty()) {
            startTrackUri?.let { target -> orderedTracks.indexOfFirst { it.uri == target } }?.takeIf { it >= 0 } ?: 0
        } else {
            0
        }
        val resolvedStartUri = orderedTracks.getOrNull(startIdx)?.uri ?: startTrackUri
        val resolvedOrder = orderedTracks.map { it.uri }.filter { it.startsWith("spotify:") }
            .takeIf { it.isNotEmpty() } ?: order

        if (!jamCoordinator.isGuestSyncActive() && !uri.startsWith("spotify:station:") &&
            slimBridge.shouldRouteContext(uri, resolvedStartUri) &&
            slimBridge.tryPlay(
                uri = uri,
                startTrackUri = resolvedStartUri,
                order = resolvedOrder,
                seedTracks = orderedTracks,
            )
        ) {
            if (orderedTracks.isEmpty()) {
                seedSpotifyTvContextAsync(scope, library, autoplaySession, logger, uri, resolvedStartUri) { activeContextUri.get() }
            }
            return
        }
        slimBridge.deactivateAndPause()
        val finalTracks = orderedTracks.ifEmpty {
            val loaded = library.loadContext(uri).tracks
            if (loaded.isEmpty()) return
            if (!order.isNullOrEmpty()) {
                val byUri = loaded.associateBy { it.uri }
                order.mapNotNull { byUri[it] }.ifEmpty { loaded }
            } else {
                loaded
            }
        }
        val nativeIdx = resolvedStartUri?.let { target -> finalTracks.indexOfFirst { it.uri == target } }?.takeIf { it >= 0 } ?: 0
        play(finalTracks[nativeIdx], finalTracks)
    }

    override suspend fun playWithSource(track: DesktopAudioTrack, sourceExtensionId: String?) {
        executePlayWithSource(
            track = track,
            sourceExtensionId = sourceExtensionId,
            currentPlayback = _playback.value,
            settingsStore = settingsStore,
            extensions = extensions,
            audioEngine = audioEngine,
            builtinAudioResolver = builtinAudioResolver,
            slimChromiumHost = slimChromiumHost,
            slimBridge = slimBridge,
            resolveStream = ::resolveStreamForEngine,
            onExplicitTrackStarting = ::onExplicitTrackStarting,
        )
    }

    override suspend fun playRadioStation(station: DesktopRadioStation) {
        activeContextUri.set(null)
        slimBridge.deactivateAndPause()
        lyricsController.clearToIdle()
        abLoopController.clear()
        val baseTrack = station.toAudioTrack()
        val track = if (station.hls && baseTrack.mimeType.isNullOrBlank()) {
            baseTrack.copy(mimeType = HLS_MIME_TYPE)
        } else {
            baseTrack
        }
        localPlayTracker.onExplicitPlayStarting(track)?.let(::recordLocalPlayAsync)
        audioEngine.setQueue(listOf(track), startIndex = 0, play = true)
    }

    override suspend fun togglePlayPause() {
        val action = if (_playback.value.isPlaying) ReveraJamMessageTypes.CMD_PAUSE else ReveraJamMessageTypes.CMD_RESUME
        if (jamCoordinator.trySendGuestCommand(action)) return
        directTransport.togglePlayPause()
    }

    override suspend fun pause() {
        if (!jamCoordinator.trySendGuestCommand(ReveraJamMessageTypes.CMD_PAUSE)) directTransport.pause()
    }

    override suspend fun resume() {
        if (!jamCoordinator.trySendGuestCommand(ReveraJamMessageTypes.CMD_RESUME)) directTransport.resume()
    }

    override suspend fun seekTo(positionMs: Long) {
        if (!jamCoordinator.trySendGuestCommand(ReveraJamMessageTypes.CMD_SEEK, positionMs = positionMs.coerceAtLeast(0L))) {
            directTransport.seekTo(positionMs)
        }
    }

    override suspend fun next() {
        if (!jamCoordinator.trySendGuestCommand(ReveraJamMessageTypes.CMD_NEXT)) directTransport.next()
    }

    override suspend fun previous() {
        if (!jamCoordinator.trySendGuestCommand(ReveraJamMessageTypes.CMD_PREVIOUS)) directTransport.previous()
    }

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

    override suspend fun setShuffle(enabled: Boolean) = directTransport.setShuffle(enabled)

    override suspend fun setRepeat(mode: Repeat) = directTransport.setRepeat(mode)

    override suspend fun enqueue(track: DesktopAudioTrack, playNext: Boolean) {
        if (!jamCoordinator.trySendGuestCommand(ReveraJamMessageTypes.CMD_ENQUEUE, track = track)) {
            directTransport.enqueue(track, playNext)
        }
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
    override suspend fun setSleepTimerEndOfTrack(enabled: Boolean) = sleepTimer.setEndOfTrack(enabled, _playback.value.currentTrack?.uri)
    override fun setAbLoopPointA() { abLoopController.setPointA(_playback.value.currentTrack?.uri, _playback.value.positionMs) }
    override fun setAbLoopPointB() { abLoopController.setPointB(_playback.value.currentTrack?.uri, _playback.value.positionMs) }
    override fun clearAbLoop() = abLoopController.clear()

    override suspend fun refreshJam() = jamCoordinator.refresh()
    override suspend fun startJam() = jamCoordinator.start()
    override suspend fun joinJam(token: String) = jamCoordinator.join(token)
    override suspend fun leaveJam() = jamCoordinator.leave()
    override suspend fun endJam() = jamCoordinator.end()
    override fun startReveraRoom(allowGuestControl: Boolean, relayUrl: String?) = jamCoordinator.startReveraRoom(allowGuestControl, relayUrl)
    override fun setJamMirrorEnabled(enabled: Boolean) = jamCoordinator.setMirrorEnabled(enabled)
    override fun setJamGuestControl(allow: Boolean) = jamCoordinator.setGuestControl(allow)

    suspend fun resolveStreamForEngine(track: DesktopAudioTrack, ahead: Boolean): DesktopAudioTrack =
        DesktopPlaybackAdapters.resolveStreamForEngine(
            track, ahead, downloads, settingsStore, extensions, routingToExtension, builtinAudioResolver, librespotService,
        )

    override fun close() {
        observerJobs.forEach { it.cancel() }
        observerJobs.clear()
        slimBridge.close()
        lyricsController.close()
        sleepTimer.close()
        jamCoordinator.close()
        jamPlaybackBridge.close()
        (auth as? DesktopAuthSessionManager)?.listenSyncBridge?.detachHost()
    }

    private fun onExplicitTrackStarting(track: DesktopAudioTrack) {
        localPlayTracker.onExplicitPlayStarting(track)?.let(::recordLocalPlayAsync)
        if (_playback.value.currentTrack?.uri != track.uri) abLoopController.clear()
    }

    private fun enrichTrackWithDownload(track: DesktopAudioTrack): DesktopAudioTrack =
        DesktopPlaybackAdapters.enrichTrackWithDownload(track, downloads)

    private fun observeAudioEngine() {
        observerJobs += scope.launch {
            audioEngine.state.collect { localState ->
                if (!slimBridge.isUsingRemote) {
                    publishPlaybackState(localState, usingRemote = false)
                    notifyListenSync(localState)
                }
            }
        }
    }

    private fun observeSpotifyDevices() {
        observerJobs += scope.launch {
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
        jamCoordinator.onPlaybackObserved(state)
        autoplaySession?.onPlaybackObserved(state)
        if (updateOs) {
            DesktopPlaybackAdapters.toOsMediaMetadata(
                state = state,
                usingRemoteSpotify = usingRemote,
                canAutoplay = settingsStore.current().autoplayEnabled && state.currentTrack?.isLive != true,
            )?.let(os::updateMediaState)
        }
        lyricsController.onPlaybackStateChanged(state)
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
        observerJobs += scope.launch {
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
        observerJobs += scope.launch {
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
                contextUriProvider = { activeContextUri.get() },
                usingRemoteSpotify = { slimBridge.isUsingRemote },
                routingToExtension = { routingToExtension.get() },
                onPlayRemotePick = { track, posMs -> play(track); if (posMs > 0L) seekTo(posMs) },
            ),
        )
    }

    private suspend fun fallbackFromStalledSpotifyTv(
        track: DesktopAudioTrack,
        resumePositionMs: Long,
        upcomingQueue: List<DesktopAudioTrack>,
    ) {
        fun cleanTrack(item: DesktopAudioTrack): DesktopAudioTrack = enrichTrackWithDownload(
            item.copy(
                sourceExtensionId = null,
                streamUrl = null,
                streamHeaders = emptyMap(),
                dashManifest = null,
                mimeType = null,
                codec = null,
                bitrateKbps = null,
            ),
        )
        val cleanCurrent = cleanTrack(track)
        val cleanUpcoming = upcomingQueue
            .filter { it.uri != cleanCurrent.uri && !it.uri.startsWith("spotify:ad:") }
            .map(::cleanTrack)
        val cleanQueue = listOf(cleanCurrent) + cleanUpcoming
        val clampedPos = resumePositionMs.coerceAtLeast(0L)
        autoplaySession?.resetForContext(activeContextUri.get(), cleanQueue, 0)
        audioEngine.setQueue(cleanQueue, startIndex = 0, play = true, initialPositionMs = clampedPos)
    }

    private fun notifyListenSync(state: DesktopPlaybackState) {
        if (listenSyncSuppressed) return
        val localNow = DesktopPlaybackAdapters.toLocalNow(
            state,
            audioEngine.dspConfig.value.speed,
            activeContextUri.get().orEmpty(),
        )
        if (localNow == null) {
            if (listenSyncObserver == null && state.currentTrack != null) {
                (auth as? DesktopAuthSessionManager)?.listenSyncBridge?.stopSync(
                    reason = "non-mirrored track (${state.currentTrack.source})",
                    pauseRemote = true,
                )
            }
            return
        }
        listenSyncObserver?.invoke(localNow)
            ?: (auth as? DesktopAuthSessionManager)?.listenSyncBridge?.onLocal(localNow)
    }

    companion object {
        private const val TAG = "DesktopPlayback"
        private const val HLS_MIME_TYPE = "application/vnd.apple.mpegurl"
    }
}
