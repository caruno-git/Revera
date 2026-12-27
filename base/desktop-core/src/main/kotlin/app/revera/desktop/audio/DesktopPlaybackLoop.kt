/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.automix.MixPlan
import app.revera.desktop.contracts.DesktopAudioStats
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.yield
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal class QueuedTrackTarget(
    val queueIndex: Int,
    val track: DesktopAudioTrack,
)

internal class OpenPlaybackDeck(
    val queueIndex: Int,
    val track: DesktopAudioTrack,
    val decoder: PcmAudioDecoder,
) {
    val codecUpper: String = decoder.info.codec.uppercase(Locale.ROOT)
    val containerUpper: String = decoder.info.container.uppercase(Locale.ROOT)
}

internal interface PlaybackLoopHost {
    val isClosed: Boolean
    val isPlayingWanted: AtomicBoolean
    val pendingSeekMs: AtomicLong
    val dspConfigVersion: AtomicLong
    val wakeSignal: Channel<Unit>

    fun currentDspConfig(): DesktopDspConfig

    fun currentVolume(): Float

    fun isMuted(): Boolean

    fun onActiveSinkChanged(sink: AudioOutputSink?)

    suspend fun openDeck(queueIndex: Int, track: DesktopAudioTrack): OpenPlaybackDeck

    fun createSink(sampleRateHz: Int, channels: Int): AudioOutputSink

    suspend fun peekCrossfadeTarget(): QueuedTrackTarget?

    suspend fun onCrossfadePromoted(deck: OpenPlaybackDeck)

    suspend fun advanceToNextTrack(): QueuedTrackTarget?

    fun prefetchedCount(): Int

    fun publishPlaying(
        deck: OpenPlaybackDeck,
        stats: DesktopAudioStats,
        positionMs: Long,
    )

    fun publishTrackEnded(finalPositionMs: Long)

    fun publishError(message: String)
}

/**
 * Single-threaded audio playback loop executing on the dedicated audio worker:
 * decode -> equal-power/AutoMix crossfade -> DSP chain -> output sink.
 */
internal class DesktopPlaybackLoop(
    private val host: PlaybackLoopHost,
    private val dspChain: DesktopDspChain,
    private val crossfadeMixer: DesktopCrossfadeMixer,
    private val logger: DesktopLogger,
) {
    private val dspOut = MutableDspOutput()

    suspend fun run(
        startIndex: Int,
        startTrack: DesktopAudioTrack,
        initialPositionMs: Long,
    ) {
        var deckA: OpenPlaybackDeck? = null
        var deckB: OpenPlaybackDeck? = null
        var activeSink: AudioOutputSink? = null
        try {
            val initialDeck = host.openDeck(startIndex, startTrack)
            deckA = initialDeck
            if (initialPositionMs > 0L) {
                initialDeck.decoder.seekMs(initialPositionMs)
            }

            var sampleRate = initialDeck.decoder.info.sampleRateHz
            var channels = initialDeck.decoder.info.channels
            var sink = openConfiguredSink(sampleRate, channels)
            activeSink = sink

            var lastDspVersion = host.dspConfigVersion.get()
            dspChain.configure(sampleRate, channels)
            dspChain.updateConfig(
                newConfig = host.currentDspConfig(),
                trackReplayGainDb = initialDeck.track.replayGainDb,
                trackIsSpeech = initialDeck.track.isSpeech,
            )
            dspChain.flush()
            crossfadeMixer.reset()

            var sourceFramesA = (initialPositionMs * sampleRate) / 1000L
            var crossfadeFramesElapsed = 0L
            var crossfadeTotalFrames = 0L
            var activeMixPlan: MixPlan? = null
            var crossfadeTried = false

            var readBufA = FloatArray(CHUNK_FRAMES * channels)
            var readBufB = FloatArray(CHUNK_FRAMES * channels)
            var mixBuf = FloatArray(CHUNK_FRAMES * channels)
            var lastUiPublishMs = 0L
            var sinkPaused = !host.isPlayingWanted.get()

            publishSnapshot(initialDeck, sink, initialPositionMs, automixActive = false, automixNote = null)

            while (!host.isClosed) {
                val currentDeckA = deckA ?: break

                // Apply live DSP updates strictly on the audio worker thread.
                val latestVersion = host.dspConfigVersion.get()
                if (latestVersion != lastDspVersion) {
                    lastDspVersion = latestVersion
                    dspChain.updateConfig(
                        newConfig = host.currentDspConfig(),
                        trackReplayGainDb = currentDeckA.track.replayGainDb,
                        trackIsSpeech = currentDeckA.track.isSpeech,
                    )
                }

                val requestedSeek = host.pendingSeekMs.getAndSet(NO_SEEK)
                if (requestedSeek >= 0L) {
                    closeQuietly(deckB?.decoder)
                    deckB = null
                    activeMixPlan = null
                    crossfadeFramesElapsed = 0L
                    crossfadeTotalFrames = 0L
                    crossfadeTried = false
                    crossfadeMixer.reset()
                    currentDeckA.decoder.seekMs(requestedSeek)
                    dspChain.flush()
                    sink.flush()
                    sourceFramesA = (requestedSeek * sampleRate) / 1000L
                    publishSnapshot(currentDeckA, sink, requestedSeek, automixActive = false, automixNote = null)
                }

                if (!host.isPlayingWanted.get()) {
                    if (!sinkPaused) {
                        sink.pause()
                        sinkPaused = true
                    }
                    host.wakeSignal.receive()
                    continue
                }
                if (sinkPaused) {
                    sink.start()
                    sinkPaused = false
                }

                val currentPosMs = (sourceFramesA * 1000L) / sampleRate
                val totalDurationMs = currentDeckA.track.durationMs
                val dspCfg = host.currentDspConfig()

                if (deckB == null && !crossfadeTried && !currentDeckA.track.isLive &&
                    (dspCfg.crossfadeSeconds > 0 || dspCfg.autoMixEnabled) &&
                    DesktopCrossfadeMixer.shouldStartCrossfade(
                        crossfadeSeconds = dspCfg.crossfadeSeconds,
                        autoMixEnabled = dspCfg.autoMixEnabled,
                        durationMs = totalDurationMs,
                        positionMs = currentPosMs,
                    )
                ) {
                    crossfadeTried = true
                    val target = host.peekCrossfadeTarget()
                    if (target != null && !target.track.isLive) {
                        val opened = tryOpenCrossfadeDeck(target.queueIndex, target.track, sampleRate, channels)
                        if (opened != null) {
                            deckB = opened
                            activeMixPlan = if (dspCfg.autoMixEnabled) {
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
                                activePlan = activeMixPlan,
                            ).coerceAtLeast(250L)
                            crossfadeTotalFrames = ((fadeMs * sampleRate) / 1000L).coerceAtLeast(1L)
                            crossfadeFramesElapsed = 0L
                            crossfadeMixer.reset()
                        }
                    }
                }

                val framesA = currentDeckA.decoder.readFrames(readBufA, CHUNK_FRAMES)
                val currentDeckB = deckB
                if (currentDeckB != null) {
                    val framesB = currentDeckB.decoder.readFrames(readBufB, CHUNK_FRAMES)
                    val progress = (crossfadeFramesElapsed.toFloat() / crossfadeTotalFrames.coerceAtLeast(1L))
                        .coerceIn(0f, 1f)
                    val mixedFrames = crossfadeMixer.mixBuffers(
                        out = mixBuf,
                        deckA = readBufA,
                        framesA = framesA,
                        deckB = readBufB,
                        framesB = framesB,
                        sampleRateHz = sampleRate,
                        channels = channels,
                        progress = progress,
                        plan = activeMixPlan,
                    )
                    if (mixedFrames > 0) {
                        dspChain.processInto(mixBuf, mixedFrames, dspOut)
                        if (dspOut.frames > 0) {
                            sink.writeInterleavedFloat(dspOut.samples, dspOut.frames)
                        }
                        sourceFramesA += framesA
                        crossfadeFramesElapsed += framesB
                    }
                    if (framesA <= 0 || crossfadeFramesElapsed >= crossfadeTotalFrames) {
                        closeQuietly(currentDeckA.decoder)
                        deckA = currentDeckB
                        deckB = null
                        sourceFramesA = crossfadeFramesElapsed
                        activeMixPlan = null
                        crossfadeFramesElapsed = 0L
                        crossfadeTotalFrames = 0L
                        crossfadeTried = false
                        crossfadeMixer.reset()
                        host.onCrossfadePromoted(currentDeckB)
                        dspChain.updateTrackMetadata(currentDeckB.track.replayGainDb, currentDeckB.track.isSpeech)
                        publishSnapshot(
                            deck = currentDeckB,
                            sink = sink,
                            positionMs = (sourceFramesA * 1000L) / sampleRate,
                            automixActive = false,
                            automixNote = null,
                        )
                        yield()
                        continue
                    }
                } else {
                    if (framesA <= 0) {
                        closeQuietly(currentDeckA.decoder)
                        deckA = null
                        val nextTarget = host.advanceToNextTrack()
                        if (nextTarget == null) {
                            host.isPlayingWanted.set(false)
                            sink.pause()
                            host.publishTrackEnded(totalDurationMs)
                            break
                        }
                        val nextDeck = host.openDeck(nextTarget.queueIndex, nextTarget.track)
                        deckA = nextDeck
                        host.onCrossfadePromoted(nextDeck)
                        val nextRate = nextDeck.decoder.info.sampleRateHz
                        val nextCh = nextDeck.decoder.info.channels
                        if (nextRate != sampleRate || nextCh != channels) {
                            closeQuietly(sink)
                            sampleRate = nextRate
                            channels = nextCh
                            sink = openConfiguredSink(sampleRate, channels)
                            activeSink = sink
                            readBufA = FloatArray(CHUNK_FRAMES * channels)
                            readBufB = FloatArray(CHUNK_FRAMES * channels)
                            mixBuf = FloatArray(CHUNK_FRAMES * channels)
                            dspChain.configure(sampleRate, channels)
                        }
                        dspChain.updateTrackMetadata(nextDeck.track.replayGainDb, nextDeck.track.isSpeech)
                        dspChain.flush()
                        sourceFramesA = 0L
                        crossfadeTried = false
                        publishSnapshot(nextDeck, sink, 0L, automixActive = false, automixNote = null)
                        yield()
                        continue
                    }
                    dspChain.processInto(readBufA, framesA, dspOut)
                    if (dspOut.frames > 0) {
                        sink.writeInterleavedFloat(dspOut.samples, dspOut.frames)
                    }
                    sourceFramesA += framesA
                }

                val now = System.currentTimeMillis()
                if (now - lastUiPublishMs >= UI_STATS_INTERVAL_MS) {
                    lastUiPublishMs = now
                    val updatedPosMs = (sourceFramesA * 1000L) / sampleRate
                    publishSnapshot(
                        deck = currentDeckA,
                        sink = sink,
                        positionMs = updatedPosMs,
                        automixActive = activeMixPlan != null,
                        automixNote = activeMixPlan?.note,
                    )
                }
                yield()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error(TAG, "Playback error on '${startTrack.title}': ${e.message}", e)
            host.isPlayingWanted.set(false)
            host.publishError(e.message ?: "Audio playback failed")
        } finally {
            closeQuietly(deckA?.decoder)
            closeQuietly(deckB?.decoder)
            closeQuietly(activeSink)
            host.onActiveSinkChanged(null)
        }
    }

    private suspend fun tryOpenCrossfadeDeck(
        nextIdx: Int,
        nextTrack: DesktopAudioTrack,
        expectedRate: Int,
        expectedChannels: Int,
    ): OpenPlaybackDeck? = try {
        val opened = host.openDeck(nextIdx, nextTrack)
        if (opened.decoder.info.sampleRateHz == expectedRate &&
            opened.decoder.info.channels == expectedChannels
        ) {
            opened
        } else {
            closeQuietly(opened.decoder)
            null
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.warn(TAG, "Crossfade deck open failed: ${e.message}")
        null
    }

    private fun openConfiguredSink(sampleRateHz: Int, channels: Int): AudioOutputSink {
        val created = host.createSink(sampleRateHz, channels)
        created.setVolume(host.currentVolume(), host.isMuted())
        if (host.isPlayingWanted.get()) {
            created.start()
        }
        host.onActiveSinkChanged(created)
        return created
    }

    private fun publishSnapshot(
        deck: OpenPlaybackDeck,
        sink: AudioOutputSink,
        positionMs: Long,
        automixActive: Boolean,
        automixNote: String?,
    ) {
        val info = deck.decoder.info
        val metrics = dspChain.metrics()
        val resolvedSourceLabel = when (deck.track.sourceExtensionId) {
            DesktopLibrespotService.PROVIDER_ID -> "Spotify Direct (librespot)"
            DesktopLosslessAudioResolver.PROVIDER_ID -> "Hi-Fi Lossless (Qobuz)"
            DesktopSoundCloudAudioFallback.PROVIDER_ID -> "SoundCloud"
            DesktopBuiltinAudioResolver.PROVIDER_ID -> "YouTube Music (Songs)"
            else -> deck.track.source.badgeLabel
        }
        val stats = DesktopAudioStats(
            sourceLabel = resolvedSourceLabel,
            codec = deck.codecUpper,
            container = deck.containerUpper,
            sampleRateHz = info.sampleRateHz,
            bitDepth = info.bitDepth,
            bitrateKbps = info.bitrateKbps,
            channels = info.channels,
            decoderBackend = info.decoderBackend,
            outputDevice = sink.deviceName,
            dspBypassActive = metrics.dspBypassActive,
            eqActive = metrics.eqActive,
            spatialActive = metrics.spatialActive,
            reverbActive = metrics.reverbActive,
            pitchFactor = metrics.pitchFactor,
            speedFactor = metrics.speedFactor,
            normalizationGainDb = metrics.normalizationGainDb,
            bufferFilledMs = sink.bufferedMs,
            prefetchedCount = host.prefetchedCount(),
            underrunCount = sink.underrunCount.toInt().coerceAtLeast(0),
            automixActive = automixActive,
            automixNote = automixNote,
        )
        host.publishPlaying(deck, stats, positionMs)
    }

    private fun closeQuietly(closeable: java.io.Closeable?) {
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
        private const val CHUNK_FRAMES: Int = 1024
        private const val UI_STATS_INTERVAL_MS: Long = 200L
    }
}
