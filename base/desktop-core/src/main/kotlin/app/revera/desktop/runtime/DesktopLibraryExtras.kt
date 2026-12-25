/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.HomeFeed
import app.myspoti.api.MediaKind
import app.myspoti.api.TimeRange
import app.myspoti.api.Uri
import app.myspoti.api.WhatsNewContent
import app.myspoti.api.WhatsNewItem
import app.myspoti.api.WhatsNewState
import app.myspoti.api.best
import app.myspoti.api.canonicalUri
import app.myspoti.api.groupRecents
import app.myspoti.api.whatsNewSections
import app.myspoti.spotify.SpotifyApi
import app.myspoti.ytmusic.YtmAccount
import app.myspoti.ytmusic.YtmHomeParse
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopFriendActivity
import app.revera.desktop.contracts.DesktopHomeChip
import app.revera.desktop.contracts.DesktopHomeFeedSnapshot
import app.revera.desktop.contracts.DesktopHomeShelf
import app.revera.desktop.contracts.DesktopLocalPlayRecord
import app.revera.desktop.contracts.DesktopLocalPlaySummary
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopRecapRange
import app.revera.desktop.contracts.DesktopRecapSnapshot
import app.revera.desktop.contracts.DesktopRecentEntry
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopTrackCredits
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.contracts.DesktopWhatsNewFilter
import app.revera.desktop.contracts.DesktopWhatsNewItem
import app.revera.desktop.contracts.DesktopWhatsNewSnapshot
import app.revera.desktop.os.AtomicFileStore
import app.revera.desktop.runtime.DesktopLibraryMappers.LIKED_SONGS_URI
import app.revera.desktop.runtime.DesktopLibraryMappers.isSpotifySaved
import app.revera.desktop.runtime.DesktopLibraryMappers.isVisibleHomeItem
import app.revera.desktop.runtime.DesktopLibraryMappers.toDesktopHomeChip
import app.revera.desktop.runtime.DesktopLibraryMappers.toMediaItem
import app.revera.desktop.runtime.DesktopLibraryMappers.toYtmMediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal class TimedLruFlightCache<V : Any>(
    private val maxEntries: Int,
    private val ttlMs: Long,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private data class Entry<V>(val value: V, val expiresAtMs: Long)

    private val lock = Any()
    private val generation = AtomicLong(0L)
    private val lru = object : LinkedHashMap<String, Entry<V>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry<V>>): Boolean = size > maxEntries
    }
    private val inFlight = ConcurrentHashMap<String, Deferred<V>>()

    fun peek(key: String): V? {
        val now = clockMs()
        synchronized(lock) {
            val entry = lru[key] ?: return null
            if (now < entry.expiresAtMs) return entry.value
            lru.remove(key)
            return null
        }
    }

    fun put(key: String, value: V) {
        val expiresAt = clockMs() + ttlMs
        synchronized(lock) { generation.incrementAndGet(); lru[key] = Entry(value, expiresAt) }
        inFlight.remove(key)
    }

    fun invalidate(key: String) {
        synchronized(lock) { generation.incrementAndGet(); lru.remove(key) }
        inFlight.remove(key)
    }

    fun clear() {
        synchronized(lock) { generation.incrementAndGet(); lru.clear() }
        inFlight.clear()
    }

    suspend fun getOrLoad(key: String, shouldCache: (V) -> Boolean = { true }, loader: suspend () -> V): V =
        getOrLoadWithPolicy(key) { val loaded = loader(); loaded to shouldCache(loaded) }

    suspend fun getOrLoadWithPolicy(key: String, loader: suspend () -> Pair<V, Boolean>): V {
        peek(key)?.let { return it }
        var isOwner = false
        val deferred = inFlight.computeIfAbsent(key) {
            isOwner = true
            val genAtStart = generation.get()
            scope.async(start = CoroutineStart.LAZY) {
                peek(key)?.let { return@async it }
                val (loaded, cacheable) = loader()
                if (cacheable) {
                    val expiresAt = clockMs() + ttlMs
                    synchronized(lock) { if (generation.get() == genAtStart) lru[key] = Entry(loaded, expiresAt) }
                }
                loaded
            }
        }
        if (isOwner) deferred.invokeOnCompletion { inFlight.remove(key, deferred) }
        deferred.start()
        val loaded = deferred.await()
        return peek(key) ?: loaded
    }
}

internal class DesktopLocalPlayHistoryStore(
    private val file: File,
    private val json: Json,
    private val logger: DesktopLogger,
) {
    private val lock = Any()
    private val records = loadFromDisk().toMutableList()

    fun snapshot(): List<DesktopLocalPlayRecord> = synchronized(lock) { records.toList() }

    suspend fun record(track: DesktopAudioTrack, nowMs: Long = System.currentTimeMillis()): List<DesktopLocalPlayRecord> {
        val entry = DesktopLocalPlayRecord(
            trackId = track.id, uri = track.uri, title = track.title, artist = track.artist,
            album = track.album, coverUrl = track.coverUrl, durationMs = track.durationMs.coerceAtLeast(0L), playedAtMs = nowMs,
        )
        val updated = synchronized(lock) {
            records.add(0, entry)
            while (records.size > MAX_RECORDS) records.removeAt(records.lastIndex)
            records.toList()
        }
        withContext(Dispatchers.IO) {
            try {
                AtomicFileStore.writeTextAtomically(file, json.encodeToString(updated))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(TAG, "Failed to persist play history: ${e.message}", e)
            }
        }
        return updated
    }

    private fun loadFromDisk(): List<DesktopLocalPlayRecord> {
        val raw = runCatching { AtomicFileStore.readTextOrNull(file) }.getOrNull() ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<DesktopLocalPlayRecord>>(raw).sortedByDescending { it.playedAtMs }.take(MAX_RECORDS)
        }.getOrDefault(emptyList())
    }

    companion object {
        private const val TAG = "PlayHistoryStore"
        const val MAX_RECORDS = 2000
    }
}

internal class DesktopLocalLikesStore(
    private val file: File,
    private val json: Json,
    private val logger: DesktopLogger,
) {
    @Serializable
    private data class StoredLikedTrack(
        val id: String, val uri: String, val title: String, val artist: String,
        val album: String = "", val durationMs: Long = 0L, val coverUrl: String? = null, val localPath: String? = null,
    )

    private val lock = Any()
    private val items = loadFromDisk().toMutableMap()

    fun isLiked(uri: Uri): Boolean = synchronized(lock) { items.containsKey(uri) }

    fun snapshot(): List<DesktopAudioTrack> = synchronized(lock) {
        items.values.map { s ->
            DesktopAudioTrack(
                id = s.id, uri = s.uri, title = s.title, artist = s.artist, album = s.album,
                durationMs = s.durationMs, coverUrl = s.coverUrl,
                source = if (s.localPath != null) DesktopTrackSource.LOCAL_FILE else DesktopTrackSource.EXTENSION,
                localPath = s.localPath,
            )
        }
    }

    suspend fun toggle(track: DesktopAudioTrack): Pair<Boolean, List<DesktopAudioTrack>> {
        val likedNow = synchronized(lock) {
            if (items.containsKey(track.uri)) {
                items.remove(track.uri); false
            } else {
                items[track.uri] = StoredLikedTrack(
                    track.id, track.uri, track.title, track.artist, track.album, track.durationMs, track.coverUrl, track.localPath,
                )
                true
            }
        }
        val persisted = synchronized(lock) { items.values.toList() }
        withContext(Dispatchers.IO) {
            try {
                AtomicFileStore.writeTextAtomically(file, json.encodeToString(persisted))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn("LocalLikesStore", "Failed to persist local likes: ${e.message}", e)
            }
        }
        return likedNow to snapshot()
    }

    private fun loadFromDisk(): Map<String, StoredLikedTrack> {
        val raw = runCatching { AtomicFileStore.readTextOrNull(file) }.getOrNull() ?: return emptyMap()
        if (raw.isBlank()) return emptyMap()
        return runCatching { json.decodeFromString<List<StoredLikedTrack>>(raw).associateBy { it.uri } }.getOrDefault(emptyMap())
    }
}

internal data class DesktopLocalRecapStats(
    val playCount: Int,
    val listeningMinutes: Long,
    val topTracks: List<DesktopLocalPlaySummary>,
    val topArtists: List<DesktopLocalPlaySummary>,
)

internal fun DesktopRecapSnapshot.withLocalStats(stats: DesktopLocalRecapStats): DesktopRecapSnapshot = copy(
    localPlayCount = stats.playCount, localListeningMinutes = stats.listeningMinutes,
    topLocalTracks = stats.topTracks, topLocalArtists = stats.topArtists,
)

internal object DesktopLibraryExtras {
    private const val TAG = "DesktopLibraryExtras"
    private const val MAX_SHORTCUT_ITEMS = 8
    private const val MAX_LOCAL_RECAP_ITEMS = 20
    private const val SHORT_TERM_MS = 28L * 86_400_000L
    private const val MEDIUM_TERM_MS = 180L * 86_400_000L
    private val DAY_MONTH_FMT = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val DAY_MONTH_YEAR_FMT = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

    fun timeOfDayGreeting(hourOfDay: Int = LocalTime.now().hour): String = when (hourOfDay) {
        in 5..11 -> "Good morning"
        in 12..17 -> "Good afternoon"
        else -> "Good evening"
    }

    fun resolveNextHomeFacet(currentFacet: String, requestedFacet: String, chips: List<DesktopHomeChip>): String {
        val trimmed = requestedFacet.trim()
        if (trimmed.isEmpty()) return ""
        if (currentFacet != trimmed) return trimmed
        return chips.firstOrNull { chip -> chip.subChips.any { it.id == trimmed } }?.id.orEmpty()
    }

    fun buildSpotifyHomeFeed(feed: HomeFeed, activeFacet: String, settings: DesktopSettings): DesktopHomeFeedSnapshot {
        val chips = feed.chips.map { it.toDesktopHomeChip() }.filterNot { chip ->
            (settings.hidePodcasts && chip.id.contains("podcast", ignoreCase = true)) ||
                (settings.hideAudiobooks && chip.id.contains("audiobook", ignoreCase = true))
        }.ifEmpty {
            buildList {
                add(DesktopHomeChip(id = "music-chip", label = "Music"))
                if (!settings.hidePodcasts) add(DesktopHomeChip(id = "podcasts-chip", label = "Podcasts"))
                if (!settings.hideAudiobooks) add(DesktopHomeChip(id = "audiobooks-chip", label = "Audiobooks"))
            }
        }
        var shortcutSeen = false
        val shelves = feed.shelves.mapIndexedNotNull { idx, shelf ->
            val visibleItems = shelf.items.map { it.toMediaItem(DesktopTrackSource.SPOTIFY_WEB) }
                .filter { isVisibleHomeItem(it, settings) }.distinctBy { it.uri }
            val rawTitle = shelf.title?.trim().orEmpty()
            if (rawTitle.isEmpty() && !shortcutSeen) {
                shortcutSeen = true
                val includeLiked = !activeFacet.contains("podcast", ignoreCase = true) &&
                    !activeFacet.contains("audiobook", ignoreCase = true)
                val hasLiked = visibleItems.any { item ->
                    item.uri == LIKED_SONGS_URI ||
                        (item.uri.startsWith("spotify:user:") && item.uri.endsWith(":collection")) ||
                        item.title.trim().equals("Liked Songs", ignoreCase = true)
                }
                val shortcuts = if (includeLiked && !hasLiked) (listOf(likedSongsShortcut()) + visibleItems).take(MAX_SHORTCUT_ITEMS)
                else visibleItems.take(MAX_SHORTCUT_ITEMS)
                shortcuts.takeIf { it.isNotEmpty() }?.let {
                    DesktopHomeShelf(id = shelf.uri ?: "spotify-shortcuts", title = "", items = it, isShortcutGrid = true)
                }
            } else if (visibleItems.isEmpty()) {
                null
            } else {
                DesktopHomeShelf(id = shelf.uri ?: "spotify-shelf-$idx", title = rawTitle, items = visibleItems)
            }
        }
        return DesktopHomeFeedSnapshot(
            greeting = feed.greeting.ifBlank { timeOfDayGreeting() }, chips = chips, activeFacet = activeFacet, shelves = shelves,
        )
    }

    fun buildYtmHomeFeed(page: YtmHomeParse.Page, activeFacet: String): DesktopHomeFeedSnapshot {
        val chips = page.chips.map { chip -> DesktopHomeChip(id = chip.browse.key, label = chip.title) }
        val shelves = page.shelves.mapIndexedNotNull { idx, shelf ->
            val items = shelf.items.map { it.toYtmMediaItem(shelf.artwork) }.distinctBy { it.uri }
            if (items.isEmpty()) null else DesktopHomeShelf(
                id = shelf.browseId?.let { "ytm-$it-$idx" } ?: "ytm-shelf-$idx",
                title = shelf.title.ifBlank { if (shelf.speedDial) "Speed dial" else "Listen Again" },
                items = items, isSpeedDial = shelf.speedDial,
            )
        }
        return DesktopHomeFeedSnapshot(greeting = timeOfDayGreeting(), chips = chips, activeFacet = activeFacet, shelves = shelves)
    }

    fun toApiTimeRange(range: DesktopRecapRange): TimeRange = when (range) {
        DesktopRecapRange.SHORT_TERM -> TimeRange.SHORT_TERM
        DesktopRecapRange.MEDIUM_TERM -> TimeRange.MEDIUM_TERM
        DesktopRecapRange.LONG_TERM -> TimeRange.LONG_TERM
    }

    fun computeLocalRecapStats(
        records: List<DesktopLocalPlayRecord>,
        range: DesktopRecapRange,
        nowMs: Long = System.currentTimeMillis(),
    ): DesktopLocalRecapStats {
        val cutoffMs = when (range) {
            DesktopRecapRange.SHORT_TERM -> nowMs - SHORT_TERM_MS
            DesktopRecapRange.MEDIUM_TERM -> nowMs - MEDIUM_TERM_MS
            DesktopRecapRange.LONG_TERM -> Long.MIN_VALUE
        }
        val filtered = if (range == DesktopRecapRange.LONG_TERM) records
        else records.filter { it.playedAtMs == 0L || it.playedAtMs >= cutoffMs }
        val totalMs = filtered.sumOf { it.durationMs.coerceAtLeast(0L) }
        val topTracks = summarizeLocalPlays(filtered, { it.uri.ifBlank { "${it.title}|${it.artist}" } }) { g ->
            g.first().title to g.first().artist
        }
        val topArtists = summarizeLocalPlays(filtered, { it.artist.trim().ifBlank { "Unknown Artist" }.lowercase(Locale.ROOT) }) { g ->
            val unique = g.map { it.uri.ifBlank { it.title } }.distinct().size
            g.first().artist.trim().ifBlank { "Unknown Artist" } to (if (unique == 1) "1 track" else "$unique tracks")
        }
        return DesktopLocalRecapStats(filtered.size, totalMs / 60_000L, topTracks, topArtists)
    }

    private fun summarizeLocalPlays(
        records: List<DesktopLocalPlayRecord>,
        keySelector: (DesktopLocalPlayRecord) -> String,
        labels: (List<DesktopLocalPlayRecord>) -> Pair<String, String>,
    ): List<DesktopLocalPlaySummary> = records.groupBy(keySelector).values.map { group ->
        val (name, subtitle) = labels(group)
        DesktopLocalPlaySummary(
            name = name, subtitle = subtitle, playCount = group.size,
            totalMs = group.sumOf { it.durationMs.coerceAtLeast(0L) }, coverUrl = group.firstNotNullOfOrNull { it.coverUrl },
        )
    }.sortedWith(compareByDescending<DesktopLocalPlaySummary> { it.playCount }.thenByDescending { it.totalMs })
        .take(MAX_LOCAL_RECAP_ITEMS)

    fun buildLocalRecents(records: List<DesktopLocalPlayRecord>): List<DesktopRecentEntry> =
        records.take(100).map { rec ->
            DesktopRecentEntry(
                uri = rec.uri, kind = MediaKind.TRACK, title = rec.title,
                subtitle = listOf(rec.artist, rec.album).filter { it.isNotBlank() }.joinToString(" · "),
                imageUrl = rec.coverUrl, durationMs = rec.durationMs, playedAtMs = rec.playedAtMs,
                typeLabel = "Track", source = inferTrackSource(rec.uri),
            )
        }

    fun mapWhatsNewSnapshot(
        rawItems: List<WhatsNewItem>,
        filter: DesktopWhatsNewFilter,
        nowMs: Long = System.currentTimeMillis(),
    ): Pair<DesktopWhatsNewSnapshot, List<String>> {
        val deduped = rawItems.distinctBy { it.id }
        val sections = whatsNewSections(deduped, nowMs)
        val today = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault()).toLocalDate()
        val newItems = sections.fresh.mapNotNull { mapWhatsNewItem(it, today) }
        val earlierItems = sections.earlier.mapNotNull { mapWhatsNewItem(it, today) }
        val unseenIds = deduped.filter { it.state == WhatsNewState.NEW }.map { it.id }
        val snapshot = DesktopWhatsNewSnapshot(
            filter = filter, newItems = newItems, earlierItems = earlierItems,
            unseenCount = newItems.size, loading = false, error = null,
        )
        return snapshot to unseenIds
    }

    suspend fun fetchSpotifyWhatsNew(spotify: SpotifyApi, filter: DesktopWhatsNewFilter): Pair<DesktopWhatsNewSnapshot, List<String>> {
        val content = when (filter) {
            DesktopWhatsNewFilter.ALL -> WhatsNewContent.ALL
            DesktopWhatsNewFilter.MUSIC -> WhatsNewContent.MUSIC
            DesktopWhatsNewFilter.PODCASTS -> WhatsNewContent.PODCASTS
        }
        return mapWhatsNewSnapshot(spotify.home.whatsNewFeed(0, 50, content).items, filter)
    }

    suspend fun fetchSpotifyRecents(
        spotify: SpotifyApi,
        localRecords: List<DesktopLocalPlayRecord>,
        logger: DesktopLogger,
    ): List<DesktopRecentEntry> {
        val fromRecents = try {
            val raw = spotify.recents.recentEntries(0, 50).items
            groupRecents(raw).flatMap { it.groups }.map { group ->
                val item = group.context
                DesktopRecentEntry(
                    uri = item.uri, kind = item.kind, title = item.title, subtitle = item.subtitle.orEmpty(),
                    imageUrl = item.images.best(300)?.url, durationMs = item.durationMs,
                    playedAtMs = item.playedAtMs ?: group.dayMs ?: 0L, typeLabel = item.typeLabel,
                    groupCount = group.count.takeIf { it > 1 }, source = DesktopTrackSource.SPOTIFY_WEB,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(TAG, "spotify.recents.recentEntries failed, falling back: ${e.message}")
            emptyList()
        }
        if (fromRecents.isNotEmpty()) return fromRecents
        val fromHistory = try {
            spotify.users.history().map { entry ->
                DesktopRecentEntry(
                    uri = entry.uri, kind = entry.kind, title = entry.name,
                    subtitle = entry.kind.name.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase(Locale.ROOT) },
                    imageUrl = entry.images.best(300)?.url, playedAtMs = entry.playedAtMs ?: 0L,
                    source = DesktopTrackSource.SPOTIFY_WEB,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(TAG, "spotify.users.history failed: ${e.message}")
            emptyList()
        }
        return fromHistory.ifEmpty { buildLocalRecents(localRecords) }
    }

    suspend fun fetchYtmRecents(ytm: YtmAccount, localRecords: List<DesktopLocalPlayRecord>): List<DesktopRecentEntry> {
        val localEntries = buildLocalRecents(localRecords)
        val ytmEntries = safeOrDefault(emptyList()) {
            ytm.library.history(50).map { track ->
                DesktopRecentEntry(
                    uri = track.uri, kind = MediaKind.TRACK, title = track.name,
                    subtitle = track.artists.joinToString(", ") { it.name },
                    imageUrl = track.album?.images?.best(300)?.url, durationMs = track.durationMs,
                    typeLabel = "Track", source = DesktopTrackSource.YTMUSIC,
                )
            }
        }
        return (localEntries + ytmEntries).distinctBy { "${it.uri}:${it.playedAtMs}" }
    }

    suspend fun fetchSpotifyFriendActivity(spotify: SpotifyApi, logger: DesktopLogger): List<DesktopFriendActivity> = try {
        spotify.users.friendActivity().mapNotNull { entry ->
            val track = entry.track ?: return@mapNotNull null
            DesktopFriendActivity(
                userUri = entry.user.uri, userName = entry.user.name, userAvatarUrl = entry.user.imageUrl,
                trackUri = track.uri, trackTitle = track.name, artistName = track.artists.joinToString(", ") { it.name },
                artistUri = track.artists.firstOrNull()?.uri?.takeIf { it.isNotBlank() },
                albumName = track.album?.name?.takeIf { it.isNotBlank() },
                albumImageUrl = entry.trackImageUrl ?: track.album?.images?.best(300)?.url,
                contextName = entry.contextName, contextUri = entry.contextUri, timestampMs = entry.timestampMs,
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.debug(TAG, "Friend activity unavailable: ${e.message}"); emptyList()
    }

    suspend fun fetchSpotifyTrackCredits(spotify: SpotifyApi, trackUri: Uri): DesktopTrackCredits = coroutineScope {
        val creditsD = async { spotify.extras.credits(trackUri) }
        val titleD = async { safeOrDefault("") { spotify.catalog.track(trackUri).name } }
        val roles = creditsD.await().roles.mapNotNull { role ->
            val names = role.artists.map { it.name.trim() }.filter { it.isNotEmpty() }.distinct()
            if (names.isEmpty()) null else role.role.ifBlank { "Contributor" } to names
        }
        DesktopTrackCredits(titleD.await().ifBlank { trackUri.substringAfterLast(':') }, roles, source = "Spotify")
    }

    suspend fun startSpotifyRadio(spotify: SpotifyApi, seedUri: Uri): DesktopContextPage? {
        val radioUri = spotify.extras.radio(seedUri)?.takeIf { it.isNotBlank() } ?: return null
        return DesktopLibraryMappers.loadSpotifyContext(spotify, radioUri)
    }

    suspend fun toggleSpotifyFollowContext(
        spotify: SpotifyApi,
        uri: Uri,
        kind: MediaKind,
        savedChecker: suspend (Uri) -> Boolean = { isSpotifySaved(spotify, it) },
    ): Boolean {
        val resolvedUri = canonicalUri(uri)
        return when (if (kind == MediaKind.UNKNOWN) MediaKind.of(resolvedUri) else kind) {
            MediaKind.PLAYLIST -> {
                val saved = savedChecker(resolvedUri)
                if (saved) spotify.playlists.unfollow(resolvedUri) else spotify.playlists.follow(resolvedUri)
                !saved
            }
            MediaKind.USER -> {
                val following = spotify.users.isFollowing(listOf(resolvedUri)).firstOrNull() == true
                if (following) spotify.users.unfollow(listOf(resolvedUri)) else spotify.users.follow(listOf(resolvedUri))
                !following
            }
            MediaKind.EPISODE -> {
                val saved = savedChecker(resolvedUri)
                spotify.podcasts.setEpisodeSaved(resolvedUri, !saved)
                !saved
            }
            else -> {
                val saved = savedChecker(resolvedUri)
                if (saved) spotify.library.remove(listOf(resolvedUri)) else spotify.library.add(listOf(resolvedUri))
                !saved
            }
        }
    }

    private fun likedSongsShortcut(): DesktopMediaItem = DesktopMediaItem(
        uri = LIKED_SONGS_URI, kind = MediaKind.PLAYLIST, title = "Liked Songs",
        subtitle = "Your liked tracks", source = DesktopTrackSource.SPOTIFY_WEB,
    )

    private fun mapWhatsNewItem(item: WhatsNewItem, today: LocalDate): DesktopWhatsNewItem? {
        item.album?.let { album ->
            val typeLabel = when (album.type.uppercase(Locale.ROOT)) {
                "SINGLE" -> "Single"
                "EP" -> "EP"
                "COMPILATION" -> "Compilation"
                else -> "Album"
            }
            val parsedDate = parseIsoDate(album.releaseDate)
            val artists = album.artists.joinToString(", ") { it.name }
            return DesktopWhatsNewItem(
                id = item.id, uri = album.uri, kind = MediaKind.ALBUM, title = album.name,
                subtitle = listOf(typeLabel, artists).filter { it.isNotBlank() }.joinToString(" · "),
                imageUrl = album.images.best(300)?.url, releaseDateMs = parsedDate?.first ?: 0L,
                releaseLabel = parsedDate?.second?.let { formatDateLabel(it, today) }.orEmpty(),
                unseen = item.state == WhatsNewState.NEW,
            )
        }
        val ep = item.episode ?: return null
        val parsedDate = parseIsoDate(ep.releaseDate)
        return DesktopWhatsNewItem(
            id = item.id, uri = ep.uri, kind = MediaKind.EPISODE, title = ep.name,
            subtitle = ep.show?.name.orEmpty().ifBlank { "Episode" },
            imageUrl = ep.images.ifEmpty { ep.show?.images.orEmpty() }.best(300)?.url,
            releaseDateMs = parsedDate?.first ?: 0L,
            releaseLabel = parsedDate?.second?.let { formatDateLabel(it, today) }.orEmpty(),
            durationMs = ep.durationMs, unseen = item.state == WhatsNewState.NEW, explicit = ep.explicit,
        )
    }

    private fun parseIsoDate(iso: String?): Pair<Long, LocalDate>? {
        if (iso.isNullOrBlank()) return null
        val zone = ZoneId.systemDefault()
        runCatching { OffsetDateTime.parse(iso) }.getOrNull()?.let { dt ->
            return dt.toInstant().toEpochMilli() to dt.atZoneSameInstant(zone).toLocalDate()
        }
        runCatching { Instant.parse(iso) }.getOrNull()?.let { inst ->
            return inst.toEpochMilli() to inst.atZone(zone).toLocalDate()
        }
        return runCatching { LocalDate.parse(iso.take(10)) }.getOrNull()?.let { date ->
            date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() to date
        }
    }

    private fun formatDateLabel(date: LocalDate, today: LocalDate): String = when (date) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> date.format(if (date.year == today.year) DAY_MONTH_FMT else DAY_MONTH_YEAR_FMT)
    }

    private fun inferTrackSource(uri: String): DesktopTrackSource = when {
        uri.startsWith("spotify:") -> DesktopTrackSource.SPOTIFY_WEB
        uri.startsWith("ytmusic:") -> DesktopTrackSource.YTMUSIC
        uri.startsWith("radio:") -> DesktopTrackSource.LIVE_RADIO
        uri.startsWith("local:") -> DesktopTrackSource.LOCAL_FILE
        else -> DesktopTrackSource.EXTENSION
    }

    private inline fun <T> safeOrDefault(fallback: T, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        fallback
    }
}
