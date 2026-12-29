/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Headless [AudioOutputSink] for unit tests and offline verification.
 */
class NullAudioSink(
    override val sampleRateHz: Int,
    override val channels: Int,
    private val onSamples: ((FloatArray, Int) -> Unit)? = null,
) : AudioOutputSink {
    private val framesWritten = AtomicLong(0L)
    private val flushes = AtomicLong(0L)

    @Volatile
    var isStarted: Boolean = false
        private set

    @Volatile
    var isClosed: Boolean = false
        private set

    @Volatile
    var lastVolume: Float = 0.85f
        private set

    @Volatile
    var isMuted: Boolean = false
        private set

    @Volatile
    var peakAmplitude: Float = 0f
        private set

    val totalFramesWritten: Long
        get() = framesWritten.get()

    val flushCount: Long
        get() = flushes.get()

    override val deviceName: String = "NullAudioSink"
    override val underrunCount: Long = 0L
    override val bufferedMs: Long = 0L

    override fun start() {
        if (!isClosed) isStarted = true
    }

    override fun pause() {
        isStarted = false
    }

    override fun flush() {
        flushes.incrementAndGet()
    }

    override fun setVolume(volume: Float, muted: Boolean) {
        lastVolume = volume.coerceIn(0f, 1f)
        isMuted = muted
    }

    override fun writeInterleavedFloat(samples: FloatArray, frameCount: Int): Int {
        if (isClosed || frameCount <= 0) return 0
        val valid = minOf(frameCount, samples.size / channels)
        if (valid <= 0) return 0
        val gain = if (isMuted) 0f else lastVolume
        var localPeak = peakAmplitude
        val total = valid * channels
        for (i in 0 until total) {
            val amp = abs(samples[i] * gain)
            if (amp > localPeak) localPeak = amp
        }
        peakAmplitude = localPeak
        onSamples?.invoke(samples, valid)
        framesWritten.addAndGet(valid.toLong())
        return valid
    }

    override fun close() {
        isClosed = true
        isStarted = false
    }
}
