/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.sound.sampled.Mixer
import javax.sound.sampled.SourceDataLine

interface AudioOutputSink : Closeable {
    val sampleRateHz: Int
    val channels: Int
    val deviceName: String
    val underrunCount: Long
    val bufferedMs: Long

    fun start()
    fun pause()
    fun flush()
    fun setVolume(volume: Float, muted: Boolean)

    /** Writes [frameCount] interleaved float32 frames; returns frames accepted. */
    fun writeInterleavedFloat(samples: FloatArray, frameCount: Int): Int
}

/**
 * Desktop output sink backed by `javax.sound.sampled.SourceDataLine`.
 * Negotiates 24-bit or 16-bit signed LE PCM automatically, applies click-free software
 * volume/mute scaling, detects buffer underruns, and reports the active OS output device.
 */
class JavaSoundAudioSink(
    override val sampleRateHz: Int,
    override val channels: Int,
    preferredDeviceName: String? = null,
) : AudioOutputSink {
    private val line: SourceDataLine
    private val bitsPerSample: Int
    private val bytesPerFrame: Int
    private val lineBufferBytes: Int
    private val closed = AtomicBoolean(false)
    private val underruns = AtomicLong(0L)
    private val controlLock = Any()

    @Volatile
    private var targetGain: Float = 0.85f

    private var currentGain: Float = 0.85f
    @Volatile
    private var playing: Boolean = false
    @Volatile
    private var hasWrittenSinceStart: Boolean = false
    private var pcmBuffer: ByteArray

    override val deviceName: String
    override val underrunCount: Long
        get() = underruns.get()

    override val bufferedMs: Long
        get() {
            if (closed.get() || bytesPerFrame <= 0 || sampleRateHz <= 0) return 0L
            val filledBytes = (lineBufferBytes - line.available()).coerceAtLeast(0)
            val filledFrames = filledBytes / bytesPerFrame
            return (filledFrames * 1000L) / sampleRateHz
        }

    init {
        val negotiated = JavaSoundMixerNegotiator.openBestLine(sampleRateHz, channels, preferredDeviceName)
        line = negotiated.line
        bitsPerSample = negotiated.bitsPerSample
        bytesPerFrame = negotiated.format.frameSize
        lineBufferBytes = negotiated.bufferBytes
        deviceName = negotiated.deviceName
        pcmBuffer = ByteArray(JavaSoundMixerNegotiator.DEFAULT_PCM_FRAMES * bytesPerFrame)
    }

    override fun start() {
        synchronized(controlLock) {
            if (closed.get()) return
            playing = true
            hasWrittenSinceStart = false
            try {
                line.start()
            } catch (_: IllegalStateException) {
                // Line may have closed concurrently during rapid skip.
            } catch (_: SecurityException) {
                // Best-effort start.
            }
        }
    }

    override fun pause() {
        synchronized(controlLock) {
            if (closed.get()) return
            playing = false
            try {
                line.stop()
            } catch (_: IllegalStateException) {
                // Line may have closed concurrently during rapid skip.
            } catch (_: SecurityException) {
                // Best-effort pause.
            }
        }
    }

    override fun flush() {
        synchronized(controlLock) {
            if (closed.get()) return
            val wasPlaying = playing
            hasWrittenSinceStart = false
            try {
                // Stop before flushing so OS mixers drop buffered PCM immediately and unblock line.write().
                line.stop()
                line.flush()
                if (wasPlaying && !closed.get()) {
                    line.start()
                }
            } catch (_: IllegalStateException) {
                // Line may have closed concurrently during rapid skip.
            } catch (_: SecurityException) {
                // Best-effort flush.
            }
        }
    }

    override fun setVolume(volume: Float, muted: Boolean) {
        if (!volume.isFinite()) return
        val clamped = volume.coerceIn(0f, 1f)
        targetGain = if (muted) 0f else clamped
    }

    override fun writeInterleavedFloat(samples: FloatArray, frameCount: Int): Int {
        if (closed.get() || frameCount <= 0) return 0
        val ch = channels
        val validFrames = minOf(frameCount, samples.size / ch)
        if (validFrames <= 0) return 0

        if (playing && hasWrittenSinceStart && line.available() >= lineBufferBytes) {
            underruns.incrementAndGet()
        }

        val byteCount = validFrames * bytesPerFrame
        if (pcmBuffer.size < byteCount) {
            pcmBuffer = ByteArray(byteCount)
        }

        val goal = targetGain
        val startGain = if (hasWrittenSinceStart) currentGain else goal
        JavaSoundPcmQuantizer.quantizeFloatToPcmLe(
            samples = samples,
            validFrames = validFrames,
            ch = ch,
            bitsPerSample = bitsPerSample,
            startGain = startGain,
            targetGain = goal,
            out = pcmBuffer,
        )
        currentGain = goal

        if (playing && !line.isRunning) {
            synchronized(controlLock) {
                if (playing && !closed.get() && !line.isRunning) {
                    try {
                        line.start()
                    } catch (_: IllegalStateException) {
                        // Line may have closed concurrently during rapid skip.
                    } catch (_: SecurityException) {
                        // Best-effort restart after underrun.
                    }
                }
            }
        }
        val writtenBytes = line.write(pcmBuffer, 0, byteCount)
        if (writtenBytes > 0) {
            hasWrittenSinceStart = true
        }
        return writtenBytes / bytesPerFrame
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            synchronized(controlLock) {
                playing = false
                try {
                    line.stop()
                    line.flush()
                    line.close()
                } catch (_: IllegalStateException) {
                    // Best-effort close.
                } catch (_: SecurityException) {
                    // Best-effort close.
                }
            }
        }
    }

    companion object {
        internal fun isLinuxOs(osName: String = System.getProperty("os.name", "")): Boolean =
            JavaSoundMixerNegotiator.isLinuxOs(osName)

        internal fun rankLinuxMixers(mixers: List<Mixer.Info>): List<Mixer.Info> =
            JavaSoundMixerNegotiator.rankLinuxMixers(mixers)

        internal fun scoreLinuxMixerName(name: String, description: String): Int =
            JavaSoundMixerNegotiator.scoreLinuxMixerName(name, description)

        internal fun quantizeFloatToPcmLe(
            samples: FloatArray,
            validFrames: Int,
            ch: Int,
            bitsPerSample: Int,
            startGain: Float,
            targetGain: Float,
            out: ByteArray,
        ) = JavaSoundPcmQuantizer.quantizeFloatToPcmLe(
            samples = samples,
            validFrames = validFrames,
            ch = ch,
            bitsPerSample = bitsPerSample,
            startGain = startGain,
            targetGain = targetGain,
            out = out,
        )
    }
}
