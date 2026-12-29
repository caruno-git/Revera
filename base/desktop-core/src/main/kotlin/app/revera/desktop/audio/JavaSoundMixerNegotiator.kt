/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import java.io.IOException
import java.util.Locale
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.Mixer
import javax.sound.sampled.SourceDataLine

/**
 * Negotiates the highest-quality supported JavaSound [SourceDataLine] (24-bit before 16-bit LE PCM)
 * and ranks Linux sound servers (PipeWire/PulseAudio/ALSA default) ahead of raw hardware devices.
 */
internal object JavaSoundMixerNegotiator {
    const val DEFAULT_PCM_FRAMES: Int = 2048
    const val TARGET_BUFFER_MS: Long = 350L

    private val LINUX_CAPTURE_HINTS = listOf("capture", "microphone", "input")
    private val LINUX_HARDWARE_HINTS = listOf("hda intel", "hda nvidia", "hda ati", "hdmi", "spdif", "iec958", "loopback")

    data class NegotiatedLine(
        val line: SourceDataLine,
        val format: AudioFormat,
        val bitsPerSample: Int,
        val bufferBytes: Int,
        val deviceName: String,
    )

    fun openBestLine(
        rate: Int,
        ch: Int,
        preferredDevice: String?,
    ): NegotiatedLine {
        val candidateBits = intArrayOf(24, 16)
        var lastError: Exception? = null
        val mixers = AudioSystem.getMixerInfo()

        if (!preferredDevice.isNullOrBlank()) {
            val matched = mixers.firstOrNull { it.name.equals(preferredDevice, ignoreCase = true) }
            if (matched != null) {
                for (bits in candidateBits) {
                    val opened = tryOpenOnMixer(matched, rate, ch, bits) { lastError = it }
                    if (opened != null) return opened
                }
            }
        }

        if (isLinuxOs() && mixers.isNotEmpty()) {
            for (mixerInfo in rankLinuxMixers(mixers.toList())) {
                for (bits in candidateBits) {
                    val opened = tryOpenOnMixer(mixerInfo, rate, ch, bits) { lastError = it }
                    if (opened != null) return opened
                }
            }
        }

        for (bits in candidateBits) {
            val fmt = pcmFormat(rate, ch, bits)
            val info = DataLine.Info(SourceDataLine::class.java, fmt)
            if (!AudioSystem.isLineSupported(info)) continue
            try {
                val dataLine = AudioSystem.getLine(info) as SourceDataLine
                val bufBytes = computeBufferBytes(rate, fmt.frameSize)
                dataLine.open(fmt, bufBytes)
                val activeDevice = resolveDefaultDeviceName(mixers, info)
                return NegotiatedLine(dataLine, fmt, bits, dataLine.bufferSize, activeDevice)
            } catch (e: LineUnavailableException) {
                lastError = e
            } catch (e: IllegalArgumentException) {
                lastError = e
            }
        }

        throw IOException(
            "No JavaSound output line available for ${rate}Hz/${ch}ch: ${lastError?.message ?: "unsupported format"}",
            lastError,
        )
    }

    fun isLinuxOs(osName: String = System.getProperty("os.name", "")): Boolean =
        osName.lowercase(Locale.ROOT).contains("linux")

    fun rankLinuxMixers(mixers: List<Mixer.Info>): List<Mixer.Info> =
        mixers.sortedByDescending { info -> scoreLinuxMixerName(info.name.orEmpty(), info.description.orEmpty()) }

    fun scoreLinuxMixerName(name: String, description: String): Int {
        val lowerName = name.trim().lowercase(Locale.ROOT)
        val lowerDesc = description.trim().lowercase(Locale.ROOT)
        val combined = "$lowerName $lowerDesc"
        if (lowerName.startsWith("port ") || lowerDesc.contains("port mixer")) return -500

        val isPipeWire = combined.contains("pipewire")
        val isPulse = combined.contains("pulseaudio") || lowerName == "pulse" ||
            lowerName.startsWith("pulse ") || lowerName.startsWith("pulse [") || lowerName.contains("[pulse")
        val isDefaultAlsa = lowerName == "default [default]" || lowerName == "default" || lowerName.startsWith("default [")
        val isSharedServer = isPipeWire || isPulse || isDefaultAlsa

        var score = when {
            isPipeWire -> 300
            isPulse -> 260
            isDefaultAlsa -> 220
            combined.contains("default audio device") -> 150
            combined.contains("dmix") -> 80
            else -> 0
        }
        val isCaptureOnly = !combined.contains("playback") &&
            (LINUX_CAPTURE_HINTS.any { combined.contains(it) } || lowerName.contains("mic ") || lowerName.endsWith(" mic"))
        if (isCaptureOnly) score -= 180
        if (!isSharedServer) {
            if (combined.contains("plughw:") || combined.contains("hw:")) score -= 200
            if (combined.contains("direct audio device")) score -= 120
            if (LINUX_HARDWARE_HINTS.any { combined.contains(it) }) score -= 50
        }
        return score
    }

    private fun tryOpenOnMixer(
        mixerInfo: Mixer.Info,
        rate: Int,
        ch: Int,
        bits: Int,
        onError: ((Exception) -> Unit)? = null,
    ): NegotiatedLine? {
        val fmt = pcmFormat(rate, ch, bits)
        val info = DataLine.Info(SourceDataLine::class.java, fmt)
        return try {
            val mixer = AudioSystem.getMixer(mixerInfo)
            if (!mixer.isLineSupported(info)) return null
            val dataLine = mixer.getLine(info) as SourceDataLine
            val bufBytes = computeBufferBytes(rate, fmt.frameSize)
            dataLine.open(fmt, bufBytes)
            NegotiatedLine(dataLine, fmt, bits, dataLine.bufferSize, mixerInfo.name)
        } catch (e: LineUnavailableException) {
            onError?.invoke(e)
            null
        } catch (e: IllegalArgumentException) {
            onError?.invoke(e)
            null
        }
    }

    private fun resolveDefaultDeviceName(
        mixers: Array<Mixer.Info>,
        info: DataLine.Info,
    ): String {
        val ordered = if (isLinuxOs()) rankLinuxMixers(mixers.toList()) else mixers.toList()
        for (m in ordered) {
            val supported = try {
                AudioSystem.getMixer(m).isLineSupported(info)
            } catch (_: IllegalArgumentException) {
                false
            }
            if (supported && m.name.isNotBlank()) {
                return m.name
            }
        }
        return "System Default"
    }

    private fun pcmFormat(rate: Int, ch: Int, bits: Int): AudioFormat {
        val frameSize = ch * (bits / 8)
        return AudioFormat(
            AudioFormat.Encoding.PCM_SIGNED,
            rate.toFloat(),
            bits,
            ch,
            frameSize,
            rate.toFloat(),
            false,
        )
    }

    private fun computeBufferBytes(rate: Int, frameSize: Int): Int {
        // ~350 ms output buffer absorbs OS scheduling jitter, GC pauses, and network hiccups
        // while pause() and flush() still take effect immediately.
        val frames = ((rate * TARGET_BUFFER_MS) / 1000L).toInt().coerceAtLeast(DEFAULT_PCM_FRAMES)
        return frames * frameSize
    }
}
