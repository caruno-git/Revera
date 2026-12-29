/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.revera.desktop.contracts.DesktopLogEntry
import app.revera.desktop.contracts.DesktopLogLevel
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

internal object AudioTestFixtures {
    fun createTempWorkDir(prefix: String): File {
        val base = File(System.getProperty("java.io.tmpdir")).apply { mkdirs() }
        val dir = File(base, "$prefix-${System.nanoTime()}")
        dir.mkdirs()
        return dir
    }

    fun createPaths(root: File): DesktopPaths = DesktopPaths(
        configDir = File(root, "config"),
        dataDir = File(root, "data"),
        cacheDir = File(root, "cache"),
        logsDir = File(root, "logs"),
        extensionsDir = File(root, "extensions"),
        downloadsDir = File(root, "downloads"),
        browserProfileDir = File(root, "browser"),
        lyricsCacheDir = File(root, "lyrics-cache"),
        streamCacheDir = File(root, "stream-cache"),
    ).also { it.ensureDirectories() }

    fun sineStereo(
        sampleRateHz: Int,
        frames: Int,
        freqLeftHz: Double,
        freqRightHz: Double = freqLeftHz,
        ampLeft: Float = 0.5f,
        ampRight: Float = ampLeft,
    ): FloatArray {
        val out = FloatArray(frames * 2)
        for (i in 0 until frames) {
            val t = i.toDouble() / sampleRateHz
            out[i * 2] = (ampLeft * sin(2.0 * PI * freqLeftHz * t)).toFloat()
            out[i * 2 + 1] = (ampRight * sin(2.0 * PI * freqRightHz * t)).toFloat()
        }
        return out
    }

    fun buildWavBytes(
        sampleRateHz: Int,
        channels: Int,
        frames: Int,
        bitsPerSample: Int = 16,
        ieeeFloat: Boolean = false,
        freqLeftHz: Double = 440.0,
        freqRightHz: Double = 660.0,
        amplitude: Double = 0.5,
    ): ByteArray {
        val bytesPerSample = bitsPerSample / 8
        val blockAlign = channels * bytesPerSample
        val byteRate = sampleRateHz * blockAlign
        val dataSize = frames * blockAlign
        val riffSize = 36 + dataSize

        val out = ByteArrayOutputStream(44 + dataSize)
        val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        hdr.put("RIFF".toByteArray(Charsets.US_ASCII))
        hdr.putInt(riffSize)
        hdr.put("WAVE".toByteArray(Charsets.US_ASCII))
        hdr.put("fmt ".toByteArray(Charsets.US_ASCII))
        hdr.putInt(16)
        hdr.putShort((if (ieeeFloat) 3 else 1).toShort())
        hdr.putShort(channels.toShort())
        hdr.putInt(sampleRateHz)
        hdr.putInt(byteRate)
        hdr.putShort(blockAlign.toShort())
        hdr.putShort(bitsPerSample.toShort())
        hdr.put("data".toByteArray(Charsets.US_ASCII))
        hdr.putInt(dataSize)
        out.write(hdr.array())

        val sampleBuf = ByteBuffer.allocate(blockAlign).order(ByteOrder.LITTLE_ENDIAN)
        for (f in 0 until frames) {
            val t = f.toDouble() / sampleRateHz
            sampleBuf.clear()
            for (c in 0 until channels) {
                val freq = if (c == 0) freqLeftHz else freqRightHz
                val sample = amplitude * sin(2.0 * PI * freq * t)
                when {
                    ieeeFloat && bitsPerSample == 32 -> sampleBuf.putFloat(sample.toFloat())
                    bitsPerSample == 16 -> {
                        val s16 = (sample * 32767.0).roundToInt().coerceIn(-32768, 32767)
                        sampleBuf.putShort(s16.toShort())
                    }
                    bitsPerSample == 24 -> {
                        val s24 = (sample * 8_388_607.0).roundToInt().coerceIn(-8_388_608, 8_388_607)
                        sampleBuf.put((s24 and 0xFF).toByte())
                        sampleBuf.put(((s24 shr 8) and 0xFF).toByte())
                        sampleBuf.put(((s24 shr 16) and 0xFF).toByte())
                    }
                    else -> {
                        val s32 = (sample * 2_147_483_647.0).toLong().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
                        sampleBuf.putInt(s32)
                    }
                }
            }
            out.write(sampleBuf.array())
        }
        return out.toByteArray()
    }

    fun rms(samples: FloatArray, frameCount: Int, channels: Int, channelIndex: Int = 0): Double {
        if (frameCount <= 0) return 0.0
        var sumSq = 0.0
        for (f in 0 until frameCount) {
            val s = samples[f * channels + channelIndex].toDouble()
            sumSq += s * s
        }
        return kotlin.math.sqrt(sumSq / frameCount)
    }

    fun estimateFrequencyHz(
        samples: FloatArray,
        frameCount: Int,
        channels: Int,
        sampleRateHz: Int,
        skipLeadingFrames: Int = 0,
    ): Double {
        val start = skipLeadingFrames.coerceIn(0, (frameCount - 2).coerceAtLeast(0))
        var crossings = 0
        var prev = samples[start * channels]
        for (f in (start + 1) until frameCount) {
            val cur = samples[f * channels]
            if (prev <= 0f && cur > 0f) {
                crossings++
            }
            prev = cur
        }
        val measuredSec = (frameCount - start).toDouble() / sampleRateHz
        return if (measuredSec > 0.0) crossings / measuredSec else 0.0
    }

    class FakeSettingsStore(initial: DesktopSettings = DesktopSettings()) : DesktopSettingsStore {
        private val state = MutableStateFlow(initial)
        override val settings: StateFlow<DesktopSettings> = state.asStateFlow()

        override fun current(): DesktopSettings = state.value

        override suspend fun update(transform: (DesktopSettings) -> DesktopSettings): DesktopSettings {
            val next = transform(state.value)
            state.value = next
            return next
        }

        override suspend fun reload(): DesktopSettings = state.value

        override suspend fun reset(): DesktopSettings {
            val fresh = DesktopSettings()
            state.value = fresh
            return fresh
        }
    }

    class FakeLogger : DesktopLogger {
        private val _entries = MutableStateFlow<List<DesktopLogEntry>>(emptyList())
        override val entries: StateFlow<List<DesktopLogEntry>> = _entries.asStateFlow()

        override fun log(level: DesktopLogLevel, tag: String, message: String, throwable: Throwable?) {
            val item = DesktopLogEntry(System.currentTimeMillis(), level, tag, message)
            _entries.value = _entries.value + item
        }

        override suspend fun exportDiagnostics(destination: File): File {
            destination.writeText(_entries.value.joinToString("\n") { "${it.level} ${it.tag}: ${it.message}" })
            return destination
        }
    }
}
