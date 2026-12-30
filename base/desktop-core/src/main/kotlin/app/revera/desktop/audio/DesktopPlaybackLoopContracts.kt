/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.revera.desktop.contracts.DesktopAudioStats
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDspConfig
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal class PendingDeckOpen {
    private val jobRef = AtomicReference<Job?>(null)
    private val readyDeck = AtomicReference<OpenPlaybackDeck?>(null)
    private val discarded = AtomicBoolean(false)

    val isCompleted: Boolean
        get() = jobRef.get()?.isCompleted == true

    fun attach(job: Job) {
        jobRef.set(job)
        if (discarded.get()) job.cancel()
    }

    fun publish(deck: OpenPlaybackDeck) {
        if (discarded.get() || !readyDeck.compareAndSet(null, deck)) {
            runCatching { deck.decoder.close() }
        }
    }

    fun takeIfReady(): OpenPlaybackDeck? = readyDeck.getAndSet(null)

    fun cancelAndDiscard() {
        discarded.set(true)
        jobRef.get()?.cancel()
        readyDeck.getAndSet(null)?.let { runCatching { it.decoder.close() } }
    }
}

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

    fun isGenerationActive(generation: Long): Boolean

    fun onActiveSinkChanged(sink: AudioOutputSink?)

    fun onActiveDecodersChanged(primary: PcmAudioDecoder?, secondary: PcmAudioDecoder?)

    suspend fun openDeck(queueIndex: Int, track: DesktopAudioTrack): OpenPlaybackDeck

    fun openDeckAsync(generation: Long, queueIndex: Int, track: DesktopAudioTrack): PendingDeckOpen

    fun createSink(sampleRateHz: Int, channels: Int): AudioOutputSink

    suspend fun peekCrossfadeTarget(): QueuedTrackTarget?

    suspend fun onCrossfadePromoted(deck: OpenPlaybackDeck, alreadyPlaying: Boolean = true)

    fun onTrackPlaybackStarted(generation: Long, deck: OpenPlaybackDeck) {}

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

internal object DesktopPlaybackStatsBuilder {
    fun buildStats(
        deck: OpenPlaybackDeck,
        sink: AudioOutputSink,
        metrics: DspLiveMetrics,
        prefetchedCount: Int,
        automixActive: Boolean,
        automixNote: String?,
    ): DesktopAudioStats {
        val info = deck.decoder.info
        val resolvedSourceLabel = when (deck.track.sourceExtensionId) {
            DesktopLibrespotService.PROVIDER_ID -> "Spotify Direct (librespot)"
            DesktopLosslessAudioResolver.PROVIDER_ID -> "Hi-Fi Lossless (Qobuz)"
            DesktopSoundCloudAudioFallback.PROVIDER_ID -> "SoundCloud"
            DesktopBuiltinAudioResolver.PROVIDER_ID -> "YouTube Music (Songs)"
            else -> deck.track.source.badgeLabel
        }
        return DesktopAudioStats(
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
            prefetchedCount = prefetchedCount,
            underrunCount = sink.underrunCount.toInt().coerceAtLeast(0),
            automixActive = automixActive,
            automixNote = automixNote,
        )
    }
}
