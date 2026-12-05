package com.music.spotui.extensions

import app.myspoti.extensions.AudioStream
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LosslessStreamingPolicyTest {
    private fun stream(codec: String? = null, mime: String? = null, url: String = "https://example.test/stream", manifest: String? = null) =
        AudioStream(url, emptyMap(), mime, null, codec = codec, manifest = manifest)
    private fun allowed(s: AudioStream, enabled: Boolean = true, wifi: Boolean = false) =
        LosslessStreamingPolicy.allows(s, enabled, wifi)

    @Test fun wifiAndDefaultOffKeepExistingSources() {
        for (s in listOf(stream("flac"), stream("alac"), stream(), stream(manifest = "dash"))) {
            assertTrue(allowed(s, wifi = true))
            assertTrue(allowed(s, enabled = false))
        }
    }

    @Test fun cellularRejectsLosslessAndUnknownContainers() {
        for (s in listOf(stream("FLAC"), stream("alac"), stream(mime = "audio/x-flac"),
            stream(mime = "audio/wav"), stream(url = "https://example.test/a.FLAC?token=x"),
            stream(manifest = "dash"), stream(mime = "audio/mp4"), stream(), stream("pcm_s16le")))
            assertFalse(s.toString(), allowed(s))
    }

    @Test fun cellularAllowsExplicitlyLossyFormats() {
        for (s in listOf(stream("aac"), stream("MP3"), stream("opus"), stream("vorbis"),
            stream(mime = "audio/mpeg"), stream(url = "https://example.test/a.aac?x=1")))
            assertTrue(s.toString(), allowed(s))
    }

    @Test fun conflictingLosslessEvidenceWinsOverLossyLabels() {
        assertFalse(allowed(stream("aac", mime = "audio/flac")))
        assertFalse(allowed(stream("mp3", manifest = "dash")))
        assertFalse(allowed(stream("aac").copy(source = "FLAC 24-bit")))
    }

    @Test fun cachedAnswerIsRecheckedWhenNetworkChanges() {
        val cached = stream("flac")
        assertTrue(allowed(cached, wifi = true))
        assertFalse(allowed(cached, wifi = false))
        assertTrue(allowed(cached, enabled = false))
    }
}
