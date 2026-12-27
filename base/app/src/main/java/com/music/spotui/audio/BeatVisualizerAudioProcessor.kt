package com.music.spotui.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Passthrough Media3 [AudioProcessor] that taps incoming PCM16 / PCM Float audio
 * into [BeatSpectrumAnalyzer] and publishes throttled [BeatSpectrumFrame] updates.
 *
 * Audio bytes pass through completely unmodified.
 */
@OptIn(UnstableApi::class)
class BeatVisualizerAudioProcessor(
    fftSize: Int = 1024,
    private val barCount: Int = 32,
    private val minFrameIntervalMs: Long = 16L,
) : BaseAudioProcessor() {

    @Volatile var enabled: Boolean = false

    private val analyzer = BeatSpectrumAnalyzer(fftSize = fftSize, barCount = barCount)
    private val window = FloatArray(fftSize)
    private var windowPos = 0
    private var lastEmitMs = 0L

    private val _frames = MutableStateFlow(BeatSpectrumFrame.empty(barCount))
    val frames: StateFlow<BeatSpectrumFrame> = _frames.asStateFlow()

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val supported = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        return if (supported) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val out = replaceOutputBuffer(remaining)
        out.put(inputBuffer)
        out.flip()

        if (enabled && inputAudioFormat.sampleRate > 0) {
            val tapBuf = if (out.order() == ByteOrder.LITTLE_ENDIAN) {
                out
            } else {
                out.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            }
            val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
            when (inputAudioFormat.encoding) {
                C.ENCODING_PCM_16BIT -> consumePcm16(tapBuf, remaining, channels)
                C.ENCODING_PCM_FLOAT -> consumePcmFloat(tapBuf, remaining, channels)
            }
        }
    }

    override fun onFlush() {
        windowPos = 0
        analyzer.reset()
        _frames.value = BeatSpectrumFrame.empty(barCount)
    }

    override fun onReset() {
        windowPos = 0
        lastEmitMs = 0L
        analyzer.reset()
        _frames.value = BeatSpectrumFrame.empty(barCount)
    }

    private fun consumePcm16(buf: ByteBuffer, byteCount: Int, channels: Int) {
        val frameBytes = channels * 2
        val limit = byteCount - frameBytes
        var pos = 0
        when (channels) {
            2 -> while (pos <= limit) {
                pushMono((buf.getShort(pos).toInt() + buf.getShort(pos + 2).toInt()) * INV_65536)
                pos += 4
            }
            1 -> while (pos <= limit) {
                pushMono(buf.getShort(pos).toInt() * INV_32768)
                pos += 2
            }
            else -> {
                val invScale = INV_32768 / channels
                while (pos <= limit) {
                    var sum = 0
                    for (c in 0 until channels) {
                        sum += buf.getShort(pos + (c shl 1)).toInt()
                    }
                    pushMono(sum * invScale)
                    pos += frameBytes
                }
            }
        }
    }

    private fun consumePcmFloat(buf: ByteBuffer, byteCount: Int, channels: Int) {
        val frameBytes = channels * 4
        val limit = byteCount - frameBytes
        var pos = 0
        when (channels) {
            2 -> while (pos <= limit) {
                pushMono(((buf.getFloat(pos) + buf.getFloat(pos + 4)) * 0.5f).coerceIn(-1f, 1f))
                pos += 8
            }
            1 -> while (pos <= limit) {
                pushMono(buf.getFloat(pos).coerceIn(-1f, 1f))
                pos += 4
            }
            else -> {
                val invChannels = 1f / channels
                while (pos <= limit) {
                    var sum = 0f
                    for (c in 0 until channels) {
                        sum += buf.getFloat(pos + (c shl 2))
                    }
                    pushMono((sum * invChannels).coerceIn(-1f, 1f))
                    pos += frameBytes
                }
            }
        }
    }

    private fun pushMono(sample: Float) {
        window[windowPos++] = sample
        if (windowPos == window.size) {
            windowPos = 0
            emitWindowIfReady()
        }
    }

    private fun emitWindowIfReady() {
        val now = System.currentTimeMillis()
        if (now - lastEmitMs < minFrameIntervalMs) return
        lastEmitMs = now
        _frames.value = analyzer.analyze(window, inputAudioFormat.sampleRate, now)
    }

    private companion object {
        const val INV_32768 = 1f / 32768f
        const val INV_65536 = 1f / 65536f
    }
}
