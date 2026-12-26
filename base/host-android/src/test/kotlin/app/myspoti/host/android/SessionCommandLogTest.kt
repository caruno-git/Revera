package app.myspoti.host.android

import android.support.v4.media.session.PlaybackStateCompat
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionCommandLogTest {
    @Test fun pauseSentToAPausedSession() {
        assertEquals(
            "from com.android.bluetooth, session paused, published 4200 ms ago, music active=false",
            SessionCommandLog.describe("com.android.bluetooth", PlaybackStateCompat.STATE_PAUSED, 4_200L, musicActive = false),
        )
    }

    @Test fun loadingIsToldApartFromPlaying() {
        assertEquals(
            "from unknown, session buffering, published 10 ms ago, music active=true",
            SessionCommandLog.describe("unknown", PlaybackStateCompat.STATE_BUFFERING, 10L, musicActive = true),
        )
        assertEquals(
            "from unknown, session playing, published 10 ms ago, music active=true",
            SessionCommandLog.describe("unknown", PlaybackStateCompat.STATE_PLAYING, 10L, musicActive = true),
        )
    }

    @Test fun nothingPublishedYet() {
        assertEquals(
            "from unknown, session none, nothing published, music active=false",
            SessionCommandLog.describe("unknown", null, null, musicActive = false),
        )
    }
}
