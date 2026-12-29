/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.librarysync

import app.myspoti.api.Album
import app.myspoti.api.AlbumRef
import app.myspoti.api.ArtistRef
import app.myspoti.api.Playlist
import app.myspoti.api.Track
import app.myspoti.catalog.Match
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.di.YtmRuntime
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable

@Serializable
data class SyncCandidate(
    val id: String, val title: String, val artist: String, val durationMs: Long,
    val albumId: String?, val albumTitle: String?, val explicit: Boolean?, val playable: Boolean,
) {
    fun track() = Track(id, title, durationMs, listOf(ArtistRef("", artist)), albumId?.let { AlbumRef(it, albumTitle.orEmpty()) }, explicit == true, playable)
    companion object {
        fun of(t: Track) = SyncCandidate(t.uri, t.name, t.artists.firstOrNull()?.name.orEmpty(), t.durationMs,
            t.album?.uri, t.album?.name, t.explicit, t.playable)
    }
}

data class SyncSlice(val songs: List<Track>, val next: String?)

/** Injectable transport: the queue has no dependency on a WebView, cookies, or provider-specific JSON. */
interface SyncProvider {
    val id: String
    suspend fun accountId(): String
    suspend fun playlists(): List<Playlist>
    suspend fun page(playlist: String?, cursor: String?): SyncSlice
    suspend fun searchAlbums(query: String): List<Album>
    suspend fun albumTracks(id: String): List<SyncCandidate>
    suspend fun searchSongs(query: String): List<SyncCandidate>
    suspend fun liked(id: String): Boolean
    suspend fun like(id: String)
    suspend fun createPlaylist(title: String): String
    suspend fun renamePlaylist(id: String, title: String)
    suspend fun append(playlist: String, track: String)
    val appendBatchSize: Int get() = 1
    suspend fun appendBatch(playlist: String, tracks: List<String>) { tracks.forEach { append(playlist, it) } }
    val likeBatchSize: Int get() = 1
    suspend fun likedBatch(ids: List<String>): Set<String> = ids.filter { liked(it) }.toSet()
    suspend fun likeBatch(ids: List<String>) { ids.forEach { like(it) } }
    suspend fun resolveFallbackSong(track: SourceTrack, titleQuery: String): SyncCandidate? =
        LibrarySyncMatch.choose(track, searchSongs("$titleQuery ${track.artist}"))
    suspend fun editablePlaylist(id: String): Boolean = playlists().any { it.uri == id && it.editable }

    suspend fun allTracks(playlist: String): List<String> {
        val result = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        var cursor: String? = null
        do {
            val p = page(playlist, cursor)
            result += p.songs.map { it.uri }
            cursor = p.next
            check(cursor == null || seen.add(cursor)) { "Repeated target page" }
            if (cursor != null) delay(350)
        } while (cursor != null)
        return result
    }
}

class SpotifySyncProvider : SyncProvider {
    override val id = "spotify"
    private val api get() = MyspotiRuntime.spotify
    override suspend fun accountId(): String = api.users.me().uri.also { check(it.startsWith("spotify:user:")) }
    override suspend fun playlists() = api.playlists.mine()
    override suspend fun page(playlist: String?, cursor: String?): SyncSlice {
        val offset = cursor?.toInt() ?: 0
        return if (playlist == null) api.library.likedTracks(offset, 100).let { SyncSlice(it.items.map { r -> r.track }, it.nextOffset?.toString()) }
        else api.playlists.tracks(playlist, offset, 100).let { SyncSlice(it.items, it.nextOffset?.toString()) }
    }
    override suspend fun searchAlbums(query: String) = api.search.albums(query, 0, 10).items
    override suspend fun albumTracks(id: String): List<SyncCandidate> {
        val songs = mutableListOf<SyncCandidate>()
        var offset = 0
        do {
            val page = api.catalog.albumTracks(id, offset, 100)
            songs += page.items.map(SyncCandidate::of)
            val next = page.nextOffset ?: break
            check(next > offset)
            offset = next
            delay(350)
        } while (true)
        return songs
    }
    override suspend fun searchSongs(query: String) = api.search.tracks(query, 0, 10).items.map(SyncCandidate::of)
    override suspend fun liked(id: String) = api.library.contains(listOf(id)).single()
    override val likeBatchSize = 20
    override suspend fun likedBatch(ids: List<String>): Set<String> {
        if (ids.isEmpty()) return emptySet()
        val likedSet = mutableSetOf<String>()
        for (chunk in ids.distinct().chunked(40)) {
            val flags = api.library.contains(chunk)
            chunk.zip(flags).forEach { (id, isLiked) -> if (isLiked) likedSet += id }
        }
        return likedSet
    }
    override suspend fun like(id: String) { api.library.add(listOf(id)); check(liked(id)) { "Like not confirmed" } }
    override suspend fun likeBatch(ids: List<String>) {
        if (ids.isEmpty()) return
        api.library.add(ids)
        check(likedBatch(ids).containsAll(ids)) { "Like not confirmed" }
    }
    override suspend fun createPlaylist(title: String): String = api.playlists.create(title)
    override suspend fun renamePlaylist(id: String, title: String) = api.playlists.rename(id, title)
    override suspend fun append(playlist: String, track: String) = api.playlists.addTracks(playlist, listOf(track))
    override val appendBatchSize = 25
    override suspend fun appendBatch(playlist: String, tracks: List<String>) {
        if (tracks.isEmpty()) return
        api.playlists.addTracks(playlist, tracks)
    }
}

class YoutubeSyncProvider : SyncProvider {
    override val id = "ytmusic"
    private val account get() = YtmRuntime.account
    override suspend fun accountId() = account.librarySync.accountId()
    override suspend fun playlists() = account.librarySync.playlists()
    override suspend fun page(playlist: String?, cursor: String?) = account.librarySync.page(playlist, cursor).let { SyncSlice(it.tracks, it.next) }
    override suspend fun searchAlbums(query: String) = account.metadata.albums(query, 0, 10).items
    override suspend fun albumTracks(id: String) = account.librarySync.catalogAlbum(id).map(SyncCandidate::of)
    override suspend fun searchSongs(query: String): List<SyncCandidate> {
        // Search results themselves are untrusted: admit only recordings confirmed on catalog album pages.
        val hits = account.metadata.tracks(query, 0, 10).items
        val result = mutableListOf<SyncCandidate>()
        for (album in hits.mapNotNull { it.album?.uri }.distinct().take(3)) {
            delay(350)
            result += albumTracks(album)
        }
        return result.distinctBy { it.id }
    }
    override suspend fun resolveFallbackSong(track: SourceTrack, titleQuery: String): SyncCandidate? {
        val hits = account.metadata.tracks("$titleQuery ${track.artist}", 0, 10).items
        for (album in hits.mapNotNull { it.album?.uri }.distinct().take(3)) {
            delay(350)
            val hit = LibrarySyncMatch.choose(track, albumTracks(album))
            if (hit != null) return hit
        }
        return null
    }
    override suspend fun liked(id: String) = account.actions.rating(id) == app.myspoti.ytmusic.YtmActions.Rating.LIKE
    override suspend fun like(id: String) = account.actions.rate(id, app.myspoti.ytmusic.YtmActions.Rating.LIKE)
    override suspend fun createPlaylist(title: String) = account.actions.createPlaylist(title)
    override suspend fun renamePlaylist(id: String, title: String) = account.actions.renamePlaylist(id, title)
    override suspend fun append(playlist: String, track: String) = account.librarySync.append(playlist, track)
    override val appendBatchSize = 20
    override suspend fun appendBatch(playlist: String, tracks: List<String>) = account.librarySync.appendBatch(playlist, tracks)
    override suspend fun editablePlaylist(id: String) = account.actions.editablePlaylist(id)
}

/** Conservative recording gate, shared by album and individual fallback searches. */
object LibrarySyncMatch {
    fun choose(source: SourceTrack, candidates: List<SyncCandidate>): SyncCandidate? {
        val ranked = candidates.distinctBy { it.id }.asSequence()
            .filter { it.playable && source.durationMs > 0 && it.durationMs > 0 }
            .filter { kotlin.math.abs(source.durationMs - it.durationMs) <= 3_000 }
            .filter { source.isExplicit == null || it.explicit == source.isExplicit }
            .filter { Match.artistFit(source.artist, listOf(it.artist)) >= 0.85 }
            .map { it to Match.score(source.title, source.artist, source.durationMs, it.track()) }
            .filter { it.second >= Match.SURE }.sortedByDescending { it.second }.toList()
        val best = ranked.firstOrNull() ?: return null
        // Two similarly ranked different recordings: leave unresolved rather than guess.
        if (ranked.drop(1).any { best.second - it.second < 0.03 && Match.title(best.first.title) != Match.title(it.first.title) }) return null
        return best.first
    }
}
