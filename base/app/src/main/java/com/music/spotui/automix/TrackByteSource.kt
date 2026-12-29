/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.automix

import android.media.MediaDataSource
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import com.music.spotui.data.offline.ExtStreamCache
import com.music.spotui.di.Graph
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Random-access adapter over the player's data source, reading ahead: a background thread fetches
 * bytes ahead of the decoder (up to [AHEAD_BYTES]) while the codec decodes, and retains a small
 * history window so MP4 fragment seeks do not reopen the network stream.
 */
@OptIn(UnstableApi::class)
internal class TrackByteSource(
    private val uri: Uri,
    private val cancelled: () -> Boolean,
) : MediaDataSource() {
    // Through the media cache for an extension's song: bytes read for analysis are reused by playback.
    private val data = ExtStreamCache.Factory(Graph.app).createDataSource()
    private var size = -1L
    private var sizeKnown = false

    /** [data] is open at 0 from [getSize], not read yet: the first read from 0 continues from it. */
    private var openAtStart = false
    private var ahead: Ahead? = null

    /** Time the decoder waited for bytes (ns), bytes read, and non-sequential restarts. */
    var readNs = 0L
    var readBytes = 0L
    var restarts = 0

    private val history = ArrayDeque<Pair<Long, ByteArray>>()
    private var historyBytes = 0L

    private fun remember(start: Long, chunk: ByteArray) {
        history.addLast(start to chunk)
        historyBytes += chunk.size
        while (historyBytes > HISTORY_BYTES && history.size > 1) {
            historyBytes -= history.removeFirst().second.size
        }
    }

    /** Bytes at [position] (before [until]) from [history], or -1 when absent. */
    private fun fromHistory(position: Long, until: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        for (i in history.indices.reversed()) {
            val (start, c) = history[i]
            if (position < start || position >= start + c.size) continue
            val from = (position - start).toInt()
            val n = minOf(length.toLong(), c.size - from.toLong(), until - position).toInt()
            if (n <= 0) return -1
            System.arraycopy(c, from, buffer, offset, n)
            return n
        }
        return -1
    }

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (cancelled()) throw InterruptedException("cancelled")
        if (length == 0) return 0
        if (position < 0) return -1
        if (sizeKnown && size >= 0 && position >= size) return -1
        val t0 = System.nanoTime()
        try {
            var a = ahead
            // A little back (extractor going back to a fragment's samples): serve from memory.
            if (a != null && position < a.pos) {
                val n = fromHistory(position, a.pos, buffer, offset, length)
                if (n > 0) {
                    readBytes += n
                    return n
                }
            }
            // A little further on (extractor skipping a box): consume from bytes read ahead.
            if (a != null && position > a.pos && position - a.pos <= SKIP_BYTES) a.skip(position - a.pos)
            if (a == null || a.pos != position) {
                if (a != null) restarts++
                a?.close()
                a = Ahead(position, openAtStart && position == 0L).also { ahead = it }
                openAtStart = false
            }
            val n = a.read(buffer, offset, length)
            if (n > 0) readBytes += n
            return n
        } finally {
            readNs += System.nanoTime() - t0
        }
    }

    @Synchronized
    override fun getSize(): Long {
        if (!sizeKnown) {
            ahead?.close()
            ahead = null
            if (openAtStart) runCatching { data.close() }
            val total = data.open(DataSpec.Builder().setUri(uri).build())
            size = if (total >= 0) total else -1
            sizeKnown = true
            openAtStart = true
        }
        return size
    }

    @Synchronized
    override fun close() {
        ahead?.close()
        ahead = null
        if (openAtStart) {
            runCatching { data.close() }
            openAtStart = false
        }
    }

    /** Fetches sequential chunks from [start] on a daemon thread into a bounded queue. */
    private inner class Ahead(start: Long, private val alreadyOpen: Boolean) {
        /** Offset of the next byte handed to the decoder. */
        var pos = start
        private val chunks = LinkedBlockingQueue<ByteArray>(AHEAD_BYTES / CHUNK)
        @Volatile private var stopped = false
        @Volatile private var failure: Throwable? = null
        private var chunk: ByteArray? = null
        private var at = 0
        private val thread = Thread {
            try {
                if (!alreadyOpen) {
                    val remaining = data.open(DataSpec.Builder().setUri(uri).setPosition(start).build())
                    if (!sizeKnown) {
                        size = if (remaining >= 0) start + remaining else -1
                        sizeKnown = true
                    }
                }
                while (!stopped) {
                    val buf = ByteArray(CHUNK)
                    var n = 0
                    while (n < CHUNK && !stopped) {
                        val r = data.read(buf, n, CHUNK - n)
                        if (r == C.RESULT_END_OF_INPUT) break
                        n += r
                    }
                    if (n > 0) chunks.put(if (n == CHUNK) buf else buf.copyOf(n))
                    if (n < CHUNK) break
                }
            } catch (e: Exception) {
                if (!stopped) failure = e
            } catch (e: OutOfMemoryError) {
                if (!stopped) failure = e
            } catch (e: LinkageError) {
                if (!stopped) failure = e
            } finally {
                runCatching { data.close() }
                // Empty sentinel marks end-of-stream or failure for the reader.
                chunks.offer(END)
            }
        }.apply {
            isDaemon = true
            name = "automix-read"
            start()
        }

        fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            var c = chunk
            if (c == null || at >= c.size) {
                var next: ByteArray? = null
                while (next == null) {
                    if (cancelled()) throw IOException("cancelled")
                    next = chunks.poll(100, TimeUnit.MILLISECONDS)
                }
                if (next.isEmpty()) {
                    chunk = END
                    at = 0
                    // Put back for any later read of the end.
                    chunks.offer(END)
                    failure?.let { throw if (it is IOException) it else IOException(it) }
                    return -1
                }
                c = next
                chunk = c
                at = 0
                remember(pos, c)
            }
            val n = minOf(length, c.size - at)
            System.arraycopy(c, at, buffer, offset, n)
            at += n
            pos += n
            return n
        }

        /** Drops [n] bytes ahead sequentially so the next read starts [n] bytes further on. */
        fun skip(n: Long) {
            var left = n
            val scratch = ByteArray(minOf(left, CHUNK.toLong()).toInt())
            while (left > 0) {
                val r = read(scratch, 0, minOf(left, scratch.size.toLong()).toInt())
                if (r <= 0) return
                left -= r
            }
        }

        fun close() {
            stopped = true
            chunks.clear()
            thread.interrupt()
            runCatching { thread.join(2_000) }
        }
    }

    companion object {
        private const val CHUNK = 256 * 1024
        private const val AHEAD_BYTES = 16 * 1024 * 1024
        private const val SKIP_BYTES = 4L * 1024 * 1024
        private const val HISTORY_BYTES = 4L * 1024 * 1024
        private val END = ByteArray(0)
    }
}
