package com.music.spotui.di

import app.myspoti.engine.NativeEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/**
 * Audiobook chapters on the native engine, with the page behind it: a chapter must be heard within
 * [waitMs] of its play. One that is not (Spotify gives no file for it, the licence is refused, nothing
 * comes) goes to the page, and so do the chapters after it until the app starts again; the engine
 * lets go of the account's playback first ([leave]).
 */
internal class ChapterAudio(private val waitMs: Long = 10_000L, private val leave: () -> Unit) {
    /** False once a chapter did not play on the engine: the page plays them. */
    @Volatile var works = true
        private set

    private val waiting = AtomicInteger()
    @Volatile private var failure: String? = null

    /**
     * Sends the play of a chapter ([send]) and waits until [now] says it is heard: [chapter], or any
     * chapter with null (a book from where it was left). Throws when it does not play. [still] false
     * (the user paused or picked something else) ends the wait without a word.
     */
    suspend fun play(chapter: String?, sinceMs: Long, now: () -> NativeEngine.Now?, still: () -> Boolean, send: suspend () -> Unit) {
        failure = null
        waiting.incrementAndGet()
        try {
            send()
            val over = withTimeoutOrNull(waitMs) {
                while (still() && failure == null && !heard(now(), chapter, sinceMs)) delay(POLL_MS)
            } != null
            if (still() && (!over || failure != null)) error("the chapter did not play: ${failure ?: "not heard in $waitMs ms"}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!still()) return
            giveUp()
            throw e
        } finally {
            waiting.decrementAndGet()
        }
    }

    private fun heard(n: NativeEngine.Now?, chapter: String?, sinceMs: Long): Boolean =
        n != null && n.atMs >= sinceMs && !n.buffering && if (chapter != null) n.uri == chapter else n.uri.startsWith(CHAPTER)

    /**
     * The engine reported [message]. Returns the chapter the page has to play now: one the engine
     * moved on to by itself (the end of the one before, a skip) and has no file for.
     */
    fun failed(message: String): String? {
        if (waiting.get() > 0) {
            if (FATAL.any(message::startsWith)) failure = message
            return null
        }
        val chapter = NO_FILE.find(message)?.groupValues?.get(1) ?: return null
        giveUp()
        return chapter
    }

    private fun giveUp() {
        works = false
        leave()
    }

    companion object {
        private const val CHAPTER = "spotify:chapter:"
        private const val POLL_MS = 100L
        /** The player's own failure, and a load that ended in one. */
        private val FATAL = listOf("player:", "dealer: no playable file")
        private val NO_FILE = Regex("""no playable file for (spotify:chapter:\w+)""")

        fun isBook(contextUri: String, trackUri: String?): Boolean =
            (trackUri ?: contextUri).startsWith(CHAPTER) || contextUri.startsWith("spotify:audiobook:")
    }
}
