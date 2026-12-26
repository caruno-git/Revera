/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.local.LibraryOrder.Sort
import org.junit.Assert.assertEquals
import org.junit.Test

class CarLibraryTest {
    private fun playlist(id: String, added: String = "") = LibraryEntry(id, id, "", "", isPlaylist = true, addedAt = added)
    private val all = listOf(
        playlist(Api.HomeCache.LIKED_SONGS_ID), playlist(Api.EPISODES_ID),
        playlist("Rock", "2024-01-01"), playlist("Dance", "2025-01-01"),
        LibraryEntry("f", "Folder", "", "", isPlaylist = false, folderUri = "spotify:user:u:folder:f"),
        LibraryEntry("Album", "Album", "", "", isPlaylist = false),
    )

    private fun names(node: String, sort: Sort) = CarLibrary.arrange(node, all, sort).map { it.name }

    @Test
    fun `playlists come with their folders, without albums and the app's own entries`() {
        assertEquals(listOf("Rock", "Dance", "Folder"), names("playlists", Sort.CUSTOM))
        assertEquals(listOf("Album"), names("albums", Sort.CUSTOM))
    }

    @Test
    fun `the chosen order is the car's too`() {
        assertEquals(listOf("Dance", "Folder", "Rock"), names("playlists", Sort.ALPHABETICAL))
        assertEquals(listOf("Dance", "Rock", "Folder"), names("playlists", Sort.RECENTLY_ADDED))
    }
}
