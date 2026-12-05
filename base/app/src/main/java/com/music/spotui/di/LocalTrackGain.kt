package com.music.spotui.di

import androidx.annotation.OptIn
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment

/** Converts track gain tags to the native player's nominal -14 LUFS reference. */
@OptIn(UnstableApi::class)
internal fun localTrackGainDb(metadata: Metadata?): Double? {
    if (metadata == null) return null
    var r128: Double? = null
    for (index in 0 until metadata.length()) {
        val (key, value) = when (val entry = metadata[index]) {
            is VorbisComment -> entry.key to entry.value
            is TextInformationFrame -> entry.description to entry.values.firstOrNull()
            is InternalFrame -> entry.description to entry.text
            else -> continue
        }
        if (value == null) continue
        when {
            key.equals("REPLAYGAIN_TRACK_GAIN", ignoreCase = true) -> {
                val gain = value.trim().lowercase().removeSuffix("db").trim().toDoubleOrNull()
                if (gain != null && gain.isFinite()) return gain + 4.0
            }
            key.equals("R128_TRACK_GAIN", ignoreCase = true) -> {
                val gain = value.trim().toShortOrNull()
                if (gain != null) r128 = gain / 256.0 + 9.0
            }
        }
    }
    return r128
}
