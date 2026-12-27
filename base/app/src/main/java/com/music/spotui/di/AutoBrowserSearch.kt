package com.music.spotui.di

import android.os.Bundle
import android.os.SystemClock
import android.support.v4.media.MediaBrowserCompat.MediaItem
import android.util.Log
import app.myspoti.engine.R
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.LibraryEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.ConcurrentHashMap

/** Text search and voice playback resolution for Android Auto. */
internal object AutoBrowserSearch {
    private val PLAYLIST_KEYWORD_REGEX = Regex(
        """\b(playlist|playlists|hits?|mix|mixes|daylist|daily\s+mix|top\s+\d+|top\s+hits|best\s+of|essentials|vibes|party|workout|chill|lofi|lo\s+fi|beats|collection|liked\s+songs|charts?|trending|favorites|favourites|evergreen|melodies|classics|nonstop|jukebox|discover\s+weekly|release\s+radar)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val PLAYLIST_STRIP_REGEX = Regex("""\bplaylists?\b""", RegexOption.IGNORE_CASE)
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")
    private val SHUFFLE_PREFIX_REGEX = Regex("^\\s*shuffle\\s+(.+)\\z", RegexOption.IGNORE_CASE)
    private val SHUFFLE_SUFFIX_REGEX = Regex("^(.+?)\\s+(?:on\\s+shuffle|shuffled)\\s*\\z", RegexOption.IGNORE_CASE)

    private const val VOICE_WINDOW_MS = 15_000L
    private const val VOICE_CACHE_MAX = 30

    private val voicePlaylistCache = ConcurrentHashMap<String, String>()

    @Volatile
    private var pendingVoiceKey: String? = null

    @Volatile
    private var pendingVoiceShuffle: Boolean = false

    @Volatile
    private var pendingVoiceAt: Long = 0L

    fun clearSession() {
        voicePlaylistCache.clear()
        pendingVoiceKey = null
        pendingVoiceShuffle = false
        pendingVoiceAt = 0L
    }

    suspend fun search(query: String): List<MediaItem> {
        if (!AutoBrowserPages.awaitPlayer()) throw AudioNotReady("search")
        val searchTerm = cleanPlaylistQuery(query)
        // The last answer: the music comes first, the podcasts and episodes in a second one.
        val (r, libraryPlaylists) = coroutineScope {
            val searchJob = async { AutoBrowserPages.lastResult { Graph.api.searchEverything(searchTerm) } }
            val libraryJob = async { loadLibraryPlaylists() }
            searchJob.await() to libraryJob.await()
        }
        if (r == null && libraryPlaylists.isEmpty()) return emptyList()
        val context = Graph.app
        val target = normalizeQuery(searchTerm)
        val matchedLibrary = if (target.isNotEmpty()) {
            libraryPlaylists.filter {
                val n = normalizeQuery(it.name)
                n.isNotEmpty() && (n == target || n.contains(target) || (n.length >= 3 && target.contains(n)))
            }
        } else {
            emptyList()
        }
        val seenPl = HashSet<String>()
        val mergedPlaylists = ArrayList<LibraryEntry>()
        (matchedLibrary + r?.playlists.orEmpty().filter { it.spotifyId.isNotBlank() && !it.isFolder }).forEach {
            if (seenPl.add(it.spotifyId)) mergedPlaylists += it
        }
        val playlistItems = mergedPlaylists.take(8)
        val topSongExact = r?.songs?.firstOrNull()?.let { normalizeQuery(it.title) == target } == true
        val preferPlaylists = looksLikePlaylistQuery(query) ||
            matchedLibrary.isNotEmpty() ||
            (!topSongExact && pickBestPlaylist(playlistItems, query, allowFallbackFirst = false, exactOnly = true) != null)

        val songs = r?.songs.orEmpty().take(if (preferPlaylists) 6 else 8)
        val out = ArrayList<MediaItem>()
        val playlistsTitle = context.getString(R.string.aa_playlists)
        val songsTitle = context.getString(R.string.aa_songs)

        fun addPlaylists() {
            playlistItems.forEach {
                val isLiked = it.spotifyId == Api.HomeCache.LIKED_SONGS_ID
                val id = if (isLiked) "liked" else "pl:${it.spotifyId}"
                val icon = if (isLiked) AutoBrowserTree.likedIcon(it.coverUri, context) else AutoBrowserTree.art(it.coverUri)
                out += AutoBrowserTree.browsable(id, it.name, icon, subtitle = it.subtitle, group = playlistsTitle)
            }
        }
        fun addSongs() {
            songs.firstOrNull()?.let { out += AutoBrowserTree.radioItem(context, it.url, it.url, it.title) }
            songs.forEach { out += AutoBrowserTree.playable("", it, songsTitle) }
        }

        if (preferPlaylists) {
            addPlaylists()
            addSongs()
        } else {
            addSongs()
            addPlaylists()
        }

        val albums = context.getString(R.string.aa_albums)
        r?.albums.orEmpty().filter { it.spotifyId.isNotBlank() }.take(6).forEach {
            out += AutoBrowserTree.browsable("al:${it.spotifyId}", it.name, AutoBrowserTree.art(it.coverUri), subtitle = it.artists, group = albums)
        }
        val artists = context.getString(R.string.aa_artists)
        r?.artists.orEmpty().filter { it.id.isNotBlank() }.take(6).forEach {
            out += AutoBrowserTree.browsable("ar:${it.id}|${it.name}", it.name, AutoBrowserTree.art(it.coverUri), group = artists)
        }
        val podcasts = context.getString(R.string.recents_filter_podcasts)
        r?.shows.orEmpty().filter { it.id.isNotBlank() }.take(6).forEach {
            out += AutoBrowserTree.browsable("sh:${it.id}", it.name, AutoBrowserTree.art(it.coverUri), subtitle = it.publisher, group = podcasts)
        }
        val episodes = context.getString(R.string.show_tab_episodes)
        r?.episodes.orEmpty().take(6).forEach { out += AutoBrowserTree.playable("", it, episodes) }
        return out
    }

    /** Voice search ("play X"): resolves matching playlists when requested, else the best track. */
    suspend fun playFromSearch(query: String, extras: Bundle? = null): Boolean {
        // A cold start asks before the page is up: waiting gives the answer, returning at
        // once would tell the driver nothing matched.
        if (!AutoBrowserPages.awaitPlayer()) {
            Log.w("Myspoti", "voice search dropped: the player page is not ready")
            return false
        }
        val playlistHint = extras?.getString("android.intent.extra.playlist")?.takeIf { it.isNotBlank() }
        val rawQuery = (playlistHint ?: query).trim()
        if (rawQuery.isBlank()) return false

        val pMatch = SHUFFLE_PREFIX_REGEX.matchEntire(rawQuery)
        val sMatch = if (pMatch == null) SHUFFLE_SUFFIX_REGEX.matchEntire(rawQuery) else null
        val wantsShuffle = pMatch != null || sMatch != null
        val effectiveQuery = (pMatch?.groupValues?.get(1) ?: sMatch?.groupValues?.get(1) ?: rawQuery).trim()
        if (effectiveQuery.isBlank()) return false

        val searchTerm = cleanPlaylistQuery(effectiveQuery)
        val target = normalizeQuery(searchTerm)
        val focus = extras?.getString("android.intent.extra.focus").orEmpty()
        val explicitPlaylist = looksLikePlaylistQuery(effectiveQuery, extras) || wantsShuffle
        val isTrackFocus = focus == "vnd.android.cursor.item/audio" && !explicitPlaylist

        if (!isTrackFocus && (target == "liked songs" || target == "my liked songs" || target == "liked")) {
            if (startNode("liked", wantsShuffle)) return true
        }
        if (explicitPlaylist && target.isNotBlank()) {
            val cached = voicePlaylistCache[target]
            if (cached != null) {
                if (startNode(cached, wantsShuffle)) return true else voicePlaylistCache.remove(target)
            }
        }
        pendingVoiceKey = target.takeIf { explicitPlaylist }
        pendingVoiceShuffle = wantsShuffle
        pendingVoiceAt = SystemClock.elapsedRealtime()
        val (results, libraryPlaylists) = coroutineScope {
            val searchJob = async { AutoBrowserPages.firstResult { Graph.api.searchEverything(searchTerm) } }
            val libraryJob = async { if (isTrackFocus) emptyList() else loadLibraryPlaylists() }
            searchJob.await() to libraryJob.await()
        }

        if (!isTrackFocus) {
            val libMatch = pickBestPlaylist(libraryPlaylists, effectiveQuery, allowFallbackFirst = false)
            if (libMatch != null && playPlaylistEntry(libMatch)) return true

            val publicPlaylists = results?.playlists.orEmpty()
            val topSongExact = results?.songs?.firstOrNull()?.let { normalizeQuery(it.title) == target } == true
            val publicMatch = when {
                explicitPlaylist -> pickBestPlaylist(publicPlaylists, effectiveQuery, allowFallbackFirst = true)
                !topSongExact -> pickBestPlaylist(publicPlaylists, effectiveQuery, allowFallbackFirst = false, exactOnly = true)
                else -> null
            }
            if (publicMatch != null && playPlaylistEntry(publicMatch)) return true
        }

        val song = results?.songs?.firstOrNull() ?: return false
        AutoBrowserPlayback.play("t||${song.url}")
        return true
    }

    private suspend fun loadLibraryPlaylists(): List<LibraryEntry> = try {
        (AutoBrowserPages.firstResult { Graph.api.getLibrary() } ?: emptyList())
            .filter { it.isPlaylist && it.spotifyId.isNotBlank() && !it.isFolder }
    } catch (ce: CancellationException) {
        throw ce
    } catch (ex: Exception) {
        Log.w("Myspoti", "auto search library lookup failed: ${ex.javaClass.simpleName}")
        emptyList()
    }

    private fun normalizeQuery(text: String): String =
        NON_ALNUM_REGEX.replace(text.lowercase(), " ").trim()

    private fun cleanPlaylistQuery(raw: String): String =
        WHITESPACE_REGEX.replace(PLAYLIST_STRIP_REGEX.replace(raw, " "), " ").trim().ifBlank { raw.trim() }

    private fun looksLikePlaylistQuery(query: String, extras: Bundle? = null): Boolean {
        val focus = extras?.getString("android.intent.extra.focus").orEmpty()
        if (focus == "vnd.android.cursor.item/playlist") return true
        if (!extras?.getString("android.intent.extra.playlist").isNullOrBlank()) return true
        val userQuery = extras?.getString("android.intent.extra.user_query").orEmpty()
        return PLAYLIST_KEYWORD_REGEX.containsMatchIn(query) || PLAYLIST_KEYWORD_REGEX.containsMatchIn(userQuery)
    }

    private fun pickBestPlaylist(
        playlists: List<LibraryEntry>,
        query: String,
        allowFallbackFirst: Boolean,
        exactOnly: Boolean = false,
    ): LibraryEntry? {
        val valid = playlists.filter { it.spotifyId.isNotBlank() && !it.isFolder }
        if (valid.isEmpty()) return null
        val cleaned = normalizeQuery(cleanPlaylistQuery(query))
        val target = cleaned.removePrefix("my ").trim().ifBlank { cleaned }
        if (target.isEmpty()) return if (allowFallbackFirst) valid.firstOrNull() else null
        valid.firstOrNull { normalizeQuery(it.name) == target }?.let { return it }
        if (exactOnly) return null
        valid.firstOrNull { normalizeQuery(it.name).startsWith(target) }?.let { return it }
        valid.firstOrNull { normalizeQuery(it.name).contains(target) }?.let { return it }
        val tokens = target.split(" ").filter { it.length >= 2 }
        if (tokens.isNotEmpty()) {
            valid.firstOrNull { p ->
                val n = normalizeQuery(p.name)
                tokens.all { n.contains(it) }
            }?.let { return it }
            val bestByOverlap = valid.maxByOrNull { p ->
                val n = normalizeQuery(p.name)
                tokens.count { n.contains(it) }
            }
            if (bestByOverlap != null) {
                val matched = tokens.count { normalizeQuery(bestByOverlap.name).contains(it) }
                if (matched >= 2 || (allowFallbackFirst && matched >= 1)) return bestByOverlap
            }
        }
        return if (allowFallbackFirst) valid.firstOrNull() else null
    }

    private suspend fun startNode(node: String, wantsShuffle: Boolean): Boolean {
        val page = AutoBrowserPages.contextPage(node)?.takeIf { it.tracks.isNotEmpty() } ?: return false
        AutoBrowserPages.put(page)
        SongPlayer.registerContextName(page.uri, page.name)
        val chosen = if (wantsShuffle) page.tracks.random() else page.tracks.first()
        val prefix = if (wantsShuffle) "shuf" else "t"
        AutoBrowserPlayback.play("$prefix|${page.uri}|${chosen.url}")
        return true
    }

    private suspend fun playPlaylistEntry(entry: LibraryEntry, shuffle: Boolean = false): Boolean {
        val node = if (entry.spotifyId == Api.HomeCache.LIKED_SONGS_ID) "liked" else "pl:" + entry.spotifyId
        val loaded = AutoBrowserPages.contextPage(node)?.takeIf { it.tracks.isNotEmpty() } ?: return false
        val page = if (loaded.name.isBlank() && entry.name.isNotBlank()) loaded.copy(name = entry.name) else loaded
        AutoBrowserPages.put(page)
        SongPlayer.registerContextName(page.uri, page.name)
        val freshVoice = SystemClock.elapsedRealtime() - pendingVoiceAt < VOICE_WINDOW_MS
        val doShuffle = shuffle || (freshVoice && pendingVoiceShuffle)
        if (freshVoice) {
            pendingVoiceKey?.takeIf { it.isNotBlank() }?.let { key ->
                if (voicePlaylistCache.size >= VOICE_CACHE_MAX) voicePlaylistCache.clear()
                voicePlaylistCache[key] = node
            }
        }
        pendingVoiceKey = null
        pendingVoiceShuffle = false
        val chosen = if (doShuffle) page.tracks.random() else page.tracks.first()
        val prefix = if (doShuffle) "shuf" else "t"
        AutoBrowserPlayback.play("$prefix|${page.uri}|${chosen.url}")
        return true
    }
}
