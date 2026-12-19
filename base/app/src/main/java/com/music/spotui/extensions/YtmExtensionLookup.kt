package com.music.spotui.extensions

import com.music.spotui.data.catalog.CatalogRuntime
import com.music.spotui.data.offline.OfflineDownloader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** Recording identity shared by YTM downloads and extension playback; the queue keeps its YTM URI. */
internal object YtmExtensionLookup {
    data class Recording(val spotifyId: String?, val isrc: String?, val uri: String)

    suspend fun find(
        uri: String,
        lookup: suspend (String) -> String? = { CatalogRuntime.spotifyTrackFor(it)?.first },
        lookupIsrc: suspend (String) -> String? = { app.myspoti.host.android.MyspotiRuntime.spotify.catalog.isrc("spotify:track:$it") },
        spotifyReady: Boolean = true,
        timeoutMs: Long = 20_000,
    ): Recording {
        // Playback already has the YTM title/artist. An unloaded Spotify player must
        // not hold that recording behind catalogue and ISRC startup timeouts.
        if (!spotifyReady) return Recording(null, null, uri)
        return withTimeoutOrNull(timeoutMs) {
            val id = try {
                withTimeoutOrNull(15_000) { lookup(uri) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            val isrc = if (id == null) null else try {
                withTimeoutOrNull(5_000) {
                    lookupIsrc(id)
                }?.let(OfflineDownloader::normalizeIsrc)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            Recording(id, isrc, id?.let { "spotify:track:$it" } ?: uri)
        } ?: Recording(null, null, uri)
    }
}
