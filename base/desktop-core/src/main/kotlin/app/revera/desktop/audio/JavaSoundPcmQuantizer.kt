/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

/**
 * Click-free Float32-to-signed-little-endian PCM quantizer (16-bit and 24-bit) with
 * linear per-frame volume ramping and stereo steady-gain fast paths.
 */
internal object JavaSoundPcmQuantizer {
    private const val SCALE_16: Float = 32_767f
    private const val SCALE_24: Float = 8_388_607f

    fun quantizeFloatToPcmLe(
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
