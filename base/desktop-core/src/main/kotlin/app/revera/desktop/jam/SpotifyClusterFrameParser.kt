/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.jam

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.UUID
import java.util.zip.GZIPInputStream

/**
 * Pure parser for Spotify Dealer WebSocket frames, gzipped Base64 cluster payloads,
 * Connect-State cluster JSON snapshots, and Base62 Spotify track IDs.
 */
internal object SpotifyClusterFrameParser {
    private const val MAX_GZIP_OUTPUT_BYTES = 2 * 1024 * 1024
    private const val BASE62_ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private val BASE62_RADIX = BigInteger.valueOf(62L)
    private val json = Json { ignoreUnknownKeys = true }

    fun buildHobsDeviceId(clientDeviceId: String): String {
        val prefix = clientDeviceId.filter { it.isLetterOrDigit() }.take(27).ifBlank { "revera" }
        val suffix = UUID.randomUUID().toString().replace("-", "").take(6)
        return "hobs_${prefix}_$suffix"
    }

    fun extractConnectionId(frameText: String): String? {
        val headers = parseJsonObject(frameText)?.get("headers") as? JsonObject ?: return null
        return headers.entries.firstOrNull { (k, _) -> k.equals("spotify-connection-id", ignoreCase = true) }
            ?.value?.prim?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    fun parseDealerFrame(frameText: String, observedAtMs: Long = System.currentTimeMillis()): ClusterPlaybackSnapshot? {
        val frame = parseJsonObject(frameText) ?: return null
        if (frame.str("type") != "message") return null
        if (!frame.str("uri").orEmpty().startsWith("hm://connect-state/v1/cluster", ignoreCase = true)) return null
        val headers = frame["headers"] as? JsonObject
        val gzipHeader = headers?.entries?.firstOrNull { (k, _) -> k.equals("transfer-encoding", ignoreCase = true) }
            ?.value?.prim?.contentOrNull.orEmpty().contains("gzip", ignoreCase = true)
        val payloads = frame["payloads"] as? JsonArray ?: return null
        if (payloads.isEmpty()) return null
        val clusterObj = when (val first = payloads.first()) {
            is JsonObject -> first
            is JsonPrimitive -> decodePayloadObject(
                payloads.mapNotNull { it.prim?.contentOrNull }.joinToString(""),
                gzipHint = gzipHeader,
            ) ?: return null
            else -> return null
        }
        return parseClusterJson(clusterObj, observedAtMs)
    }

    fun parseClusterJson(root: JsonObject, observedAtMs: Long = System.currentTimeMillis()): ClusterPlaybackSnapshot? {
        val cluster = root["cluster"] as? JsonObject ?: root
        val ps = cluster["player_state"] as? JsonObject ?: return null
        val track = ps["track"] as? JsonObject
        val meta = track?.get("metadata") as? JsonObject
        val trackUri = track?.str("uri")?.takeIf { it.isNotBlank() }
        val isPlaying = ps.bool("is_playing") == true
        val isAd = trackUri?.startsWith("spotify:ad:", ignoreCase = true) == true ||
            meta?.str("is_advertisement").equals("true", ignoreCase = true) ||
            meta?.str("media.type").equals("ad", ignoreCase = true) ||
            track?.str("provider").equals("ad", ignoreCase = true)

        return ClusterPlaybackSnapshot(
            activeDeviceId = cluster.str("active_device_id")?.takeIf { it.isNotBlank() },
            trackUri = trackUri,
            title = meta?.str("title") ?: track?.str("name").orEmpty(),
            artist = extractArtistNames(meta),
            album = meta?.str("album_title").orEmpty(),
            coverUrl = resolveCoverUrl(
                meta?.str("image_xlarge_url") ?: meta?.str("image_large_url")
                    ?: meta?.str("image_url") ?: meta?.str("image_small_url"),
            ),
            durationMs = (ps.long("duration") ?: meta?.long("duration") ?: 0L).coerceAtLeast(0L),
            positionMs = (ps.long("position_as_of_timestamp") ?: 0L).coerceAtLeast(0L),
            serverTimestampMs = ps.long("timestamp") ?: cluster.long("timestamp") ?: observedAtMs,
            isPlaying = isPlaying,
            isPaused = !isPlaying || ps.bool("is_paused") == true,
            playbackRate = ps.double("playback_speed")?.toFloat()?.takeIf { it.isFinite() && it > 0f } ?: 1.0f,
            isAd = isAd,
            nextTracks = parseNextTracks(ps["next_tracks"] as? JsonArray),
            observedAtMs = observedAtMs,
        )
    }

    fun spotifyIdToHex32(base62Id: String): String? {
        val clean = base62Id.trim()
        if (clean.isEmpty()) return null
        var acc = BigInteger.ZERO
        for (ch in clean) {
            val digit = BASE62_ALPHABET.indexOf(ch)
            if (digit < 0) return null
            acc = acc.multiply(BASE62_RADIX).add(BigInteger.valueOf(digit.toLong()))
        }
        val hex = acc.toString(16)
        return if (hex.length > 32) null else hex.padStart(32, '0')
    }

    fun resolveCoverUrl(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        if (value.startsWith("https://", true) || value.startsWith("http://", true)) return value
        if (value.startsWith("spotify:image:", true)) {
            return value.substringAfterLast(':').trim().takeIf { it.isNotEmpty() }?.let { "https://i.scdn.co/image/$it" }
        }
        return null
    }

    fun parseJsonObject(text: String): JsonObject? =
        runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()

    private fun decodePayloadObject(rawPayload: String, gzipHint: Boolean): JsonObject? {
        val trimmed = rawPayload.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{")) return parseJsonObject(trimmed)
        val decoded = runCatching { Base64.getDecoder().decode(trimmed) }.getOrNull() ?: return null
        val looksGzip = decoded.size >= 2 && (decoded[0].toInt() and 0xFF) == 0x1F && (decoded[1].toInt() and 0xFF) == 0x8B
        val text = if (gzipHint || looksGzip) {
            gunzipUtf8(decoded) ?: return null
        } else {
            String(decoded, StandardCharsets.UTF_8)
        }
        return parseJsonObject(text)
    }

    private fun gunzipUtf8(bytes: ByteArray): String? = runCatching {
        GZIPInputStream(ByteArrayInputStream(bytes)).use { gz ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (true) {
                val read = gz.read(buf)
                if (read <= 0) break
                total += read
                if (total > MAX_GZIP_OUTPUT_BYTES) return null
                out.write(buf, 0, read)
            }
            out.toString(StandardCharsets.UTF_8.name())
        }
    }.getOrNull()

    private fun extractArtistNames(meta: JsonObject?): String {
        if (meta == null) return ""
        val artists = ArrayList<String>()
        meta.str("artist_name")?.takeIf { it.isNotBlank() }?.let { artists += it }
        for (idx in 1..6) {
            val next = meta.str("artist_name:$idx")?.takeIf { it.isNotBlank() } ?: break
            if (next !in artists) artists += next
        }
        if (artists.isEmpty()) meta.str("album_artist_name")?.takeIf { it.isNotBlank() }?.let { artists += it }
        return artists.joinToString(", ")
    }

    private fun parseNextTracks(arr: JsonArray?): List<ClusterNextTrack> {
        if (arr == null || arr.isEmpty()) return emptyList()
        val result = ArrayList<ClusterNextTrack>()
        for (el in arr) {
            if (result.size >= 15) break
            val item = el as? JsonObject ?: continue
            val uri = item.str("uri")?.takeIf { it.isNotBlank() } ?: continue
            if (uri.startsWith("spotify:delimiter", true) || uri.startsWith("spotify:ad:", true)) continue
            val meta = item["metadata"] as? JsonObject
            result += ClusterNextTrack(
                uri = uri,
                title = meta?.str("title") ?: item.str("name").orEmpty(),
                artist = extractArtistNames(meta),
                album = meta?.str("album_title").orEmpty(),
                coverUrl = resolveCoverUrl(
                    meta?.str("image_large_url") ?: meta?.str("image_url") ?: meta?.str("image_small_url"),
                ),
                durationMs = (meta?.long("duration") ?: 0L).coerceAtLeast(0L),
            )
        }
        return result
    }

    private val JsonElement?.prim: JsonPrimitive? get() = this as? JsonPrimitive
    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
    private fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
}
