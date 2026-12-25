package com.music.spotui.data.local

import android.util.Log
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.offline.LyricsEmbedder
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.Graph

/** Reads and persists `<basename>.lrc` sidecar lyrics for tracks in the connected media folder. */
object MediaLibraryLyrics {
    fun readSidecar(track: LyricsApi.Track): Lyrics? = runCatching {
        val ctx = Graph.app
        val lrc = (track.offlineKey.takeIf { it.isNotBlank() }?.let(OfflineStore::readSidecarLrc))
            ?: MediaLibrary.readSidecarLrcForMeta(ctx, track.title, track.artist, track.durationMs)
            ?: return null
        val lines = LyricsApi.parseLrc(lrc)
        if (lines.isEmpty()) return null
        val synced = lines.any { it.timeMs > 0L }
        Lyrics(lines = lines, synced = synced, provider = "Local LRC", uncapped = true)
    }.getOrNull()?.also {
        Log.d("LyricsApi", "${track.title}: ${it.lines.size} lines read from local .lrc")
    }

    fun saveSidecarIfMissing(track: LyricsApi.Track, lyrics: Lyrics) {
        if (!LyricsApi.keepable(lyrics) || lyrics.provider == "Local LRC") return
        val lrcText = runCatching { LyricsEmbedder.lrcText(lyrics) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return
        runCatching {
            val ctx = Graph.app
            val savedByOffline = track.offlineKey.takeIf { it.isNotBlank() }?.let { key ->
                OfflineStore.saveSidecarLrc(key, lrcText, overwrite = false)
            } ?: false
            if (!savedByOffline) {
                MediaLibrary.saveSidecarLrcForMeta(ctx, track.title, track.artist, track.durationMs, lrcText, overwrite = false)
            }
        }
    }
}
