package com.music.spotui.ui.viewmodel

import com.music.spotui.data.offline.OfflineStore

internal fun confirmedTrackIdFromUri(uri: String): String =
    if (uri.startsWith("spotify:track:")) uri.removePrefix("spotify:track:") else ""

/**
 * The Spotify id of the song shown, once the engine confirms it: CurrentSongState uses this
 * canonical id. A download the local player plays ("local:<its local id>", shown under that uri's
 * song id) is its song too, by [downloadedTrackId]: without it a downloaded song had no Canvas
 * (B23) nor its artists' credit.
 */
internal fun confirmedTrackIdForDisplay(
    uri: String,
    displayedSongId: Int,
    downloadedTrackId: (Long) -> String? = { OfflineStore.byLocalId(it)?.trackId },
): String {
    if (uri.startsWith("local:")) {
        val localId = uri.removePrefix("local:").toLongOrNull() ?: return ""
        if ((uri.hashCode() and 0x7fffffff) != displayedSongId) return ""
        return downloadedTrackId(localId).orEmpty()
    }
    val trackId = confirmedTrackIdFromUri(uri)
    val confirmedSongId = ("track:$trackId").hashCode() and 0x7fffffff
    return trackId.takeIf { it.isNotBlank() && confirmedSongId == displayedSongId }.orEmpty()
}

internal data class CanvasTrackState(val trackId: String = "", val url: String? = null)
internal data class CanvasRequest(val generation: Long, val trackId: String, val fetch: Boolean)

/** Main-thread request ownership; generations also distinguish a replay of the same id. */
internal class CanvasRequests {
    var state = CanvasTrackState()
        private set
    private var generation = 0L
    private var loading = false
    private var resolved = false

    fun select(trackId: String, allowFetch: Boolean = true): CanvasRequest? {
        val changed = trackId != state.trackId
        val fetch = trackId.isNotBlank() && allowFetch && (changed || (!loading && !resolved))
        val stopLoading = !allowFetch && loading
        if (!changed && !fetch && !stopLoading) return null
        generation++
        if (changed) {
            state = CanvasTrackState(trackId)
            resolved = false
        }
        loading = fetch
        return CanvasRequest(generation, trackId, fetch)
    }

    fun owns(request: CanvasRequest): Boolean =
        request.generation == generation && request.trackId == state.trackId

    fun complete(request: CanvasRequest, url: String?): Boolean {
        if (!owns(request) || !request.fetch || !loading) return false
        state = CanvasTrackState(request.trackId, url?.takeIf { it.isNotBlank() })
        loading = false
        resolved = true
        return true
    }

    /** A result known without asking (cache). */
    fun resolve(trackId: String, url: String?) {
        generation++
        state = CanvasTrackState(trackId, url?.takeIf { it.isNotBlank() })
        loading = false
        resolved = true
    }

    fun fail(request: CanvasRequest): Boolean {
        if (!owns(request) || !request.fetch || !loading) return false
        state = CanvasTrackState(request.trackId)
        loading = false
        resolved = false
        return true
    }
}
