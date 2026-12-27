/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix

import app.myspoti.automix.segue.SegueTuning
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class RustDspFallbackTest {
    @Test
    fun expectedFramesMatchesFeatureFrameFormula() {
        assertEquals(1, RustDsp.expectedFrames(0))
        assertEquals(1, RustDsp.expectedFrames(128))
        assertEquals(1, RustDsp.expectedFrames(Features.N - 1))
        assertEquals(1, RustDsp.expectedFrames(Features.N))
        assertEquals(13, RustDsp.expectedFrames(4096))
        assertEquals(83, RustDsp.expectedFrames(Features.RATE))
    }

    @Test
    fun unpackOnsetFeaturesSplitsSevenSeriesAndRejectsInvalidLayouts() {
        val frames = 3
        val packed = FloatArray(frames * RustDsp.PACKED_SERIES_COUNT) { idx -> idx.toFloat() }
        val unpacked = RustDsp.unpackOnsetFeatures(packed, frames)
        assertNotNull(unpacked)
        if (unpacked != null) {
            assertArrayEquals(floatArrayOf(0f, 1f, 2f), unpacked.onset, 0f)
            assertArrayEquals(floatArrayOf(3f, 4f, 5f), unpacked.bassOnset, 0f)
            assertArrayEquals(floatArrayOf(6f, 7f, 8f), unpacked.lowDb, 0f)
            assertArrayEquals(floatArrayOf(9f, 10f, 11f), unpacked.midDb, 0f)
            assertArrayEquals(floatArrayOf(12f, 13f, 14f), unpacked.highDb, 0f)
            assertArrayEquals(floatArrayOf(15f, 16f, 17f), unpacked.rmsDb, 0f)
            assertArrayEquals(floatArrayOf(18f, 19f, 20f), unpacked.bassDb, 0f)
        }
        assertNull(RustDsp.unpackOnsetFeatures(null, frames))
        assertNull(RustDsp.unpackOnsetFeatures(packed, 0))
        assertNull(RustDsp.unpackOnsetFeatures(packed, -1))
        assertNull(RustDsp.unpackOnsetFeatures(FloatArray(frames * RustDsp.PACKED_SERIES_COUNT - 1), frames))
        assertNull(RustDsp.unpackOnsetFeatures(FloatArray(frames * RustDsp.PACKED_SERIES_COUNT + 1), frames))
    }

    @Test
    fun invalidLengthGuardsReturnNullWithoutThrowing() {
        val pcm = FloatArray(2048)
        assertNull(RustDsp.onsetFeatures(pcm, -1, SegueTuning.BASS_LOW_HZ, SegueTuning.BASS_HIGH_HZ))
        assertNull(RustDsp.onsetFeatures(pcm, pcm.size + 1, SegueTuning.BASS_LOW_HZ, SegueTuning.BASS_HIGH_HZ))
    }

    @Test
    fun featuresFallbackMatchesKotlinReferenceAcrossEdgeCases() {
        val shortPcm = FloatArray(128) { i -> (0.25 * sin(2.0 * PI * 100.0 * i / Features.RATE)).toFloat() }
        val shortActual = Features.of(shortPcm, null, threads = 1)
        val shortKotlin = Features.ofKotlin(shortPcm, null, threads = 1)
        assertEquals(1, shortActual.frames)
        assertEquals(0f, shortActual.onset[0], 0f)
        assertEquals(0f, shortActual.bassOnset[0], 0f)
        assertSeriesClose(shortKotlin.lowDb, shortActual.lowDb, 0.05f)
        assertSeriesClose(shortKotlin.rmsDb, shortActual.rmsDb, 0.05f)

        val silence = FloatArray(4096)
        val silentFeatures = Features.of(silence, null, threads = 1)
        assertEquals(13, silentFeatures.frames)
        for (f in 0 until silentFeatures.frames) {
            assertEquals(0f, silentFeatures.onset[f], 0f)
            assertEquals(0f, silentFeatures.bassOnset[f], 0f)
            assertEquals(-120f, silentFeatures.rmsDb[f], 0.01f)
            assertEquals(-120f, silentFeatures.bassDb[f], 0.01f)
        }

        val length = Features.RATE * 2
        val padded = FloatArray(length + 4096) { i ->
            if (i >= length) {
                0.9f
            } else {
                val env = if (i < Features.RATE / 2) 0.1 else 0.7
                val t = i.toDouble() / Features.RATE
                (env * (0.6 * sin(2.0 * PI * 80.0 * t) + 0.3 * sin(2.0 * PI * 880.0 * t) + 0.15 * sin(2.0 * PI * 4000.0 * t))).toFloat()
            }
        }
        val singleThread = Features.of(padded, null, threads = 1, length = length)
        val twoThreads = Features.of(padded, null, threads = 2, length = length)
        val kotlinRef = Features.ofKotlin(padded, null, threads = 1, length = length)

        assertEquals(kotlinRef.frames, singleThread.frames)
        assertArrayEquals(singleThread.onset, twoThreads.onset, 0f)
        assertArrayEquals(singleThread.bassOnset, twoThreads.bassOnset, 0f)
        assertArrayEquals(singleThread.rmsDb, twoThreads.rmsDb, 0f)

        assertSeriesClose(kotlinRef.onset, singleThread.onset, 0.1f)
        assertSeriesClose(kotlinRef.bassOnset, singleThread.bassOnset, 0.1f)
        assertSeriesClose(kotlinRef.lowDb, singleThread.lowDb, 0.1f)
        assertSeriesClose(kotlinRef.midDb, singleThread.midDb, 0.1f)
        assertSeriesClose(kotlinRef.highDb, singleThread.highDb, 0.1f)
        assertSeriesClose(kotlinRef.rmsDb, singleThread.rmsDb, 0.1f)
        assertSeriesClose(kotlinRef.bassDb, singleThread.bassDb, 0.1f)
    }

    @Test(expected = InterruptedException::class)
    fun cancelledExtractionThrowsInterruptedException() {
        Features.of(FloatArray(4096), null, cancelled = { true }, threads = 2)
    }

    private fun assertSeriesClose(expected: FloatArray, actual: FloatArray, delta: Float) {
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) {
            assertTrue("Non-finite actual value at $i: ${actual[i]}", actual[i].isFinite())
            assertTrue(
                "Mismatch at index $i: expected=${expected[i]}, actual=${actual[i]}, delta=$delta",
                abs(expected[i] - actual[i]) <= delta,
            )
        }
    }
}
