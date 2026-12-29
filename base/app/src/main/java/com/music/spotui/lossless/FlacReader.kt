package com.music.spotui.lossless

/**
 * Clean-room FLAC STREAMINFO header parser.
 * Reads sample rate, channel count, bits-per-sample, and total sample count directly
 * from the 34-byte STREAMINFO metadata block following the `fLaC` magic header.
 */
object FlacReader {
    private val MAGIC = byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte())

    fun parseHeader(bytes: ByteArray, offset: Int = 0): StreamAudioHeader? {
        // Need 4 bytes magic + 4 bytes block header + 34 bytes STREAMINFO = 42 bytes.
        if (offset < 0 || bytes.size - offset < 42) return null
        for (i in 0 until 4) {
            if (bytes[offset + i] != MAGIC[i]) return null
        }

        val blockHeader = bytes[offset + 4].toInt() and 0xFF
        val blockType = blockHeader and 0x7F
        if (blockType != 0) return null // 0 == STREAMINFO

        val blockLen = ((bytes[offset + 5].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 6].toInt() and 0xFF) shl 8) or
            (bytes[offset + 7].toInt() and 0xFF)
        if (blockLen < 34) return null

        val s = offset + 8
        // STREAMINFO layout:
        // [0..1] min block size, [2..3] max block size
        // [4..6] min frame size, [7..9] max frame size
        // [10..17] 20-bit sampleRate | 3-bit (channels-1) | 5-bit (bps-1) | 36-bit totalSamples
        val b10 = (bytes[s + 10].toInt() and 0xFF).toLong()
        val b11 = (bytes[s + 11].toInt() and 0xFF).toLong()
        val b12 = (bytes[s + 12].toInt() and 0xFF).toLong()
        val b13 = (bytes[s + 13].toInt() and 0xFF).toLong()
        val b14 = (bytes[s + 14].toInt() and 0xFF).toLong()
        val b15 = (bytes[s + 15].toInt() and 0xFF).toLong()
        val b16 = (bytes[s + 16].toInt() and 0xFF).toLong()
        val b17 = (bytes[s + 17].toInt() and 0xFF).toLong()

        val sampleRate = ((b10 shl 12) or (b11 shl 4) or (b12 ushr 4)).toInt()
        val channels = (((b12 ushr 1) and 0x07L) + 1L).toInt()
        val bitsPerSample = ((((b12 and 0x01L) shl 4) or (b13 ushr 4)) + 1L).toInt()
        val totalSamples = ((b13 and 0x0FL) shl 32) or
            (b14 shl 24) or (b15 shl 16) or (b16 shl 8) or b17

        if (sampleRate <= 0 || channels <= 0 || bitsPerSample <= 0) return null
        return StreamAudioHeader(
            codec = StreamAudioHeader.Codec.FLAC,
            sampleRateHz = sampleRate,
            bitsPerSample = bitsPerSample,
            channels = channels,
            totalSamples = totalSamples,
        )
    }
}
