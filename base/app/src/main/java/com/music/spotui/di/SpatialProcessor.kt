package com.music.spotui.di

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** The stereo width the local player's spatial stage follows; null: off (see EqualizerPref). Read on the audio thread. */
object Spatial {
    /** 1 is the song as it came; above, the sides are brought out. */
    const val MIN_WIDTH = 1.1f
    const val MAX_WIDTH = 2.5f
    const val DEFAULT_WIDTH = 1.6f
    @Volatile var current: Float? = null
}

/**
 * Mid/side stereo widener for ExoPlayer's audio chain (stereo 16-bit and float PCM).
 * Off or settled at width 1 performs exact zero-DSP copy; peaks are limited at -0.1 dBFS.
 */
@UnstableApi
class SpatialProcessor(private val source: () -> Float? = { Spatial.current }) : BaseAudioProcessor() {
    private var float = false
    private var width = 1f
    private var cachedWidth = 1f
    private var cachedGain = 1f
    private var limiterGain = 1f
    private var release = 0f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val enc = inputAudioFormat.encoding
        if (!AudioProcessorSupport.isSupportedPcmEncoding(enc) || inputAudioFormat.channelCount != 2 || inputAudioFormat.sampleRate <= 0) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        float = enc == C.ENCODING_PCM_FLOAT
        // Back up in about 200 ms once a peak has passed.
        release = AudioProcessorSupport.expSmoothingFactorF(0.2f, inputAudioFormat.sampleRate)
        return inputAudioFormat
    }

    override fun onFlush() {
        // A new stream (or a seek) starts at the width, not gliding to it.
        width = target()
        limiterGain = 1f
    }

    override fun onReset() {
        width = 1f; cachedWidth = 1f; cachedGain = 1f; limiterGain = 1f
    }

    private fun target(): Float = source()?.coerceIn(1f, Spatial.MAX_WIDTH) ?: 1f

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val target = target()
        if (target == 1f && abs(width - 1f) < SETTLED && limiterGain > 1f - SETTLED) {
            // Exact copy: nothing heard is changed, nothing computed.
            width = 1f; limiterGain = 1f
            val out = replaceOutputBuffer(inputBuffer.remaining())
            out.put(inputBuffer)
            out.flip()
            return
        }
        val frameBytes = AudioProcessorSupport.bytesPerSample(float) * 2
        val frames = inputBuffer.remaining() / frameBytes
        if (frames == 0) return
        val out = replaceOutputBuffer(frames * frameBytes)
        inputBuffer.order(ByteOrder.nativeOrder())
        var left = frames
        while (left > 0) {
            val block = min(left, GLIDE_FRAMES)
            if (width != target) {
                width += (target - width) * GLIDE_RATE
                if (abs(target - width) < SETTLED) width = target
            }
            // Back at width 1, nothing can go past full scale any more: the limiter lets go as fast
            // as a width glides, and the copy takes over once it has.
            val unwinding = width == 1f
            if (unwinding) limiterGain += (1f - limiterGain) * GLIDE_RATE
            if (width != cachedWidth) {
                cachedWidth = width
                cachedGain = makeup(width)
            }
            val gain = cachedGain
            val cSame = 0.5f * (1f + width) * gain
            val cCross = 0.5f * (1f - width) * gain
            var lim = limiterGain
            val rel = release
            if (float) {
                for (f in 0 until block) {
                    val l = inputBuffer.float
                    val r = inputBuffer.float
                    val outL = l * cSame + r * cCross
                    val outR = r * cSame + l * cCross
                    if (!unwinding) lim = updateLimiter(outL, outR, lim, rel)
                    out.putFloat(outL * lim)
                    out.putFloat(outR * lim)
                }
            } else {
                for (f in 0 until block) {
                    val l = inputBuffer.short * AudioProcessorSupport.PCM_16_INV_SCALE_F
                    val r = inputBuffer.short * AudioProcessorSupport.PCM_16_INV_SCALE_F
                    val outL = l * cSame + r * cCross
                    val outR = r * cSame + l * cCross
                    if (!unwinding) lim = updateLimiter(outL, outR, lim, rel)
                    out.putShort(AudioProcessorSupport.floatToPcm16(outL * lim))
                    out.putShort(AudioProcessorSupport.floatToPcm16(outR * lim))
                }
            }
            limiterGain = lim
            left -= block
        }
        out.flip()
    }

    private fun updateLimiter(outL: Float, outR: Float, currentLim: Float, rel: Float): Float {
        val peak = max(abs(outL), abs(outR))
        var lim = currentLim + (1f - currentLim) * rel
        if (peak * lim > AudioProcessorSupport.LIMITER_CEILING_F) lim = AudioProcessorSupport.LIMITER_CEILING_F / peak
        return lim
    }

    companion object {
        /**
         * The level the whole is turned down to at [width]: a quarter of what the side gained, so a
         * centred voice stays close to where it was (0.8, -1.9 dB, at width 2) and the limiter is
         * left the rare peaks of a hard-panned sound.
         */
        internal fun makeup(width: Float): Float = 1f / (1f + (width - 1f) * 0.25f)

        private const val GLIDE_FRAMES = 64
        private const val GLIDE_RATE = 0.08f
        private const val SETTLED = 0.001f
    }
}
