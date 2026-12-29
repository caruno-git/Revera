package com.music.spotui.karaoke

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.exp

/**
 * Real-time stereo karaoke / vocal-attenuation Media3 [AudioProcessor].
 *
 * Uses Mid/Side separation with a low-pass bass preservation crossover (~180 Hz)
 * so center-panned vocals are attenuated while kick drum and sub-bass stay intact.
 * Works immediately without an ONNX model; can be swapped with offline [MdxStft] stems.
 */
@OptIn(UnstableApi::class)
class KaraokeAudioProcessor : BaseAudioProcessor() {

    /** 0.0 = original mix, 1.0 = maximum center-vocal suppression. */
    @Volatile
    var vocalSuppression: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
        }

    private var lpAlpha = 0.025f
    private var lpState = 0f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount != 2) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        val fc = 180.0
        lpAlpha = (1.0 - exp(-2.0 * PI * fc / inputAudioFormat.sampleRate.coerceAtLeast(8000))).toFloat()
        lpState = 0f
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val amount = vocalSuppression
        if (amount <= 0.001f) {
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }

        val frames = remaining ushr 2
        val frameBytes = frames shl 2
        val out = replaceOutputBuffer(frameBytes)
        val midGain = 1f - amount
        val alpha = lpAlpha
        var state = lpState
        for (i in 0 until frames) {
            val lRaw = inputBuffer.short.toInt()
            val rRaw = inputBuffer.short.toInt()

            val mid = (lRaw + rRaw) * INV_65536
            val side = (lRaw - rRaw) * INV_65536

            // Preserve low-end punch (<180 Hz) in the center channel.
            state += alpha * (mid - state)
            val processedMid = state + (mid - state) * midGain

            val outL = (processedMid + side).coerceIn(-1f, 1f)
            val outR = (processedMid - side).coerceIn(-1f, 1f)

            out.putShort((outL * 32767f).toInt().toShort())
            out.putShort((outR * 32767f).toInt().toShort())
        }
        if (remaining > frameBytes) inputBuffer.position(inputBuffer.limit())
        lpState = state
        out.flip()
    }

    override fun onFlush() { lpState = 0f }

    override fun onReset() { lpState = 0f }

    private companion object {
        const val INV_65536 = 1f / 65536f
    }
}
