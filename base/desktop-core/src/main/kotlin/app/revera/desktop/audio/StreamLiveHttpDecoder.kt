/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import okhttp3.Response
import java.io.IOException
import java.io.InputStream

/**
 * Decodes a continuous non-HLS HTTP live stream (e.g. Icecast/Shoutcast MP3/AAC) in rolling chunks.
 */
internal class LiveHttpStreamDecoder(
    private val response: Response,
    private val stream: InputStream,
    private val extHint: String,
) : PcmAudioDecoder {
    private var active: PcmAudioDecoder? = null
    private var closed = false
    override val info: AudioStreamInfo

    init {
        val first = readNextChunkDecoder()
            ?: throw IOException("Unable to decode initial live stream audio chunk")
        active = first
        info = first.info.copy(
            durationMs = 0L,
            container = "live-$extHint",
            decoderBackend = "${first.info.decoderBackend} (Live)",
        )
    }

    override fun readFrames(outInterleavedFloat: FloatArray, maxFrames: Int): Int {
        if (closed || maxFrames <= 0) return 0
        while (!closed) {
            val dec = active
            if (dec != null) {
                val read = dec.readFrames(outInterleavedFloat, maxFrames)
                if (read > 0) return read
                dec.close()
                active = null
            }
            val next = readNextChunkDecoder() ?: return 0
            active = next
        }
        return 0
    }

    override fun seekMs(positionMs: Long): Boolean = false

    override fun close() {
        if (!closed) {
            closed = true
            try {
                active?.close()
            } catch (_: IOException) {
                // Ignore close error on teardown.
            }
            active = null
            response.close()
        }
    }

    private fun readNextChunkDecoder(): PcmAudioDecoder? {
        val buffer = ByteArray(LIVE_CHUNK_BYTES)
        var filled = 0
        while (filled < LIVE_CHUNK_BYTES && !closed) {
            val n = try {
                stream.read(buffer, filled, LIVE_CHUNK_BYTES - filled)
            } catch (_: IOException) {
                return null
            }
            if (n < 0) break
            filled += n
        }
        if (filled == 0) return null
        val slice = if (filled == buffer.size) buffer else buffer.copyOf(filled)
        return try {
            AudioDecoderFactory.openBytes(slice, hintExt = extHint, containerHint = extHint)
        } catch (_: IOException) {
            null
        }
    }

    companion object {
        private const val LIVE_CHUNK_BYTES = 64 * 1024
    }
}
