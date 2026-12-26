package com.music.spotui.extensions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalQualityTest {
    @Test
    fun formatsHiResLosslessFlac() {
        val q = LocalQuality(
            codec = "FLAC",
            bitDepth = 24,
            sampleRate = 96_000,
            bitrate = 2_800_000,
            channels = 2,
            isLossless = true,
            isHiRes = true,
        )
        assertTrue(q.isLossless)
        assertTrue(q.isHiRes)
        assertEquals("FLAC · 24-bit · 96 kHz", q.formatCompact())
        assertEquals("FLAC · 24-bit · 96 kHz · 2 ch · 2800 kbit/s", q.formatDetailed())
    }

    @Test
    fun formatsCdLosslessFlac() {
        val q = LocalQuality(
            codec = "FLAC",
            bitDepth = 16,
            sampleRate = 44_100,
            bitrate = 900_000,
            channels = 2,
            isLossless = true,
            isHiRes = false,
        )
        assertTrue(q.isLossless)
        assertFalse(q.isHiRes)
        assertEquals("FLAC · 16-bit · 44.1 kHz", q.formatCompact())
        assertEquals("FLAC · 16-bit · 44.1 kHz · 2 ch · 900 kbit/s", q.formatDetailed())
    }

    @Test
    fun formatsLossyMp3AndAac() {
        val mp3 = LocalQuality(
            codec = "MP3",
            bitDepth = 0,
            sampleRate = 44_100,
            bitrate = 320_000,
            channels = 2,
            isLossless = false,
            isHiRes = false,
        )
        assertFalse(mp3.isLossless)
        assertEquals("MP3 · 320 kbit/s", mp3.formatCompact())
        assertEquals("MP3 · 44.1 kHz · 2 ch · 320 kbit/s", mp3.formatDetailed())

        val aac = LocalQuality(
            codec = "AAC",
            bitDepth = 0,
            sampleRate = 48_000,
            bitrate = 0,
            channels = 2,
            isLossless = false,
            isHiRes = false,
        )
        assertEquals("AAC · 48 kHz", aac.formatCompact())
    }
}
