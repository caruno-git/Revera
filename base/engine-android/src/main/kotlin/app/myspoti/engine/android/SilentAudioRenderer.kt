// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine.android

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream

/**
 * Plays an audio stream through without decoding it: the format is read first (which makes the
 * sample queue acquire the DRM session, so the licence is asked as for a decoder), then each
 * sample is taken off the stream once the playback position has reached it, without its data
 * (nothing copied, nothing decrypted). Ready when the next sample can be read (encrypted samples
 * only once their keys are there) or one is already held ahead of the position; ended once the
 * stream's end was read and the position has passed the last sample.
 */
@OptIn(UnstableApi::class)
class SilentAudioRenderer : BaseRenderer(C.TRACK_TYPE_AUDIO) {
    private val formatHolder = FormatHolder()
    private val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED)
    private var formatRead = false
    private var inputEnded = false
    /** The last sample taken off the stream (renderer time), C.TIME_UNSET before any. */
    private var lastSampleUs = C.TIME_UNSET
    private var nextSampleUs = C.TIME_UNSET
    private var positionUs = 0L

    /** Samples taken so far (tests). */
    var samplesTaken = 0
        private set

    override fun getName() = "SilentAudioRenderer"

    override fun supportsFormat(format: Format): Int =
        RendererCapabilities.create(if (MimeTypes.isAudio(format.sampleMimeType)) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE)

    override fun onPositionReset(positionUs: Long, joining: Boolean) {
        this.positionUs = positionUs
        inputEnded = false
        lastSampleUs = C.TIME_UNSET
        nextSampleUs = C.TIME_UNSET
    }

    override fun onStreamChanged(
        formats: Array<Format>,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId,
    ) {
        nextSampleUs = C.TIME_UNSET
    }

    override fun onEnabled(joining: Boolean, mayRenderStartOfStream: Boolean) {
        formatRead = false
        nextSampleUs = C.TIME_UNSET
    }

    override fun onDisabled() {
        formatRead = false
        inputEnded = false
        lastSampleUs = C.TIME_UNSET
        nextSampleUs = C.TIME_UNSET
    }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        this.positionUs = positionUs
        if (!formatRead) {
            formatHolder.clear()
            buffer.clear()
            if (readSource(formatHolder, buffer, SampleStream.FLAG_REQUIRE_FORMAT) != C.RESULT_FORMAT_READ) return
            formatRead = true
        }
        if (nextSampleUs != C.TIME_UNSET && positionUs < nextSampleUs) return
        nextSampleUs = C.TIME_UNSET
        while (!inputEnded) {
            formatHolder.clear()
            buffer.clear()
            // Peek first so a sample ahead of the position stays on the stream until its time.
            when (readSource(formatHolder, buffer, SampleStream.FLAG_PEEK or SampleStream.FLAG_OMIT_SAMPLE_DATA)) {
                C.RESULT_FORMAT_READ -> continue
                C.RESULT_NOTHING_READ -> return
            }
            if (!buffer.isEndOfStream && buffer.timeUs > positionUs) {
                nextSampleUs = buffer.timeUs
                return
            }
            formatHolder.clear()
            buffer.clear()
            if (readSource(formatHolder, buffer, SampleStream.FLAG_OMIT_SAMPLE_DATA) != C.RESULT_BUFFER_READ) return
            if (buffer.isEndOfStream) inputEnded = true
            else {
                lastSampleUs = buffer.timeUs
                samplesTaken++
            }
        }
    }

    override fun isReady(): Boolean = formatRead && (isSourceReady || inputEnded)

    override fun isEnded(): Boolean = inputEnded && (lastSampleUs == C.TIME_UNSET || positionUs >= lastSampleUs)
}
