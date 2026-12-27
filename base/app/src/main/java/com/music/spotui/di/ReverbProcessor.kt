package com.music.spotui.di

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Reverb parameters read by [ReverbProcessor] on the audio thread. Swapped whole, never mutated. */
class ReverbTuning(mix: Float, roomSize: Float, damping: Float) {
    val mix: Float = mix.coerceIn(Reverb.MIN_PARAM, Reverb.MAX_PARAM)
    val roomSize: Float = roomSize.coerceIn(Reverb.MIN_PARAM, Reverb.MAX_PARAM)
    val damping: Float = damping.coerceIn(Reverb.MIN_PARAM, Reverb.MAX_PARAM)
    val active: Boolean = this.mix > SETTLED_MIX

    companion object {
        internal const val SETTLED_MIX = 0.001f
    }
}

/** The reverb settings the local player's reverb stages follow; null: off (see EqualizerPref). */
object Reverb {
    const val MIN_PARAM = 0f
    const val MAX_PARAM = 1f
    @Volatile var current: ReverbTuning? = null
}

/**
 * Built-in stereo Freeverb for the local player (8 parallel lowpass-feedback combs + 4 series
 * Schroeder allpasses per channel, 16-bit and float PCM stereo/mono). Inactive bypasses bit-exact.
 */
@UnstableApi
class ReverbProcessor(private val source: () -> ReverbTuning? = { Reverb.current }) : BaseAudioProcessor() {
    private class CombFilter(length: Int) {
        val buffer = FloatArray(length)
        var index = 0
        var store = 0f

        fun clear() { buffer.fill(0f); index = 0; store = 0f }

        fun process(input: Float, feedback: Float, damp1: Float, damp2: Float): Float {
            val out = buffer[index]
            val filtered = out * damp2 + store * damp1
            store = if (abs(filtered) < AudioProcessorSupport.DENORMAL_FLOOR_F) 0f else filtered
            val next = input + store * feedback
            buffer[index] = if (abs(next) < AudioProcessorSupport.DENORMAL_FLOOR_F) 0f else next
            index++
            if (index >= buffer.size) index = 0
            return out
        }
    }

    private class AllpassFilter(length: Int) {
        val buffer = FloatArray(length)
        var index = 0

        fun clear() { buffer.fill(0f); index = 0 }

        fun process(input: Float): Float {
            val bufOut = buffer[index]
            val v = input + bufOut * ALLPASS_FEEDBACK
            buffer[index] = if (abs(v) < AudioProcessorSupport.DENORMAL_FLOOR_F) 0f else v
            index++
            if (index >= buffer.size) index = 0
            return bufOut - v * ALLPASS_FEEDBACK
        }
    }

    private var channels = 0
    private var sampleRate = 0
    private var isFloat = false
    private var pipelineActive = false
    private var refreshPending = false
    private var buffersDirty = false

    private var currentMix = 0f
    private var currentRoomSize = 0.5f
    private var currentDamping = 0.5f
    private var limiterGain = 1f
    private var limiterRelease = 0f

    private var allocatedRate = 0
    private var allocatedChannels = 0
    private var combsL: Array<CombFilter> = emptyArray()
    private var combsR: Array<CombFilter> = emptyArray()
    private var allpassesL: Array<AllpassFilter> = emptyArray()
    private var allpassesR: Array<AllpassFilter> = emptyArray()

    private fun target(): ReverbTuning? = source()?.takeIf { it.active }
    private fun isSettledOff(t: ReverbTuning?, lim: Float): Boolean =
        t == null && currentMix <= ReverbTuning.SETTLED_MIX && lim >= 1f - ReverbTuning.SETTLED_MIX

    private fun applyFormat(fmt: AudioProcessor.AudioFormat) {
        channels = fmt.channelCount
        sampleRate = fmt.sampleRate
        isFloat = fmt.encoding == C.ENCODING_PCM_FLOAT
        limiterRelease = AudioProcessorSupport.expSmoothingFactorF(LIMITER_RELEASE_SEC, sampleRate)
    }

    private fun resetToBypass() {
        currentMix = 0f
        limiterGain = 1f
        clearBuffers()
    }

    override fun isActive(): Boolean = super.isActive() && (target() != null || currentMix > ReverbTuning.SETTLED_MIX)

    /** Signals [com.music.spotui.automix.SegueSink] when reverb is enabled while PCM audio is already running. */
    internal fun consumePipelineRefreshRequest(): Boolean {
        if (!super.isActive() || pipelineActive || refreshPending || target() == null) return false
        refreshPending = true
        return true
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val enc = inputAudioFormat.encoding
        if (!AudioProcessorSupport.isSupportedPcmEncoding(enc) ||
            inputAudioFormat.channelCount !in 1..2 ||
            inputAudioFormat.sampleRate <= 0
        ) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        return inputAudioFormat
    }

    override fun onFlush() {
        val liveEngage = refreshPending
        refreshPending = false
        if (outputAudioFormat == AudioProcessor.AudioFormat.NOT_SET) {
            pipelineActive = false
            return
        }
        applyFormat(inputAudioFormat)
        clearBuffers()
        limiterGain = 1f

        val t = target()
        pipelineActive = t != null
        if (t != null) {
            ensureBuffers()
            currentRoomSize = t.roomSize
            currentDamping = t.damping
            // A live mid-song enable fades mix in from zero; a new stream or seek starts at target.
            currentMix = if (liveEngage) 0f else t.mix
        } else {
            currentMix = 0f
        }
    }

    override fun onReset() {
        channels = 0; sampleRate = 0; isFloat = false
        pipelineActive = false; refreshPending = false; buffersDirty = false
        currentMix = 0f; currentRoomSize = 0.5f; currentDamping = 0.5f
        limiterGain = 1f; limiterRelease = 0f
        allocatedRate = 0; allocatedChannels = 0
        combsL = emptyArray(); combsR = emptyArray()
        allpassesL = emptyArray(); allpassesR = emptyArray()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val t = target()
        if (isSettledOff(t, limiterGain)) {
            resetToBypass()
            val out = replaceOutputBuffer(inputBuffer.remaining())
            out.put(inputBuffer)
            out.flip()
            return
        }
        if (sampleRate <= 0 || channels !in 1..2) {
            val fmt = inputAudioFormat
            if (fmt == AudioProcessor.AudioFormat.NOT_SET || fmt.sampleRate <= 0 || fmt.channelCount !in 1..2) return
            applyFormat(fmt)
        }
        ensureBuffers()

        val frameBytes = AudioProcessorSupport.bytesPerSample(isFloat) * channels
        val frames = inputBuffer.remaining() / frameBytes
        if (frames == 0) return

        val out = replaceOutputBuffer(frames * frameBytes)
        inputBuffer.order(ByteOrder.nativeOrder())

        val targetMix = t?.mix ?: 0f
        val targetRoom = t?.roomSize ?: currentRoomSize
        val targetDamp = t?.damping ?: currentDamping
        val localCombsL = combsL
        val localCombsR = combsR
        val localAllpassesL = allpassesL
        val localAllpassesR = allpassesR
        val rel = limiterRelease
        var lim = limiterGain
        var left = frames
        buffersDirty = true

        while (left > 0) {
            if (isSettledOff(t, lim)) {
                resetToBypass()
                lim = 1f
                AudioProcessorSupport.copySlice(inputBuffer, out, left * frameBytes)
                break
            }
            val block = min(left, GLIDE_FRAMES)
            val glideAlpha = 1f - exp(-block / (GLIDE_TAU_SEC * sampleRate))
            currentMix = approach(currentMix, targetMix, glideAlpha)
            currentRoomSize = approach(currentRoomSize, targetRoom, glideAlpha)
            currentDamping = approach(currentDamping, targetDamp, glideAlpha)

            val unwinding = t == null && currentMix <= ReverbTuning.SETTLED_MIX
            if (unwinding) {
                currentMix = 0f
                lim += (1f - lim) * glideAlpha
                if (lim >= 1f - ReverbTuning.SETTLED_MIX) lim = 1f
            }

            val feedback = OFFSET_ROOM + currentRoomSize * SCALE_ROOM
            val damp1 = currentDamping * SCALE_DAMP
            val damp2 = 1f - damp1
            val angle = currentMix * HALF_PI
            val dry = cos(angle)
            val wet = sin(angle) * WET_GAIN
            val wet1 = wet * WET_MAIN
            val wet2 = wet * WET_CROSS

            if (channels == 2) {
                for (f in 0 until block) {
                    val l = readSample(inputBuffer)
                    val r = readSample(inputBuffer)
                    val inL = (l * STEREO_MAIN_IN + r * STEREO_CROSS_IN) * INPUT_GAIN
                    val inR = (r * STEREO_MAIN_IN + l * STEREO_CROSS_IN) * INPUT_GAIN
                    var accL = 0f
                    var accR = 0f
                    for (i in 0 until COMB_COUNT) {
                        accL += localCombsL[i].process(inL, feedback, damp1, damp2)
                        accR += localCombsR[i].process(inR, feedback, damp1, damp2)
                    }
                    var wetL = accL
                    var wetR = accR
                    for (i in 0 until ALLPASS_COUNT) {
                        wetL = localAllpassesL[i].process(wetL)
                        wetR = localAllpassesR[i].process(wetR)
                    }
                    var outL = l * dry + wetL * wet1 + wetR * wet2
                    var outR = r * dry + wetR * wet1 + wetL * wet2
                    if (!unwinding) lim = updateLimiter(max(abs(outL), abs(outR)), lim, rel)
                    outL *= lim
                    outR *= lim
                    writeSample(out, outL)
                    writeSample(out, outR)
                }
            } else {
                for (f in 0 until block) {
                    val m = readSample(inputBuffer)
                    val inM = m * INPUT_GAIN
                    var acc = 0f
                    for (i in 0 until COMB_COUNT) acc += localCombsL[i].process(inM, feedback, damp1, damp2)
                    var wetM = acc
                    for (i in 0 until ALLPASS_COUNT) wetM = localAllpassesL[i].process(wetM)
                    var outM = m * dry + wetM * wet
                    if (!unwinding) lim = updateLimiter(abs(outM), lim, rel)
                    outM *= lim
                    writeSample(out, outM)
                }
            }
            left -= block
        }

        limiterGain = lim
        if (isSettledOff(t, limiterGain)) resetToBypass()
        out.flip()
    }

    private fun updateLimiter(peak: Float, currentLim: Float, rel: Float): Float {
        var lim = currentLim + (1f - currentLim) * rel
        if (peak * lim > AudioProcessorSupport.LIMITER_CEILING_F) lim = AudioProcessorSupport.LIMITER_CEILING_F / peak
        return lim
    }

    private fun readSample(buffer: ByteBuffer): Float {
        if (!isFloat) return buffer.short * AudioProcessorSupport.PCM_16_INV_SCALE_F
        val v = buffer.float
        return if (v.isFinite()) v.coerceIn(-INPUT_CLAMP, INPUT_CLAMP) else 0f
    }

    private fun writeSample(buffer: ByteBuffer, sample: Float) {
        val safe = if (sample.isFinite()) sample.coerceIn(-1f, 1f) else 0f
        if (isFloat) buffer.putFloat(safe) else buffer.putShort(AudioProcessorSupport.floatToPcm16(safe))
    }

    private fun approach(current: Float, target: Float, alpha: Float): Float {
        if (current == target) return target
        val next = current + (target - current) * alpha
        return if (abs(target - next) < ReverbTuning.SETTLED_MIX) target else next
    }

    private fun ensureBuffers() {
        if (allocatedRate == sampleRate && allocatedChannels == channels && combsL.size == COMB_COUNT) return
        allocatedRate = sampleRate
        allocatedChannels = channels
        combsL = Array(COMB_COUNT) { i -> CombFilter(scaleDelay(COMB_TUNING[i], sampleRate)) }
        allpassesL = Array(ALLPASS_COUNT) { i -> AllpassFilter(scaleDelay(ALLPASS_TUNING[i], sampleRate)) }
        if (channels == 2) {
            combsR = Array(COMB_COUNT) { i -> CombFilter(scaleDelay(COMB_TUNING[i] + STEREO_SPREAD, sampleRate)) }
            allpassesR = Array(ALLPASS_COUNT) { i -> AllpassFilter(scaleDelay(ALLPASS_TUNING[i] + STEREO_SPREAD, sampleRate)) }
        } else {
            combsR = emptyArray()
            allpassesR = emptyArray()
        }
        buffersDirty = false
    }

    private fun clearBuffers() {
        if (!buffersDirty && combsL.isEmpty()) return
        for (comb in combsL) comb.clear()
        for (comb in combsR) comb.clear()
        for (ap in allpassesL) ap.clear()
        for (ap in allpassesR) ap.clear()
        buffersDirty = false
    }

    private companion object {
        val COMB_TUNING = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
        val ALLPASS_TUNING = intArrayOf(556, 441, 341, 225)
        const val COMB_COUNT = 8
        const val ALLPASS_COUNT = 4
        const val STEREO_SPREAD = 23
        const val REFERENCE_RATE = 44_100L

        const val INPUT_GAIN = 0.03f
        const val WET_GAIN = 3.0f
        const val WET_MAIN = 0.85f
        const val WET_CROSS = 0.15f
        const val STEREO_MAIN_IN = 0.7f
        const val STEREO_CROSS_IN = 0.3f
        const val OFFSET_ROOM = 0.70f
        const val SCALE_ROOM = 0.28f
        const val SCALE_DAMP = 0.60f
        const val ALLPASS_FEEDBACK = 0.5f

        const val GLIDE_FRAMES = 64
        const val GLIDE_TAU_SEC = 0.015f
        const val LIMITER_RELEASE_SEC = 0.2f
        const val INPUT_CLAMP = 16f
        const val HALF_PI = (PI / 2.0).toFloat()

        fun scaleDelay(base44100: Int, sampleRate: Int): Int =
            ((base44100.toLong() * sampleRate) / REFERENCE_RATE).toInt().coerceAtLeast(1)
    }
}
