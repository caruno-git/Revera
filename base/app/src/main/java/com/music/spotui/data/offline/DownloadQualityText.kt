package com.music.spotui.data.offline

import android.content.Context
import app.myspoti.engine.R

internal object DownloadQualityText {
    fun name(quality: String): Int = when (quality) {
        "HI_RES" -> R.string.quality_download_hires
        "SMALL" -> R.string.quality_download_small
        else -> R.string.quality_download_cd
    }

    fun summary(context: Context, tracks: List<OfflineTrack>): String {
        val formats = tracks.groupingBy { it.file.substringAfterLast('.', "?").uppercase() }.eachCount()
            .toSortedMap().entries.joinToString(" · ") { "${it.key}: ${it.value}" }
        val lower = tracks.count { it.qualityFallback != null }
        return listOfNotNull(formats.takeIf { it.isNotBlank() },
            lower.takeIf { it > 0 }?.let { context.getString(R.string.download_quality_fallback_count, it) }).joinToString(" · ")
    }

    fun details(context: Context, track: OfflineTrack): String {
        val format = track.file.substringAfterLast('.', "").uppercase()
        val fallback = track.qualityFallback?.let { context.getString(R.string.download_quality_fallback, context.getString(name(it))) }
        return listOfNotNull(track.artist.takeIf { it.isNotBlank() }, format.takeIf { it.isNotBlank() }, fallback).joinToString(" · ")
    }
}
