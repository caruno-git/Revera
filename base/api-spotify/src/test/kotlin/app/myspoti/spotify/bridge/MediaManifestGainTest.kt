package app.myspoti.spotify.bridge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class MediaManifestGainTest {
    @Test fun usesAudioGainForTheRequestedTrack() {
        MediaManifests.record("""
            {"state_machine":{"tracks":[{
              "metadata":{"uri":"spotify:track:normalization-test"},
              "manifest":{
                "file_ids_mp4":[{"track_type":"VIDEO","gain_db":-30},{"gain_db":null}],
                "file_ids_mp4_dual":[{"track_type":"AUDIO","gain_db":-5.5}]
              }
            }]}}
        """.trimIndent())

        assertEquals(-5.5, MediaManifests.gainDb("spotify:track:normalization-test"))
        assertNull(MediaManifests.gainDb("spotify:track:unknown-normalization-test"))
    }
}
