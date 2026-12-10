package com.music.spotui.di

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeAudioAdStallTest {
    @Test fun aStalledMirrorDoesNotAdvance() {
        assertFalse(adStallAdvances(mirrors = true, localActive = true))
        assertFalse(adStallAdvances(mirrors = true, localActive = false))
    }

    @Test fun aLocalQueuePlayingDoesNotAdvance() {
        assertFalse(adStallAdvances(mirrors = false, localActive = true))
    }

    @Test fun aStalledHeardEngineAdvances() {
        assertTrue(adStallAdvances(mirrors = false, localActive = false))
    }
}
