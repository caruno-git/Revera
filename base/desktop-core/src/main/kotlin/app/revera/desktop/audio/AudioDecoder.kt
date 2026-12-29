/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import java.io.Closeable
import java.io.File
import java.io.IOException

data class AudioStreamInfo(
    val sampleRateHz: Int,
    val channels: Int,
    val bitDepth: Int,
    val durationMs: Long,
    val bitrateKbps: Int,
    val codec: String,
    val container: String,
    val decoderBackend: String,
)

interface PcmAudioDecoder : Closeable {
    val info: AudioStreamInfo

    /**
     * Decodes up to [maxFrames] interleaved float32 frames into [outInterleavedFloat].
     * Returns frames decoded (> 0), or 0 when end of stream is reached.
     */
    fun readFrames(outInterleavedFloat: FloatArray, maxFrames: Int): Int

    /** Seeks to [positionMs] in the source timeline; returns true on success. */
    fun seekMs(positionMs: Long): Boolean
}

object AudioDecoderFactory {
    fun openFile(file: File): PcmAudioDecoder {
        if (!file.isFile) {
            throw IOException("Audio file not found: ${file.path}")
        }
        val ext = file.extension.lowercase()
        if (NativeDesktopDecoder.isAvailable) {
            val nativeDecoder = NativeDesktopDecoder.openFile(file)
            if (nativeDecoder != null) {
                return nativeDecoder
            }
        }
        return WavPcmDecoder.openFile(file, containerHint = ext)
    }

    fun openBytes(
        bytes: ByteArray,
        hintExt: String? = null,
        containerHint: String = "",
    ): PcmAudioDecoder {
        if (bytes.isEmpty()) {
            throw IOException("Empty audio buffer")
        }
        val normalizedHint = hintExt?.trim()?.trimStart('.')?.lowercase()?.ifBlank { null }
        val container = containerHint.ifBlank { normalizedHint.orEmpty() }
        if (NativeDesktopDecoder.isAvailable) {
            val nativeDecoder = NativeDesktopDecoder.openBytes(bytes, normalizedHint, container)
            if (nativeDecoder != null) {
                return nativeDecoder
            }
        }
        return WavPcmDecoder.openBytes(bytes, containerHint = container)
    }

    fun probeFile(file: File): AudioStreamInfo? {
        if (!file.isFile) return null
        return try {
            openFile(file).use { it.info }
        } catch (_: IOException) {
            null
        }
    }
}
