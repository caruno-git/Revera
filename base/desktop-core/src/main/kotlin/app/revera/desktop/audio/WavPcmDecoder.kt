/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.UnsupportedAudioFileException

/**
 * Pure-JVM WAV decoder (8/16/24/32-bit PCM & 32-bit IEEE float) with JavaSound fallback
 * so audio playback works even when the native decoder library is unavailable.
 */
object WavPcmDecoder {
    private const val FORMAT_PCM = 1
    private const val FORMAT_IEEE_FLOAT = 3
    private const val FORMAT_EXTENSIBLE = 0xFFFE

    fun openFile(file: File, containerHint: String = ""): PcmAudioDecoder {
        if (!file.isFile) {
            throw IOException("Audio file does not exist: ${file.path}")
        }
        val raf = RandomAccessFile(file, "r")
        val header = try {
            parseWavHeader(
                totalLength = raf.length(),
                readAt = { offset, dst, len ->
                    raf.seek(offset)
                    readFully(raf, dst, len)
                },
            )
        } catch (e: IOException) {
            raf.close()
            throw e
        }
        if (header != null) {
            return FileWavDecoder(raf, header)
        }
        raf.close()
        return openJavaSoundFile(file, containerHint)
    }

    fun openBytes(bytes: ByteArray, containerHint: String = ""): PcmAudioDecoder {
        val header = parseWavHeader(
            totalLength = bytes.size.toLong(),
            readAt = { offset, dst, len ->
                val start = offset.toInt()
                if (start < 0 || start + len > bytes.size) {
                    false
                } else {
                    bytes.copyInto(dst, 0, start, start + len)
                    true
                }
            },
        )
        if (header != null) {
            return ByteArrayWavDecoder(bytes, header)
        }
        return openJavaSoundBytes(bytes, containerHint)
    }

    private data class WavHeader(
        val audioFormat: Int,
        val channels: Int,
        val sampleRate: Int,
        val bitsPerSample: Int,
        val blockAlign: Int,
        val dataOffset: Long,
        val dataSize: Long,
        val totalLength: Long,
    ) {
        val bytesPerSample: Int get() = bitsPerSample / 8
        val totalFrames: Long get() = if (blockAlign > 0) dataSize / blockAlign else 0L

        fun toStreamInfo(): AudioStreamInfo {
            val durationMs = if (sampleRate > 0) (totalFrames * 1000L) / sampleRate else 0L
            val bitrateKbps = if (durationMs > 0L) ((totalLength * 8L) / durationMs).toInt() else 0
            return AudioStreamInfo(
                sampleRateHz = sampleRate,
                channels = channels,
                bitDepth = bitsPerSample,
                durationMs = durationMs,
                bitrateKbps = bitrateKbps,
                codec = if (audioFormat == FORMAT_IEEE_FLOAT) "pcm_f32" else "pcm",
                container = "wav",
                decoderBackend = "JVM WAV",
            )
        }
    }

    private fun parseWavHeader(
        totalLength: Long,
        readAt: (offset: Long, dst: ByteArray, len: Int) -> Boolean,
    ): WavHeader? {
        if (totalLength < 44L) return null
        val riff = ByteArray(12)
        if (!readAt(0L, riff, 12)) return null
        if (asciiTag(riff, 0) != "RIFF" || asciiTag(riff, 8) != "WAVE") return null

        var formatTag = -1
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0
        var blockAlign = 0
        var dataOffset = -1L
        var dataSize = 0L

        val chunkHdr = ByteArray(8)
        var pos = 12L
        while (pos + 8L <= totalLength) {
            if (!readAt(pos, chunkHdr, 8)) break
            val id = asciiTag(chunkHdr, 0)
            val chunkSize = readUInt32Le(chunkHdr, 4)
            val payloadOffset = pos + 8L
            val clampedSize = minOf(chunkSize, (totalLength - payloadOffset).coerceAtLeast(0L))

            if (id == "fmt " && clampedSize >= 16L) {
                val fmtLen = minOf(clampedSize.toInt(), 40)
                val fmt = ByteArray(fmtLen)
                if (!readAt(payloadOffset, fmt, fmtLen)) return null
                var rawTag = readUInt16Le(fmt, 0)
                channels = readUInt16Le(fmt, 2)
                sampleRate = readUInt32Le(fmt, 4).toInt()
                blockAlign = readUInt16Le(fmt, 12)
                bitsPerSample = readUInt16Le(fmt, 14)
                if (rawTag == FORMAT_EXTENSIBLE && fmtLen >= 40) {
                    val subTag = readUInt16Le(fmt, 24)
                    rawTag = subTag
                }
                formatTag = rawTag
            } else if (id == "data") {
                dataOffset = payloadOffset
                dataSize = clampedSize
                if (formatTag != -1) break
            }

            val paddedSize = chunkSize + (chunkSize and 1L)
            if (paddedSize < 0L || payloadOffset + paddedSize <= pos) break
            pos = payloadOffset + paddedSize
        }

        if (dataOffset < 0L || channels !in 1..8 || sampleRate <= 0) return null
        val supportedPcm = formatTag == FORMAT_PCM && (bitsPerSample == 8 || bitsPerSample == 16 || bitsPerSample == 24 || bitsPerSample == 32)
        val supportedFloat = formatTag == FORMAT_IEEE_FLOAT && bitsPerSample == 32
        if (!supportedPcm && !supportedFloat) return null
        val expectedAlign = channels * (bitsPerSample / 8)
        val effectiveAlign = if (blockAlign >= expectedAlign) blockAlign else expectedAlign
        return WavHeader(
            audioFormat = formatTag,
            channels = channels,
            sampleRate = sampleRate,
            bitsPerSample = bitsPerSample,
            blockAlign = effectiveAlign,
            dataOffset = dataOffset,
            dataSize = dataSize,
            totalLength = totalLength,
        )
    }

    private fun decodeSamples(
        header: WavHeader,
        raw: ByteArray,
        frames: Int,
        out: FloatArray,
    ) {
        val channels = header.channels
        val blockAlign = header.blockAlign
        val bps = header.bytesPerSample
        val isFloat = header.audioFormat == FORMAT_IEEE_FLOAT
        var outIdx = 0
        for (f in 0 until frames) {
            val frameBase = f * blockAlign
            for (c in 0 until channels) {
                val off = frameBase + c * bps
                val sample = when {
                    isFloat -> {
                        val bits = (raw[off].toInt() and 0xFF) or
                            ((raw[off + 1].toInt() and 0xFF) shl 8) or
                            ((raw[off + 2].toInt() and 0xFF) shl 16) or
                            ((raw[off + 3].toInt() and 0xFF) shl 24)
                        val v = Float.fromBits(bits)
                        if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f
                    }
                    header.bitsPerSample == 8 -> {
                        ((raw[off].toInt() and 0xFF) - 128) * (1f / 128f)
                    }
                    header.bitsPerSample == 16 -> {
                        val lo = raw[off].toInt() and 0xFF
                        val hi = raw[off + 1].toInt()
                        ((hi shl 8) or lo) * (1f / 32768f)
                    }
                    header.bitsPerSample == 24 -> {
                        val b0 = raw[off].toInt() and 0xFF
                        val b1 = raw[off + 1].toInt() and 0xFF
                        val b2 = raw[off + 2].toInt()
                        val signed24 = (b2 shl 16) or (b1 shl 8) or b0
                        signed24 * (1f / 8_388_608f)
                    }
                    else -> {
                        val signed32 = (raw[off].toInt() and 0xFF) or
                            ((raw[off + 1].toInt() and 0xFF) shl 8) or
                            ((raw[off + 2].toInt() and 0xFF) shl 16) or
                            (raw[off + 3].toInt() shl 24)
                        (signed32.toDouble() / 2_147_483_648.0).toFloat()
                    }
                }
                out[outIdx++] = sample
            }
        }
    }

    private class FileWavDecoder(
        private val raf: RandomAccessFile,
        private val header: WavHeader,
    ) : PcmAudioDecoder {
        override val info: AudioStreamInfo = header.toStreamInfo()
        private var currentFrame = 0L
        private var scratch = ByteArray(0)
        private var closed = false

        init {
            raf.seek(header.dataOffset)
        }

        override fun readFrames(outInterleavedFloat: FloatArray, maxFrames: Int): Int {
            if (closed || maxFrames <= 0) return 0
            val capacityFrames = outInterleavedFloat.size / header.channels
            val remainingFrames = (header.totalFrames - currentFrame).coerceAtLeast(0L)
            val toRead = minOf(maxFrames.toLong(), capacityFrames.toLong(), remainingFrames).toInt()
            if (toRead <= 0) return 0
            val byteCount = toRead * header.blockAlign
            if (scratch.size < byteCount) {
                scratch = ByteArray(byteCount)
            }
            var filled = 0
            while (filled < byteCount) {
                val n = raf.read(scratch, filled, byteCount - filled)
                if (n < 0) break
                filled += n
            }
            val actualFrames = filled / header.blockAlign
            if (actualFrames <= 0) return 0
            decodeSamples(header, scratch, actualFrames, outInterleavedFloat)
            currentFrame += actualFrames
            return actualFrames
        }

        override fun seekMs(positionMs: Long): Boolean {
            if (closed) return false
            val targetFrame = ((positionMs.coerceAtLeast(0L) * header.sampleRate) / 1000L)
                .coerceIn(0L, header.totalFrames)
            val targetOffset = header.dataOffset + targetFrame * header.blockAlign
            raf.seek(targetOffset)
            currentFrame = targetFrame
            return true
        }

        override fun close() {
            if (!closed) {
                closed = true
                raf.close()
            }
        }
    }

    private class ByteArrayWavDecoder(
        private val bytes: ByteArray,
        private val header: WavHeader,
    ) : PcmAudioDecoder {
        override val info: AudioStreamInfo = header.toStreamInfo()
        private var currentFrame = 0L
        private var scratch = ByteArray(0)
        private var closed = false

        override fun readFrames(outInterleavedFloat: FloatArray, maxFrames: Int): Int {
            if (closed || maxFrames <= 0) return 0
            val capacityFrames = outInterleavedFloat.size / header.channels
            val remainingFrames = (header.totalFrames - currentFrame).coerceAtLeast(0L)
            val toRead = minOf(maxFrames.toLong(), capacityFrames.toLong(), remainingFrames).toInt()
            if (toRead <= 0) return 0
            val byteOffset = (header.dataOffset + currentFrame * header.blockAlign).toInt()
            val byteCount = toRead * header.blockAlign
            if (byteOffset + byteCount > bytes.size) return 0
            if (scratch.size < byteCount) {
                scratch = ByteArray(byteCount)
            }
            bytes.copyInto(scratch, 0, byteOffset, byteOffset + byteCount)
            decodeSamples(header, scratch, toRead, outInterleavedFloat)
            currentFrame += toRead
            return toRead
        }

        override fun seekMs(positionMs: Long): Boolean {
            if (closed) return false
            currentFrame = ((positionMs.coerceAtLeast(0L) * header.sampleRate) / 1000L)
                .coerceIn(0L, header.totalFrames)
            return true
        }

        override fun close() {
            closed = true
        }
    }

    private fun openJavaSoundFile(file: File, containerHint: String): PcmAudioDecoder {
        val opener = { AudioSystem.getAudioInputStream(file) }
        return JavaSoundFallbackDecoder(opener, file.length(), containerHint.ifBlank { file.extension.lowercase() })
    }

    private fun openJavaSoundBytes(bytes: ByteArray, containerHint: String): PcmAudioDecoder {
        val opener = { AudioSystem.getAudioInputStream(ByteArrayInputStream(bytes)) }
        return JavaSoundFallbackDecoder(opener, bytes.size.toLong(), containerHint.ifBlank { "audio" })
    }

    private class JavaSoundFallbackDecoder(
        private val openRaw: () -> AudioInputStream,
        byteLength: Long,
        container: String,
    ) : PcmAudioDecoder {
        private var pcmStream: AudioInputStream
        private val channels: Int
        private val sampleRate: Int
        private val frameBytes: Int
        private var scratch = ByteArray(0)
        private var closed = false
        override val info: AudioStreamInfo

        init {
            val opened = try {
                openConverted()
            } catch (e: UnsupportedAudioFileException) {
                throw IOException("Unsupported audio format: ${e.message}", e)
            }
            pcmStream = opened.first
            val fmt = opened.second
            channels = fmt.channels.coerceAtLeast(1)
            sampleRate = fmt.sampleRate.toInt().coerceAtLeast(8_000)
            frameBytes = channels * 2
            val frameLen = opened.third
            val durationMs = if (frameLen > 0L) (frameLen * 1000L) / sampleRate else 0L
            val bitrateKbps = if (durationMs > 0L && byteLength > 0L) ((byteLength * 8L) / durationMs).toInt() else 0
            info = AudioStreamInfo(
                sampleRateHz = sampleRate,
                channels = channels,
                bitDepth = 16,
                durationMs = durationMs,
                bitrateKbps = bitrateKbps,
                codec = "pcm",
                container = container,
                decoderBackend = "JavaSound",
            )
        }

        private fun openConverted(): Triple<AudioInputStream, AudioFormat, Long> {
            val base = openRaw()
            val baseFmt = base.format
            val targetFmt = AudioFormat(
                AudioFormat.Encoding.PCM_SIGNED,
                baseFmt.sampleRate,
                16,
                baseFmt.channels,
                baseFmt.channels * 2,
                baseFmt.sampleRate,
                false,
            )
            val converted = AudioSystem.getAudioInputStream(targetFmt, base)
            return Triple(converted, targetFmt, base.frameLength)
        }

        override fun readFrames(outInterleavedFloat: FloatArray, maxFrames: Int): Int {
            if (closed || maxFrames <= 0) return 0
            val capFrames = outInterleavedFloat.size / channels
            val targetFrames = minOf(maxFrames, capFrames)
            if (targetFrames <= 0) return 0
            val byteCount = targetFrames * frameBytes
            if (scratch.size < byteCount) {
                scratch = ByteArray(byteCount)
            }
            var filled = 0
            while (filled < byteCount) {
                val n = pcmStream.read(scratch, filled, byteCount - filled)
                if (n < 0) break
                filled += n
            }
            val frames = filled / frameBytes
            if (frames <= 0) return 0
            var outIdx = 0
            var inIdx = 0
            val totalSamples = frames * channels
            while (outIdx < totalSamples) {
                val lo = scratch[inIdx].toInt() and 0xFF
                val hi = scratch[inIdx + 1].toInt()
                outInterleavedFloat[outIdx++] = ((hi shl 8) or lo) * (1f / 32768f)
                inIdx += 2
            }
            return frames
        }

        override fun seekMs(positionMs: Long): Boolean {
            if (closed) return false
            return try {
                pcmStream.close()
                pcmStream = openConverted().first
                val targetBytes = ((positionMs.coerceAtLeast(0L) * sampleRate) / 1000L) * frameBytes
                var remaining = targetBytes
                val skipBuf = ByteArray(8192)
                while (remaining > 0L) {
                    val chunk = minOf(remaining, skipBuf.size.toLong()).toInt()
                    val n = pcmStream.read(skipBuf, 0, chunk)
                    if (n <= 0) break
                    remaining -= n
                }
                true
            } catch (_: IOException) {
                false
            } catch (_: UnsupportedAudioFileException) {
                false
            }
        }

        override fun close() {
            if (!closed) {
                closed = true
                try {
                    pcmStream.close()
                } catch (_: IOException) {
                    // Best-effort close on stream teardown.
                }
            }
        }
    }

    private fun readFully(raf: RandomAccessFile, dst: ByteArray, len: Int): Boolean {
        var read = 0
        while (read < len) {
            val n = raf.read(dst, read, len - read)
            if (n < 0) return false
            read += n
        }
        return true
    }

    private fun asciiTag(buf: ByteArray, offset: Int): String =
        String(buf, offset, 4, Charsets.US_ASCII)

    private fun readUInt16Le(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or ((buf[offset + 1].toInt() and 0xFF) shl 8)

    private fun readUInt32Le(buf: ByteArray, offset: Int): Long =
        (buf[offset].toLong() and 0xFFL) or
            ((buf[offset + 1].toLong() and 0xFFL) shl 8) or
            ((buf[offset + 2].toLong() and 0xFFL) shl 16) or
            ((buf[offset + 3].toLong() and 0xFFL) shl 24)
}
