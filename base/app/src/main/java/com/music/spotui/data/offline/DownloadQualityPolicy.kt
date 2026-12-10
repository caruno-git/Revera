package com.music.spotui.data.offline

/** Minimum audio requirements; container names or source labels do not establish measured quality. */
internal object DownloadQualityPolicy {
    fun matches(quality: String, losslessFlac: Boolean, bitDepth: Int?, sampleRate: Int?, allowUnknown: Boolean = false): Boolean {
        if (quality != "CD" && quality != "HI_RES") return true
        if (!losslessFlac) return false
        val minimumBits = if (quality == "HI_RES") 24 else 16
        return (bitDepth?.let { it >= minimumBits } ?: allowUnknown) &&
            (sampleRate?.let { it >= 44_100 } ?: allowUnknown)
    }
}
