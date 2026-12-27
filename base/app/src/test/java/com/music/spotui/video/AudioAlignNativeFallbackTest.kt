package com.music.spotui.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class AudioAlignNativeFallbackTest {
    @Test
    fun shortInputProducesEmptyFeaturesInBothPaths() {
        for (size in listOf(0, 1, 512, 1023)) {
            val pcm = FloatArray(size)
            assertEquals(0, AudioAlign.features(pcm).size)
            assertEquals(0, AudioAlign.featuresKotlin(pcm).size)
        }
    }

    @Test
    fun singleFrameAndMultiFrameFeaturesMatchKotlinReference() {
        val singleFrame = FloatArray(1024) { i ->
            (0.4 * sin(2.0 * PI * 440.0 * i / 11_025.0)).toFloat()
        }
        val singleActual = AudioAlign.features(singleFrame)
        val singleExpected = AudioAlign.featuresKotlin(singleFrame)
        assertMatrixClose(singleExpected, singleActual, 1e-9)

        val pcm = FloatArray(4096) { i ->
            val mod = 0.25 + 0.75 * ((i % 1024) / 1024.0)
            (mod * (0.5 * sin(2.0 * PI * 330.0 * i / 11_025.0) + 0.25 * sin(2.0 * PI * 1760.0 * i / 11_025.0))).toFloat()
        }
        val expectedFrames = 1 + (pcm.size - 1024) / 220
        val first = AudioAlign.features(pcm)
        val second = AudioAlign.features(pcm)
        val kotlinRef = AudioAlign.featuresKotlin(pcm)

        assertEquals(expectedFrames, first.size)
        assertMatrixClose(kotlinRef, first, 1e-9)
        assertMatrixClose(first, second, 0.0)
    }

    private fun assertMatrixClose(expected: Array<DoubleArray>, actual: Array<DoubleArray>, eps: Double) {
        assertEquals(expected.size, actual.size)
        for (fr in expected.indices) {
            assertEquals(32, actual[fr].size)
            for (b in 0 until 32) {
                assertTrue("Non-finite feature at [$fr][$b]", actual[fr][b].isFinite())
                assertTrue(
                    "Mismatch at [$fr][$b]: expected=${expected[fr][b]}, actual=${actual[fr][b]}",
                    abs(expected[fr][b] - actual[fr][b]) <= eps,
                )
            }
        }
    }
}
