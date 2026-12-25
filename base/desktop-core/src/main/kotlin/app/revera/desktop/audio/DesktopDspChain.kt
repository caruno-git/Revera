/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopDspSettings
import app.revera.desktop.contracts.DesktopEqPreset
import app.revera.desktop.contracts.DesktopReverbPreset
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

data class DspChainOutput(
    val samples: FloatArray,
    val frames: Int,
    val bypassed: Boolean,
)

internal class MutableDspOutput(
    var samples: FloatArray = FloatArray(0),
    var frames: Int = 0,
    var bypassed: Boolean = true,
)

data class DspLiveMetrics(
    val dspBypassActive: Boolean,
    val eqActive: Boolean,
    val spatialActive: Boolean,
    val reverbActive: Boolean,
    val pitchFactor: Float,
    val speedFactor: Float,
    val normalizationGainDb: Float,
)

/**
 * Complete pure-Kotlin Float32 PCM DSP pipeline:
 * Normalization -> 10-band EQ / AutoEQ -> Spatial -> Freeverb -> Pitch/Speed -> Safety Limiter.
 * Guarantees bit-exact zero-copy bypass when [DesktopDspConfig.isBypassEligible] holds and
 * guarantees output peaks never exceed -0.1 dBFS (0.9886) under any extreme effect combination.
 */
class DesktopDspChain {
    private val normalization = DesktopNormalizationStage()
    private val equalizer = DesktopEqualizerStage()
    private val spatial = DesktopSpatialStage()
    private val reverb = DesktopReverbStage()
    private val pitchSpeed = DesktopPitchSpeedStage()

    private var config: DesktopDspConfig = DesktopDspConfig()
    private var configBypassEligible: Boolean = config.isBypassEligible
    private var sampleRate = 0
    private var channels = 0
    private var replayGainDb: Double? = null
    private var isSpeech = false

    private var workBuffer = FloatArray(0)
    private val rateScratch = MutableRateOutput()
    private val publicOutScratch = MutableDspOutput()
    private var safetyLimiterGain = 1f
    private var safetyRelease = 0f

    fun configure(sampleRateHz: Int, channelCount: Int) {
        if (sampleRateHz <= 0 || channelCount < 1) return
        val changed = sampleRate != sampleRateHz || channels != channelCount
        sampleRate = sampleRateHz
        channels = channelCount
        safetyRelease = 1f - exp(-1f / (SAFETY_RELEASE_SEC * sampleRate))
        normalization.configure(sampleRateHz, channelCount)
        equalizer.configure(sampleRateHz, channelCount)
        spatial.configure(sampleRateHz, channelCount)
        reverb.configure(sampleRateHz, channelCount)
        pitchSpeed.configure(sampleRateHz, channelCount)
        if (changed) {
            safetyLimiterGain = 1f
        }
        applyConfigToStages()
    }

    fun updateConfig(
        newConfig: DesktopDspConfig,
        trackReplayGainDb: Double? = replayGainDb,
        trackIsSpeech: Boolean = isSpeech,
    ) {
        config = newConfig
        configBypassEligible = newConfig.isBypassEligible
        replayGainDb = trackReplayGainDb
        isSpeech = trackIsSpeech
        applyConfigToStages()
    }

    fun updateTrackMetadata(trackReplayGainDb: Double?, trackIsSpeech: Boolean) {
        replayGainDb = trackReplayGainDb
        isSpeech = trackIsSpeech
        applyConfigToStages()
    }

    fun flush() {
        normalization.flush()
        equalizer.flush()
        spatial.flush()
        reverb.flush()
        pitchSpeed.flush()
        safetyLimiterGain = 1f
    }

    fun reset() {
        sampleRate = 0
        channels = 0
        normalization.reset()
        equalizer.reset()
        spatial.reset()
        reverb.reset()
        pitchSpeed.reset()
        safetyLimiterGain = 1f
        safetyRelease = 0f
    }

    fun metrics(): DspLiveMetrics {
        val bypass = isBitPerfectBypassNow()
        return DspLiveMetrics(
            dspBypassActive = bypass,
            eqActive = !bypass && equalizer.isActive,
            spatialActive = !bypass && spatial.isActive,
            reverbActive = !bypass && reverb.isActive,
            pitchFactor = pitchSpeed.effectivePitch,
            speedFactor = pitchSpeed.effectiveSpeed,
            normalizationGainDb = if (bypass) 0f else normalization.appliedGainDb,
        )
    }

    /**
     * Processes [frames] interleaved float frames.
     * When bypass-eligible and all stages are settled, returns [input] directly with zero copy.
     */
    fun process(input: FloatArray, frames: Int): DspChainOutput {
        processInto(input, frames, publicOutScratch)
        return DspChainOutput(publicOutScratch.samples, publicOutScratch.frames, publicOutScratch.bypassed)
    }

    /**
     * Zero-allocation hot-path variant populating [out] in place without wrapper allocations.
     */
    internal fun processInto(input: FloatArray, frames: Int, out: MutableDspOutput) {
        if (frames <= 0 || sampleRate <= 0 || channels < 1) {
            out.samples = input
            out.frames = frames.coerceAtLeast(0)
            out.bypassed = true
            return
        }
        val ch = channels
        val sampleCount = min(frames * ch, input.size)
        val clampedFrames = sampleCount / ch
        if (clampedFrames <= 0) {
            out.samples = input
            out.frames = 0
            out.bypassed = true
            return
        }
        if (isBitPerfectBypassNow()) {
            out.samples = input
            out.frames = clampedFrames
            out.bypassed = true
            return
        }

        val alignedSamples = clampedFrames * ch
        if (workBuffer.size < alignedSamples) {
            workBuffer = FloatArray(alignedSamples)
        }
        input.copyInto(workBuffer, 0, 0, alignedSamples)

        var modified = false
        if (normalization.processInPlace(workBuffer, clampedFrames)) {
            modified = true
        }
        if (equalizer.processInPlace(workBuffer, clampedFrames)) {
            modified = true
        }
        if (spatial.processInPlace(workBuffer, clampedFrames)) {
            modified = true
        }
        if (reverb.processInPlace(workBuffer, clampedFrames)) {
            modified = true
        }

        pitchSpeed.processInto(workBuffer, clampedFrames, rateScratch)
        val outBuf = rateScratch.samples
        val outFrames = rateScratch.frames
        if (!rateScratch.bypassed) {
            modified = true
        }

        if (!modified && config.bitPerfectBypass) {
            out.samples = input
            out.frames = clampedFrames
            out.bypassed = true
            return
        }

        applySafetyLimiter(outBuf, outFrames, ch)
        out.samples = outBuf
        out.frames = outFrames
        out.bypassed = false
    }

    private fun isBitPerfectBypassNow(): Boolean =
        configBypassEligible &&
            !normalization.isActive &&
            !equalizer.isActive &&
            !spatial.isActive &&
            !reverb.isActive &&
            !pitchSpeed.isActive

    private fun applyConfigToStages() {
        normalization.update(
            enabled = config.normalizeVolume,
            replayGainDb = replayGainDb,
            targetLufs = config.normalizeTargetLufs,
        )
        equalizer.update(
            enabled = config.eqEnabled,
            bandGainsDb = config.bandGainsDb,
            preampDb = config.preampDb,
            fixedBands = config.fixedBands,
        )
        spatial.update(
            enabled = config.spatialEnabled,
            width = config.spatialWidth,
        )
        reverb.update(
            enabled = config.reverbEnabled,
            mix = config.reverbMix,
            roomSize = config.reverbRoomSize,
            damping = config.reverbDamping,
        )
        pitchSpeed.update(
            speed = config.speed,
            pitch = config.pitch,
            linkPitchToSpeed = config.linkPitchToSpeed,
            isSpeech = isSpeech,
        )
    }

    private fun applySafetyLimiter(samples: FloatArray, frames: Int, ch: Int) {
        if (frames <= 0) return
        val rel = safetyRelease
        var lim = safetyLimiterGain
        if (ch == 2) {
            var idx = 0
            val endIdx = frames shl 1
            while (idx < endIdx) {
                val rawL = samples[idx]
                val rawR = samples[idx + 1]
                val cleanL = if (rawL.isFinite()) rawL else 0f
                val cleanR = if (rawR.isFinite()) rawR else 0f
                val aL = abs(cleanL)
                val aR = abs(cleanR)
                val peak = if (aL >= aR) aL else aR
                lim += (1f - lim) * rel
                if (peak * lim > CEILING) {
                    lim = CEILING / peak
                }
                samples[idx] = clampCeiling(cleanL * lim)
                samples[idx + 1] = clampCeiling(cleanR * lim)
                idx += 2
            }
            safetyLimiterGain = lim
            return
        }
        for (f in 0 until frames) {
            val base = f * ch
            var peak = 0f
            for (c in 0 until ch) {
                val raw = samples[base + c]
                val clean = if (raw.isFinite()) raw else 0f
                samples[base + c] = clean
                val a = abs(clean)
                if (a > peak) peak = a
            }
            lim += (1f - lim) * rel
            if (peak * lim > CEILING) {
                lim = CEILING / peak
            }
            for (c in 0 until ch) {
                samples[base + c] = clampCeiling(samples[base + c] * lim)
            }
        }
        safetyLimiterGain = lim
    }

    private fun clampCeiling(v: Float): Float =
        if (v > CEILING) CEILING else if (v < -CEILING) -CEILING else v

    companion object {
        const val CEILING: Float = 0.9886f
        private const val SAFETY_RELEASE_SEC: Float = 0.15f
    }
}

fun DesktopDspSettings.toDspConfig(): DesktopDspConfig {
    val eqPreset = DesktopEqPreset.fromName(eqPresetName)
    val revPreset = DesktopReverbPreset.fromName(reverbPresetName)
    val useAutoEq = autoEqEnabled && autoEqGainsDb.size == DesktopEqBands.COUNT
    val effectiveEqEnabled = eqEnabled || useAutoEq
    val gains = when {
        useAutoEq -> autoEqGainsDb
        eqPreset == DesktopEqPreset.CUSTOM -> customBandGainsDb
        else -> eqPreset.gainsDb.toList()
    }
    val preamp = when {
        useAutoEq -> autoEqPreampDb
        eqPreset == DesktopEqPreset.CUSTOM -> customPreampDb
        else -> eqPreset.preampDb
    }
    val revMix = if (revPreset == DesktopReverbPreset.CUSTOM) reverbMix else revPreset.mix
    val revRoom = if (revPreset == DesktopReverbPreset.CUSTOM) reverbRoomSize else revPreset.roomSize
    val revDamp = if (revPreset == DesktopReverbPreset.CUSTOM) reverbDamping else revPreset.damping

    return DesktopDspConfig(
        eqEnabled = effectiveEqEnabled,
        eqPreset = eqPreset,
        bandGainsDb = gains,
        preampDb = preamp,
        fixedBands = useAutoEq && autoEqFixedBands,
        autoEqName = autoEqName,
        autoEqEnabled = useAutoEq,
        spatialEnabled = spatialEnabled,
        spatialWidth = spatialWidth,
        reverbEnabled = reverbEnabled,
        reverbPreset = revPreset,
        reverbMix = revMix,
        reverbRoomSize = revRoom,
        reverbDamping = revDamp,
        speed = speed,
        pitch = pitch,
        linkPitchToSpeed = linkPitchToSpeed,
        normalizeVolume = normalizeVolume,
        normalizeTargetLufs = normalizeTargetLufs,
        crossfadeSeconds = crossfadeSeconds,
        autoMixEnabled = autoMixEnabled,
        bitPerfectBypass = bitPerfectBypass,
    )
}
