/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Image
import app.myspoti.api.MediaKind
import app.myspoti.api.best
import app.myspoti.api.canonicalUri
import app.myspoti.spotify.SpotifyApi
import app.revera.desktop.audio.TrackMatchScoring
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.runtime.DesktopLibraryMappers.toAudioTrack
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class RadioApolloResult(
    val tracks: List<DesktopAudioTrack>,
    val relatedArtistNames: Set<String>,
)

/**
 * Pure-HTTP Spotify recommendation, affinity-graph, duration hydration, and cross-source
 * URI resolution fetchers verified for both Free and Premium sessions.
 */
class DesktopAutoplaySpotifySources(
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private data class CachedRelatedArtists(val names: Set<String>, val expiresAtMs: Long)

    internal data class HydratedTrackMeta(
        val durationMs: Long,
        val album: String? = null,
        val albumUri: String? = null,
        val coverUrl: String? = null,
        val primaryArtistUri: String? = null,
    )

    private val relatedArtistCache = ConcurrentHashMap<String, CachedRelatedArtists>()

    suspend fun fetchRadioApollo(
        spotify: SpotifyApi,
        seedUri: String,
        prevTrackIds: List<String> = emptyList(),
        count: Int = DEFAULT_RADIO_APOLLO_COUNT,
    ): RadioApolloResult {
        val cleanSeed = canonicalUri(seedUri.trim())
        if (cleanSeed.isEmpty()) return RadioApolloResult(emptyList(), emptySet())
        val encodedSeed = URLEncoder.encode(cleanSeed, Charsets.UTF_8).replace("+", "%20")
        val barePrevIds = prevTrackIds
            .mapNotNull(DesktopAutoplaySessionState::extractSpotifyTrackId)
            .distinct()
            .take(MAX_PREV_TRACK_IDS)
        val url = buildString {
            append(RADIO_APOLLO_BASE_URL).append(encodedSeed)
            append("?count=").append(count.coerceIn(1, 50)).append("&autoplay=true")
            if (barePrevIds.isNotEmpty()) append("&prev_tracks=").append(barePrevIds.joinToString(","))
        }
        val root = safeSpotifyCall(null) { spotify.raw.get(url) } ?: return RadioApolloResult(emptyList(), emptySet())
        return parseRadioApolloJson(root)
    }

    suspend fun fetchPlaylistExtender(
        spotify: SpotifyApi,
        playlistUri: String,
        skipTrackIds: List<String> = emptyList(),
        limit: Int = DEFAULT_PLAYLIST_EXTENDER_LIMIT,
    ): List<DesktopAudioTrack> {
        val canonical = canonicalUri(playlistUri.trim())
        if (!canonical.startsWith("spotify:playlist:")) return emptyList()
        val bareSkips = skipTrackIds
            .mapNotNull(DesktopAutoplaySessionState::extractSpotifyTrackId)
            .distinct()
            .take(MAX_PLAYLIST_EXTENDER_SKIPS)
        return safeSpotifyCall(emptyList()) {
            spotify.playlists.recommended(canonical, limit = limit.coerceIn(1, 50), skip = bareSkips)
                .filter { it.playable && it.uri.startsWith("spotify:track:") }
                .map { it.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB) }
        }
    }

    suspend fun fetchInternalRecommender(spotify: SpotifyApi, trackUri: String): List<DesktopAudioTrack> {
        val clean = trackUri.trim()
        if (!clean.startsWith("spotify:track:")) return emptyList()
        val vars = buildJsonObject { put("uri", clean) }
        val root = safeSpotifyCall(null) { spotify.raw.gql("internalLinkRecommenderTrack", vars) } ?: return emptyList()
        return parseInternalRecommenderJson(root)
    }

    suspend fun fetchRelatedArtistNames(spotify: SpotifyApi, artistUri: String): Set<String> {
        val clean = artistUri.trim()
        if (!clean.startsWith("spotify:artist:")) return emptySet()
        val now = clockMs()
        relatedArtistCache[clean]?.let { cached ->
            if (now < cached.expiresAtMs) return cached.names
            relatedArtistCache.remove(clean, cached)
        }
        val names = safeSpotifyCall(null) {
            spotify.catalog.relatedArtists(clean)
                .map { DesktopAutoplaySessionState.primaryArtistKey(it.name) }
                .filter { it.isNotEmpty() }
                .toSet()
        } ?: return emptySet()
        if (relatedArtistCache.size >= MAX_RELATED_ARTIST_CACHE_ENTRIES) pruneExpiredRelatedArtists(now)
        relatedArtistCache[clean] = CachedRelatedArtists(names, now + RELATED_ARTISTS_TTL_MS)
        return names
    }

    suspend fun hydrateDurations(spotify: SpotifyApi, tracks: List<DesktopAudioTrack>): List<DesktopAudioTrack> {
        if (tracks.isEmpty()) return tracks
        val uris = tracks.asSequence()
            .filter { it.durationMs <= 0L && it.uri.startsWith("spotify:track:") }
            .map { it.uri }
            .distinct()
            .take(MAX_DECORATE_BATCH)
            .toList()
        if (uris.isEmpty()) return tracks
        val vars = buildJsonObject { putJsonArray("uris") { uris.forEach { add(JsonPrimitive(it)) } } }
        val root = safeSpotifyCall(null) { spotify.raw.gql("decorateContextTracks", vars) } ?: return tracks
        val metaByUri = parseDecorateContextTracksJson(root)
        if (metaByUri.isEmpty()) return tracks
        return tracks.map { track ->
            val meta = metaByUri[track.uri] ?: return@map track
            track.copy(
                durationMs = if (track.durationMs > 0L) track.durationMs else meta.durationMs,
                album = track.album.ifBlank { meta.album.orEmpty() },
                albumUri = track.albumUri ?: meta.albumUri,
                coverUrl = track.coverUrl ?: meta.coverUrl,
                primaryArtistUri = track.primaryArtistUri ?: meta.primaryArtistUri,
            )
        }
    }

    suspend fun resolveToSpotifyTrack(spotify: SpotifyApi, track: DesktopAudioTrack): DesktopAudioTrack? {
        if (track.uri.startsWith("spotify:track:")) return track
        val normIsrc = DesktopAutoplaySessionState.normalizeIsrc(track.isrc)
        val target = DesktopPlaybackAdapters.toExtensionTrackInfo(track).copy(isrc = normIsrc)
        if (normIsrc != null) {
            val exact = safeSpotifyCall(emptyList()) { spotify.search.tracks("isrc:$normIsrc", 0, 3).items }
                .firstOrNull { it.playable && it.uri.startsWith("spotify:track:") }
            if (exact != null) return exact.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB).copy(isrc = normIsrc)
        }
        val cleanArtist = (track.artists.firstOrNull()?.takeIf { it.isNotBlank() } ?: track.artist.substringBefore(',')).trim()
        val query = listOf(cleanArtist, track.title.trim()).filter { it.isNotEmpty() }.joinToString(" ")
        if (query.isBlank()) return null
        val hits = safeSpotifyCall(emptyList()) { spotify.search.tracks(query, 0, 5).items }
        val best = hits.asSequence()
            .filter { cand ->
                if (!cand.playable || !cand.uri.startsWith("spotify:track:")) return@filter false
                val candArtist = cand.artists.joinToString(", ") { it.name }
                TrackMatchScoring.hasTitleOverlap(target, cand.name) &&
                    TrackMatchScoring.hasArtistOverlap(target, cand.name, candArtist) &&
                    (track.durationMs <= 0L || TrackMatchScoring.isStrictDurationMatch(cand.durationMs, track.durationMs))
            }
            .maxByOrNull { cand ->
                TrackMatchScoring.scoreCandidate(target, cand.name, cand.artists.joinToString(", ") { it.name }, cand.durationMs)
            } ?: return null
        return best.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB).let { mapped ->
            if (normIsrc != null && mapped.isrc == null) mapped.copy(isrc = normIsrc) else mapped
        }
    }

    suspend fun loadStationContext(spotify: SpotifyApi, stationUri: String): DesktopContextPage {
        val apollo = fetchRadioApollo(spotify, stationUriToSeedUri(stationUri), emptyList(), STATION_TRACK_COUNT)
        val hydrated = hydrateDurations(spotify, apollo.tracks)
        return DesktopContextPage(
            uri = stationUri, kind = MediaKind.PLAYLIST, title = "Radio",
            subtitle = "${hydrated.size} tracks", imageUrl = hydrated.firstOrNull()?.coverUrl, tracks = hydrated,
        )
    }

    private fun pruneExpiredRelatedArtists(now: Long) {
        relatedArtistCache.entries.removeIf { now >= it.value.expiresAtMs }
        if (relatedArtistCache.size >= MAX_RELATED_ARTIST_CACHE_ENTRIES) relatedArtistCache.clear()
    }

    private inline fun <T> safeSpotifyCall(fallback: T, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        fallback
    }

    companion object {
        private const val RADIO_APOLLO_BASE_URL = "https://spclient.wg.spotify.com/radio-apollo/v3/stations/"
        private const val SPOTIFY_IMAGE_CDN_PREFIX = "https://i.scdn.co/image/"
        private const val DEFAULT_RADIO_APOLLO_COUNT = 20
        private const val STATION_TRACK_COUNT = 30
        private const val DEFAULT_PLAYLIST_EXTENDER_LIMIT = 15
        private const val MAX_PREV_TRACK_IDS = 40
        private const val MAX_PLAYLIST_EXTENDER_SKIPS = 50
        private const val MAX_DECORATE_BATCH = 30
        private const val RELATED_ARTISTS_TTL_MS = 30L * 60_000L
        private const val MAX_RELATED_ARTIST_CACHE_ENTRIES = 512
        private val STATION_SEED_KINDS = setOf("playlist", "track", "artist", "album")

        internal fun stationUriToSeedUri(stationUri: String): String {
            val trimmed = stationUri.trim()
            if (!trimmed.startsWith("spotify:station:")) return canonicalUri(trimmed)
            val parts = trimmed.removePrefix("spotify:station:").split(':')
            if (parts.size >= 2) {
                val kind = parts[0].lowercase(Locale.ROOT)
                if (kind in STATION_SEED_KINDS && parts[1].isNotBlank()) {
                    return "spotify:$kind:${parts[1]}"
                }
            }
            return trimmed
        }

        internal fun normalizeSpotifyImageUrl(raw: String?): String? {
            val value = raw?.trim().orEmpty()
            if (value.isEmpty()) return null
            if (value.startsWith("spotify:image:", ignoreCase = true)) {
                val hex = value.substring("spotify:image:".length).trim()
                return if (hex.isNotEmpty()) "$SPOTIFY_IMAGE_CDN_PREFIX$hex" else null
            }
            return value.takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) }
        }

        internal fun parseRadioApolloJson(root: JsonElement?): RadioApolloResult {
            val obj = root as? JsonObject ?: return RadioApolloResult(emptyList(), emptySet())
            val tracks = (obj["tracks"] as? JsonArray).orEmpty().mapNotNull { elem ->
                val row = elem as? JsonObject ?: return@mapNotNull null
                val uri = row.str("uri")?.trim().orEmpty()
                if (!uri.startsWith("spotify:track:")) return@mapNotNull null
                val meta = row["metadata"] as? JsonObject
                val title = meta?.str("title")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: row.str("name")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return@mapNotNull null
                val artists = extractApolloArtists(row, meta)
                val coverUrl = normalizeSpotifyImageUrl(
                    meta?.str("image_xlarge_url") ?: meta?.str("image_large_url")
                        ?: meta?.str("image_url") ?: row.str("image_url"),
                )
                DesktopAudioTrack(
                    id = DesktopAutoplaySessionState.extractSpotifyTrackId(uri) ?: uri.substringAfterLast(':'),
                    uri = uri, title = title, artist = artists.joinToString(", "), artists = artists,
                    primaryArtistUri = (meta?.str("artist_uri") ?: row.str("artist_uri"))?.takeIf { it.startsWith("spotify:artist:") },
                    album = (meta?.str("album_title") ?: row.str("album_title") ?: row.str("album_name")).orEmpty().trim(),
                    albumUri = (meta?.str("album_uri") ?: row.str("album_uri"))?.takeIf { it.startsWith("spotify:album:") },
                    durationMs = meta?.long("duration")?.takeIf { it > 0L }
                        ?: row.long("duration_ms")?.takeIf { it > 0L }
                        ?: row.long("duration")?.takeIf { it > 0L } ?: 0L,
                    coverUrl = coverUrl, source = DesktopTrackSource.SPOTIFY_WEB,
                )
            }
            val relatedNames = (obj["related_artists"] as? JsonArray).orEmpty().mapNotNull { elem ->
                val rawName = when (elem) {
                    is JsonObject -> elem.str("artistName") ?: elem.str("name") ?: elem.str("artist_name")
                    is JsonPrimitive -> elem.contentOrNull?.takeUnless { it.startsWith("spotify:") }
                    else -> null
                }
                rawName?.let(DesktopAutoplaySessionState::primaryArtistKey)?.takeIf { it.isNotEmpty() }
            }.toSet()
            return RadioApolloResult(tracks = tracks, relatedArtistNames = relatedNames)
        }

        internal fun parseInternalRecommenderJson(root: JsonElement?): List<DesktopAudioTrack> =
            root.listAt("data.seoRecommendedTrack.items").mapNotNull { item ->
                val data = item.objAt("data") ?: (item as? JsonObject) ?: return@mapNotNull null
                if (data.boolAt("playability.playable") == false) return@mapNotNull null
                val uri = data.strAt("uri")?.trim().orEmpty()
                val title = data.strAt("name")?.trim().orEmpty()
                if (!uri.startsWith("spotify:track:") || title.isEmpty()) return@mapNotNull null
                val artistNodes = data.listAt("artists.items")
                val artists = artistNodes.mapNotNull { (it.strAt("profile.name") ?: it.strAt("name"))?.trim()?.takeIf(String::isNotEmpty) }
                val albumObj = data.objAt("albumOfTrack")
                DesktopAudioTrack(
                    id = data.strAt("id")?.trim()?.takeIf(String::isNotEmpty)
                        ?: DesktopAutoplaySessionState.extractSpotifyTrackId(uri) ?: uri.substringAfterLast(':'),
                    uri = uri, title = title, artist = artists.joinToString(", "), artists = artists,
                    primaryArtistUri = artistNodes.firstOrNull()?.strAt("uri")?.takeIf { it.startsWith("spotify:artist:") },
                    album = albumObj?.strAt("name")?.trim().orEmpty(),
                    albumUri = albumObj?.strAt("uri")?.takeIf { it.startsWith("spotify:album:") },
                    durationMs = data.longAt("duration.totalMilliseconds") ?: data.longAt("trackDuration.totalMilliseconds") ?: 0L,
                    coverUrl = bestCoverUrl(albumObj?.listAt("coverArt.sources").orEmpty()),
                    source = DesktopTrackSource.SPOTIFY_WEB,
                )
            }

        internal fun parseDecorateContextTracksJson(root: JsonElement?): Map<String, HydratedTrackMeta> {
            val nodes = root.listAt("data.tracks").ifEmpty { root.listAt("data.tracksUnion") }.ifEmpty { root.listAt("data.lookup") }
            if (nodes.isEmpty()) return emptyMap()
            val out = HashMap<String, HydratedTrackMeta>(nodes.size * 2)
            for (elem in nodes) {
                val wrapper = elem as? JsonObject ?: continue
                val data = wrapper.objAt("data") ?: wrapper
                val uri = (data.strAt("uri") ?: wrapper.strAt("_uri") ?: wrapper.strAt("uri"))?.trim().orEmpty()
                if (!uri.startsWith("spotify:track:")) continue
                val albumObj = data.objAt("albumOfTrack")
                out[uri] = HydratedTrackMeta(
                    durationMs = data.longAt("duration.totalMilliseconds") ?: data.longAt("trackDuration.totalMilliseconds") ?: 0L,
                    album = albumObj?.strAt("name")?.trim()?.takeIf(String::isNotEmpty),
                    albumUri = albumObj?.strAt("uri")?.takeIf { it.startsWith("spotify:album:") },
                    coverUrl = bestCoverUrl(albumObj?.listAt("coverArt.sources").orEmpty()),
                    primaryArtistUri = data.listAt("artists.items").firstOrNull()?.strAt("uri")?.takeIf { it.startsWith("spotify:artist:") },
                )
            }
            return out
        }

        private fun extractApolloArtists(row: JsonObject, meta: JsonObject?): List<String> {
            val ordered = LinkedHashSet<String>()
            meta?.str("artist_name")?.trim()?.takeIf(String::isNotEmpty)?.let { ordered += it }
            meta?.entries?.mapNotNull { (key, value) ->
                if (!key.startsWith("artist_name:")) return@mapNotNull null
                val idx = key.substring("artist_name:".length).toIntOrNull() ?: return@mapNotNull null
                val text = (value as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
                idx to text
            }?.sortedBy { it.first }?.forEach { ordered += it.second }
            if (ordered.isEmpty()) {
                row.str("artist_name")?.trim()?.takeIf(String::isNotEmpty)?.let { ordered += it }
                (row["artists"] as? JsonArray).orEmpty().forEach { elem ->
                    (elem as? JsonObject)?.str("name")?.trim()?.takeIf(String::isNotEmpty)?.let { ordered += it }
                }
            }
            return ordered.toList()
        }

        private fun bestCoverUrl(sources: List<JsonElement>): String? = sources.mapNotNull { src ->
            val url = normalizeSpotifyImageUrl(src.strAt("url")) ?: return@mapNotNull null
            Image(url = url, width = src.longAt("width")?.toInt(), height = src.longAt("height")?.toInt())
        }.best(640)?.url

        private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        private fun JsonObject.long(key: String): Long? =
            (this[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() ?: it.contentOrNull?.toLongOrNull() }

        private fun JsonElement?.atPath(path: String): JsonElement? {
            var current: JsonElement? = this ?: return null
            var start = 0
            while (current is JsonObject) {
                val dot = path.indexOf('.', start)
                val key = if (dot < 0) path.substring(start) else path.substring(start, dot)
                current = current[key]?.takeUnless { it is JsonNull }
                if (dot < 0) return current
                start = dot + 1
            }
            return null
        }

        private fun JsonElement?.objAt(path: String): JsonObject? = atPath(path) as? JsonObject
        private fun JsonElement?.listAt(path: String): List<JsonElement> = (atPath(path) as? JsonArray).orEmpty()
        private fun JsonElement?.strAt(path: String): String? = (atPath(path) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        private fun JsonElement?.longAt(path: String): Long? =
            (atPath(path) as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() ?: it.contentOrNull?.toLongOrNull() }
        private fun JsonElement?.boolAt(path: String): Boolean? = (atPath(path) as? JsonPrimitive)?.booleanOrNull
    }
}
