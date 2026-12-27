/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.api.AlbumRef
import app.myspoti.api.ArtistRef
import app.myspoti.api.Image
import app.myspoti.api.ItemKind
import app.myspoti.api.NowPlaying
import app.myspoti.api.PlayerRestrictions
import app.myspoti.api.PlayerState
import app.myspoti.api.Repeat
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Maps normalized JSON state snapshots emitted by [DesktopSpotifyTvBridgeScript] into Revera's
 * [PlayerState] and [NowPlaying] models.
 */
internal object DesktopSpotifyTvStateParser {

    fun parseHarmonyPlayerState(obj: JsonObject): PlayerState? {
        if (obj.isEmpty()) return null
        val itemObj = obj["item"] as? JsonObject
        val item = itemObj?.let(::parseTrack)
        val prev = (obj["previous"] as? JsonObject)?.let(::parseTrack)
        val next = (obj["next"] as? JsonObject)?.let(::parseTrack)
        val restObj = obj["restrictions"] as? JsonObject
        val restrictions = PlayerRestrictions(
            canPause = restObj?.boolField("canPause") ?: true,
            canResume = restObj?.boolField("canResume") ?: true,
            canSeek = restObj?.boolField("canSeek") ?: true,
            canSkipNext = restObj?.boolField("canSkipNext") ?: true,
            canSkipPrevious = restObj?.boolField("canSkipPrevious") ?: true,
        )
        val repeat = when (obj.strField("repeat")?.uppercase()) {
            "TRACK" -> Repeat.TRACK
            "CONTEXT" -> Repeat.CONTEXT
            else -> Repeat.OFF
        }
        return PlayerState(
            item = item,
            contextUri = obj.strField("contextUri"),
            contextName = obj.strField("contextName"),
            previous = prev,
            next = next,
            isPaused = obj.boolField("isPaused") ?: true,
            isBuffering = obj.boolField("isBuffering") ?: false,
            positionMs = (obj.longField("positionMs") ?: 0L).coerceAtLeast(0L),
            timestampMs = obj.longField("timestampMs") ?: System.currentTimeMillis(),
            speed = obj.doubleField("speed")?.takeIf { it.isFinite() } ?: 1.0,
            shuffle = obj.boolField("shuffle") ?: false,
            repeat = repeat,
            restrictions = restrictions,
        )
    }

    fun parseTrack(obj: JsonObject): NowPlaying? {
        val uri = obj.strField("uri")?.takeIf { it.isNotBlank() } ?: return null
        val kind = when (obj.strField("kind")?.uppercase()) {
            "AD" -> ItemKind.AD
            "EPISODE" -> ItemKind.EPISODE
            else -> if (uri.startsWith("spotify:ad:")) ItemKind.AD else ItemKind.TRACK
        }
        val artists = (obj["artists"] as? JsonArray).orEmpty().mapNotNull { entry ->
            val a = entry as? JsonObject ?: return@mapNotNull null
            val name = a.strField("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            ArtistRef(uri = a.strField("uri").orEmpty(), name = name)
        }
        val albumObj = obj["album"] as? JsonObject
        val albumImages = (albumObj?.get("images") as? JsonArray).orEmpty().mapNotNull { entry ->
            val im = entry as? JsonObject ?: return@mapNotNull null
            val url = im.strField("url")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Image(url = url, width = im.intField("width"), height = im.intField("height"))
        }
        val album = albumObj?.let {
            val name = it.strField("name").orEmpty()
            if (name.isBlank() && albumImages.isEmpty()) null
            else AlbumRef(uri = it.strField("uri").orEmpty(), name = name, images = albumImages)
        }
        val imageUrl = obj.strField("imageUrl")?.takeIf { it.isNotBlank() }
            ?: albumImages.firstOrNull()?.url
        val isQueued = obj.boolField("isQueued") == true
        val provider = if (isQueued) "queue" else obj.strField("provider")
        return NowPlaying(
            kind = kind,
            uri = uri,
            uid = obj.strField("uid"),
            name = obj.strField("name").orEmpty().ifBlank { if (kind == ItemKind.AD) "Advertisement" else "Unknown Track" },
            artists = artists,
            album = album,
            imageUrl = imageUrl,
            durationMs = (obj.longField("durationMs") ?: 0L).coerceAtLeast(0L),
            explicit = obj.boolField("explicit") ?: false,
            provider = provider,
            mediaType = obj.strField("mediaType"),
        )
    }

    internal fun JsonObject.strField(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

    internal fun JsonObject.intField(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

    internal fun JsonObject.longField(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

    internal fun JsonObject.doubleField(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

    internal fun JsonObject.boolField(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
}
