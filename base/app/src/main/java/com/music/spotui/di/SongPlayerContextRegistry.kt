/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks Spotify list contexts (album / playlist / artist / liked songs), their display names,
 * and track row indices for deep playlist playback.
 */
internal class SongPlayerContextRegistry(private val core: SongPlayerState) {

    // Context (album/playlist/artist/liked) a track was listed in, so playing it keeps
    // Spotify's own queue and autoplay for that context.
    private val contextRegistry = ConcurrentHashMap<String, String>()

    /** Each list's play keys in its own order, as last registered: where a picked song sits in it. */
    private val contextRows = ConcurrentHashMap<String, List<String>>()

    // Names of the lists playback started from, as the app's own pages name them (B26).
    private val contextNames = ConcurrentHashMap<String, String>()

    /** Remember the Spotify context the given play keys belong to. */
    fun registerContext(urls: List<String>, contextUri: String) {
        urls.forEach { contextRegistry[it] = contextUri }
        contextRows[contextUri] = urls
    }

    fun contextFor(song: String): String? = contextRegistry[song]

    /**
     * The place of [song] in the list [ctx], sent with its uri as the official player sends a row's
     * index with its uri (past [SongPlayerConst.INDEXED_ROW_FROM]).
     */
    fun rowIndex(song: String, ctx: String, order: List<String>?): Int? {
        if (order != null) return null
        val at = contextRows[ctx]?.indexOf(song) ?: return null
        return at.takeIf { it >= SongPlayerConst.INDEXED_ROW_FROM }
    }

    /** [name] of the list at [contextUri], for the player header and the queue sheet. */
    fun registerContextName(contextUri: String, name: String) {
        if (contextUri.isNotBlank() && name.isNotBlank()) contextNames[contextUri] = name
    }

    /** The app's name for [contextUri], "" when the app never played from it (B26). */
    fun knownContextName(contextUri: String): String = contextNames[contextUri].orEmpty()

    /**
     * Whether playback came from [contextUri]. Spotify can report an internal playlist URI for
     * Liked Songs or another list played with an explicit order, so retain the context the app
     * requested while the current item still belongs to that request.
     */
    fun isPlayingContext(contextUri: String): Boolean {
        val now = core.nowPlayingState.value
        if (now.contextUri == contextUri) return true
        val requested = SongPlayer.playbackModes.playedOrder?.takeIf { it.first == contextUri } ?: return false
        val requestedItems = requested.second ?: contextRows[contextUri]
        return requestedItems?.contains(now.uri) == true
    }

    /** Liked Songs plays as its own context: Spotify maps it to the account's liked list. */
    fun registerLikedSongs(urls: List<String>) = registerContext(urls, SongPlayerConst.LIKED_CONTEXT)

    fun clearSession() {
        contextRegistry.clear()
        contextRows.clear()
        contextNames.clear()
    }
}
