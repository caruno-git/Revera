/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Decodes a continuous non-HLS HTTP live stream (e.g. Icecast/Shoutcast MP3/AAC) using a
 * background read-ahead chunk queue so network reads never stall the audio output thread.
 */
internal class LiveHttpStreamDecoder(
    private val response: Response,
    private val stream: InputStream,
    private val extHint: String,
) : PcmAudioDecoder {
    private val closed = AtomicBoolean(false)
    private val chunkQueue = ArrayBlockingQueue<ByteArray>(PREFETCH_CHUNKS)
    private var active: PcmAudioDecoder? = null
    private val readerThread: Thread
    override val info: AudioStreamInfo

    init {
        val firstBytes = readRawChunk()
            ?: throw IOException("Unable to read initial live stream audio chunk")
        val first = decodeChunkBytes(firstBytes)
            ?: throw IOException("Unable to decode initial live stream audio chunk")
        active = first
        info = first.info.copy(
            durationMs = 0L,
            container = "live-$extHint",
            decoderBackend = "${first.info.decoderBackend} (Live)",
        )
        readerThread = Thread(::runReaderLoop, "revera-live-http-reader").apply {
            isDaemon = true
            start()
        }
    }

    override fun readFrames(outInterleavedFloat: FloatArray, maxFrames: Int): Int {
        if (closed.get() || maxFrames <= 0) return 0
        while (!closed.get()) {
            val dec = active
            if (dec != null) {
                val read = dec.readFrames(outInterleavedFloat, maxFrames)
                if (read > 0) return read
                dec.close()
                active = null
            }
            val nextBytes = try {
                chunkQueue.take()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return 0
            }
            if (nextBytes.isEmpty() || closed.get()) return 0
            active = decodeChunkBytes(nextBytes) ?: return 0
        }
        return 0
    }

    override fun seekMs(positionMs: Long): Boolean = false

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { response.close() }
            readerThread.interrupt()
            chunkQueue.clear()
            chunkQueue.offer(EOF_SENTINEL)
            try {
                active?.close()
            } catch (_: IOException) {
                // Ignore close error on teardown.
            }
            active = null
        }
    }

    private fun runReaderLoop() {
        try {
            while (!closed.get()) {
                val chunk = readRawChunk() ?: return
                try {
                    chunkQueue.put(chunk)
                } catch (_: InterruptedException) {
                    return
                }
            }
        } finally {
            while (!chunkQueue.offer(EOF_SENTINEL)) {
                chunkQueue.poll()
                if (closed.get()) break
            }
        }
    }

    private fun readRawChunk(): ByteArray? {
        val buffer = ByteArray(LIVE_CHUNK_BYTES)
        var filled = 0
        while (filled < LIVE_CHUNK_BYTES && !closed.get()) {
            val n = try {
                stream.read(buffer, filled, LIVE_CHUNK_BYTES - filled)
            } catch (_: IOException) {
                return null
            }
            if (n < 0) break
            filled += n
        }
        if (filled == 0) return null
        return if (filled == buffer.size) buffer else buffer.copyOf(filled)
    }

    private fun decodeChunkBytes(bytes: ByteArray): PcmAudioDecoder? = try {
        AudioDecoderFactory.openBytes(bytes, hintExt = extHint, containerHint = extHint)
    } catch (_: IOException) {
        null
    }

    companion object {
        private const val LIVE_CHUNK_BYTES = 64 * 1024
        private const val PREFETCH_CHUNKS = 3
        private val EOF_SENTINEL = ByteArray(0)
    }
}
