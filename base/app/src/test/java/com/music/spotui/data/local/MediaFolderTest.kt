package com.music.spotui.data.local

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaFolderTest {
    @Test fun legacyPathsUseSameFolderAsRelativePath() {
        val root = "/storage/emulated/0"
        assertEquals("Music/Artist/", mediaFolder("$root/Music/Artist/song.mp3", root))
        assertEquals("Music/Artist/", mediaFolder("Music/Artist/", null))
        assertEquals("", mediaFolder("$root/song.mp3", root))
        assertEquals("", mediaFolder(null, root))
    }

    @Test fun removableStorageStaysDistinct() {
        assertEquals("/storage/card/Music/", mediaFolder("/storage/card/Music/song.mp3", "/storage/emulated/0"))
    }
}
