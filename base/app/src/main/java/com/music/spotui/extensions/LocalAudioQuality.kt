package com.music.spotui.extensions

import androidx.media3.common.C
import androidx.media3.common.Format
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.LocalPlayer
import java.util.Locale

/** Parsed audio quality info for a local or offline file, combining decoder format with file extension fallback. */
data class LocalQuality(
    val codec: String,
    val bitDepth: Int,
    val sampleRate: Int,
    val bitrate: Int,
    val channels: Int,
    val isLossless: Boolean,
    val isHiRes: Boolean,
) {
    fun formatCompact(): String = buildList {
        if (codec.isNotBlank()) add(codec)
        if (isLossless) {
            if (bitDepth > 0) add("$bitDepth-bit")
            if (sampleRate > 0) add(formatSampleRate(sampleRate))
        } else {
            if (bitrate > 0) add("${bitrate / 1000} kbit/s")
            else if (sampleRate > 0) add(formatSampleRate(sampleRate))
        }
    }.joinToString(" · ")

    fun formatDetailed(): String = buildList {
        if (codec.isNotBlank()) add(codec)
        if (bitDepth > 0) add("$bitDepth-bit")
        if (sampleRate > 0) add(formatSampleRate(sampleRate))
        if (channels > 0) add("$channels ch")
        if (bitrate > 0) add("${bitrate / 1000} kbit/s")
    }.joinToString(" · ")

    private fun formatSampleRate(rate: Int): String =
        if (rate % 1000 == 0) "${rate / 1000} kHz"
        else "%.1f kHz".format(Locale.US, rate / 1000.0)
}

object LocalAudioQuality {
    private val losslessCodecs = setOf("FLAC", "ALAC", "WAV", "PCM", "AIFF", "AIF", "APE", "WV", "DSD")

    private fun normalizeCodec(mimeOrCodec: String?, fallbackExt: String?): String {
        val raw = mimeOrCodec.orEmpty().lowercase()
        val ext = fallbackExt.orEmpty().lowercase()
        return when {
            "flac" in raw -> "FLAC"
            "alac" in raw -> "ALAC"
            "audio/raw" in raw || "pcm" in raw -> when (ext) {
                "wav" -> "WAV"
                "aiff", "aif" -> "AIFF"
                else -> "PCM"
            }
            "wav" in raw || "x-wav" in raw -> "WAV"
            "aiff" in raw -> "AIFF"
            "opus" in raw -> "Opus"
            "vorbis" in raw -> "Ogg Vorbis"
            "mp4a" in raw || "aac" in raw -> "AAC"
            "mpeg" in raw || "mp3" in raw -> "MP3"
            "ape" in raw -> "APE"
            "wavpack" in raw -> "WV"
            ext.isNotBlank() -> when (ext) {
                "m4a", "m4b" -> "AAC"
                "oga", "ogg" -> "Ogg Vorbis"
                "aif" -> "AIFF"
                else -> ext.uppercase()
            }
            raw.isNotBlank() -> raw.substringBefore(';').substringAfter('/').uppercase()
            else -> ""
        }
    }

    private fun bitDepthOfPcm(pcmEncoding: Int): Int = when (pcmEncoding) {
        C.ENCODING_PCM_8BIT -> 8
        C.ENCODING_PCM_16BIT -> 16
        C.ENCODING_PCM_24BIT -> 24
        C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
        C.ENCODING_PCM_32BIT -> 32
        C.ENCODING_PCM_32BIT_BIG_ENDIAN -> 32
        C.ENCODING_PCM_FLOAT -> 32
        else -> 0
    }

    /** Returns quality info for a local/offline [LocalTrack] using the player's reported decoder format when available. */
    fun of(t: LocalTrack, format: Format? = LocalPlayer.audioFormat()): LocalQuality? {
        if (t.uri.scheme != "file" && t.uri.scheme != "content") return null
        val offline = OfflineStore.byLocalId(t.id)
        val ext = offline?.file?.substringAfterLast('.', "")
            ?.ifBlank { null }
            ?: t.uri.lastPathSegment?.substringAfterLast('.', "")?.ifBlank { null }
        val codec = normalizeCodec(format?.sampleMimeType ?: format?.codecs, ext)
        val sampleRate = format?.sampleRate?.takeIf { it > 0 } ?: 0
        val bitDepth = format?.pcmEncoding?.let(::bitDepthOfPcm) ?: 0
        val formatBitrate = format?.bitrate?.takeIf { it > 0 } ?: 0
        val bitrate = if (formatBitrate > 0) {
            formatBitrate
        } else {
            val bytes = t.fileBytes.takeIf { it > 0 } ?: offline?.bytes?.takeIf { it > 0 } ?: 0L
            val durMs = t.durationMs.takeIf { it > 0 } ?: offline?.durationMs?.takeIf { it > 0 } ?: 0L
            if (bytes > 0L && durMs > 0L) ((bytes * 8_000L) / durMs).toInt().takeIf { it > 0 } ?: 0 else 0
        }
        val channels = format?.channelCount?.takeIf { it > 0 } ?: 0
        val isLossless = codec in losslessCodecs ||
            offline?.source?.contains("flac", true) == true ||
            offline?.source?.contains("alac", true) == true ||
            offline?.source?.contains("lossless", true) == true
        val isHiRes = isLossless && (
            bitDepth > 16 || sampleRate > 48_000 ||
                offline?.source?.contains("24-bit", true) == true ||
                offline?.source?.contains("96 kHz", true) == true ||
                offline?.source?.contains("192 kHz", true) == true ||
                offline?.source?.contains("88.2 kHz", true) == true
            )
        return LocalQuality(
            codec = codec,
            bitDepth = bitDepth,
            sampleRate = sampleRate,
            bitrate = bitrate,
            channels = channels,
            isLossless = isLossless,
            isHiRes = isHiRes,
        )
    }

    /** Human-readable quality line for the Audio Quality sheet. */
    fun detailedLabel(t: LocalTrack): String {
        val file = OfflineStore.byLocalId(t.id)
        val detailed = of(t)?.formatDetailed()?.takeIf { it.isNotBlank() }
        return when {
            detailed != null && file != null ->
                listOfNotNull(detailed, file.source.ifBlank { null }).distinct().joinToString(" · ")
            detailed != null -> detailed
            file != null ->
                listOfNotNull(file.file.substringAfterLast('.').uppercase().ifBlank { null }, file.source.ifBlank { null }).joinToString(" · ")
            else -> t.uri.takeIf { it.scheme == ExtensionAudio.SCHEME }
                ?.let { ExtensionAudio.qualityOf(it.lastPathSegment.orEmpty()) }
                ?: ""
        }
    }
}
