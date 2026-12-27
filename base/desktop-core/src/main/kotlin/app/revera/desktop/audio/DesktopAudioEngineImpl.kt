/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.api.Repeat
import app.revera.desktop.contracts.DesktopAudioEngine
import app.revera.desktop.contracts.DesktopAudioStats
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
import app.revera.desktop.runtime.DesktopPlaybackAdapters
import kotlinx.coroutines.CoroutineScope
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
    private val streamResolver: suspend (DesktopAudioTrack, Boolean) -> DesktopAudioTrack = { track, _ -> track },
    private val sinkFactory: (Int, Int) -> AudioOutputSink = { sr, ch -> JavaSoundAudioSink(sr, ch) },
    private val debugMonitor: DesktopDebugMonitorImpl? = null,
    private val streamInvalidator: ((DesktopAudioTrack) -> Unit)? = null,
    private val librespotOpener: ((String) -> PcmAudioDecoder)? = null,
    autoplayProvider: (suspend (List<DesktopAudioTrack>, Set<String>) -> List<DesktopAudioTrack>)? = null,
) : DesktopAudioEngine {
    private val engineJob = SupervisorJob(scope.coroutineContext[Job])
    private val engineScope = CoroutineScope(scope.coroutineContext + engineJob)
    private val autoplayCoordinator = autoplayProvider?.let { DesktopEngineAutoplayCoordinator(engineScope, logger, it) }
    private val streamCache = DesktopStreamCache(paths.streamCacheDir)
    private val streamSource = StreamMediaSource(httpClient, streamCache, librespotOpener = librespotOpener)
    private val prefetcher = DesktopQueuePrefetcher(
        settingsStore = settingsStore,
        streamSource = streamSource,
        streamResolver = streamResolver,
        logger = logger,
        scope = engineScope,
        debugMonitor = debugMonitor,
    )
    private val dspChain = DesktopDspChain()
    private val crossfadeMixer = DesktopCrossfadeMixer()
    private val queueState = DesktopQueueState()
    private val controlMutex = Mutex()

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
    private val wakeSignal = Channel<Unit>(Channel.CONFLATED)

    @Volatile private var activeSink: AudioOutputSink? = null
    @Volatile private var volumeLevel: Float = 0.85f
    @Volatile private var mutedFlag: Boolean = false
    private var playbackJob: Job? = null

    private val loopHost = object : PlaybackLoopHost {
        override val isClosed: Boolean get() = closed.get()
        override val isPlayingWanted: AtomicBoolean get() = this@DesktopAudioEngineImpl.isPlayingWanted
        override val pendingSeekMs: AtomicLong get() = this@DesktopAudioEngineImpl.pendingSeekMs
        override val dspConfigVersion: AtomicLong get() = this@DesktopAudioEngineImpl.dspConfigVersion
        override val wakeSignal: Channel<Unit> get() = this@DesktopAudioEngineImpl.wakeSignal
        override fun currentDspConfig(): DesktopDspConfig = _dspConfig.value
        override fun currentVolume(): Float = volumeLevel
        override fun isMuted(): Boolean = mutedFlag
        override fun onActiveSinkChanged(sink: AudioOutputSink?) { activeSink = sink }

        override suspend fun openDeck(queueIndex: Int, track: DesktopAudioTrack): OpenPlaybackDeck {
            val openStartNs = System.nanoTime()
            val prefetched = prefetcher.consume(track.id)
            if (prefetched != null) {
                debugMonitor?.recordEvent(
                    kind = DesktopDebugEventKind.CACHE,
                    status = DesktopDebugEventStatus.CACHE_HIT,
                    source = prefetched.track.sourceExtensionId ?: prefetched.track.source.name,
                    summary = "Prefetch hit '${track.title}'",
                    detail = track.artist,
                    durationMs = 0L,
                    bytes = prefetched.cachedFile?.takeIf { it.isFile }?.length(),
                )
            }
            var resolved = prefetched?.track ?: streamResolver(track, false)
            val decoder = try {
                streamSource.openCancellable(resolved, cachedFile = prefetched?.cachedFile)
            } catch (e: IOException) {
                val msg = e.message.orEmpty()
                val isLibrespot = resolved.streamUrl?.startsWith(DesktopLibrespotService.URI_SCHEME) == true
                val isStaleHttp = msg.contains("HTTP 403") || msg.contains("HTTP 410") || msg.contains("HTTP 401")
                if (isLibrespot) {
                    logger.warn("DesktopAudioEngine", "librespot open failed for '${track.title}', falling back: $msg")
                    val fallbackTrack = streamResolver(
                        track.copy(
                            streamUrl = null,
                            dashManifest = null,
                            sourceExtensionId = DesktopPlaybackAdapters.CASCADE_FALLBACK_PROVIDER_ID,
                        ),
                        false,
                    )
                    if (!fallbackTrack.streamUrl.isNullOrBlank() &&
                        !fallbackTrack.streamUrl.startsWith(DesktopLibrespotService.URI_SCHEME)
                    ) {
                        resolved = fallbackTrack
                        streamSource.openCancellable(resolved, cachedFile = null)
                    } else {
                        throw e
                    }
                } else if (isStaleHttp && streamInvalidator != null && resolved.localPath.isNullOrBlank()) {
                    streamInvalidator.invoke(resolved)
                    val refreshed = streamResolver(track.copy(streamUrl = null, dashManifest = null), false)
                    if (!refreshed.streamUrl.isNullOrBlank() && refreshed.streamUrl != resolved.streamUrl) {
                        resolved = refreshed
                        streamSource.openCancellable(resolved, cachedFile = null)
                    } else {
                        throw e
                    }
                } else {
                    throw e
                }
            }
            if (prefetched == null) {
                debugMonitor?.recordEvent(
                    kind = DesktopDebugEventKind.CACHE,
                    status = DesktopDebugEventStatus.OK,
                    source = resolved.sourceExtensionId ?: resolved.source.name,
                    summary = "Opened stream '${track.title}'",
                    detail = "${resolved.codec ?: decoder.info.codec} · ${track.artist}",
                    durationMs = (System.nanoTime() - openStartNs) / 1_000_000L,
                )
            }
            val enriched = resolved.copy(
                durationMs = if (decoder.info.durationMs > 0L) decoder.info.durationMs else resolved.durationMs,
                codec = resolved.codec ?: decoder.info.codec,
                sampleRateHz = resolved.sampleRateHz ?: decoder.info.sampleRateHz,
                bitDepth = resolved.bitDepth ?: decoder.info.bitDepth,
                bitrateKbps = resolved.bitrateKbps ?: decoder.info.bitrateKbps.takeIf { it > 0 },
            )
            return OpenPlaybackDeck(queueIndex = queueIndex, track = enriched, decoder = decoder)
        }

        override fun createSink(sampleRateHz: Int, channels: Int): AudioOutputSink =
            sinkFactory(sampleRateHz, channels)

        override suspend fun peekCrossfadeTarget(): QueuedTrackTarget? = controlMutex.withLock {
            val nextIdx = queueState.peekNextIndexForTransition() ?: return@withLock null
            val track = queueState.queue.getOrNull(nextIdx) ?: return@withLock null
            QueuedTrackTarget(nextIdx, track)
        }

        override suspend fun onCrossfadePromoted(deck: OpenPlaybackDeck) {
            controlMutex.withLock {
                queueState.skipTo(deck.queueIndex)
                queueState.replaceAt(deck.queueIndex, deck.track)
                triggerPrefetchLocked()
                triggerAutoplayPrefillLocked()
            }
        }

        override suspend fun advanceToNextTrack(): QueuedTrackTarget? {
            val immediate = controlMutex.withLock {
                val nextIdx = queueState.nextIndex(manualSkip = false) ?: return@withLock null
                queueState.skipTo(nextIdx)
                queueState.queue.getOrNull(nextIdx)?.let { QueuedTrackTarget(nextIdx, it) }
            }
            if (immediate != null) return immediate
            return resolveEndOfQueueWithAutoplay(manualSkip = false)
        }

        override fun prefetchedCount(): Int = prefetcher.prefetchedCount()

        override fun publishPlaying(deck: OpenPlaybackDeck, stats: DesktopAudioStats, positionMs: Long) {
            _state.update {
                it.copy(
                    currentTrack = deck.track, isPlaying = isPlayingWanted.get(), isBuffering = false,
                    positionMs = positionMs, durationMs = deck.track.durationMs,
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
            if (!alreadyQueued) autoplayCoordinator?.onQueueChanged(initialQueueSize = 1)
            startAtIndexLocked(idx, positionMs.coerceAtLeast(0L), autoPlay = true)
        }
    }

    override suspend fun setQueue(tracks: List<DesktopAudioTrack>, startIndex: Int, play: Boolean) {
        if (closed.get()) return
        controlMutex.withLock {
            if (tracks.isEmpty()) {
                clearStateLocked()
                return
            }
            autoplayCoordinator?.onQueueChanged(initialQueueSize = tracks.size)
            val idx = queueState.setQueue(tracks, startIndex)
            startAtIndexLocked(idx, initialPositionMs = 0L, autoPlay = play)
        }
    }

    override suspend fun enqueue(tracks: List<DesktopAudioTrack>, playNext: Boolean) {
        if (closed.get() || tracks.isEmpty()) return
        controlMutex.withLock {
            val wasEmpty = queueState.queue.isEmpty()
            queueState.enqueue(tracks, playNext)
            _state.update {
                it.copy(
                    queue = queueState.queue,
                    queueIndex = queueState.currentIndex,
                    currentTrack = queueState.currentTrack,
                )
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
                _state.update {
                    it.copy(
                        queue = queueState.queue,
                        queueIndex = queueState.currentIndex,
                    )
                }
                triggerPrefetchLocked()
                triggerAutoplayPrefillLocked()
            }
        }
    }

    override suspend fun moveInQueue(fromIndex: Int, toIndex: Int) {
        if (closed.get()) return
        controlMutex.withLock {
            if (queueState.move(fromIndex, toIndex)) {
                _state.update {
                    it.copy(
                        queue = queueState.queue,
                        queueIndex = queueState.currentIndex,
                    )
                }
                triggerPrefetchLocked()
                triggerAutoplayPrefillLocked()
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
            activeSink?.pause()
            _state.update { it.copy(isPlaying = false) }
            wakeSignal.trySend(Unit)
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
            val duration = _state.value.durationMs
            val clamped = if (duration > 0L) positionMs.coerceIn(0L, duration) else positionMs.coerceAtLeast(0L)
            if (playbackJob?.isActive != true) {
                startAtIndexLocked(currentIdx, initialPositionMs = clamped, autoPlay = isPlayingWanted.get())
                return
            }
            pendingSeekMs.set(clamped)
            _state.update { it.copy(positionMs = clamped) }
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
        val autoplayTarget = resolveEndOfQueueWithAutoplay(manualSkip = true) ?: return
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
            triggerAutoplayPrefillLocked()
        }
    }

    override suspend fun setRepeat(mode: Repeat) {
        controlMutex.withLock {
            queueState.repeat = mode
            _state.update { it.copy(repeat = mode) }
            triggerAutoplayPrefillLocked()
        }
    }

    override fun updateDsp(config: DesktopDspConfig) {
        _dspConfig.value = config
        dspConfigVersion.incrementAndGet()
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            isPlayingWanted.set(false)
            playbackJob?.cancel()
            playbackJob = null
            wakeSignal.close()
            autoplayCoordinator?.close()
            prefetcher.close()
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
        pendingSeekMs.set(DesktopPlaybackLoop.NO_SEEK)
        playbackJob?.cancel()
        playbackJob = null
        wakeSignal.trySend(Unit)
        queueState.clear()
        autoplayCoordinator?.onQueueChanged()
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
        prefetcher.prefetchUpcoming(
            queue = queueState.queue,
            currentIndex = queueState.currentIndex,
            shuffleOrder = queueState.shuffleOrder,
        )
    }

    private fun triggerAutoplayPrefillLocked() {
        val coord = autoplayCoordinator ?: return
        val current = queueState.currentTrack ?: return
        coord.maybePrefill(
            currentTrack = current,
            currentIndex = queueState.currentIndex,
            remainingUpcoming = queueState.remainingUpcomingCount(),
            repeat = queueState.repeat,
            autoplayEnabled = settingsStore.current().autoplayEnabled,
            queueSnapshot = queueState.queue,
        ) { expectedGen, fetched ->
            controlMutex.withLock { appendAutoplayTracksLocked(expectedGen, fetched) }
        }
    }

    private fun appendAutoplayTracksLocked(expectedGen: Long, fetched: List<DesktopAudioTrack>): Boolean {
        val coord = autoplayCoordinator ?: return false
        if (closed.get() || coord.currentGeneration() != expectedGen || queueState.repeat != Repeat.OFF) return false
        if (!settingsStore.current().autoplayEnabled) return false
        val fresh = DesktopEngineAutoplayCoordinator.filterFresh(fetched, queueState.queue)
        if (fresh.isEmpty()) return false
        queueState.appendAutoplay(fresh) ?: return false
        _state.update { it.copy(queue = queueState.queue, queueIndex = queueState.currentIndex) }
        triggerPrefetchLocked()
        return true
    }

    private suspend fun resolveEndOfQueueWithAutoplay(manualSkip: Boolean): QueuedTrackTarget? {
        val coord = autoplayCoordinator ?: return null
        val (current, curIdx, expectedGen, snapshot) = controlMutex.withLock {
            if (closed.get() || queueState.repeat != Repeat.OFF || !settingsStore.current().autoplayEnabled) {
                return null
            }
            val track = queueState.currentTrack?.takeUnless { it.isLive } ?: return null
            AutoplaySeedRequest(track, queueState.currentIndex, coord.currentGeneration(), queueState.queue)
        }
        val fetched = coord.awaitOrFetch(current, curIdx, expectedGen, snapshot)
        return controlMutex.withLock {
            if (closed.get() || coord.currentGeneration() != expectedGen) return@withLock null
            if (fetched.isNotEmpty()) appendAutoplayTracksLocked(expectedGen, fetched)
            val nextIdx = queueState.nextIndex(manualSkip = manualSkip) ?: return@withLock null
            queueState.skipTo(nextIdx)
            queueState.queue.getOrNull(nextIdx)?.let { QueuedTrackTarget(nextIdx, it) }
        }
    }

    private data class AutoplaySeedRequest(
        val currentTrack: DesktopAudioTrack,
        val currentIndex: Int,
        val expectedGen: Long,
        val snapshot: List<DesktopAudioTrack>,
    )

    private fun startAtIndexLocked(index: Int, initialPositionMs: Long, autoPlay: Boolean) {
        val track = queueState.queue.getOrNull(index) ?: return
        val previousJob = playbackJob
        previousJob?.cancel()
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
        triggerPrefetchLocked()
        triggerAutoplayPrefillLocked()
        playbackJob = engineScope.launch(audioDispatcher) {
            previousJob?.join()
            playbackLoop.run(index, track, initialPositionMs)
        }
    }

    companion object {
        private const val PREVIOUS_RESTART_THRESHOLD_MS: Long = 3_000L
    }
}
