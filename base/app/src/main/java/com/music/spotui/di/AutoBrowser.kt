package com.music.spotui.di

import android.content.Context
import android.os.Bundle
import android.support.v4.media.MediaBrowserCompat.MediaItem

/**
 * The hidden player did not come up in time (cold start, no network). The browse answer is
 * an empty folder then — MediaBrowserCompat has no error reply — and the log says why.
 */
class AudioNotReady(what: String) : IllegalStateException("player not ready: $what")

/**
 * Android Auto / media browser tree, built from the app's own data (not the web page).
 *
 * Root tabs (Auto allows four): Home (recently played, then home feed shelves), Library (Liked
 * Songs, playlists, albums, artists), Podcasts (New episodes, then followed shows), Downloads
 * (served from local files without network). Search answers songs, playlists, albums, artists,
 * podcasts and episodes as titled groups.
 *
 * Delegates tree construction, search/voice resolution, and playback dispatch to internal
 * `AutoBrowser*.kt` modules.
 */
object AutoBrowser {
    const val ROOT = "root"

    /** The account signs out: nothing it listed or cached for voice search stays for the next one. */
    fun clearSession() {
        AutoBrowserPages.clear()
        AutoBrowserSearch.clearSession()
    }

    suspend fun children(context: Context, parentId: String): List<MediaItem> =
        AutoBrowserTree.children(context, parentId)

    suspend fun search(query: String): List<MediaItem> =
        AutoBrowserSearch.search(query)

    suspend fun playFromSearch(query: String, extras: Bundle? = null): Boolean =
        AutoBrowserSearch.playFromSearch(query, extras)

    fun play(mediaId: String) = AutoBrowserPlayback.play(mediaId)

    /** The list node of a context uri a song's media id names, to read it again. */
    internal fun nodeOf(contextUri: String): String? = AutoBrowserPages.nodeOf(contextUri)
}
