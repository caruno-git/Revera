package com.music.spotui.di

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.music.spotui.data.preferences.readAutoEqCatalog
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class EqualizerFrequencyResponseTest {
    @Test fun measuredFloatPcmMatchesTheReferenceAcrossTheAudibleRange() {
        val catalog = readAutoEqCatalog(File("src/main/assets/autoeq/profiles.tsv").bufferedReader())
        val hd600 = catalog.single { it.model == "Sennheiser HD 600" && it.matches(listOf("oratory1990")) }.tuning()
        val profiles = listOf(
            EqTuning(hd600.gains, hd600.preamp, fixedBands = true),
            EqTuning(FloatArray(10) { if (it % 2 == 0) 12f else -12f }, -9f, fixedBands = true),
            EqTuning(FloatArray(10) { if (it % 2 == 0) -12f else 12f }, -9f, fixedBands = true),
            EqTuning(FloatArray(10) { if (it % 2 == 0) 12f else -12f }, -9f),
            EqTuning(FloatArray(10) { if (it % 2 == 0) -12f else 12f }, -9f),
        )
        var overallError = 0.0
        for (rate in listOf(22_050, 32_000, 33_000, 44_100, 48_000, 96_000, 192_000)) {
            val maxHz = minOf(20_000.0, rate * 0.499)
            val frequencies = (0..300).map { 20 * (maxHz / 20).pow(it / 300.0) } +
                listOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16_000.0)
                    .filter { it < rate / 2.0 }
            var rateError = 0.0
            for (profile in profiles) {
                val processor = EqualizerProcessor { profile }
                processor.configure(AudioProcessor.AudioFormat(rate, 1, C.ENCODING_PCM_FLOAT))
                processor.flush()
                // Let the boosted 31 Hz filter decay before measuring the response.
                val impulse = impulseResponse(processor, rate * 2 / 3)
                val error = frequencies.maxOf { hz ->
                    abs(measuredImpulseDb(impulse, hz, rate) - referenceEqDb(profile, hz, rate))
                }
                rateError = maxOf(rateError, error)
            }
            overallError = maxOf(overallError, rateError)
            println("Equalizer maximum frequency-response error at $rate Hz: $rateError dB")
        }
        assertTrue("Maximum frequency-response error was $overallError dB", overallError < 0.00002)
    }

    @Test fun pendingFormatDoesNotChangeTheOutputUntilFlush() {
        val tuning = EqTuning(FloatArray(10) { if (it == 5) 6f else 0f }, -3f)
        val processor = EqualizerProcessor { tuning }
        val floatMono = AudioProcessor.AudioFormat(48_000, 1, C.ENCODING_PCM_FLOAT)
        processor.configure(floatMono)
        processor.flush()
        val reference = impulseResponse(processor, 4096)
        processor.flush()

        processor.configure(AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT))

        val beforeFlush = impulseResponse(processor, 4096)
        assertArrayEquals(reference, beforeFlush, 0f)
        processor.flush()
        val input = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
        input.putShort(8192).putShort(0).flip()
        processor.queueInput(input)
        val output = processor.output
        assertEquals(4, output.remaining())
        assertTrue(output.short > 0)
        assertEquals(0, output.short.toInt())
    }

    private fun impulseResponse(processor: EqualizerProcessor, frames: Int): FloatArray {
        val input = ByteBuffer.allocateDirect(4096 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        val result = FloatArray(frames)
        for (start in result.indices step 4096) {
            val count = minOf(4096, frames - start)
            input.clear()
            repeat(count) { input.putFloat(if (start + it == 0) 0.1f else 0f) }
            input.flip()
            processor.queueInput(input)
            val output = processor.output
            assertEquals(count * Float.SIZE_BYTES, output.remaining())
            repeat(count) { result[start + it] = output.float }
        }
        return result
    }

    private fun measuredImpulseDb(samples: FloatArray, hz: Double, rate: Int): Double {
        val step = 2 * PI * hz / rate
        val stepCos = cos(step)
        val stepSin = sin(step)
        var re = 0.0
        var im = 0.0
        var phaseCos = 1.0
        var phaseSin = 0.0
        for (sample in samples) {
            re += sample * phaseCos
            im += sample * phaseSin
            val nextCos = phaseCos * stepCos - phaseSin * stepSin
            phaseSin = phaseSin * stepCos + phaseCos * stepSin
            phaseCos = nextCos
        }
        return 20 * log10(hypot(re, im) / 0.1)
    }
}

/** Independent direct-form biquad reference from the W3C Audio EQ Cookbook. */
internal fun referenceEqDb(tuning: EqTuning, hz: Double, rate: Int): Double {
    val omega = 2 * PI * hz / rate
    fun magnitude(c0: Double, c1: Double, c2: Double) =
        hypot(c0 + c1 * cos(omega) + c2 * cos(2 * omega), c1 * sin(omega) + c2 * sin(2 * omega))

    val centers = doubleArrayOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16_000.0)
    var result = tuning.preampDb.toDouble()
    for ((band, center) in centers.withIndex()) {
        val gain = tuning.gainsDb[band]
        if (center >= rate / 2.0 || gain == 0f) continue
        val a = 10.0.pow(gain / 40.0)
        val w = 2 * PI * center / rate
        val c = cos(w)
        val sum = a + 1
        val diff = a - 1
        val shelfTerm = sin(w) * sqrt(a) / 0.707
        val alpha = sin(w) / (2 * 1.41)
        val response = when {
            !tuning.fixedBands && band == 0 ->
                a * magnitude(sum - diff * c + shelfTerm, 2 * (diff - sum * c), sum - diff * c - shelfTerm) /
                    magnitude(sum + diff * c + shelfTerm, -2 * (diff + sum * c), sum + diff * c - shelfTerm)
            !tuning.fixedBands && band == centers.lastIndex ->
                a * magnitude(sum + diff * c + shelfTerm, -2 * (diff + sum * c), sum + diff * c - shelfTerm) /
                    magnitude(sum - diff * c + shelfTerm, 2 * (diff - sum * c), sum - diff * c - shelfTerm)
            else -> magnitude(1 + alpha * a, -2 * c, 1 - alpha * a) /
                magnitude(1 + alpha / a, -2 * c, 1 - alpha / a)
        }
        result += 20 * log10(response)
    }
    return result
}
