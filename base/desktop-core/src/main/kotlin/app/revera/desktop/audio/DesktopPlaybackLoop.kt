/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.automix.MixPlan
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.yield
import java.io.Closeable
import java.io.IOException
import kotlin.math.abs

/**
 * Single-threaded audio playback loop executing on the dedicated audio worker:
 * decode -> equal-power/AutoMix crossfade -> DSP chain -> output sink.
 */
internal class DesktopPlaybackLoop(
    private val host: PlaybackLoopHost,
    private val dspChain: DesktopDspChain,
    private val crossfadeMixer: DesktopCrossfadeMixer,
    private val logger: DesktopLogger,
    private val syncRateMultiplierProvider: () -> Float = { 1.0f },
) {
    private val dspOut = MutableDspOutput()

    suspend fun run(
        generation: Long,
        startIndex: Int,
        startTrack: DesktopAudioTrack,
        initialPositionMs: Long,
    ) {
        val state = LoopState(generation)
        try {
            if (!host.isGenerationActive(generation)) return
            val initialDeck = host.openDeck(startIndex, startTrack)
            if (!host.isGenerationActive(generation)) {
                closeQuietly(initialDeck.decoder)
                return
            }
            state.deckA = initialDeck
            host.onActiveDecodersChanged(initialDeck.decoder, null)
            val queuedInitialSeek = host.pendingSeekMs.getAndSet(NO_SEEK)
            val requestedInitialMs = if (queuedInitialSeek >= 0L) queuedInitialSeek else initialPositionMs
            val startPosMs = applyInitialSeek(state, initialDeck, requestedInitialMs)
            state.initializeFromDeck(initialDeck, startPosMs)
            publishSnapshot(state, initialDeck, startPosMs, automixActive = false, automixNote = null)

            while (!host.isClosed && host.isGenerationActive(generation)) {
                val currentDeckA = state.deckA ?: break
                syncDspAndRate(state, currentDeckA)
                handlePendingSeek(state, currentDeckA)

                if (!host.isPlayingWanted.get()) {
                    if (!state.sinkPaused) {
                        state.sink?.pause()
                        state.sinkPaused = true
                    }
                    host.wakeSignal.receive()
                    continue
                }
                if (state.sinkPaused) {
                    state.sink?.start()
                    state.sinkPaused = false
                }
                if (state.eofAfterSeek) {
                    state.eofAfterSeek = false
                    if (advanceToNextDeck(state, currentDeckA)) {
                        yield()
                        continue
                    }
                    break
                }

                maybeStartCrossfade(state, currentDeckA)
                pollPendingCrossfade(state, currentDeckA)

                val framesA = currentDeckA.decoder.readFrames(state.readBufA, CHUNK_FRAMES)
                if (!host.isGenerationActive(generation)) break
                if (host.pendingSeekMs.get() >= 0L) continue
                val currentDeckB = state.deckB
                if (currentDeckB != null) {
                    if (stepCrossfade(state, currentDeckA, currentDeckB, framesA)) {
                        yield()
                        continue
                    }
                } else if (framesA <= 0) {
                    if (advanceToNextDeck(state, currentDeckA)) {
                        yield()
                        continue
                    }
                    break
                } else {
                    processSingleDeckFrames(state, framesA)
                    if (state.playbackStartedNotifiedForDeck !== currentDeckA) {
                        state.playbackStartedNotifiedForDeck = currentDeckA
                        host.onTrackPlaybackStarted(state.generation, currentDeckA)
                    }
                }

                if (host.pendingSeekMs.get() >= 0L) continue
                maybePublishStats(state, currentDeckA)
                yield()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!host.isGenerationActive(generation)) return
            logger.error(TAG, "Playback error on '${startTrack.title}': ${e.message}", e)
            host.isPlayingWanted.set(false)
            host.publishError(e.message ?: "Audio playback failed")
        } finally {
            state.cancelPendingCrossfade()
            host.onActiveDecodersChanged(null, null)
            closeQuietly(state.deckA?.decoder)
            closeQuietly(state.deckB?.decoder)
            closeQuietly(state.sink)
            host.onActiveSinkChanged(null)
        }
    }

    private inner class LoopState(val generation: Long) {
        var deckA: OpenPlaybackDeck? = null
        var deckB: OpenPlaybackDeck? = null
        var pendingCrossfadeOpen: PendingDeckOpen? = null
        var sink: AudioOutputSink? = null
        var sampleRate: Int = 0
        var channels: Int = 0
        var lastDspVersion: Long = 0L
        var lastSyncMultiplier: Float = 1.0f
        var sourceFramesA: Long = 0L
        var crossfadeFramesElapsed: Long = 0L
        var crossfadeTotalFrames: Long = 0L
        var activeMixPlan: MixPlan? = null
        var crossfadeTried: Boolean = false
        var readBufA: FloatArray = FloatArray(0)
        var readBufB: FloatArray = FloatArray(0)
        var mixBuf: FloatArray = FloatArray(0)
        var lastUiPublishMs: Long = 0L
        var sinkPaused: Boolean = false
        var eofAfterSeek: Boolean = false
        var playbackStartedNotifiedForDeck: OpenPlaybackDeck? = null

        fun initializeFromDeck(initialDeck: OpenPlaybackDeck, initialPositionMs: Long) {
            sampleRate = initialDeck.decoder.info.sampleRateHz
            channels = initialDeck.decoder.info.channels
            sink = openConfiguredSink(sampleRate, channels)
            lastDspVersion = host.dspConfigVersion.get()
            lastSyncMultiplier = currentSyncMultiplier()
            dspChain.configure(sampleRate, channels)
            dspChain.updateConfig(
                newConfig = applyTransientSyncRate(host.currentDspConfig(), lastSyncMultiplier),
                trackReplayGainDb = initialDeck.track.replayGainDb,
                trackIsSpeech = initialDeck.track.isSpeech,
            )
            dspChain.flush()
            crossfadeMixer.reset()
            sourceFramesA = (initialPositionMs * sampleRate) / 1000L
            reallocateBuffers(channels)
            sinkPaused = !host.isPlayingWanted.get()
        }

        fun reallocateBuffers(channelCount: Int) {
            readBufA = FloatArray(CHUNK_FRAMES * channelCount)
            readBufB = FloatArray(CHUNK_FRAMES * channelCount)
            mixBuf = FloatArray(CHUNK_FRAMES * channelCount)
        }

        fun cancelPendingCrossfade() {
            val pending = pendingCrossfadeOpen ?: return
            pendingCrossfadeOpen = null
            pending.cancelAndDiscard()
        }

        fun resetCrossfadeState() {
            cancelPendingCrossfade()
            activeMixPlan = null
            crossfadeFramesElapsed = 0L
            crossfadeTotalFrames = 0L
            crossfadeTried = false
            crossfadeMixer.reset()
        }
    }

    private fun syncDspAndRate(state: LoopState, currentDeckA: OpenPlaybackDeck) {
        val latestVersion = host.dspConfigVersion.get()
        val latestSyncMultiplier = currentSyncMultiplier()
        if (latestVersion != state.lastDspVersion || abs(latestSyncMultiplier - state.lastSyncMultiplier) >= SYNC_RATE_EPSILON) {
            state.lastDspVersion = latestVersion
            state.lastSyncMultiplier = latestSyncMultiplier
            dspChain.updateConfig(
                newConfig = applyTransientSyncRate(host.currentDspConfig(), latestSyncMultiplier),
                trackReplayGainDb = currentDeckA.track.replayGainDb,
                trackIsSpeech = currentDeckA.track.isSpeech,
            )
        }
    }

    private fun applyInitialSeek(state: LoopState, deck: OpenPlaybackDeck, requestedMs: Long): Long {
        if (requestedMs <= 0L) return 0L
        val clamped = clampPositionForDeck(requestedMs, deck)
        if (clamped <= 0L) return 0L
        val decoderTarget = toDecoderSeekTarget(clamped, deck)
        val ok = deck.decoder.seekMs(decoderTarget)
        if (ok) {
            state.eofAfterSeek = false
            return clamped
        }
        if (isNearDeckEnd(clamped, deck)) {
            state.eofAfterSeek = true
            return clamped
        }
        return 0L
    }

    private fun handlePendingSeek(state: LoopState, currentDeckA: OpenPlaybackDeck) {
        while (host.isGenerationActive(state.generation)) {
            val requestedSeek = host.pendingSeekMs.getAndSet(NO_SEEK)
            if (requestedSeek < 0L) return
            closeQuietly(state.deckB?.decoder)
            state.deckB = null
            host.onActiveDecodersChanged(currentDeckA.decoder, null)
            state.resetCrossfadeState()

            val clamped = clampPositionForDeck(requestedSeek, currentDeckA)
            val decoderTarget = toDecoderSeekTarget(clamped, currentDeckA)
            val seekOk = currentDeckA.decoder.seekMs(decoderTarget)
            // Coalesce rapid seeks: if a newer target arrived during decoder.seekMs(), apply it immediately.
            if (host.pendingSeekMs.get() >= 0L) continue

            val publishedPos = when {
                seekOk -> {
                    state.eofAfterSeek = false
                    dspChain.flush()
                    state.sink?.flush()
                    state.sourceFramesA = (clamped * state.sampleRate) / 1000L
                    clamped
                }
                isNearDeckEnd(clamped, currentDeckA) -> {
                    state.eofAfterSeek = true
                    dspChain.flush()
                    state.sink?.flush()
                    state.sourceFramesA = (clamped * state.sampleRate) / 1000L
                    clamped
                }
                else -> (state.sourceFramesA * 1000L) / state.sampleRate
            }
            publishSnapshot(state, currentDeckA, publishedPos, automixActive = false, automixNote = null)
            if (host.pendingSeekMs.get() < 0L) return
        }
    }

    private fun clampPositionForDeck(requestedMs: Long, deck: OpenPlaybackDeck): Long {
        val trackDur = deck.track.durationMs.takeIf { it > 0L } ?: deck.decoder.info.durationMs
        return if (trackDur > 0L) requestedMs.coerceIn(0L, trackDur) else requestedMs.coerceAtLeast(0L)
    }

    private fun toDecoderSeekTarget(clampedMs: Long, deck: OpenPlaybackDeck): Long {
        val decoderDur = deck.decoder.info.durationMs
        return if (decoderDur > 0L && clampedMs >= decoderDur) (decoderDur - 1L).coerceAtLeast(0L) else clampedMs
    }

    private fun isNearDeckEnd(clampedMs: Long, deck: OpenPlaybackDeck): Boolean {
        val knownDur = deck.decoder.info.durationMs.takeIf { it > 0L } ?: deck.track.durationMs
        return knownDur > 0L && clampedMs >= (knownDur - EOF_SEEK_MARGIN_MS).coerceAtLeast(0L)
    }

    private suspend fun maybeStartCrossfade(state: LoopState, currentDeckA: OpenPlaybackDeck) {
        if (state.deckB != null || state.pendingCrossfadeOpen != null || state.crossfadeTried || currentDeckA.track.isLive) return
        val dspCfg = host.currentDspConfig()
        if (dspCfg.crossfadeSeconds <= 0 && !dspCfg.autoMixEnabled) return
        val currentPosMs = (state.sourceFramesA * 1000L) / state.sampleRate
        val totalDurationMs = currentDeckA.track.durationMs
        if (!DesktopCrossfadeMixer.shouldStartCrossfade(
                crossfadeSeconds = dspCfg.crossfadeSeconds,
                autoMixEnabled = dspCfg.autoMixEnabled,
                durationMs = totalDurationMs,
                positionMs = currentPosMs,
            )
        ) {
            return
        }
        state.crossfadeTried = true
        val target = host.peekCrossfadeTarget() ?: return
        if (target.track.isLive) return
        // Open crossfade deck asynchronously on IO so network resolution never stalls Deck A audio writes.
        state.pendingCrossfadeOpen = host.openDeckAsync(state.generation, target.queueIndex, target.track)
    }

    private fun pollPendingCrossfade(state: LoopState, currentDeckA: OpenPlaybackDeck) {
        val pending = state.pendingCrossfadeOpen ?: return
        if (!pending.isCompleted) return
        state.pendingCrossfadeOpen = null
        val opened = pending.takeIfReady() ?: return
        if (!host.isGenerationActive(state.generation) ||
            opened.decoder.info.sampleRateHz != state.sampleRate ||
            opened.decoder.info.channels != state.channels
        ) {
            closeQuietly(opened.decoder)
            return
        }
        val dspCfg = host.currentDspConfig()
        val currentPosMs = (state.sourceFramesA * 1000L) / state.sampleRate
        val totalDurationMs = currentDeckA.track.durationMs
        state.deckB = opened
        host.onActiveDecodersChanged(currentDeckA.decoder, opened.decoder)
        state.activeMixPlan = if (dspCfg.autoMixEnabled) {
            DesktopCrossfadeMixer.planTransition(
                analysisA = null,
                analysisB = null,
                trackADurationMs = totalDurationMs,
                currentPositionMs = currentPosMs,
                crossfadeSeconds = dspCfg.crossfadeSeconds,
            )
        } else {
            null
        }
        val fadeMs = DesktopCrossfadeMixer.fadeDurationMs(
            crossfadeSeconds = dspCfg.crossfadeSeconds,
            trackDurationMs = totalDurationMs,
            autoMixEnabled = dspCfg.autoMixEnabled,
            activePlan = state.activeMixPlan,
        ).coerceAtLeast(250L)
        state.crossfadeTotalFrames = ((fadeMs * state.sampleRate) / 1000L).coerceAtLeast(1L)
        state.crossfadeFramesElapsed = 0L
        crossfadeMixer.reset()
    }

    private suspend fun stepCrossfade(
        state: LoopState,
        currentDeckA: OpenPlaybackDeck,
        currentDeckB: OpenPlaybackDeck,
        framesA: Int,
    ): Boolean {
        val framesB = currentDeckB.decoder.readFrames(state.readBufB, CHUNK_FRAMES)
        val progress = (state.crossfadeFramesElapsed.toFloat() / state.crossfadeTotalFrames.coerceAtLeast(1L))
            .coerceIn(0f, 1f)
        val mixedFrames = crossfadeMixer.mixBuffers(
            out = state.mixBuf,
            deckA = state.readBufA,
            framesA = framesA,
            deckB = state.readBufB,
            framesB = framesB,
            sampleRateHz = state.sampleRate,
            channels = state.channels,
            progress = progress,
            plan = state.activeMixPlan,
        )
        if (mixedFrames > 0) {
            dspChain.processInto(state.mixBuf, mixedFrames, dspOut)
            if (dspOut.frames > 0) {
                state.sink?.writeInterleavedFloat(dspOut.samples, dspOut.frames)
            }
            state.sourceFramesA += framesA
            state.crossfadeFramesElapsed += framesB
        }
        if (framesA <= 0 || state.crossfadeFramesElapsed >= state.crossfadeTotalFrames) {
            closeQuietly(currentDeckA.decoder)
            state.deckA = currentDeckB
            state.deckB = null
            host.onActiveDecodersChanged(currentDeckB.decoder, null)
            state.sourceFramesA = state.crossfadeFramesElapsed
            state.resetCrossfadeState()
            state.playbackStartedNotifiedForDeck = currentDeckB
            host.onCrossfadePromoted(currentDeckB, alreadyPlaying = true)
            dspChain.updateTrackMetadata(currentDeckB.track.replayGainDb, currentDeckB.track.isSpeech)
            publishSnapshot(
                state = state,
                deck = currentDeckB,
                positionMs = (state.sourceFramesA * 1000L) / state.sampleRate,
                automixActive = false,
                automixNote = null,
            )
            return true
        }
        return false
    }

    private suspend fun advanceToNextDeck(state: LoopState, endedDeck: OpenPlaybackDeck): Boolean {
        val totalDurationMs = endedDeck.track.durationMs
        state.cancelPendingCrossfade()
        closeQuietly(endedDeck.decoder)
        state.deckA = null
        host.onActiveDecodersChanged(null, null)
        val nextTarget = host.advanceToNextTrack()
        if (nextTarget == null || !host.isGenerationActive(state.generation)) {
            if (host.isGenerationActive(state.generation)) {
                host.isPlayingWanted.set(false)
                state.sink?.pause()
                host.publishTrackEnded(totalDurationMs)
            }
            return false
        }
        val nextDeck = host.openDeck(nextTarget.queueIndex, nextTarget.track)
        if (!host.isGenerationActive(state.generation)) {
            closeQuietly(nextDeck.decoder)
            return false
        }
        state.deckA = nextDeck
        state.playbackStartedNotifiedForDeck = null
        host.onActiveDecodersChanged(nextDeck.decoder, null)
        host.onCrossfadePromoted(nextDeck, alreadyPlaying = false)
        val nextRate = nextDeck.decoder.info.sampleRateHz
        val nextCh = nextDeck.decoder.info.channels
        if (nextRate != state.sampleRate || nextCh != state.channels) {
            closeQuietly(state.sink)
            state.sink = null
            state.sampleRate = nextRate
            state.channels = nextCh
            state.sink = openConfiguredSink(nextRate, nextCh)
            state.reallocateBuffers(nextCh)
            dspChain.configure(nextRate, nextCh)
        } else {
            state.sink?.setVolume(host.currentVolume(), host.isMuted())
            if (host.isPlayingWanted.get()) {
                state.sink?.start()
                state.sinkPaused = false
            }
        }
        dspChain.updateTrackMetadata(nextDeck.track.replayGainDb, nextDeck.track.isSpeech)
        dspChain.flush()
        host.pendingSeekMs.set(NO_SEEK)
        state.sourceFramesA = 0L
        state.eofAfterSeek = false
        state.crossfadeTried = false
        publishSnapshot(state, nextDeck, 0L, automixActive = false, automixNote = null)
        return true
    }

    private fun processSingleDeckFrames(state: LoopState, framesA: Int) {
        dspChain.processInto(state.readBufA, framesA, dspOut)
        if (dspOut.frames > 0) {
            state.sink?.writeInterleavedFloat(dspOut.samples, dspOut.frames)
        }
        state.sourceFramesA += framesA
    }

    private fun maybePublishStats(state: LoopState, currentDeckA: OpenPlaybackDeck) {
        val now = System.currentTimeMillis()
        if (now - state.lastUiPublishMs >= UI_STATS_INTERVAL_MS) {
            val rawPosMs = (state.sourceFramesA * 1000L) / state.sampleRate
            val trackDur = currentDeckA.track.durationMs
            val updatedPosMs = if (trackDur > 0L) rawPosMs.coerceAtMost(trackDur) else rawPosMs
            publishSnapshot(
                state = state,
                deck = currentDeckA,
                positionMs = updatedPosMs,
                automixActive = state.activeMixPlan != null,
                automixNote = state.activeMixPlan?.note,
            )
        }
    }

    private fun openConfiguredSink(sampleRateHz: Int, channels: Int): AudioOutputSink {
        val created = host.createSink(sampleRateHz, channels)
        created.setVolume(host.currentVolume(), host.isMuted())
        if (host.isPlayingWanted.get()) {
            created.start()
        }
        host.onActiveSinkChanged(created)
        // Re-apply after publishing activeSink to catch any volume change racing with create/start.
        created.setVolume(host.currentVolume(), host.isMuted())
        return created
    }

    private fun publishSnapshot(
        state: LoopState,
        deck: OpenPlaybackDeck,
        positionMs: Long,
        automixActive: Boolean,
        automixNote: String?,
    ) {
        val sink = state.sink ?: return
        state.lastUiPublishMs = System.currentTimeMillis()
        val stats = DesktopPlaybackStatsBuilder.buildStats(
            deck = deck,
            sink = sink,
            metrics = dspChain.metrics(),
            prefetchedCount = host.prefetchedCount(),
            automixActive = automixActive,
            automixNote = automixNote,
        )
        host.publishPlaying(deck, stats, positionMs)
    }

    private fun currentSyncMultiplier(): Float {
        val raw = syncRateMultiplierProvider()
        return if (raw.isFinite()) raw.coerceIn(MIN_SYNC_MULTIPLIER, MAX_SYNC_MULTIPLIER) else 1.0f
    }

    private fun applyTransientSyncRate(base: DesktopDspConfig, syncMultiplier: Float): DesktopDspConfig {
        val rawEffective = (base.speed * syncMultiplier).coerceIn(MIN_EFFECTIVE_SPEED, MAX_EFFECTIVE_SPEED)
        val effectiveSpeed = if (abs(rawEffective - 1.0f) < BYPASS_SPEED_EPSILON) 1.0f else rawEffective
        if (abs(effectiveSpeed - base.speed) < SYNC_RATE_EPSILON) return base
        return base.copy(speed = effectiveSpeed)
    }

    private fun closeQuietly(closeable: Closeable?) {
        if (closeable == null) return
        try {
            closeable.close()
        } catch (_: IOException) {
            // Best-effort resource cleanup.
        }
    }

    companion object {
        private const val TAG = "DesktopPlaybackLoop"
        const val NO_SEEK: Long = -1L
        private const val EOF_SEEK_MARGIN_MS: Long = 1_500L
        private const val CHUNK_FRAMES: Int = 2048
        private const val UI_STATS_INTERVAL_MS: Long = 200L
        private const val MIN_SYNC_MULTIPLIER: Float = 0.95f
        private const val MAX_SYNC_MULTIPLIER: Float = 1.05f
        private const val MIN_EFFECTIVE_SPEED: Float = 0.5f
        private const val MAX_EFFECTIVE_SPEED: Float = 2.0f
        private const val BYPASS_SPEED_EPSILON: Float = 0.001f
        private const val SYNC_RATE_EPSILON: Float = 0.0001f
    }
}
