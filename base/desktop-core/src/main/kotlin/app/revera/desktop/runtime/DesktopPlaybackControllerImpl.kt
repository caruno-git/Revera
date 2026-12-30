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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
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
    private val volumeState = DesktopPlaybackVolumeState(audioEngine.state.value.volume, audioEngine.state.value.muted)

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
    private val playbackCommandGen = AtomicLong(0L)
    private val pendingPlayGen = AtomicLong(0L)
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
        onApplyRemoteVolumeUi = { v, m ->
            val (nextV, nextM) = volumeState.applyRemote(v, m)
            _playback.update { it.copy(volume = nextV, muted = nextM) }
            scope.launch { audioEngine.setVolume(nextV); audioEngine.setMuted(nextM) }
        },
        autoplayRecommender = autoplayRecommender,
        autoplaySession = autoplaySession,
        remoteTransport = remoteTvTransport,
        recommendOverride = spotifyTvRecommendOverride,
        autoplaySuppressedProvider = { listenSyncSuppressed || jamControllerHolder.get()?.isGuestSyncActive() == true },
        onStalledTrackFallback = ::fallbackFromStalledSpotifyTv,
        onBeforeRemotePlay = {
            (auth as? DesktopAuthSessionManager)?.listenSyncBridge?.stopSyncAndAwait(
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
        observerJobs += DesktopPlaybackAdapters.observeOsMediaCommands(scope, os, this, logger, TAG)
        jamCoordinator.startObserving()
    }

    override suspend fun play(track: DesktopAudioTrack, contextTracks: List<DesktopAudioTrack>) {
        if (jamCoordinator.trySendGuestCommand(ReveraJamMessageTypes.CMD_PLAY, track = track)) return
        playInternal(track, contextTracks, playbackCommandGen.incrementAndGet())
    }

    private suspend fun playInternal(track: DesktopAudioTrack, contextTracks: List<DesktopAudioTrack>, gen: Long) {
        if (contextTracks.size <= 1) activeContextUri.set(null)
        val enriched = enrichTrackWithDownload(track)
        val anchorTracks = if (contextTracks.isNotEmpty()) contextTracks else listOf(enriched)
        val optimisticIdx = anchorTracks.indexOfFirst { it.uri == enriched.uri && it.id == enriched.id }.takeIf { it >= 0 } ?: 0
        pendingPlayGen.set(gen)
        _playback.value = buildOptimisticBufferingState(_playback.value, enriched, anchorTracks, optimisticIdx)
        val ctxUri = activeContextUri.get()
        onExplicitTrackStarting(enriched)
        if (slimBridge.shouldRouteTrack(enriched)) {
            val remoteOrder = contextTracks.map { it.uri }.filter { it.startsWith("spotify:") }.takeIf { it.size > 1 }
            val spotifyCtx = ctxUri?.takeIf { it.startsWith("spotify:") }
            if (slimBridge.tryPlay(
                    uri = spotifyCtx ?: enriched.uri, startTrackUri = enriched.uri.takeIf { spotifyCtx != null },
                    order = remoteOrder, seedTracks = anchorTracks, commandGen = gen,
                    isCurrentCommand = { playbackCommandGen.get() == gen },
                )
            ) {
                pendingPlayGen.compareAndSet(gen, 0L)
                return
            }
            if (playbackCommandGen.get() != gen) return
        }
        slimBridge.deactivateAndPause(force = true)
        if (playbackCommandGen.get() != gen) return
        val queueList = if (contextTracks.isNotEmpty()) contextTracks.map(::enrichTrackWithDownload) else listOf(enriched)
        val startIndex = queueList.indexOfFirst { it.uri == enriched.uri && it.id == enriched.id }.takeIf { it >= 0 } ?: 0
        autoplaySession?.resetForContext(ctxUri, queueList, startIndex)
        pendingPlayGen.compareAndSet(gen, 0L)
        audioEngine.setQueue(queueList, startIndex = startIndex, play = true)
    }

    override suspend fun playContext(
        uri: Uri,
        startTrackUri: Uri?,
        order: List<Uri>?,
        preloadedTracks: List<DesktopAudioTrack>,
    ) {
        val gen = playbackCommandGen.incrementAndGet()
        activeContextUri.set(uri)
        pendingPlayGen.set(gen)
        val initialTracks = orderContextTracks(preloadedTracks, order)
        val initialIdx = startTrackUri?.let { target -> initialTracks.indexOfFirst { it.uri == target } }?.takeIf { it >= 0 } ?: 0
        _playback.value = buildOptimisticBufferingState(_playback.value, initialTracks.getOrNull(initialIdx), initialTracks, initialIdx)

        val isSingleItemUri = uri.startsWith("spotify:track:") || uri.startsWith("spotify:episode:")
        var loadFailure: String? = null
        val orderedTracks = if (initialTracks.isNotEmpty()) {
            initialTracks
        } else if (!isSingleItemUri && !uri.startsWith("spotify:station:")) {
            val (fetched, err) = loadContextWithError(library, uri)
            loadFailure = err
            orderContextTracks(fetched, order)
        } else {
            emptyList()
        }
        if (playbackCommandGen.get() != gen) return
        val startIdx = if (orderedTracks.isNotEmpty()) {
            startTrackUri?.let { target -> orderedTracks.indexOfFirst { it.uri == target } }?.takeIf { it >= 0 } ?: 0
        } else 0
        if (initialTracks.isEmpty() && orderedTracks.isNotEmpty()) {
            _playback.value = buildOptimisticBufferingState(_playback.value, orderedTracks[startIdx], orderedTracks, startIdx)
        }
        val resolvedStartUri = orderedTracks.getOrNull(startIdx)?.uri ?: startTrackUri
        val resolvedOrder = orderedTracks.map { it.uri }.filter { it.startsWith("spotify:") }.takeIf { it.isNotEmpty() } ?: order

        if (!jamCoordinator.isGuestSyncActive() && !uri.startsWith("spotify:station:") &&
            slimBridge.shouldRouteContext(uri, resolvedStartUri) &&
            slimBridge.tryPlay(
                uri = uri, startTrackUri = resolvedStartUri, order = resolvedOrder,
                seedTracks = orderedTracks, commandGen = gen, isCurrentCommand = { playbackCommandGen.get() == gen },
            )
        ) {
            pendingPlayGen.compareAndSet(gen, 0L)
            if (orderedTracks.isEmpty() && playbackCommandGen.get() == gen) {
                seedSpotifyTvContextAsync(scope, library, autoplaySession, logger, uri, resolvedStartUri) { activeContextUri.get() }
            }
            return
        }
        if (playbackCommandGen.get() != gen) return
        slimBridge.deactivateAndPause(force = true)
        if (playbackCommandGen.get() != gen) return
        val finalTracks = orderedTracks.ifEmpty {
            val (loaded, err) = loadContextWithError(library, uri)
            if (err != null) loadFailure = err
            if (playbackCommandGen.get() != gen) return
            orderContextTracks(loaded, order)
        }
        if (finalTracks.isEmpty()) {
            pendingPlayGen.compareAndSet(gen, 0L)
            _playback.value = buildPlaybackErrorState(_playback.value, loadFailure ?: "Could not load tracks for $uri")
            return
        }
        val nativeIdx = resolvedStartUri?.let { target -> finalTracks.indexOfFirst { it.uri == target } }?.takeIf { it >= 0 } ?: 0
        playInternal(finalTracks[nativeIdx], finalTracks, gen)
    }

    override suspend fun playWithSource(track: DesktopAudioTrack, sourceExtensionId: String?) {
        val gen = playbackCommandGen.incrementAndGet()
        executePlayWithSource(
            track = track, sourceExtensionId = sourceExtensionId, currentPlayback = _playback.value,
            settingsStore = settingsStore, extensions = extensions, audioEngine = audioEngine,
            builtinAudioResolver = builtinAudioResolver, slimChromiumHost = slimChromiumHost,
            slimBridge = slimBridge, resolveStream = ::resolveStreamForEngine,
            onExplicitTrackStarting = ::onExplicitTrackStarting, commandGen = gen,
            isCurrentCommand = { playbackCommandGen.get() == gen },
        )
    }

    override suspend fun playRadioStation(station: DesktopRadioStation) {
        val gen = playbackCommandGen.incrementAndGet()
        activeContextUri.set(null)
        pendingPlayGen.set(gen)
        val baseTrack = station.toAudioTrack()
        val track = if (station.hls && baseTrack.mimeType.isNullOrBlank()) baseTrack.copy(mimeType = HLS_MIME_TYPE) else baseTrack
        _playback.value = buildOptimisticBufferingState(_playback.value, track, listOf(track), 0)
        slimBridge.deactivateAndPause(force = true)
        if (playbackCommandGen.get() != gen) return
        lyricsController.clearToIdle()
        abLoopController.clear()
        localPlayTracker.onExplicitPlayStarting(track)?.let(::recordLocalPlayAsync)
        pendingPlayGen.compareAndSet(gen, 0L)
        audioEngine.setQueue(listOf(track), startIndex = 0, play = true)
    }

    override suspend fun togglePlayPause() {
        val action = if (_playback.value.isPlaying) ReveraJamMessageTypes.CMD_PAUSE else ReveraJamMessageTypes.CMD_RESUME
        if (jamCoordinator.trySendGuestCommand(action)) return
        if (_playback.value.isPlaying || _playback.value.isBuffering) {
            playbackCommandGen.incrementAndGet()
            pendingPlayGen.set(0L)
            if (_playback.value.isBuffering) _playback.value = _playback.value.copy(isPlaying = false, isBuffering = false)
        }
        directTransport.togglePlayPause()
    }

    override suspend fun pause() {
        if (!jamCoordinator.trySendGuestCommand(ReveraJamMessageTypes.CMD_PAUSE)) {
            playbackCommandGen.incrementAndGet()
            pendingPlayGen.set(0L)
            if (_playback.value.isBuffering) _playback.value = _playback.value.copy(isPlaying = false, isBuffering = false)
            directTransport.pause()
        }
    }

    override suspend fun resume() {
        if (!jamCoordinator.trySendGuestCommand(ReveraJamMessageTypes.CMD_RESUME)) directTransport.resume()
    }

    override suspend fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        abLoopController.onManualSeek(clamped)
        seekInternal(clamped)
    }

    private suspend fun seekInternal(positionMs: Long) {
        if (!jamCoordinator.trySendGuestCommand(ReveraJamMessageTypes.CMD_SEEK, positionMs = positionMs)) directTransport.seekTo(positionMs)
    }

    override suspend fun next() {
        if (!jamCoordinator.trySendGuestCommand(ReveraJamMessageTypes.CMD_NEXT)) {
            playbackCommandGen.incrementAndGet(); pendingPlayGen.set(0L); directTransport.next()
        }
    }

    override suspend fun previous() {
        if (!jamCoordinator.trySendGuestCommand(ReveraJamMessageTypes.CMD_PREVIOUS)) {
            playbackCommandGen.incrementAndGet(); pendingPlayGen.set(0L); directTransport.previous()
        }
    }

    override suspend fun setVolume(volume: Float) {
        val (nextV, nextM) = volumeState.setVolume(volume)
        _playback.update { it.copy(volume = nextV, muted = nextM) }
        audioEngine.setVolume(nextV)
        if (audioEngine.state.value.muted != nextM) audioEngine.setMuted(nextM)
        slimBridge.onLocalVolumeChanged(nextV, nextM)
    }

    override suspend fun setMuted(muted: Boolean) {
        val (nextV, nextM) = volumeState.setMuted(muted)
        _playback.update { it.copy(volume = nextV, muted = nextM) }
        if (audioEngine.state.value.volume != nextV) audioEngine.setVolume(nextV)
        audioEngine.setMuted(nextM)
        slimBridge.onLocalMutedChanged(nextV, nextM)
    }

    override suspend fun setShuffle(enabled: Boolean) = directTransport.setShuffle(enabled)

    override suspend fun setRepeat(mode: Repeat) = directTransport.setRepeat(mode)

    override suspend fun enqueue(track: DesktopAudioTrack, playNext: Boolean) {
        if (!jamCoordinator.trySendGuestCommand(ReveraJamMessageTypes.CMD_ENQUEUE, track = track)) {
            directTransport.enqueue(track, playNext)
        }
    }

    override suspend fun skipToQueueIndex(index: Int) { playbackCommandGen.incrementAndGet(); pendingPlayGen.set(0L); audioEngine.skipToIndex(index) }
    override suspend fun moveQueueItem(fromIndex: Int, toIndex: Int) = audioEngine.moveInQueue(fromIndex, toIndex)
    override suspend fun removeQueueItem(index: Int) = audioEngine.removeFromQueue(index)
    override suspend fun clearQueue() { playbackCommandGen.incrementAndGet(); pendingPlayGen.set(0L); audioEngine.clearQueue() }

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
                val curGen = playbackCommandGen.get()
                val waitingForPlayStart = curGen > 0L && pendingPlayGen.get() == curGen
                if (!slimBridge.isUsingRemote && !waitingForPlayStart) {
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
        if (usingRemote) pendingPlayGen.set(0L)
        val synced = volumeState.applyTo(state)
        _playback.value = synced
        jamCoordinator.onPlaybackObserved(synced)
        autoplaySession?.onPlaybackObserved(synced)
        if (updateOs) {
            DesktopPlaybackAdapters.toOsMediaMetadata(
                state = synced,
                usingRemoteSpotify = usingRemote,
                canAutoplay = settingsStore.current().autoplayEnabled && synced.currentTrack?.isLive != true,
            )?.let(os::updateMediaState)
        }
        lyricsController.onPlaybackStateChanged(synced)
        localPlayTracker.onPlaybackObserved(synced)?.let(::recordLocalPlayAsync)
        if (sleepTimer.onPlaybackObserved(synced)) {
            pause()
            return
        }
        val loopSeekMs = abLoopController.onPlaybackObserved(synced.currentTrack?.uri, synced.positionMs, synced.isPlaying)
        if (loopSeekMs != null) seekInternal(loopSeekMs)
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
        expectedCommandGen: Long,
    ) {
        if (playbackCommandGen.get() != expectedCommandGen) return
        val cleanQueue = buildCleanNativeFallbackQueue(track, upcomingQueue, ::enrichTrackWithDownload)
        val clampedPos = resumePositionMs.coerceAtLeast(0L)
        autoplaySession?.resetForContext(activeContextUri.get(), cleanQueue, 0)
        if (playbackCommandGen.get() != expectedCommandGen) return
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
