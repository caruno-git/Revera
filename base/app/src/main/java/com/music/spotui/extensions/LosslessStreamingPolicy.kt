package com.music.spotui.extensions

import app.myspoti.extensions.AudioStream

/** Conservative classification: an opaque MP4 URL could contain ALAC as well as AAC. */
internal object LosslessStreamingPolicy {
    fun allows(stream: AudioStream, wifiOnly: Boolean, wifi: Boolean): Boolean {
        if (!wifiOnly || wifi) return true
        if (stream.manifest != null) return false // audio-source manifests are DASH FLAC.
        val codec = stream.codec?.lowercase()?.trim().orEmpty()
        val mime = stream.mimeType?.substringBefore(';')?.lowercase()?.trim().orEmpty()
        val path = stream.url.substringBefore('?').substringBefore('#').lowercase()
        val labels = "$codec $mime ${stream.source.orEmpty().lowercase()}"
        if (listOf("flac", "alac", "lossless", "wav", "aiff", "pcm").any { it in labels } ||
            listOf(".flac", ".wav", ".aif", ".aiff").any(path::endsWith)) return false
        return codec in setOf("aac", "mp3", "opus", "vorbis", "mp4a", "mp4a.40.2", "mp4a.40.5") ||
            mime in setOf("audio/aac", "audio/aacp", "audio/mpeg", "audio/mp3", "audio/opus", "audio/vorbis") ||
            listOf(".mp3", ".aac", ".opus").any(path::endsWith)
    }
}
