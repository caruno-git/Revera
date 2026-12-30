/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.api.Repeat
import app.revera.desktop.contracts.DesktopAudioEngine
import app.revera.desktop.contracts.DesktopAudioStats
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.runtime.DesktopAutoplaySessionState
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Desktop playback engine implementing [DesktopAudioEngine] with dedicated audio loop,
 * pure-Kotlin Float32 DSP chain, equal-power/AutoMix crossfade, and multi-track prefetcher.
 */
class DesktopAudioEngineImpl(
    paths: DesktopPaths,
    private val settingsStore: DesktopSettingsStore,
    private val logger: DesktopLogger,
    scope: CoroutineScope,
    httpClient: OkHttpClient,
    streamResolver: suspend (DesktopAudioTrack, Boolean) -> DesktopAudioTrack = { track, _ -> track },
    private val sinkFactory: (Int, Int) -> AudioOutputSink = { sr, ch -> JavaSoundAudioSink(sr, ch) },
    debugMonitor: DesktopDebugMonitorImpl? = null,
    streamInvalidator: ((DesktopAudioTrack) -> Unit)? = null,
    librespotOpener: ((String) -> PcmAudioDecoder)? = null,
    autoplayProvider: (suspend (List<DesktopAudioTrack>, Set<String>) -> List<DesktopAudioTrack>)? = null,
    autoplaySession: DesktopAutoplaySessionState? = null,
    prefetchStartDelayMs: Long = DesktopQueuePrefetcher.ENGINE_STEADY_DELAY_MS,
    prefetchRapidSkipDelayMs: Long = DesktopQueuePrefetcher.ENGINE_RAPID_SKIP_DELAY_MS,
) : DesktopAudioEngine {
    private val engineJob = SupervisorJob(scope.coroutineContext[Job])
    private val engineScope = CoroutineScope(scope.coroutineContext + engineJob)
    private val streamCache = DesktopStreamCache(paths.streamCacheDir)
    private val streamSource = StreamMediaSource(httpClient, streamCache, librespotOpener = librespotOpener)
    private val prefetcher = DesktopQueuePrefetcher(
        settingsStore, streamSource, streamResolver, logger, engineScope,
        debugMonitor = debugMonitor, sequential = true,
        startDelayMs = prefetchStartDelayMs, rapidSkipDelayMs = prefetchRapidSkipDelayMs,
    )
    private val deckOpener = DesktopEngineDeckOpener(
        prefetcher, streamSource, streamResolver, streamInvalidator, debugMonitor, logger,
    )
    private val dspChain = DesktopDspChain()
    private val crossfadeMixer = DesktopCrossfadeMixer()
    private val queueState = DesktopQueueState()
    private val controlMutex = Mutex()
    private val playbackLoopMutex = Mutex()

    private val audioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "revera-audio-engine").apply {
            isDaemon = true
            priority = (Thread.MAX_PRIORITY - 1).coerceAtLeast(Thread.NORM_PRIORITY)
        }
    }
    private val audioDispatcher = audioExecutor.asCoroutineDispatcher()

    private val _dspConfig = MutableStateFlow(settingsStore.current().dsp.toDspConfig())
    override val dspConfig: StateFlow<DesktopDspConfig> = _dspConfig.asStateFlow()

    private val _state = MutableStateFlow(DesktopPlaybackState())
    override val state: StateFlow<DesktopPlaybackState> = _state.asStateFlow()

    private val closed = AtomicBoolean(false)
    private val isPlayingWanted = AtomicBoolean(false)
    private val pendingSeekMs = AtomicLong(DesktopPlaybackLoop.NO_SEEK)
    private val dspConfigVersion = AtomicLong(0L)
    private val playbackGeneration = AtomicLong(0L)
    private val currentTrackPlayingGen = AtomicLong(0L)
    private val wakeSignal = Channel<Unit>(Channel.CONFLATED)

    @Volatile private var activeSink: AudioOutputSink? = null
    @Volatile private var activePrimaryDecoder: PcmAudioDecoder? = null
    @Volatile private var activeSecondaryDecoder: PcmAudioDecoder? = null
    @Volatile private var volumeLevel: Float = 0.85f
    @Volatile private var mutedFlag: Boolean = false
    @Volatile private var syncRateMultiplier: Float = 1.0f
    @Volatile private var autoplaySuppressed: Boolean = false
    private var playbackJob: Job? = null

    private val autoplayBridge = DesktopEngineAutoplayBridge(
        controlMutex = controlMutex,
        queueState = queueState,
        settingsStore = settingsStore,
        coordinator = autoplayProvider?.let {
            DesktopEngineAutoplayCoordinator(engineScope, logger, it, autoplaySession) {
                (settingsStore.current().prefetchDepth + 1).coerceIn(2, 4)
            }
        },
        isClosed = { closed.get() },
        isAutoplaySuppressed = { autoplaySuppressed },
        onQueueAppendedLocked = {
            _state.update { it.copy(queue = queueState.queue, queueIndex = queueState.currentIndex) }
            triggerPrefetchLocked()
        },
    )

    private val loopHost = object : PlaybackLoopHost {
        override val isClosed: Boolean get() = closed.get()
        override val isPlayingWanted: AtomicBoolean get() = this@DesktopAudioEngineImpl.isPlayingWanted
        override val pendingSeekMs: AtomicLong get() = this@DesktopAudioEngineImpl.pendingSeekMs
        override val dspConfigVersion: AtomicLong get() = this@DesktopAudioEngineImpl.dspConfigVersion
        override val wakeSignal: Channel<Unit> get() = this@DesktopAudioEngineImpl.wakeSignal
        override fun currentDspConfig(): DesktopDspConfig = _dspConfig.value
        override fun currentVolume(): Float = volumeLevel
        override fun isMuted(): Boolean = mutedFlag
        override fun isGenerationActive(generation: Long): Boolean =
            !closed.get() && playbackGeneration.get() == generation
        override fun onActiveSinkChanged(sink: AudioOutputSink?) { activeSink = sink }
        override fun onActiveDecodersChanged(primary: PcmAudioDecoder?, secondary: PcmAudioDecoder?) {
            activePrimaryDecoder = primary
            activeSecondaryDecoder = secondary
        }

        override suspend fun openDeck(queueIndex: Int, track: DesktopAudioTrack): OpenPlaybackDeck =
            deckOpener.openDeck(queueIndex, track)

        override fun openDeckAsync(
            generation: Long,
            queueIndex: Int,
            track: DesktopAudioTrack,
        ): PendingDeckOpen {
            val handle = PendingDeckOpen()
            handle.attach(
                engineScope.launch(Dispatchers.IO) {
                    if (!isGenerationActive(generation)) return@launch
                    try {
                        val deck = deckOpener.openDeck(queueIndex, track)
                        if (!isGenerationActive(generation)) {
                            runCatching { deck.decoder.close() }
                        } else {
                            handle.publish(deck)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.warn(TAG, "Crossfade deck open failed: ${e.message}")
                    }
                },
            )
            return handle
        }

        override fun createSink(sampleRateHz: Int, channels: Int): AudioOutputSink =
            sinkFactory(sampleRateHz, channels)

        override suspend fun peekCrossfadeTarget(): QueuedTrackTarget? = controlMutex.withLock {
            val nextIdx = queueState.peekNextIndexForTransition() ?: return@withLock null
            val track = queueState.queue.getOrNull(nextIdx) ?: return@withLock null
            QueuedTrackTarget(nextIdx, track)
        }

        override suspend fun onCrossfadePromoted(deck: OpenPlaybackDeck, alreadyPlaying: Boolean) {
            controlMutex.withLock {
                queueState.skipTo(deck.queueIndex)
                queueState.replaceAt(deck.queueIndex, deck.track)
                if (alreadyPlaying) {
                    currentTrackPlayingGen.set(playbackGeneration.get())
                    triggerPrefetchLocked()
                    autoplayBridge.triggerPrefillLocked()
                }
            }
        }

        override fun onTrackPlaybackStarted(generation: Long, deck: OpenPlaybackDeck) {
            engineScope.launch {
                controlMutex.withLock {
                    if (!isGenerationActive(generation) || !isPlayingWanted.get()) return@withLock
                    currentTrackPlayingGen.set(generation)
                    triggerPrefetchLocked()
                    autoplayBridge.triggerPrefillLocked()
                }
            }
        }

        override suspend fun advanceToNextTrack(): QueuedTrackTarget? {
            val immediate = controlMutex.withLock {
                val nextIdx = queueState.nextIndex(manualSkip = false) ?: return@withLock null
                queueState.skipTo(nextIdx)
                queueState.queue.getOrNull(nextIdx)?.let { QueuedTrackTarget(nextIdx, it) }
            }
            if (immediate != null) return immediate
            return autoplayBridge.resolveEndOfQueue(manualSkip = false)
        }

        override fun prefetchedCount(): Int = prefetcher.prefetchedCount()

        override fun publishPlaying(deck: OpenPlaybackDeck, stats: DesktopAudioStats, positionMs: Long) {
            val pendingSeek = pendingSeekMs.get()
            val effectivePos = if (pendingSeek >= 0L) pendingSeek else positionMs
            _state.update {
                it.copy(
                    currentTrack = deck.track, isPlaying = isPlayingWanted.get(), isBuffering = false,
                    positionMs = effectivePos, durationMs = deck.track.durationMs,
                    queueIndex = deck.queueIndex, error = null, stats = stats,
                )
            }
        }

        override fun publishTrackEnded(finalPositionMs: Long) {
            _state.update { it.copy(isPlaying = false, isBuffering = false, positionMs = finalPositionMs) }
        }

        override fun publishError(message: String) {
            _state.update { it.copy(isPlaying = false, isBuffering = false, error = message) }
        }
    }

    private val playbackLoop = DesktopPlaybackLoop(
        host = loopHost,
        dspChain = dspChain,
        crossfadeMixer = crossfadeMixer,
        logger = logger,
        syncRateMultiplierProvider = { syncRateMultiplier },
    )

    init {
        paths.ensureDirectories()
        dspChain.updateConfig(_dspConfig.value)
    }

    override suspend fun playTrack(track: DesktopAudioTrack, positionMs: Long) {
        if (closed.get()) return
        controlMutex.withLock {
            prefetcher.consume(track.id)
            val alreadyQueued = queueState.queue.any { it.id == track.id }
            val idx = queueState.selectOrReplaceWithTrack(track)
            if (!alreadyQueued) autoplayBridge.onQueueChanged(initialQueueSize = 1)
            startAtIndexLocked(idx, positionMs.coerceAtLeast(0L), autoPlay = true)
        }
    }

    override suspend fun setQueue(tracks: List<DesktopAudioTrack>, startIndex: Int, play: Boolean) =
        setQueue(tracks, startIndex, play, initialPositionMs = 0L)

    override suspend fun setQueue(tracks: List<DesktopAudioTrack>, startIndex: Int, play: Boolean, initialPositionMs: Long) {
        if (closed.get()) return
        controlMutex.withLock {
            if (tracks.isEmpty()) {
                clearStateLocked()
                return
            }
            autoplayBridge.onQueueChanged(initialQueueSize = tracks.size)
            val idx = queueState.setQueue(tracks, startIndex)
            startAtIndexLocked(idx, initialPositionMs = initialPositionMs.coerceAtLeast(0L), autoPlay = play)
        }
    }

    override suspend fun enqueue(tracks: List<DesktopAudioTrack>, playNext: Boolean) {
        if (closed.get() || tracks.isEmpty()) return
        controlMutex.withLock {
            val wasEmpty = queueState.queue.isEmpty()
            queueState.enqueue(tracks, playNext)
            _state.update {
                it.copy(queue = queueState.queue, queueIndex = queueState.currentIndex, currentTrack = queueState.currentTrack)
            }
            triggerPrefetchLocked()
            if (wasEmpty && queueState.currentIndex >= 0) {
                startAtIndexLocked(queueState.currentIndex, initialPositionMs = 0L, autoPlay = false)
            }
        }
    }

    override suspend fun removeFromQueue(index: Int) {
        if (closed.get()) return
        controlMutex.withLock {
            val removedCurrent = queueState.removeAt(index)
            if (queueState.queue.isEmpty()) {
                clearStateLocked()
                return
            }
            if (removedCurrent) {
                startAtIndexLocked(queueState.currentIndex, initialPositionMs = 0L, autoPlay = isPlayingWanted.get())
            } else {
                _state.update { it.copy(queue = queueState.queue, queueIndex = queueState.currentIndex) }
                triggerPrefetchLocked()
                autoplayBridge.triggerPrefillLocked()
            }
        }
    }

    override suspend fun moveInQueue(fromIndex: Int, toIndex: Int) {
        if (closed.get()) return
        controlMutex.withLock {
            if (queueState.move(fromIndex, toIndex)) {
                _state.update { it.copy(queue = queueState.queue, queueIndex = queueState.currentIndex) }
                triggerPrefetchLocked()
                autoplayBridge.triggerPrefillLocked()
            }
        }
    }

    override suspend fun clearQueue() {
        if (closed.get()) return
        controlMutex.withLock {
            clearStateLocked()
        }
    }

    override suspend fun skipToIndex(index: Int) {
        if (closed.get()) return
        controlMutex.withLock {
            if (queueState.skipTo(index)) {
                startAtIndexLocked(index, initialPositionMs = 0L, autoPlay = true)
            }
        }
    }

    override suspend fun pause() {
        if (closed.get()) return
        controlMutex.withLock {
            isPlayingWanted.set(false)
            prefetcher.cancelExcept(null)
            val sink = activeSink
            if (sink != null) {
                runCatching { sink.pause() }
                _state.update { it.copy(isPlaying = false) }
                wakeSignal.trySend(Unit)
            } else {
                // Cancel in-flight network openDeck immediately so slow buffering cannot start audio later.
                playbackGeneration.incrementAndGet()
                playbackJob?.cancel()
                playbackJob = null
                silenceAndInterruptActivePlayback()
                _state.update { it.copy(isPlaying = false, isBuffering = false) }
                wakeSignal.trySend(Unit)
            }
        }
    }

    override suspend fun resume() {
        if (closed.get()) return
        controlMutex.withLock {
            val currentIdx = queueState.currentIndex
            if (currentIdx < 0) return
            if (playbackJob?.isActive != true) {
                val dur = _state.value.durationMs
                val startPos = if (dur > 0L && _state.value.positionMs >= dur) 0L else _state.value.positionMs
                startAtIndexLocked(currentIdx, initialPositionMs = startPos, autoPlay = true)
                return
            }
            isPlayingWanted.set(true)
            activeSink?.start()
            _state.update { it.copy(isPlaying = true) }
            triggerPrefetchLocked()
            wakeSignal.trySend(Unit)
        }
    }

    override suspend fun togglePlayPause() {
        if (_state.value.isPlaying) pause() else resume()
    }

    override suspend fun seekTo(positionMs: Long) {
        if (closed.get()) return
        controlMutex.withLock {
            val currentIdx = queueState.currentIndex
            if (currentIdx < 0) return
            val activeTrack = queueState.currentTrack
            if (activeTrack?.isLive == true) return
            val duration = _state.value.durationMs.takeIf { it > 0L } ?: (activeTrack?.durationMs ?: 0L)
            val clamped = if (duration > 0L) positionMs.coerceIn(0L, duration) else positionMs.coerceAtLeast(0L)
            if (playbackJob?.isActive != true) {
                startAtIndexLocked(currentIdx, initialPositionMs = clamped, autoPlay = isPlayingWanted.get())
                return
            }
            pendingSeekMs.set(clamped)
            _state.update { it.copy(positionMs = clamped) }
            if (isPlayingWanted.get()) {
                runCatching { activeSink?.flush() }
            }
            wakeSignal.trySend(Unit)
        }
    }

    override suspend fun next() {
        if (closed.get()) return
        val started = controlMutex.withLock {
            val target = queueState.nextIndex(manualSkip = true) ?: return@withLock false
            queueState.skipTo(target)
            startAtIndexLocked(target, initialPositionMs = 0L, autoPlay = true)
            true
        }
        if (started) return
        val autoplayTarget = autoplayBridge.resolveEndOfQueue(manualSkip = true) ?: return
        controlMutex.withLock {
            if (queueState.queue.getOrNull(autoplayTarget.queueIndex)?.id == autoplayTarget.track.id) {
                startAtIndexLocked(autoplayTarget.queueIndex, initialPositionMs = 0L, autoPlay = true)
            }
        }
    }

    override suspend fun previous() {
        if (closed.get()) return
        controlMutex.withLock {
            val currentIdx = queueState.currentIndex
            if (currentIdx < 0) return
            if (_state.value.positionMs > PREVIOUS_RESTART_THRESHOLD_MS) {
                if (playbackJob?.isActive == true) {
                    pendingSeekMs.set(0L)
                    _state.update { it.copy(positionMs = 0L) }
                    if (isPlayingWanted.get()) {
                        runCatching { activeSink?.flush() }
                    }
                    wakeSignal.trySend(Unit)
                } else {
                    startAtIndexLocked(currentIdx, initialPositionMs = 0L, autoPlay = true)
                }
                return
            }
            val target = queueState.previousIndex() ?: currentIdx
            queueState.skipTo(target)
            startAtIndexLocked(target, initialPositionMs = 0L, autoPlay = true)
        }
    }

    override suspend fun setVolume(volume: Float) {
        if (!volume.isFinite()) return
        val clamped = volume.coerceIn(0f, 1f)
        volumeLevel = clamped
        activeSink?.setVolume(clamped, mutedFlag)
        _state.update { it.copy(volume = clamped) }
    }

    override suspend fun setMuted(muted: Boolean) {
        mutedFlag = muted
        activeSink?.setVolume(volumeLevel, muted)
        _state.update { it.copy(muted = muted) }
    }

    override suspend fun setShuffle(enabled: Boolean) {
        controlMutex.withLock {
            queueState.setShuffle(enabled)
            _state.update { it.copy(shuffle = enabled) }
            triggerPrefetchLocked()
            autoplayBridge.triggerPrefillLocked()
        }
    }

    override suspend fun setRepeat(mode: Repeat) {
        controlMutex.withLock {
            queueState.repeat = mode
            _state.update { it.copy(repeat = mode) }
            autoplayBridge.triggerPrefillLocked()
        }
    }

    override fun updateDsp(config: DesktopDspConfig) {
        _dspConfig.value = config
        dspConfigVersion.incrementAndGet()
    }

    override fun setSyncRateMultiplier(multiplier: Float) {
        syncRateMultiplier = if (multiplier.isFinite()) multiplier.coerceIn(0.95f, 1.05f) else 1.0f
    }

    override fun setAutoplaySuppressed(suppressed: Boolean) {
        autoplaySuppressed = suppressed
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            isPlayingWanted.set(false)
            playbackGeneration.incrementAndGet()
            playbackJob?.cancel()
            playbackJob = null
            wakeSignal.close()
            autoplayBridge.close()
            prefetcher.close()
            silenceAndInterruptActivePlayback(asyncCloseDecoders = false)
            engineJob.cancel()
            try {
                activeSink?.close()
            } catch (_: IOException) {
                // Best-effort close on engine shutdown.
            }
            activeSink = null
            engineJob.invokeOnCompletion {
                audioExecutor.shutdownNow()
            }
        }
    }

    private fun clearStateLocked() {
        isPlayingWanted.set(false)
        playbackGeneration.incrementAndGet()
        pendingSeekMs.set(DesktopPlaybackLoop.NO_SEEK)
        playbackJob?.cancel()
        playbackJob = null
        silenceAndInterruptActivePlayback()
        wakeSignal.trySend(Unit)
        queueState.clear()
        autoplayBridge.onQueueChanged()
        prefetcher.clear()
        _state.update {
            it.copy(
                currentTrack = null, isPlaying = false, isBuffering = false,
                positionMs = 0L, durationMs = 0L, queue = emptyList(),
                queueIndex = -1, error = null, stats = DesktopAudioStats(),
            )
        }
    }

    private fun triggerPrefetchLocked() {
        if (isPlayingWanted.get() && currentTrackPlayingGen.get() == playbackGeneration.get()) {
            prefetcher.prefetchUpcoming(queueState.queue, queueState.currentIndex, queueState.shuffleOrder)
        } else {
            prefetcher.cancelExcept(queueState.currentTrack?.id)
        }
    }

    private fun silenceAndInterruptActivePlayback(asyncCloseDecoders: Boolean = true) {
        activeSink?.let { sink ->
            runCatching { sink.pause() }
            runCatching { sink.flush() }
        }
        val decA = activePrimaryDecoder
        val decB = activeSecondaryDecoder
        activePrimaryDecoder = null
        activeSecondaryDecoder = null
        if (decA != null || decB != null) {
            if (asyncCloseDecoders) {
                engineScope.launch(Dispatchers.IO) {
                    runCatching { decA?.close() }
                    runCatching { decB?.close() }
                }
            } else {
                runCatching { decA?.close() }
                runCatching { decB?.close() }
            }
        }
    }

    private fun startAtIndexLocked(index: Int, initialPositionMs: Long, autoPlay: Boolean) {
        val track = queueState.queue.getOrNull(index) ?: return
        val generation = playbackGeneration.incrementAndGet()
        currentTrackPlayingGen.set(0L)
        val previousJob = playbackJob
        previousJob?.cancel()
        silenceAndInterruptActivePlayback()
        pendingSeekMs.set(DesktopPlaybackLoop.NO_SEEK)
        isPlayingWanted.set(autoPlay)
        wakeSignal.trySend(Unit)
        _state.update {
            it.copy(
                currentTrack = track, isPlaying = autoPlay, isBuffering = true,
                positionMs = initialPositionMs, durationMs = track.durationMs,
                queue = queueState.queue, queueIndex = index, error = null,
            )
        }
        // Never compete with the active track's resolution/download: cancel unrelated prefetch jobs
        // immediately (keeping only track.id if already in-flight) and start lookahead once playing.
        prefetcher.cancelExcept(track.id)
        playbackJob = engineScope.launch(audioDispatcher) {
            playbackLoopMutex.withLock {
                if (!loopHost.isGenerationActive(generation)) return@withLock
                playbackLoop.run(generation, index, track, initialPositionMs)
            }
        }
    }

    companion object {
        private const val TAG = "DesktopAudioEngine"
        private const val PREVIOUS_RESTART_THRESHOLD_MS: Long = 3_000L
    }
}
