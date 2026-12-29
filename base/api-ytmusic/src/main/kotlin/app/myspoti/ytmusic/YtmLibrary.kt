/* SPDX-License-Identifier: GPL-3.0-only
 *
 * The browse ids (FEmusic_liked_playlists, VLLM, FEmusic_history) are those InnerTune and Metrolist use
 * (https://github.com/z-huang/InnerTune, GPL-3.0, innertube/.../YouTube.kt).
 */
package app.myspoti.ytmusic

import app.myspoti.api.Page
import app.myspoti.api.Playlist
import app.myspoti.api.Track
import app.myspoti.api.Uri
import app.myspoti.api.account.AccountLibrary
import app.myspoti.ytmusic.YtmParse.Item
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentHashMap

/** The account's library on YouTube Music, read on the user's session ([api]): Liked music, its playlists, its history. */
class YtmLibrary(private val api: InnerTube, private val maxPages: Int = 20, private val home: YtmHome? = null) : AccountLibrary {
    override val provider: String get() = Ytm.PROVIDER

    private class BrowseCursor(
        val items: ArrayList<Track> = ArrayList(),
        val entries: HashSet<String> = HashSet(),
        val tokens: HashSet<String> = HashSet(),
        var continuation: String? = null,
        var pages: Int = 0,
        var mutationVersion: Long = 0L,
        var updatedAtMs: Long = 0L,
    )

    private val cursors = ConcurrentHashMap<String, BrowseCursor>()
    private val cursorLocks = ConcurrentHashMap<String, Mutex>()

    /** Clears cached pagination state for [browseId], or all browse lists when null. */
    fun invalidate(browseId: String? = null) {
        if (browseId == null) cursors.clear() else cursors.remove(browseId)
    }

    /** Fetches pages until [offset] + [limit] tracks are available (or the list ends), returning only the requested slice. */
    private suspend fun page(browseId: String, offset: Int, limit: Int): Page<Track> {
        val needed = offset + limit
        val lock = cursorLocks.computeIfAbsent(browseId) { Mutex() }
        return lock.withLock {
            val now = System.currentTimeMillis()
            val version = api.mutationVersion.get()
            var cursor = cursors[browseId]
            if (cursor == null || cursor.mutationVersion != version || now - cursor.updatedAtMs > CURSOR_TTL_MS) {
                cursor = BrowseCursor(mutationVersion = version, updatedAtMs = now)
                val first = api.browse(browseId)
                val slice = YtmParse.playlistSlice(first)
                for (track in slice.tracks) {
                    if (cursor.entries.add(track.uid?.takeIf(String::isNotBlank) ?: track.uri)) cursor.items.add(track)
                }
                cursor.continuation = slice.continuation?.takeIf(cursor.tokens::add)
                cursor.pages = 1
                cursor.updatedAtMs = System.currentTimeMillis()
                if (cursors.size >= CURSOR_MAX_ENTRIES) {
                    val cutoff = cursor.updatedAtMs - CURSOR_TTL_MS
                    cursors.entries.removeIf { it.value.updatedAtMs < cutoff }
                    if (cursors.size >= CURSOR_MAX_ENTRIES) cursors.clear()
                }
                cursors[browseId] = cursor
            }
            while (cursor.items.size < needed && cursor.pages < maxPages) {
                val token = cursor.continuation ?: break
                val nextAnswer = api.browseMore(token)
                val slice = YtmParse.playlistSlice(nextAnswer)
                for (track in slice.tracks) {
                    if (cursor.entries.add(track.uid?.takeIf(String::isNotBlank) ?: track.uri)) cursor.items.add(track)
                }
                cursor.continuation = slice.continuation?.takeIf(cursor.tokens::add)
                cursor.pages++
                cursor.updatedAtMs = System.currentTimeMillis()
            }
            val total = cursor.items.size
            val from = offset.coerceIn(0, total)
            val to = (from + limit.coerceAtLeast(0)).coerceAtMost(total)
            val items = if (from < to) ArrayList(cursor.items.subList(from, to)) else emptyList()
            val more = cursor.continuation != null
            val hasNext = total > offset + limit || more
            Page(items, offset, if (more) total + 1 else total, if (hasNext) offset + items.size else null)
        }
    }

    override suspend fun likedTracks(offset: Int, limit: Int): Page<Track> = page(LIKED_MUSIC, offset, limit)

    override suspend fun playlists(): List<Playlist> {
        val answer = api.browse(LIKED_PLAYLISTS)
        home?.remember(answer)
        return YtmParse.cards(answer).filterIsInstance<Item.PlaylistItem>().map { it.playlist }
    }

    /** One browse/continuation walk: publish each page without refetching all earlier pages. */
    suspend fun playlistPages(uri: Uri, accept: suspend (JsonObject, List<Track>, Boolean) -> Unit) {
        val first = api.browse("VL" + idOf(uri, "playlist"))
        var answer = first
        val out = LinkedHashMap<String, Track>()
        val tokens = mutableSetOf<String>()
        var pages = 0
        while (true) {
            val slice = YtmParse.playlistSlice(answer)
            slice.tracks.forEach { out.putIfAbsent(it.uid?.takeIf(String::isNotBlank) ?: it.uri, it) }
            val next = slice.continuation
            val more = next != null && tokens.add(next) && ++pages < maxPages
            accept(first, out.values.toList(), !more)
            if (!more) return
            answer = api.browseMore(next)
        }
    }

    override suspend fun playlistTracks(uri: Uri, offset: Int, limit: Int): Page<Track> = page("VL" + idOf(uri, "playlist"), offset, limit)

    override suspend fun history(limit: Int): List<Track> =
        YtmParse.rows(api.browse(HISTORY)).filterIsInstance<Item.Song>().map { it.track }.distinctBy { it.uri }.take(limit)

    companion object {
        private const val CURSOR_TTL_MS = 60_000L
        private const val CURSOR_MAX_ENTRIES = 32
        const val LIKED_MUSIC = "VLLM"
        const val LIKED_PLAYLISTS = "FEmusic_liked_playlists"
        const val HISTORY = "FEmusic_history"

        /** The id of a `ytmusic:{kind}:{id}` uri (or the bare id). */
        fun idOf(uri: Uri, kind: String): String {
            val prefix = "${Ytm.PROVIDER}:$kind:"
            require(!uri.contains(':') || uri.startsWith(prefix)) { "not a YouTube Music $kind: $uri" }
            return uri.removePrefix(prefix)
        }
    }
}
