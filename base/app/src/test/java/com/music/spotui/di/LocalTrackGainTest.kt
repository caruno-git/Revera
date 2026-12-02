package com.music.spotui.di

import androidx.annotation.OptIn
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import app.myspoti.engine.VolumeLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(UnstableApi::class)
class LocalTrackGainTest {
    @Test fun readsReplayGainFromFlacAndId3() {
        val flac = Metadata(VorbisComment("replaygain_track_gain", " -10.0 dB "))
        val mp3 = Metadata(TextInformationFrame("TXXX", "REPLAYGAIN_TRACK_GAIN", listOf("-10.0 dB")))
        assertEquals(-6.0, checkNotNull(localTrackGainDb(flac)), 0.0)
        assertEquals(-6.0, checkNotNull(localTrackGainDb(mp3)), 0.0)
        assertEquals(0.501187, VolumeLevel.NORMAL.multiplier(localTrackGainDb(flac)), 0.000001)
    }

    @Test fun interpretsOpusTrackGainAndIgnoresMissingOrMalformedTags() {
        val opus = Metadata(VorbisComment("R128_TRACK_GAIN", "-3840"))
        assertEquals(-6.0, checkNotNull(localTrackGainDb(opus)), 0.0)
        assertNull(localTrackGainDb(Metadata(VorbisComment("REPLAYGAIN_ALBUM_GAIN", "-10 dB"))))
        assertNull(localTrackGainDb(Metadata(VorbisComment("REPLAYGAIN_TRACK_GAIN", "NaN"))))
        assertEquals(1.0, VolumeLevel.NORMAL.multiplier(localTrackGainDb(null)), 0.0)
    }
}
