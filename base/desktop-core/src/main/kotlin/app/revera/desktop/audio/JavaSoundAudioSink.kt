/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.SourceDataLine
import kotlin.math.abs
import kotlin.math.roundToInt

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

    @Volatile
    private var targetGain: Float = 0.85f

    private var currentGain: Float = 0.85f
    private var playing: Boolean = false
    private var hasWrittenSinceStart: Boolean = false
    private var pcmBuffer = ByteArray(0)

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
        val negotiated = openBestLine(sampleRateHz, channels, preferredDeviceName)
        line = negotiated.line
        bitsPerSample = negotiated.bitsPerSample
        bytesPerFrame = negotiated.format.frameSize
        lineBufferBytes = negotiated.bufferBytes
        deviceName = negotiated.deviceName
    }

    override fun start() {
        if (closed.get()) return
        playing = true
        hasWrittenSinceStart = false
        line.start()
    }

    override fun pause() {
        if (closed.get()) return
        playing = false
        line.stop()
    }

    override fun flush() {
        if (closed.get()) return
        hasWrittenSinceStart = false
        line.flush()
    }

    override fun setVolume(volume: Float, muted: Boolean) {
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
        var gain = currentGain
        val step = (goal - gain) / validFrames
        var outPos = 0

        if (bitsPerSample == 24) {
            for (f in 0 until validFrames) {
                gain += step
                val base = f * ch
                for (c in 0 until ch) {
                    val raw = samples[base + c]
                    val s = if (raw.isFinite()) (raw * gain).coerceIn(-1f, 1f) else 0f
                    val v = (s * 8_388_607.0).roundToInt().coerceIn(-8_388_608, 8_388_607)
                    pcmBuffer[outPos++] = (v and 0xFF).toByte()
                    pcmBuffer[outPos++] = ((v shr 8) and 0xFF).toByte()
                    pcmBuffer[outPos++] = ((v shr 16) and 0xFF).toByte()
                }
            }
        } else {
            for (f in 0 until validFrames) {
                gain += step
                val base = f * ch
                for (c in 0 until ch) {
                    val raw = samples[base + c]
                    val s = if (raw.isFinite()) (raw * gain).coerceIn(-1f, 1f) else 0f
                    val v = (s * 32_767.0).roundToInt().coerceIn(-32_768, 32_767)
                    pcmBuffer[outPos++] = (v and 0xFF).toByte()
                    pcmBuffer[outPos++] = ((v shr 8) and 0xFF).toByte()
                }
            }
        }
        currentGain = goal

        val writtenBytes = line.write(pcmBuffer, 0, byteCount)
        if (writtenBytes > 0) {
            hasWrittenSinceStart = true
        }
        return writtenBytes / bytesPerFrame
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            playing = false
            try {
                line.stop()
                line.flush()
                line.close()
            } catch (_: SecurityException) {
                // Best-effort close.
            }
        }
    }

    private data class NegotiatedLine(
        val line: SourceDataLine,
        val format: AudioFormat,
        val bitsPerSample: Int,
        val bufferBytes: Int,
        val deviceName: String,
    )

    private fun openBestLine(
        rate: Int,
        ch: Int,
        preferredDevice: String?,
    ): NegotiatedLine {
        val candidateBits = intArrayOf(24, 16)
        var lastError: Exception? = null
        val mixers = AudioSystem.getMixerInfo()

        if (!preferredDevice.isNullOrBlank()) {
            val matched = mixers.firstOrNull { it.name.equals(preferredDevice, ignoreCase = true) }
            if (matched != null) {
                for (bits in candidateBits) {
                    val opened = tryOpenOnMixer(matched, rate, ch, bits)
                    if (opened != null) return opened
                }
            }
        }

        for (bits in candidateBits) {
            val fmt = pcmFormat(rate, ch, bits)
            val info = DataLine.Info(SourceDataLine::class.java, fmt)
            if (!AudioSystem.isLineSupported(info)) continue
            try {
                val dataLine = AudioSystem.getLine(info) as SourceDataLine
                val bufBytes = computeBufferBytes(rate, fmt.frameSize)
                dataLine.open(fmt, bufBytes)
                val activeDevice = resolveDefaultDeviceName(mixers, info)
                return NegotiatedLine(dataLine, fmt, bits, dataLine.bufferSize, activeDevice)
            } catch (e: LineUnavailableException) {
                lastError = e
            } catch (e: IllegalArgumentException) {
                lastError = e
            }
        }

        throw IOException(
            "No JavaSound output line available for ${rate}Hz/${ch}ch: ${lastError?.message ?: "unsupported format"}",
            lastError,
        )
    }

    private fun tryOpenOnMixer(
        mixerInfo: javax.sound.sampled.Mixer.Info,
        rate: Int,
        ch: Int,
        bits: Int,
    ): NegotiatedLine? {
        val fmt = pcmFormat(rate, ch, bits)
        val info = DataLine.Info(SourceDataLine::class.java, fmt)
        return try {
            val mixer = AudioSystem.getMixer(mixerInfo)
            if (!mixer.isLineSupported(info)) return null
            val dataLine = mixer.getLine(info) as SourceDataLine
            val bufBytes = computeBufferBytes(rate, fmt.frameSize)
            dataLine.open(fmt, bufBytes)
            NegotiatedLine(dataLine, fmt, bits, dataLine.bufferSize, mixerInfo.name)
        } catch (_: LineUnavailableException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun resolveDefaultDeviceName(
        mixers: Array<javax.sound.sampled.Mixer.Info>,
        info: DataLine.Info,
    ): String {
        for (m in mixers) {
            val supported = try {
                AudioSystem.getMixer(m).isLineSupported(info)
            } catch (_: IllegalArgumentException) {
                false
            }
            if (supported && m.name.isNotBlank()) {
                return m.name
            }
        }
        return "System Default"
    }

    private fun pcmFormat(rate: Int, ch: Int, bits: Int): AudioFormat {
        val frameSize = ch * (bits / 8)
        return AudioFormat(
            AudioFormat.Encoding.PCM_SIGNED,
            rate.toFloat(),
            bits,
            ch,
            frameSize,
            rate.toFloat(),
            false,
        )
    }

    private fun computeBufferBytes(rate: Int, frameSize: Int): Int {
        // ~120 ms buffer keeps latency snappy while resisting scheduling jitter.
        val frames = ((rate * 120L) / 1000L).toInt().coerceAtLeast(2048)
        return frames * frameSize
    }
}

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
