/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.revera.desktop.contracts.DesktopDspConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class DesktopDspChainTest {
    @Test
    fun zeroCopyBitExactBypassWhenFlatAndDisabled() {
        val chain = DesktopDspChain()
        chain.configure(44_100, 2)
        chain.updateConfig(DesktopDspConfig(bitPerfectBypass = true))

        val input = AudioTestFixtures.sineStereo(44_100, 2048, 440.0, 880.0, 0.4f, 0.3f)
        val snapshot = input.copyOf()

        val result = chain.process(input, 2048)
        assertTrue(result.bypassed)
        assertSame(input, result.samples)
        assertEquals(2048, result.frames)
        for (i in input.indices) {
            assertEquals(snapshot[i].toRawBits(), result.samples[i].toRawBits())
        }
        assertTrue(chain.metrics().dspBypassActive)
    }

    @Test
    fun equalizerBoostAndCutAffectTargetBandEnergy() {
        val sampleRate = 48_000
        val frames = 8192
        val tone = AudioTestFixtures.sineStereo(sampleRate, frames, 1_000.0, 1_000.0, 0.25f)
        val dryRms = AudioTestFixtures.rms(tone, frames, 2)

        val boostChain = DesktopDspChain()
        boostChain.configure(sampleRate, 2)
        val boostGains = List(10) { idx -> if (idx == 5) 9f else 0f }
        boostChain.updateConfig(DesktopDspConfig(eqEnabled = true, bandGainsDb = boostGains))
        boostChain.flush()
        val boosted = boostChain.process(tone.copyOf(), frames)
        val boostedRms = AudioTestFixtures.rms(boosted.samples, boosted.frames, 2)

        val cutChain = DesktopDspChain()
        cutChain.configure(sampleRate, 2)
        val cutGains = List(10) { idx -> if (idx == 5) -9f else 0f }
        cutChain.updateConfig(DesktopDspConfig(eqEnabled = true, bandGainsDb = cutGains))
        cutChain.flush()
        val cut = cutChain.process(tone.copyOf(), frames)
        val cutRms = AudioTestFixtures.rms(cut.samples, cut.frames, 2)

        assertFalse(boosted.bypassed)
        assertTrue(boostedRms > dryRms * 1.8, "Expected +9 dB boost to raise RMS (dry=$dryRms, boosted=$boostedRms)")
        assertTrue(cutRms < dryRms * 0.55, "Expected -9 dB cut to reduce RMS (dry=$dryRms, cut=$cutRms)")
    }

    @Test
    fun autoEqCatalogLoadsAndGraphicEqParsesCleanly() {
        val catalog = AutoEqCatalogLoader.loadCatalog()
        assertTrue(catalog.size > 1000, "Expected bundled AutoEQ catalog to contain >1000 profiles, got ${catalog.size}")
        assertTrue(catalog.first().fixedBands)
        assertEquals(10, catalog.first().gainsDb.size)

        val matches = AutoEqCatalogLoader.search(catalog, "HD 650")
        assertTrue(matches.isNotEmpty(), "Expected AutoEQ search to match Sennheiser HD 650")

        val export = """
            Preamp: -4.2 dB
            GraphicEQ: 25 3.0; 62 2.0; 250 -1.5; 1000 0.0; 4000 2.5; 16000 -2.0
        """.trimIndent()
        val parsed = AutoEqCatalogLoader.parseGraphicEq("Custom IEM", export)
        assertNotNull(parsed)
        val profile = parsed ?: return
        assertEquals("Custom IEM", profile.name)
        assertEquals(-4.2f, profile.preampDb, 0.01f)
        assertEquals(10, profile.gainsDb.size)
        assertTrue(profile.gainsDb[1] > 1.5f)
        assertTrue(profile.gainsDb[9] < -1.0f)

        assertNull(AutoEqCatalogLoader.parseGraphicEq("Bad", "No graphic line here"))
        assertNull(AutoEqCatalogLoader.parseGraphicEq("Duplicate", "GraphicEQ: 100 1.0; 100 2.0"))
    }

    @Test
    fun spatialWidensStereoAndBypassesMono() {
        val frames = 4096
        val stereo = AudioTestFixtures.sineStereo(44_100, frames, 440.0, 660.0, 0.35f, 0.25f)
        val drySide = sideRms(stereo, frames)
        val dryMid = midRms(stereo, frames)

        val spatial = DesktopSpatialStage()
        spatial.configure(44_100, 2)
        spatial.update(enabled = true, width = 2.2f)
        spatial.flush()
        val processed = stereo.copyOf()
        assertTrue(spatial.processInPlace(processed, frames))
        val wetSide = sideRms(processed, frames)
        val wetMid = midRms(processed, frames)

        assertTrue(
            (wetSide / wetMid) > (drySide / dryMid) * 1.8,
            "Expected stereo side/mid ratio to increase significantly",
        )

        val monoStage = DesktopSpatialStage()
        monoStage.configure(44_100, 1)
        monoStage.update(enabled = true, width = 2.2f)
        monoStage.flush()
        val mono = FloatArray(1024) { i -> (0.3 * kotlin.math.sin(i * 0.05)).toFloat() }
        val monoCopy = mono.copyOf()
        assertFalse(monoStage.processInPlace(mono, 1024))
        for (i in mono.indices) {
            assertEquals(monoCopy[i].toRawBits(), mono[i].toRawBits())
        }
    }

    @Test
    fun reverbProducesWetTailAndFlushClearsAllTailBleed() {
        val reverb = DesktopReverbStage()
        reverb.configure(44_100, 2)
        reverb.update(enabled = true, mix = 0.55f, roomSize = 0.85f, damping = 0.35f)
        reverb.flush()

        val burst = AudioTestFixtures.sineStereo(44_100, 4096, 520.0, 780.0, 0.6f)
        assertTrue(reverb.processInPlace(burst, 4096))

        val silenceTail = FloatArray(4096 * 2)
        assertTrue(reverb.processInPlace(silenceTail, 4096))
        val tailPeak = silenceTail.maxOf { abs(it) }
        assertTrue(tailPeak > 0.01f, "Expected audible reverb tail after burst, peak=$tailPeak")

        reverb.flush()
        val afterFlushSilence = FloatArray(4096 * 2)
        assertTrue(reverb.processInPlace(afterFlushSilence, 4096))
        val postFlushPeak = afterFlushSilence.maxOf { abs(it) }
        assertEquals(0.0f, postFlushPeak, 0.0f, "Expected zero tail bleed immediately after flush()")
    }

    @Test
    fun extremeGainAndEffectsNeverClipAcrossSampleRates() {
        val rates = intArrayOf(44_100, 48_000, 96_000)
        for (rate in rates) {
            val chain = DesktopDspChain()
            chain.configure(rate, 2)
            chain.updateConfig(
                newConfig = DesktopDspConfig(
                    eqEnabled = true,
                    bandGainsDb = List(10) { 12f },
                    preampDb = 12f,
                    spatialEnabled = true,
                    spatialWidth = 2.5f,
                    reverbEnabled = true,
                    reverbMix = 1.0f,
                    reverbRoomSize = 1.0f,
                    reverbDamping = 0.1f,
                    normalizeVolume = true,
                    normalizeTargetLufs = -8.0f,
                ),
                trackReplayGainDb = 12.0,
                trackIsSpeech = false,
            )
            chain.flush()

            val totalFrames = rate / 2
            val hotInput = AudioTestFixtures.sineStereo(rate, totalFrames, 220.0, 1200.0, 0.95f, 0.95f)
            val chunkFrames = 4096
            var peak = 0f
            var offset = 0
            while (offset < totalFrames) {
                val n = minOf(chunkFrames, totalFrames - offset)
                val slice = hotInput.copyOfRange(offset * 2, (offset + n) * 2)
                val output = chain.process(slice, n)
                assertFalse(output.bypassed)
                assertEquals(n, output.frames)
                for (i in 0 until output.frames * 2) {
                    val sample = output.samples[i]
                    assertTrue(sample.isFinite(), "Non-finite sample at $rate Hz")
                    val a = abs(sample)
                    if (a > peak) peak = a
                }
                offset += n
            }
            assertTrue(
                peak <= DesktopDspChain.CEILING + 1e-4f,
                "Clipped output at $rate Hz: peak=$peak > ceiling=${DesktopDspChain.CEILING}",
            )
            assertTrue(peak > 0.2f, "Output collapsed to silence at $rate Hz (peak=$peak)")
        }
    }

    @Test
    fun bypassIdentityHoldsAcrossEligibleConfigsAndRecoversAfterGlideSettling() {
        val chain = DesktopDspChain()
        chain.configure(48_000, 2)

        val flatEqEligible = DesktopDspConfig(
            eqEnabled = true,
            bandGainsDb = List(10) { 0f },
            preampDb = 0f,
            spatialEnabled = true,
            spatialWidth = 1.0f,
            reverbEnabled = true,
            reverbMix = 0f,
            bitPerfectBypass = true,
        )
        assertTrue(flatEqEligible.isBypassEligible)
        chain.updateConfig(flatEqEligible)

        val input = AudioTestFixtures.sineStereo(48_000, 1024, 330.0, 990.0, 0.42f, 0.31f)
        val rawBitsBefore = IntArray(input.size) { input[it].toRawBits() }

        val out = chain.process(input, 1024)
        assertTrue(out.bypassed)
        assertSame(input, out.samples)

        val mutOut = MutableDspOutput()
        chain.processInto(input, 1024, mutOut)
        assertTrue(mutOut.bypassed)
        assertSame(input, mutOut.samples)
        for (i in input.indices) {
            assertEquals(rawBitsBefore[i], mutOut.samples[i].toRawBits())
        }

        // Enable real EQ boost -> leaves bypass; disable EQ -> glides down and returns to zero-copy identity.
        chain.updateConfig(DesktopDspConfig(eqEnabled = true, bandGainsDb = List(10) { if (it == 4) 6f else 0f }))
        val activeOut = chain.process(input, 1024)
        assertFalse(activeOut.bypassed)
        assertFalse(activeOut.samples === input)

        chain.updateConfig(DesktopDspConfig(eqEnabled = false, bitPerfectBypass = true))
        val glideScratch = FloatArray(1024 * 2)
        repeat(6) {
            chain.processInto(glideScratch, 1024, mutOut)
        }

        val recovered = chain.process(input, 1024)
        assertTrue(recovered.bypassed, "Expected zero-copy bypass to recover once EQ glide settles")
        assertSame(input, recovered.samples)
        assertTrue(chain.metrics().dspBypassActive)
    }

    @Test
    fun flatArrayEqAndBlockReverbPreserveChunkContinuityAndHandleNonFiniteInput() {
        val sampleRate = 48_000
        val totalFrames = 4096
        val source = AudioTestFixtures.sineStereo(sampleRate, totalFrames, 120.0, 3_500.0, 0.4f, 0.35f)
        val gains = listOf(4f, -3f, 2f, 0f, -4f, 5f, -2f, 3f, -1f, 4.5f)
        val chunkSizes = intArrayOf(73, 128, 333, 512, 64, 1024, 511, 1451)

        // 1. Flat-array biquad EQ chunk invariance (single block vs irregular chunk splits).
        for (fixed in booleanArrayOf(false, true)) {
            val eqSingle = DesktopEqualizerStage().apply {
                configure(sampleRate, 2)
                update(enabled = true, bandGainsDb = gains, preampDb = -2f, fixedBands = fixed)
                flush()
            }
            val eqChunked = DesktopEqualizerStage().apply {
                configure(sampleRate, 2)
                update(enabled = true, bandGainsDb = gains, preampDb = -2f, fixedBands = fixed)
                flush()
            }

            val singleBuf = source.copyOf()
            assertTrue(eqSingle.processInPlace(singleBuf, totalFrames))

            val chunkedBuf = source.copyOf()
            var offset = 0
            for (chunk in chunkSizes) {
                val slice = chunkedBuf.copyOfRange(offset * 2, (offset + chunk) * 2)
                assertTrue(eqChunked.processInPlace(slice, chunk))
                slice.copyInto(chunkedBuf, offset * 2, 0, chunk * 2)
                offset += chunk
            }
            assertEquals(totalFrames, offset)
            for (i in singleBuf.indices) {
                assertEquals(singleBuf[i], chunkedBuf[i], 1e-5f, "EQ mismatch at sample $i (fixed=$fixed)")
                assertTrue(abs(chunkedBuf[i]) <= DesktopDspChain.CEILING + 1e-4f)
            }
        }

        // 2. Block-hoisted Freeverb chunk invariance + delayed impulse preservation + non-finite safety.
        val revSingle = DesktopReverbStage().apply {
            configure(44_100, 2)
            update(enabled = true, mix = 0.6f, roomSize = 0.8f, damping = 0.4f)
            flush()
        }
        val revChunked = DesktopReverbStage().apply {
            configure(44_100, 2)
            update(enabled = true, mix = 0.6f, roomSize = 0.8f, damping = 0.4f)
            flush()
        }

        val impulse = FloatArray(totalFrames * 2)
        impulse[0] = 0.8f
        impulse[1] = -0.8f

        val revSingleBuf = impulse.copyOf()
        assertTrue(revSingle.processInPlace(revSingleBuf, totalFrames))

        val revChunkedBuf = impulse.copyOf()
        var revOffset = 0
        for (chunk in chunkSizes) {
            val slice = revChunkedBuf.copyOfRange(revOffset * 2, (revOffset + chunk) * 2)
            assertTrue(revChunked.processInPlace(slice, chunk))
            slice.copyInto(revChunkedBuf, revOffset * 2, 0, chunk * 2)
            revOffset += chunk
        }
        var delayedTailPeak = 0f
        for (i in revSingleBuf.indices) {
            assertEquals(revSingleBuf[i], revChunkedBuf[i], 1e-5f, "Reverb chunk mismatch at sample $i")
            if (i >= 2400) {
                val a = abs(revChunkedBuf[i])
                if (a > delayedTailPeak) delayedTailPeak = a
            }
        }
        assertTrue(delayedTailPeak > 1e-4f, "Expected single-sample impulse echo to survive silent delay blocks")

        val dirtySamples = FloatArray(512 * 2) { idx ->
            when (idx) {
                10 -> Float.NaN
                21 -> Float.POSITIVE_INFINITY
                42 -> Float.NEGATIVE_INFINITY
                else -> 0.5f
            }
        }
        val chain = DesktopDspChain().apply {
            configure(48_000, 2)
            updateConfig(
                DesktopDspConfig(
                    eqEnabled = true,
                    bandGainsDb = gains,
                    reverbEnabled = true,
                    reverbMix = 0.5f,
                ),
            )
            flush()
        }
        val safeOut = chain.process(dirtySamples, 512)
        for (i in 0 until safeOut.frames * 2) {
            assertTrue(safeOut.samples[i].isFinite())
            assertTrue(abs(safeOut.samples[i]) <= DesktopDspChain.CEILING + 1e-4f)
        }
    }

    private fun midRms(interleaved: FloatArray, frames: Int): Double {
        var sum = 0.0
        for (f in 0 until frames) {
            val m = 0.5 * (interleaved[f * 2] + interleaved[f * 2 + 1])
            sum += m * m
        }
        return kotlin.math.sqrt(sum / frames)
    }

    private fun sideRms(interleaved: FloatArray, frames: Int): Double {
        var sum = 0.0
        for (f in 0 until frames) {
            val s = 0.5 * (interleaved[f * 2] - interleaved[f * 2 + 1])
            sum += s * s
        }
        return kotlin.math.sqrt(sum / frames)
    }
}
