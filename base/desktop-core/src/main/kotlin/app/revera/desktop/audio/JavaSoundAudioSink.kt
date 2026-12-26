/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import java.io.Closeable
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.Mixer
import javax.sound.sampled.SourceDataLine
import kotlin.math.abs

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
        val negotiated = openBestLine(sampleRateHz, channels, preferredDeviceName)
        line = negotiated.line
        bitsPerSample = negotiated.bitsPerSample
        bytesPerFrame = negotiated.format.frameSize
        lineBufferBytes = negotiated.bufferBytes
        deviceName = negotiated.deviceName
        pcmBuffer = ByteArray(DEFAULT_PCM_FRAMES * bytesPerFrame)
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
        val startGain = currentGain
        quantizeFloatToPcmLe(
            samples = samples,
            validFrames = validFrames,
            ch = ch,
            bitsPerSample = bitsPerSample,
            startGain = startGain,
            targetGain = goal,
            out = pcmBuffer,
        )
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
                    val opened = tryOpenOnMixer(matched, rate, ch, bits) { lastError = it }
                    if (opened != null) return opened
                }
            }
        }

        if (isLinuxOs() && mixers.isNotEmpty()) {
            for (mixerInfo in rankLinuxMixers(mixers.toList())) {
                for (bits in candidateBits) {
                    val opened = tryOpenOnMixer(mixerInfo, rate, ch, bits) { lastError = it }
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
        mixerInfo: Mixer.Info,
        rate: Int,
        ch: Int,
        bits: Int,
        onError: ((Exception) -> Unit)? = null,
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
        } catch (e: LineUnavailableException) {
            onError?.invoke(e)
            null
        } catch (e: IllegalArgumentException) {
            onError?.invoke(e)
            null
        }
    }

    private fun resolveDefaultDeviceName(
        mixers: Array<Mixer.Info>,
        info: DataLine.Info,
    ): String {
        val ordered = if (isLinuxOs()) rankLinuxMixers(mixers.toList()) else mixers.toList()
        for (m in ordered) {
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
        val frames = ((rate * 120L) / 1000L).toInt().coerceAtLeast(DEFAULT_PCM_FRAMES)
        return frames * frameSize
    }

    companion object {
        private const val DEFAULT_PCM_FRAMES: Int = 2048
        private const val SCALE_16: Float = 32_767f
        private const val SCALE_24: Float = 8_388_607f

        private val LINUX_CAPTURE_HINTS = listOf("capture", "microphone", "input")
        private val LINUX_HARDWARE_HINTS = listOf("hda intel", "hda nvidia", "hda ati", "hdmi", "spdif", "iec958", "loopback")

        internal fun isLinuxOs(osName: String = System.getProperty("os.name", "")): Boolean =
            osName.lowercase(Locale.ROOT).contains("linux")

        internal fun rankLinuxMixers(mixers: List<Mixer.Info>): List<Mixer.Info> =
            mixers.sortedByDescending { info -> scoreLinuxMixerName(info.name.orEmpty(), info.description.orEmpty()) }

        internal fun scoreLinuxMixerName(name: String, description: String): Int {
            val lowerName = name.trim().lowercase(Locale.ROOT)
            val lowerDesc = description.trim().lowercase(Locale.ROOT)
            val combined = "$lowerName $lowerDesc"
            if (lowerName.startsWith("port ") || lowerDesc.contains("port mixer")) return -500

            val isPipeWire = combined.contains("pipewire")
            val isPulse = combined.contains("pulseaudio") || lowerName == "pulse" ||
                lowerName.startsWith("pulse ") || lowerName.startsWith("pulse [") || lowerName.contains("[pulse")
            val isDefaultAlsa = lowerName == "default [default]" || lowerName == "default" || lowerName.startsWith("default [")
            val isSharedServer = isPipeWire || isPulse || isDefaultAlsa

            var score = when {
                isPipeWire -> 300
                isPulse -> 260
                isDefaultAlsa -> 220
                combined.contains("default audio device") -> 150
                combined.contains("dmix") -> 80
                else -> 0
            }
            val isCaptureOnly = !combined.contains("playback") &&
                (LINUX_CAPTURE_HINTS.any { combined.contains(it) } || lowerName.contains("mic ") || lowerName.endsWith(" mic"))
            if (isCaptureOnly) score -= 180
            if (!isSharedServer) {
                if (combined.contains("plughw:") || combined.contains("hw:")) score -= 200
                if (combined.contains("direct audio device")) score -= 120
                if (LINUX_HARDWARE_HINTS.any { combined.contains(it) }) score -= 50
            }
            return score
        }

        internal fun quantizeFloatToPcmLe(
            samples: FloatArray,
            validFrames: Int,
            ch: Int,
            bitsPerSample: Int,
            startGain: Float,
            targetGain: Float,
            out: ByteArray,
        ) {
            if (validFrames <= 0 || ch <= 0) return
            val delta = targetGain - startGain
            val steady = delta == 0f
            val bytesPerSample = if (bitsPerSample == 24) 3 else 2
            if (steady && targetGain == 0f) {
                out.fill(0, 0, validFrames * ch * bytesPerSample)
                return
            }
            val step = if (steady) 0f else delta / validFrames
            if (bitsPerSample == 24) {
                quantize24Le(samples, validFrames, ch, startGain, targetGain, step, steady, out)
            } else {
                quantize16Le(samples, validFrames, ch, startGain, targetGain, step, steady, out)
            }
        }

        private fun quantize24Le(
            samples: FloatArray,
            validFrames: Int,
            ch: Int,
            startGain: Float,
            targetGain: Float,
            step: Float,
            steady: Boolean,
            out: ByteArray,
        ) {
            if (ch == 2 && steady) {
                var inPos = 0
                var outPos = 0
                val totalSamples = validFrames shl 1
                while (inPos < totalSamples) {
                    val vL = quantizeSample24(samples[inPos], targetGain)
                    out[outPos] = vL.toByte()
                    out[outPos + 1] = (vL ushr 8).toByte()
                    out[outPos + 2] = (vL ushr 16).toByte()
                    val vR = quantizeSample24(samples[inPos + 1], targetGain)
                    out[outPos + 3] = vR.toByte()
                    out[outPos + 4] = (vR ushr 8).toByte()
                    out[outPos + 5] = (vR ushr 16).toByte()
                    inPos += 2
                    outPos += 6
                }
                return
            }
            if (ch == 2) {
                var gain = startGain
                var inPos = 0
                var outPos = 0
                val totalSamples = validFrames shl 1
                while (inPos < totalSamples) {
                    gain += step
                    val vL = quantizeSample24(samples[inPos], gain)
                    out[outPos] = vL.toByte()
                    out[outPos + 1] = (vL ushr 8).toByte()
                    out[outPos + 2] = (vL ushr 16).toByte()
                    val vR = quantizeSample24(samples[inPos + 1], gain)
                    out[outPos + 3] = vR.toByte()
                    out[outPos + 4] = (vR ushr 8).toByte()
                    out[outPos + 5] = (vR ushr 16).toByte()
                    inPos += 2
                    outPos += 6
                }
                return
            }
            var gain = if (steady) targetGain else startGain
            var inPos = 0
            var outPos = 0
            var frame = 0
            while (frame < validFrames) {
                if (!steady) gain += step
                var c = 0
                while (c < ch) {
                    val v = quantizeSample24(samples[inPos++], gain)
                    out[outPos++] = v.toByte()
                    out[outPos++] = (v ushr 8).toByte()
                    out[outPos++] = (v ushr 16).toByte()
                    c++
                }
                frame++
            }
        }

        private fun quantize16Le(
            samples: FloatArray,
            validFrames: Int,
            ch: Int,
            startGain: Float,
            targetGain: Float,
            step: Float,
            steady: Boolean,
            out: ByteArray,
        ) {
            if (ch == 2 && steady) {
                var inPos = 0
                var outPos = 0
                val totalSamples = validFrames shl 1
                while (inPos < totalSamples) {
                    val vL = quantizeSample16(samples[inPos], targetGain)
                    out[outPos] = vL.toByte()
                    out[outPos + 1] = (vL ushr 8).toByte()
                    val vR = quantizeSample16(samples[inPos + 1], targetGain)
                    out[outPos + 2] = vR.toByte()
                    out[outPos + 3] = (vR ushr 8).toByte()
                    inPos += 2
                    outPos += 4
                }
                return
            }
            if (ch == 2) {
                var gain = startGain
                var inPos = 0
                var outPos = 0
                val totalSamples = validFrames shl 1
                while (inPos < totalSamples) {
                    gain += step
                    val vL = quantizeSample16(samples[inPos], gain)
                    out[outPos] = vL.toByte()
                    out[outPos + 1] = (vL ushr 8).toByte()
                    val vR = quantizeSample16(samples[inPos + 1], gain)
                    out[outPos + 2] = vR.toByte()
                    out[outPos + 3] = (vR ushr 8).toByte()
                    inPos += 2
                    outPos += 4
                }
                return
            }
            var gain = if (steady) targetGain else startGain
            var inPos = 0
            var outPos = 0
            var frame = 0
            while (frame < validFrames) {
                if (!steady) gain += step
                var c = 0
                while (c < ch) {
                    val v = quantizeSample16(samples[inPos++], gain)
                    out[outPos++] = v.toByte()
                    out[outPos++] = (v ushr 8).toByte()
                    c++
                }
                frame++
            }
        }

        private fun quantizeSample24(raw: Float, gain: Float): Int {
            if (!raw.isFinite()) return 0
            val scaled = raw * gain
            if (scaled >= 1f) return 8_388_607
            if (scaled <= -1f) return -8_388_607
            val f = scaled * SCALE_24
            return (if (f >= 0f) f + 0.5f else f - 0.5f).toInt()
        }

        private fun quantizeSample16(raw: Float, gain: Float): Int {
            if (!raw.isFinite()) return 0
            val scaled = raw * gain
            if (scaled >= 1f) return 32_767
            if (scaled <= -1f) return -32_767
            val f = scaled * SCALE_16
            return (if (f >= 0f) f + 0.5f else f - 0.5f).toInt()
        }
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
