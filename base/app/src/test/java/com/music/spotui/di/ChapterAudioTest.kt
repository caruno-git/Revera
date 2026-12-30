package com.music.spotui.di

import app.myspoti.engine.NativeEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterAudioTest {
    private val chapter = "spotify:chapter:C1"
    private var now: NativeEngine.Now? = null
    private var left = 0
    private val audio = ChapterAudio { left++ }

    private fun at(uri: String, buffering: Boolean, atMs: Long = 10) = NativeEngine.Now(
        uri = uri, name = "", artists = "", album = "", imageUrl = null, durationMs = 100_000,
        playing = !buffering, positionMs = 0, atMs = atMs, contextUri = "spotify:audiobook:B", buffering = buffering,
    )

    private suspend fun play(wanted: String? = chapter, still: () -> Boolean = { true }, send: suspend () -> Unit = {}) =
        runCatching { audio.play(wanted, 5, { now }, still, send) }

    @Test fun aChapterThatIsHeardStaysOnTheEngine() = runTest {
        launch { delay(500); now = at(chapter, buffering = true); delay(500); now = at(chapter, buffering = false) }
        assertTrue(play().isSuccess)
        assertTrue(audio.works)
        assertEquals(0, left)
    }

    @Test fun aBookWithoutAChapterWaitsForAnyChapter() = runTest {
        now = at("spotify:chapter:C7", buffering = false)
        assertTrue(play(wanted = null).isSuccess)
    }

    @Test fun aChapterThatOnlyLoadsGoesToThePage() = runTest {
        now = at(chapter, buffering = true)
        assertTrue(play().isFailure)
        assertFalse(audio.works)
        assertEquals(1, left)
    }

    @Test fun theSongBeforeItIsNotTakenForTheChapter() = runTest {
        now = at(chapter, buffering = false, atMs = 1)
        assertTrue(play().isFailure)
    }

    @Test fun aRefusedChapterGoesToThePageAtOnce() = runTest {
        launch { delay(300); assertNull(audio.failed("player: licence refused at 0 ms")) }
        assertTrue(play().isFailure)
        assertTrue(testScheduler.currentTime < 1_000)
        assertFalse(audio.works)
        assertEquals(1, left)
    }

    @Test fun aFailureOfAnotherKindDoesNotEndTheWait() = runTest {
        launch { delay(300); audio.failed("preload: timeout"); delay(300); now = at(chapter, buffering = false) }
        assertTrue(play().isSuccess)
        assertTrue(audio.works)
    }

    @Test fun aPauseOrAnotherPickEndsTheWaitWithoutTheFallback() = runTest {
        var wanted = true
        launch { delay(300); wanted = false }
        assertTrue(play(still = { wanted }).isSuccess)
        assertTrue(play(still = { false }) { error("refused") }.isSuccess)
        assertTrue(audio.works)
        assertEquals(0, left)
    }

    @Test fun aNextChapterWithoutAFileIsThePagesToPlay() {
        assertNull(audio.failed("player event: no playable file for spotify:track:T"))
        assertNull(audio.failed("player: licence refused at 0 ms"))
        assertTrue(audio.works)
        assertEquals("spotify:chapter:C2", audio.failed("player event: no playable file for spotify:chapter:C2"))
        assertFalse(audio.works)
        assertEquals(1, left)
    }

    @Test fun onlyBooksWaitToBeHeard() {
        assertTrue(ChapterAudio.isBook("spotify:audiobook:B", chapter))
        assertTrue(ChapterAudio.isBook("spotify:audiobook:B", null))
        assertTrue(ChapterAudio.isBook(chapter, null))
        assertFalse(ChapterAudio.isBook("spotify:playlist:P", "spotify:track:T"))
        assertFalse(ChapterAudio.isBook("spotify:show:S", "spotify:episode:E"))
    }
}
