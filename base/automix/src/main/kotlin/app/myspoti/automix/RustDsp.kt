/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix

/**
 * Native Rust DSP bridge for AutoMix onset and multi-band loudness extraction.
 *
 * Loads `orpheon_audio` lazily on first use and disables itself on [UnsatisfiedLinkError]
 * or [SecurityException] so pure-JVM builds, unit tests, and older native libraries
 * fall back cleanly to the pure-Kotlin implementation in [Features].
 *
 * Windowing note: `audio-transport-rust/src/dsp/onset.rs` uses a symmetric Hann window
 * (`N - 1 = 1023`), while [Features] uses periodic `hann(N)` (`N = 1024`). Across 1024
 * samples the difference is under 0.01 dB and has negligible effect on onset/band metrics.
 */
object RustDsp {
    internal const val PACKED_SERIES_COUNT = 7

    internal class OnsetFeatures(
        val onset: FloatArray,
        val bassOnset: FloatArray,
        val lowDb: FloatArray,
        val midDb: FloatArray,
        val highDb: FloatArray,
        val rmsDb: FloatArray,
        val bassDb: FloatArray,
    )

    @Volatile
    private var nativeAvailable: Boolean = true

    private val nativeLibLoaded: Boolean by lazy {
        try {
            System.loadLibrary("orpheon_audio")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            nativeAvailable = false
            false
        }
    }

    val isAvailable: Boolean
        get() {
            if (!nativeAvailable) return false
            if (!nativeLibLoaded && !nativeAvailable) return false
            return true
        }

    private external fun onsetFeaturesNative(
        mid: FloatArray,
        length: Int,
        bassLowHz: Double,
        bassHighHz: Double,
    ): FloatArray?

    /**
     * Runs the native onset and multi-band dB pass, or returns null when the native
     * library/symbol is unavailable or yields an unexpected packed array size.
     */
    internal fun onsetFeatures(
        mid: FloatArray,
        length: Int,
        bassLowHz: Double,
        bassHighHz: Double,
    ): OnsetFeatures? {
        if (!isAvailable || length < 0 || length > mid.size) return null
        val frames = expectedFrames(length)
        val packed = try {
            onsetFeaturesNative(mid, length, bassLowHz, bassHighHz)
        } catch (_: UnsatisfiedLinkError) {
            nativeAvailable = false
            return null
        }
        return unpackOnsetFeatures(packed, frames)
    }

    internal fun expectedFrames(effectiveLength: Int): Int =
        if (effectiveLength >= Features.N) (effectiveLength - Features.N) / Features.HOP + 1 else 1

    internal fun unpackOnsetFeatures(packed: FloatArray?, frames: Int): OnsetFeatures? {
        if (packed == null || frames <= 0 || packed.size != frames * PACKED_SERIES_COUNT) {
            return null
        }
        return OnsetFeatures(
            onset = packed.copyOfRange(0, frames),
            bassOnset = packed.copyOfRange(frames, frames * 2),
            lowDb = packed.copyOfRange(frames * 2, frames * 3),
            midDb = packed.copyOfRange(frames * 3, frames * 4),
            highDb = packed.copyOfRange(frames * 4, frames * 5),
            rmsDb = packed.copyOfRange(frames * 5, frames * 6),
            bassDb = packed.copyOfRange(frames * 6, frames * 7),
        )
    }
}
