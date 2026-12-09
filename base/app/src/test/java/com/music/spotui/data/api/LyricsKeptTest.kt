package com.music.spotui.data.api

import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.Lyrics
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(manifest = org.robolectric.annotation.Config.NONE, sdk = [35], application = android.app.Application::class)
class LyricsKeptTest {
    private val lines = listOf(LyricLine(0, "a"), LyricLine(1_000, "b"))

    @Test fun keptYtmLyricsAreReadByDownloadIdentityWithoutCallingTheNetwork() = kotlinx.coroutines.runBlocking {
        val root = java.nio.file.Files.createTempDirectory("kept-lyrics").toFile()
        try {
            java.io.File(root, "audio").mkdirs()
            java.io.File(root, "covers").mkdirs()
            java.io.File(root, "index.json").writeText("[]")
            com.music.spotui.data.offline.OfflineStore.load(root)
            val key = "ytm-vidAAAAAAA1"
            val file = com.music.spotui.data.offline.OfflineStore.lyricsFile(key)!!
            file.parentFile!!.mkdirs()
            file.writeText("""{"synced":false,"provider":"saved plain text","lines":[{"t":0,"x":"Kept without internet"}]}""")
            val track = LyricsApi.Track("", "Offline song", "Artist", "Album", 123000, offlineKey = key)
            LyricsApi.forget(track)
            val found = LyricsApi.fetch(track)
            org.junit.Assert.assertNotNull(found)
            org.junit.Assert.assertEquals("Kept without internet", found!!.lines.single().text)
            org.junit.Assert.assertEquals("saved plain text", found.provider)
            assertFalse(found.synced)
            LyricsApi.forget(track)
        } finally { root.deleteRecursively() }
    }

    @Test fun offlineKeyDoesNotMasqueradeAsASpotifyTrackId() {
        val track = LyricsApi.Track("", "Song", "Artist", "Album", 1000, offlineKey = "ytm-vidAAAAAAA1")
        org.junit.Assert.assertEquals("", track.trackId)
        org.junit.Assert.assertEquals("ytm-vidAAAAAAA1", track.offlineKey)
        org.junit.Assert.assertTrue(track.key.startsWith("metadata:"))
    }

    @Test fun syncedAndPlainLyricsAreKeptWithADownload() {
        assertTrue(LyricsApi.keepable(Lyrics(lines, synced = true)))
        assertTrue(LyricsApi.keepable(Lyrics(lines, synced = false)))
    }

    @Test fun aFreePreviewOrNothingIsNotKept() {
        assertFalse(LyricsApi.keepable(Lyrics(lines, synced = true, uncapped = false)))
        assertFalse(LyricsApi.keepable(Lyrics(emptyList(), synced = true)))
    }
}
