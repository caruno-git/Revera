/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.automix

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import app.myspoti.automix.Features
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Decodes a whole song to the analysis signals: mid ((L+R)/2) and side ((L-R)/2) at 22.05 kHz.
 * The bytes come through the player's own data source (downloads are decrypted there, extension
 * streams resolved, DASH answers read as one file), so a song is read the way it plays.
 */
@OptIn(UnstableApi::class)
object TrackDecoder {
    const val RATE = Features.RATE
    const val MAX_SECONDS = 18 * 60

    internal fun stereoMaxSeconds(heapBytes: Long = Runtime.getRuntime().maxMemory()): Int =
        (heapBytes / 3 / (2L * 4 * RATE)).toInt().coerceIn(60, MAX_SECONDS)

    internal fun maxSeconds(heapBytes: Long = Runtime.getRuntime().maxMemory()): Int =
        (heapBytes / 3 / (4L * RATE)).toInt().coerceIn(60, MAX_SECONDS)

    internal fun signalBytes(seconds: Int, heapBytes: Long = Runtime.getRuntime().maxMemory()): Long {
        val channels = if (seconds <= stereoMaxSeconds(heapBytes)) 2L else 1L
        return seconds.toLong() * RATE * channels * 4L
    }

    class Pcm(val mid: FloatArray, val side: FloatArray?, val length: Int) {
        var readMs = 0L
        var bytes = 0L
        var convertMs = 0L
        var restarts = 0
        internal var shareableTimeline = false
    }

    fun decode(uri: Uri, cancelled: () -> Boolean, hintDurationUs: Long = -1L): Pcm {
        val source = TrackByteSource(uri, cancelled)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(source)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("no audio track")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: throw IOException("no audio codec")
            val formatDurationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else -1L
            val durationUs = if (formatDurationUs > 0L) formatDurationUs else hintDurationUs
            val maxSec = maxSeconds()
            if (durationUs > maxSec * 1_000_000L) throw IOException("song too long to analyse")
            return run(extractor, format, mime, durationUs, maxSec, stereoMaxSeconds(), cancelled).also {
                it.readMs = source.readNs / 1_000_000
                it.bytes = source.readBytes
                it.restarts = source.restarts
                // The decoder concatenates PCM without applying container gapless trim.
                val gaplessTrim = listOf(MediaFormat.KEY_ENCODER_DELAY, MediaFormat.KEY_ENCODER_PADDING)
                    .any { key -> format.containsKey(key) && format.getInteger(key) != 0 }
                it.shareableTimeline = it.shareableTimeline && !gaplessTrim && formatDurationUs > 0 &&
                    abs(formatDurationUs / 1_000_000.0 - it.length.toDouble() / RATE) <= 0.05
            }
        } finally {
            runCatching { extractor.release() }
            source.close()
        }
    }

    private fun run(
        extractor: MediaExtractor,
        format: MediaFormat,
        mime: String,
        durationUs: Long,
        maxSec: Int,
        stereoMaxSec: Int,
        cancelled: () -> Boolean,
    ): Pcm {
        val out = Resampler(format.getInteger(MediaFormat.KEY_SAMPLE_RATE), durationUs, maxSec, stereoMaxSec)
        val timeline = DecodedTimeline()
        var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else {
            AudioFormat.ENCODING_PCM_16BIT
        }
        var shorts = ShortArray(0)
        var floats = FloatArray(0)
        var convertNs = 0L

        // Copied out in one go per buffer (a value at a time through the ByteBuffer is slow).
        fun takeTimed(buffer: ByteBuffer, timestampUs: Long) {
            val isFloat = encoding == AudioFormat.ENCODING_PCM_FLOAT
            if (!isFloat && encoding != AudioFormat.ENCODING_PCM_16BIT) throw IOException("unsupported decoded PCM")
            val values = buffer.remaining() / (if (isFloat) 4 else 2)
            val frames = values / channels
            timeline.add(timestampUs, frames, sampleRate)
            if (isFloat) {
                if (floats.size < values) floats = FloatArray(values)
                buffer.asFloatBuffer().get(floats, 0, values)
            } else {
                if (shorts.size < values) shorts = ShortArray(values)
                buffer.asShortBuffer().get(shorts, 0, values)
            }
            for (i in 0 until frames) {
                val at = i * channels
                val l = if (isFloat) floats[at] else shorts[at] / 32768f
                val r = if (channels == 1) l else if (isFloat) floats[at + 1] else shorts[at + 1] / 32768f
                out.push(if (l.isFinite()) l else 0f, if (r.isFinite()) r else 0f)
            }
        }

        fun take(buffer: ByteBuffer, timestampUs: Long) {
            val t0 = System.nanoTime()
            try {
                takeTimed(buffer, timestampUs)
            } finally {
                convertNs += System.nanoTime() - t0
            }
        }

        fun result() = out.result().also {
            it.convertMs = convertNs / 1_000_000
            it.shareableTimeline = timeline.shareable
        }

        if (mime == "audio/raw") {
            val packet = ByteBuffer.allocateDirect(1 shl 20).order(ByteOrder.LITTLE_ENDIAN)
            while (true) {
                if (cancelled()) throw InterruptedException("cancelled")
                packet.clear()
                val size = extractor.readSampleData(packet, 0)
                if (size < 0) break
                packet.position(0)
                packet.limit(size)
                take(packet, extractor.sampleTime)
                extractor.advance()
            }
            return result()
        }

        val codec = MediaCodec.createDecoderByType(mime)
        var started = false
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            started = true
            var inputDone = false
            var ended = false
            val info = MediaCodec.BufferInfo()
            // Fill every free input slot and drain every ready output without idle waits.
            while (!ended) {
                if (cancelled()) throw InterruptedException("cancelled")
                while (!inputDone) {
                    val slot = codec.dequeueInputBuffer(0)
                    if (slot < 0) break
                    val input = codec.getInputBuffer(slot) ?: throw IOException("no decoder input")
                    val size = extractor.readSampleData(input, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(slot, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
                var slot = codec.dequeueOutputBuffer(info, 2000)
                while (slot >= 0 || slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED || slot == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                    if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val f = codec.outputFormat
                        channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        encoding = if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            f.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        } else {
                            AudioFormat.ENCODING_PCM_16BIT
                        }
                        sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        out.rate(sampleRate)
                    } else if (slot >= 0) {
                        val buf = codec.getOutputBuffer(slot)?.order(ByteOrder.LITTLE_ENDIAN)
                        if (buf != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            take(buf, info.presentationTimeUs)
                        }
                        codec.releaseOutputBuffer(slot, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            ended = true
                            break
                        }
                    }
                    slot = codec.dequeueOutputBuffer(info, 0)
                }
            }
        } finally {
            if (started) runCatching { codec.stop() }
            codec.release()
        }
        return result()
    }

    /**
     * Down to 22.05 kHz: a box average over the source samples of each output sample (enough
     * against aliasing for onsets and the mel bands up to 11 kHz), linear between them.
     */
    private class Resampler(
        private var inRate: Int,
        durationUs: Long,
        maxSec: Int,
        stereoMaxSec: Int,
    ) {
        private val mostSamples = maxSec * RATE
        private val stereoMostSamples = stereoMaxSec * RATE
        private var mid = FloatArray(
            if (durationUs > 0) ((durationUs * RATE / 1_000_000L).toInt() + RATE).coerceAtMost(mostSamples)
            else minOf(RATE * 240, mostSamples),
        )
        private var side: FloatArray? = if (durationUs > stereoMaxSec * 1_000_000L || mid.size > stereoMostSamples) {
            null
        } else {
            FloatArray(mid.size)
        }
        private var n = 0
        private var pos = 0.0
        private var accM = 0.0
        private var accS = 0.0
        private var cnt = 0
        private var step = RATE.toDouble() / inRate

        fun rate(r: Int) {
            if (r in 8000..192000) {
                inRate = r
                step = RATE.toDouble() / r
            }
        }

        fun push(l: Float, r: Float) {
            accM += (l + r) * 0.5
            accS += (l - r) * 0.5
            cnt++
            pos += step
            while (pos >= 1.0) {
                pos -= 1.0
                if (n >= mid.size) {
                    if (n >= mostSamples) throw IOException("song too long to analyse")
                    val grown = minOf(mid.size * 3 / 2, mostSamples)
                    if (grown > stereoMostSamples) side = null
                    mid = mid.copyOf(grown)
                    side = side?.copyOf(grown)
                }
                mid[n] = (accM / cnt).toFloat()
                side?.set(n, (accS / cnt).toFloat())
                n++
                if (pos < 1.0) {
                    accM = 0.0
                    accS = 0.0
                    cnt = 0
                }
            }
        }

        fun result(): Pcm {
            if (n < RATE * 5) throw IOException("decoded audio too short")
            return Pcm(mid, side, n)
        }
    }
}
