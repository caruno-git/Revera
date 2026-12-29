/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopPitchSpeedStageTest {
    @Test
    fun unitySpeedAndPitchPerformZeroCopyBypass() {
        val stage = DesktopPitchSpeedStage()
        stage.configure(44_100, 2)
        stage.update(speed = 1.0f, pitch = 1.0f, linkPitchToSpeed = false, isSpeech = false)

        val input = AudioTestFixtures.sineStereo(44_100, 2048, 440.0)
        val result = stage.process(input, 2048)

        assertTrue(result.bypassed)
        assertSame(input, result.samples)
        assertEquals(2048, result.frames)
    }

    @Test
    fun tapeModeLinksPitchToSpeedWithPureResampling() {
        val sampleRate = 44_100
        val frames = sampleRate
        val input = AudioTestFixtures.sineStereo(sampleRate, frames, 440.0, 440.0, 0.5f)

        val slowStage = DesktopPitchSpeedStage()
        slowStage.configure(sampleRate, 2)
        slowStage.update(speed = 0.5f, pitch = 1.5f, linkPitchToSpeed = true, isSpeech = false)
        assertTrue(slowStage.isTapeMode)
        assertEquals(0.5f, slowStage.effectivePitch, 0.001f)

        val slowOut = slowStage.process(input, frames)
        assertFalse(slowOut.bypassed)
        val slowRatio = slowOut.frames.toDouble() / frames
        assertEquals(2.0, slowRatio, 0.05, "Expected 0.5x tape mode to double frame count")
        val slowFreq = AudioTestFixtures.estimateFrequencyHz(
            samples = slowOut.samples,
            frameCount = slowOut.frames,
            channels = 2,
            sampleRateHz = sampleRate,
            skipLeadingFrames = 200,
        )
        assertEquals(220.0, slowFreq, 12.0, "Expected 0.5x tape mode to drop 440 Hz to ~220 Hz")

        val fastStage = DesktopPitchSpeedStage()
        fastStage.configure(sampleRate, 2)
        fastStage.update(speed = 2.0f, pitch = 0.7f, linkPitchToSpeed = true, isSpeech = false)
        val fastOut = fastStage.process(input, frames)
        val fastRatio = fastOut.frames.toDouble() / frames
        assertEquals(0.5, fastRatio, 0.05, "Expected 2.0x tape mode to halve frame count")
        val fastFreq = AudioTestFixtures.estimateFrequencyHz(
            samples = fastOut.samples,
            frameCount = fastOut.frames,
            channels = 2,
            sampleRateHz = sampleRate,
            skipLeadingFrames = 200,
        )
        assertEquals(880.0, fastFreq, 20.0, "Expected 2.0x tape mode to raise 440 Hz to ~880 Hz")
    }

    @Test
    fun independentSpeedAndPitchWorkSeparately() {
        val sampleRate = 44_100
        val frames = sampleRate * 2
        val input = AudioTestFixtures.sineStereo(sampleRate, frames, 440.0, 440.0, 0.5f)

        // Speed 1.5x with 1.0x pitch: shorter duration, preserved frequency.
        val tempoStage = DesktopPitchSpeedStage()
        tempoStage.configure(sampleRate, 2)
        tempoStage.update(speed = 1.5f, pitch = 1.0f, linkPitchToSpeed = false, isSpeech = false)
        assertFalse(tempoStage.isTapeMode)

        val tempoOut = tempoStage.process(input, frames)
        val tempoRatio = tempoOut.frames.toDouble() / frames
        assertEquals(1.0 / 1.5, tempoRatio, 0.08, "Expected 1.5x tempo to shorten output frames")
        val tempoFreq = AudioTestFixtures.estimateFrequencyHz(
            samples = tempoOut.samples,
            frameCount = tempoOut.frames,
            channels = 2,
            sampleRateHz = sampleRate,
            skipLeadingFrames = 1024,
        )
        assertEquals(440.0, tempoFreq, 35.0, "Expected speed-only stretch to keep ~440 Hz pitch")

        // Speed 1.0x with 1.25x pitch: preserved duration, higher frequency.
        val pitchStage = DesktopPitchSpeedStage()
        pitchStage.configure(sampleRate, 2)
        pitchStage.update(speed = 1.0f, pitch = 1.25f, linkPitchToSpeed = false, isSpeech = false)
        val pitchOut = pitchStage.process(input, frames)
        val pitchRatio = pitchOut.frames.toDouble() / frames
        assertEquals(1.0, pitchRatio, 0.08, "Expected pitch-only shift to preserve output duration")
        val shiftedFreq = AudioTestFixtures.estimateFrequencyHz(
            samples = pitchOut.samples,
            frameCount = pitchOut.frames,
            channels = 2,
            sampleRateHz = sampleRate,
            skipLeadingFrames = 1024,
        )
        assertEquals(550.0, shiftedFreq, 45.0, "Expected 1.25x pitch shift on 440 Hz to produce ~550 Hz")
    }

    @Test
    fun speechTrackPreservesNaturalPitchEvenWithTapeModeEnabled() {
        val sampleRate = 44_100
        val frames = sampleRate * 2
        val input = AudioTestFixtures.sineStereo(sampleRate, frames, 440.0, 440.0, 0.5f)

        val stage = DesktopPitchSpeedStage()
        stage.configure(sampleRate, 2)
        stage.update(speed = 1.5f, pitch = 1.4f, linkPitchToSpeed = true, isSpeech = true)

        assertEquals(1.0f, stage.effectivePitch, 0.001f)
        assertEquals(1.5f, stage.effectiveSpeed, 0.001f)
        assertFalse(stage.isTapeMode)

        val out = stage.process(input, frames)
        assertFalse(out.bypassed)
        val ratio = out.frames.toDouble() / frames
        assertEquals(1.0 / 1.5, ratio, 0.08)
        val freq = AudioTestFixtures.estimateFrequencyHz(
            samples = out.samples,
            frameCount = out.frames,
            channels = 2,
            sampleRateHz = sampleRate,
            skipLeadingFrames = 1024,
        )
        assertEquals(440.0, freq, 35.0, "Expected speech track to preserve natural 1.0x pitch")
    }
}
