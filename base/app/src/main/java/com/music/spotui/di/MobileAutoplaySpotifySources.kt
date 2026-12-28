/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import app.myspoti.api.Image
import app.myspoti.api.Track
import app.myspoti.api.best
import app.myspoti.api.canonicalUri
import app.myspoti.spotify.SpotifyApi
import com.music.spotui.data.entity.SongsModel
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
import java.util.concurrent.ConcurrentHashMap

internal data class MobileRadioApolloResult(
    val tracks: List<SongsModel>,
    val relatedArtistNames: Set<String>,
)

/**
 * Pure-HTTP Spotify recommendation, affinity-graph, and track-metadata hydration fetchers for
 * mobile autoplay (ported from Desktop's verified multi-source pipeline).
 */
internal class MobileAutoplaySpotifySources(
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private data class CachedRelatedArtists(val names: Set<String>, val expiresAtMs: Long)

    internal data class HydratedTrackMeta(
        val durationMs: Int,
        val album: String? = null,
        val albumId: String? = null,
        val coverUri: String? = null,
        val artistIds: List<String> = emptyList(),
    )

    private val relatedArtistCache = ConcurrentHashMap<String, CachedRelatedArtists>()

    suspend fun fetchRadioApollo(
        spotify: SpotifyApi,
        seedUri: String,
        prevTrackIds: List<String> = emptyList(),
        count: Int = DEFAULT_RADIO_APOLLO_COUNT,
    ): MobileRadioApolloResult {
        val cleanSeed = canonicalUri(seedUri.trim())
        if (cleanSeed.isEmpty()) return MobileRadioApolloResult(emptyList(), emptySet())
        val encodedSeed = URLEncoder.encode(cleanSeed, Charsets.UTF_8.name()).replace("+", "%20")
        val barePrevIds = prevTrackIds
            .mapNotNull(MobileAutoplayKeys::extractSpotifyTrackId)
            .distinct()
            .take(MAX_PREV_TRACK_IDS)
        val url = buildString {
            append(RADIO_APOLLO_BASE_URL).append(encodedSeed)
            append("?count=").append(count.coerceIn(1, 50)).append("&autoplay=true")
            if (barePrevIds.isNotEmpty()) append("&prev_tracks=").append(barePrevIds.joinToString(","))
        }
        val root = safeSpotifyCall(null) { spotify.raw.get(url) }
            ?: return MobileRadioApolloResult(emptyList(), emptySet())
        return parseRadioApolloJson(root)
    }

    suspend fun fetchPlaylistExtender(
        spotify: SpotifyApi,
        playlistUri: String,
        skipTrackIds: List<String> = emptyList(),
        limit: Int = DEFAULT_PLAYLIST_EXTENDER_LIMIT,
    ): List<SongsModel> {
        val canonical = canonicalUri(playlistUri.trim())
        if (!canonical.startsWith("spotify:playlist:")) return emptyList()
        val bareSkips = skipTrackIds
            .mapNotNull(MobileAutoplayKeys::extractSpotifyTrackId)
            .distinct()
            .take(MAX_PLAYLIST_EXTENDER_SKIPS)
        return safeSpotifyCall(emptyList()) {
            spotify.playlists.recommended(canonical, limit = limit.coerceIn(1, 50), skip = bareSkips)
                .filter { it.playable && it.uri.startsWith("spotify:track:") }
                .map(::trackToSong)
        }
    }

    suspend fun fetchInternalRecommender(spotify: SpotifyApi, trackUri: String): List<SongsModel> {
        val clean = trackUri.trim()
        if (!clean.startsWith("spotify:track:")) return emptyList()
        val vars = buildJsonObject { put("uri", clean) }
        val root = safeSpotifyCall(null) { spotify.raw.gql("internalLinkRecommenderTrack", vars) }
            ?: return emptyList()
        return parseInternalRecommenderJson(root)
    }

    suspend fun fetchInspiredMix(spotify: SpotifyApi, seedUri: String, limit: Int = 30): List<SongsModel> {
        val clean = canonicalUri(seedUri.trim())
        if (clean.isEmpty()) return emptyList()
        val radio = safeSpotifyCall(null) { spotify.extras.radio(clean) } ?: return emptyList()
        return safeSpotifyCall(emptyList()) {
            spotify.playlists.tracks(radio, 0, limit).items
                .filter { it.playable && it.uri.startsWith("spotify:track:") }
                .map(::trackToSong)
        }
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
                .map { MobileAutoplayKeys.primaryArtistKey(it.name) }
                .filter { it.isNotEmpty() }
                .toSet()
        } ?: return emptySet()
        if (relatedArtistCache.size >= MAX_RELATED_ARTIST_CACHE_ENTRIES) pruneExpiredRelatedArtists(now)
        relatedArtistCache[clean] = CachedRelatedArtists(names, now + RELATED_ARTISTS_TTL_MS)
        return names
    }

    suspend fun hydrateDurations(spotify: SpotifyApi, tracks: List<SongsModel>): List<SongsModel> {
        if (tracks.isEmpty()) return tracks
        val uris = tracks.asSequence()
            .filter { it.durationMs <= 0 && it.spotifyTrackId.isNotBlank() }
            .map { "spotify:track:${it.spotifyTrackId}" }
            .distinct()
            .take(MAX_DECORATE_BATCH)
            .toList()
        if (uris.isEmpty()) return tracks
        val vars = buildJsonObject { putJsonArray("uris") { uris.forEach { add(JsonPrimitive(it)) } } }
        val root = safeSpotifyCall(null) { spotify.raw.gql("decorateContextTracks", vars) } ?: return tracks
        val metaByUri = parseDecorateContextTracksJson(root)
        if (metaByUri.isEmpty()) return tracks
        return tracks.map { track ->
            val uri = "spotify:track:${track.spotifyTrackId}"
            val meta = metaByUri[uri] ?: return@map track
            track.copy(
                durationMs = if (track.durationMs > 0) track.durationMs else meta.durationMs,
                album = track.album.ifBlank { meta.album.orEmpty() },
                albumId = track.albumId.ifBlank { meta.albumId.orEmpty() },
                coverUri = track.coverUri.ifBlank { meta.coverUri.orEmpty() },
                artistIds = track.artistIds.ifEmpty { meta.artistIds },
            )
        }
    }

    fun clearCache() {
        relatedArtistCache.clear()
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
        private const val DEFAULT_PLAYLIST_EXTENDER_LIMIT = 15
        private const val MAX_PREV_TRACK_IDS = 40
        private const val MAX_PLAYLIST_EXTENDER_SKIPS = 50
        private const val MAX_DECORATE_BATCH = 30
        private const val RELATED_ARTISTS_TTL_MS = 30L * 60_000L
        private const val MAX_RELATED_ARTIST_CACHE_ENTRIES = 512

        private val FEAT_PATTERN = Regex("""\s*[\(\[]\s*(feat|ft)\..*?[\)\]]""", RegexOption.IGNORE_CASE)

        internal fun buildPlayQuery(trackId: String, title: String, artist: String): String {
            val searchText = listOf(title.replace(FEAT_PATTERN, "").trim(), artist)
                .filter { it.isNotBlank() }
                .joinToString(" ")
            return if (trackId.isBlank()) searchText else "spotify:track:$trackId|$searchText"
        }

        internal fun stableTrackId(trackId: String): Int = ("track:$trackId").hashCode() and 0x7fffffff

        internal fun trackToSong(t: Track): SongsModel {
            val id = t.uri.substringAfterLast(':')
            val singer = t.artists.joinToString(", ") { it.name }
            return SongsModel(
                id = stableTrackId(id),
                title = t.name.take(128),
                album = t.album?.name.orEmpty(),
                singer = singer,
                coverUri = t.album?.images.orEmpty().best(300)?.url.orEmpty(),
                url = buildPlayQuery(id, t.name, singer),
                spotifyTrackId = id,
                explicit = t.explicit,
                durationMs = t.durationMs.toInt(),
                albumId = t.album?.uri?.substringAfterLast(':').orEmpty(),
                addedAt = t.addedAt.orEmpty(),
                playable = t.playable,
                artistIds = t.artists.map { it.uri.substringAfterLast(':') },
                rowUid = t.uid.orEmpty(),
            )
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

        internal fun parseRadioApolloJson(root: JsonElement?): MobileRadioApolloResult {
            val obj = root as? JsonObject ?: return MobileRadioApolloResult(emptyList(), emptySet())
            val tracks = (obj["tracks"] as? JsonArray).orEmpty().mapNotNull { elem ->
                val row = elem as? JsonObject ?: return@mapNotNull null
                val uri = row.str("uri")?.trim().orEmpty()
                val id = MobileAutoplayKeys.extractSpotifyTrackId(uri) ?: return@mapNotNull null
                val meta = row["metadata"] as? JsonObject
                val title = meta?.str("title")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: row.str("name")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return@mapNotNull null
                val artists = extractApolloArtists(row, meta)
                val singer = artists.joinToString(", ")
                val coverUrl = normalizeSpotifyImageUrl(
                    meta?.str("image_xlarge_url") ?: meta?.str("image_large_url")
                        ?: meta?.str("image_url") ?: row.str("image_url"),
                ).orEmpty()
                val primaryArtistId = (meta?.str("artist_uri") ?: row.str("artist_uri"))
                    ?.takeIf { it.startsWith("spotify:artist:") }
                    ?.substringAfterLast(':')
                val albumUri = (meta?.str("album_uri") ?: row.str("album_uri"))
                    ?.takeIf { it.startsWith("spotify:album:") }
                val durMs = (meta?.long("duration")?.takeIf { it > 0L }
                    ?: row.long("duration_ms")?.takeIf { it > 0L }
                    ?: row.long("duration")?.takeIf { it > 0L }
                    ?: 0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                SongsModel(
                    id = stableTrackId(id),
                    title = title.take(128),
                    album = (meta?.str("album_title") ?: row.str("album_title") ?: row.str("album_name")).orEmpty().trim(),
                    singer = singer,
                    coverUri = coverUrl,
                    url = buildPlayQuery(id, title, singer),
                    spotifyTrackId = id,
                    durationMs = durMs,
                    albumId = albumUri?.substringAfterLast(':').orEmpty(),
                    playable = true,
                    artistIds = listOfNotNull(primaryArtistId),
                )
            }
            val relatedNames = (obj["related_artists"] as? JsonArray).orEmpty().mapNotNull { elem ->
                val rawName = when (elem) {
                    is JsonObject -> elem.str("artistName") ?: elem.str("name") ?: elem.str("artist_name")
                    is JsonPrimitive -> elem.contentOrNull?.takeUnless { it.startsWith("spotify:") }
                    else -> null
                }
                rawName?.let(MobileAutoplayKeys::primaryArtistKey)?.takeIf { it.isNotEmpty() }
            }.toSet()
            return MobileRadioApolloResult(tracks = tracks, relatedArtistNames = relatedNames)
        }

        internal fun parseInternalRecommenderJson(root: JsonElement?): List<SongsModel> =
            root.listAt("data.seoRecommendedTrack.items").mapNotNull { item ->
                val data = item.objAt("data") ?: (item as? JsonObject) ?: return@mapNotNull null
                if (data.boolAt("playability.playable") == false) return@mapNotNull null
                val uri = data.strAt("uri")?.trim().orEmpty()
                val id = MobileAutoplayKeys.extractSpotifyTrackId(uri)
                    ?: data.strAt("id")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return@mapNotNull null
                val title = data.strAt("name")?.trim().orEmpty()
                if (title.isEmpty()) return@mapNotNull null
                val artistNodes = data.listAt("artists.items")
                val artists = artistNodes.mapNotNull { (it.strAt("profile.name") ?: it.strAt("name"))?.trim()?.takeIf(String::isNotEmpty) }
                val artistIds = artistNodes.mapNotNull {
                    it.strAt("uri")?.takeIf { u -> u.startsWith("spotify:artist:") }?.substringAfterLast(':')
                }
                val singer = artists.joinToString(", ")
                val albumObj = data.objAt("albumOfTrack")
                val durMs = (data.longAt("duration.totalMilliseconds")
                    ?: data.longAt("trackDuration.totalMilliseconds")
                    ?: 0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                SongsModel(
                    id = stableTrackId(id),
                    title = title.take(128),
                    album = albumObj?.strAt("name")?.trim().orEmpty(),
                    singer = singer,
                    coverUri = bestCoverUrl(albumObj?.listAt("coverArt.sources").orEmpty()).orEmpty(),
                    url = buildPlayQuery(id, title, singer),
                    spotifyTrackId = id,
                    durationMs = durMs,
                    albumId = albumObj?.strAt("uri")?.takeIf { it.startsWith("spotify:album:") }?.substringAfterLast(':').orEmpty(),
                    playable = true,
                    artistIds = artistIds,
                )
            }

        internal fun parseDecorateContextTracksJson(root: JsonElement?): Map<String, HydratedTrackMeta> {
            val nodes = root.listAt("data.tracks")
                .ifEmpty { root.listAt("data.tracksUnion") }
                .ifEmpty { root.listAt("data.lookup") }
            if (nodes.isEmpty()) return emptyMap()
            val out = HashMap<String, HydratedTrackMeta>(nodes.size * 2)
            for (elem in nodes) {
                val wrapper = elem as? JsonObject ?: continue
                val data = wrapper.objAt("data") ?: wrapper
                val uri = (data.strAt("uri") ?: wrapper.strAt("_uri") ?: wrapper.strAt("uri"))?.trim().orEmpty()
                if (!uri.startsWith("spotify:track:")) continue
                val albumObj = data.objAt("albumOfTrack")
                val durMs = (data.longAt("duration.totalMilliseconds")
                    ?: data.longAt("trackDuration.totalMilliseconds")
                    ?: 0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val artistIds = data.listAt("artists.items").mapNotNull {
                    it.strAt("uri")?.takeIf { u -> u.startsWith("spotify:artist:") }?.substringAfterLast(':')
                }
                out[uri] = HydratedTrackMeta(
                    durationMs = durMs,
                    album = albumObj?.strAt("name")?.trim()?.takeIf(String::isNotEmpty),
                    albumId = albumObj?.strAt("uri")?.takeIf { it.startsWith("spotify:album:") }?.substringAfterLast(':'),
                    coverUri = bestCoverUrl(albumObj?.listAt("coverArt.sources").orEmpty()),
                    artistIds = artistIds,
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

        private fun JsonObject.str(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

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
        private fun JsonElement?.strAt(path: String): String? =
            (atPath(path) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        private fun JsonElement?.longAt(path: String): Long? =
            (atPath(path) as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() ?: it.contentOrNull?.toLongOrNull() }
        private fun JsonElement?.boolAt(path: String): Boolean? = (atPath(path) as? JsonPrimitive)?.booleanOrNull
    }
}
