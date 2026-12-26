/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import app.myspoti.host.android.PlaybackService
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.local.LibraryOrder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Your Library" on the media screen of a car (Android Automotive OS): the folders, covers and order
 * of the app's own Library page, which the car never shows.
 */
internal object CarLibrary {
    /** A library folder's media id: this, then its uri. */
    const val FOLDER = "fo:"
    private const val TIMEOUT_MS = 15_000L

    /** The orders to choose from. The custom one is made by dragging, on the page a car does not show. */
    val sorts = LibraryOrder.Sort.entries - LibraryOrder.Sort.CUSTOM

    fun lists(node: String) = node == "playlists" || node == "albums" || node.startsWith(FOLDER)

    suspend fun read(node: String): List<LibraryEntry> {
        val folder = node.removePrefix(FOLDER).takeIf { it != node }
        val all = latest(if (folder == null) Graph.api.getLibraryRoot() else Graph.api.getLibraryFolder(folder))
            ?: throw AudioNotReady("browse $node")
        return arrange(node, all, LibraryOrder.sort)
    }

    /** What [node] lists of its level [all] of the library, sorted. */
    fun arrange(node: String, all: List<LibraryEntry>, sort: LibraryOrder.Sort): List<LibraryEntry> {
        val shown = all.filter {
            it.spotifyId != Api.HomeCache.LIKED_SONGS_ID && it.spotifyId != Api.EPISODES_ID &&
                (it.isPlaylist || it.isFolder) == (node != "albums")
        }
        return LibraryOrder.arrange(shown, sort, saved = emptyList(), pinned = 0)
    }

    fun sorted(artists: List<ArtistsModel>) = LibraryOrder.arrangeArtists(artists, LibraryOrder.sort)

    /** Another order; the lists the car already shows are read again. */
    fun choose(sort: LibraryOrder.Sort) {
        LibraryOrder.choose(sort)
        PlaybackService.childrenChanged(listOf("playlists", "albums", "artists") + Api.HomeCache.folders.keys.map { FOLDER + it })
    }

    /** The last answer: the first may be the library as it was the last time. */
    private suspend fun latest(answers: Flow<Response<List<LibraryEntry>>>): List<LibraryEntry>? {
        var last: List<LibraryEntry>? = null
        withTimeoutOrNull(TIMEOUT_MS) { answers.collect { if (it is Response.Success) last = it.data } }
        return last
    }
}
