/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.revera.desktop.contracts.DesktopLyricWord
import app.revera.desktop.contracts.DesktopLyrics
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.net.URI

/**
 * Pure-JVM implementation of the `myspoti.lyrics.codec(op, input)` bridge exposed to sandboxed
 * lyrics extensions (AMLL, BetterLyrics, LyricsPlus, lrc.red, KuGou, LRCLIB, NetEase, Genius).
 */
object DesktopLyricsCodec {
    private const val MAX_INPUT_CHARS = 2 * 1024 * 1024
    private val JSON = Json { ignoreUnknownKeys = true }

    fun call(operation: String, input: String): String {
        require(input.length <= MAX_INPUT_CHARS) { "lyrics input too large" }
        val root = JSON.parseToJsonElement(input) as? JsonObject
            ?: throw IllegalArgumentException("lyrics codec input must be a JSON object")
        val body = str(root["body"]).orEmpty()
        val track = root["track"] as? JsonObject
        val trackTitle = DesktopLyricsMatch.cleanTitle(str(track?.get("title")).orEmpty())
        val trackArtist = str(track?.get("artist")).orEmpty().substringBefore(',').trim()
        val trackDurationMs = long(track?.get("durationMs")) ?: 0L

        return when (operation) {
            "resolveUrl" -> {
                val base = str(root["base"]) ?: throw IllegalArgumentException("resolveUrl requires base")
                JSON.encodeToString(String.serializer(), URI(base).resolve(body).toString())
            }
            "clock" -> DesktopLyricsMatch.parseClockMs(body).coerceAtLeast(0L).toString()
            "clean" -> JSON.encodeToString(String.serializer(), DesktopLyricsMatch.cleanTitle(body))
            "match" -> DesktopLyricsMatch.isPlausibleMatch(
                candTitle = str(root["title"]).orEmpty(),
                candArtist = str(root["artist"]).orEmpty(),
                candDurationSec = ((long(root["durationMs"]) ?: 0L) / 1000L).toInt(),
                title = trackTitle,
                artist = trackArtist,
                durationSec = (trackDurationMs / 1000L).toInt(),
            ).toString()
            "sameSong" -> DesktopLyricsMatch.sameSong(
                candTitle = str(root["title"]).orEmpty(),
                candArtist = str(root["artist"]).orEmpty(),
                candDurationMs = long(root["durationMs"]) ?: 0L,
                title = trackTitle,
                artist = trackArtist,
                durationMs = trackDurationMs,
            ).toString()
            "geniusMatch" -> DesktopLyricsMatch.geniusMatch(
                candTitle = str(root["title"]).orEmpty(),
                artistNames = str(root["artist"]).orEmpty(),
                primaryArtist = str(root["primaryArtist"]).orEmpty(),
                title = trackTitle,
                artist = trackArtist,
            ).toString()
            "ttml" -> encodeOrNull(DesktopLyricsParsers.parseTtml(body))
            "lrclib" -> {
                val parsed = parseJsonObjectOrNull(body) ?: return "null"
                encodeOrNull(DesktopLyricsParsers.parseLrclib(parsed))
            }
            "lyricsplus" -> {
                val parsed = parseJsonObjectOrNull(body) ?: return "null"
                encodeOrNull(DesktopLyricsParsers.parseLyricsPlus(parsed))
            }
            "krc" -> encodeOrNull(DesktopLyricsParsers.parseKugou(body))
            "netease" -> {
                val parsed = parseJsonObjectOrNull(body) ?: return "null"
                val includeWords = bool(root["words"]) == true
                encodeOrNull(DesktopLyricsParsers.parseNetease(parsed, includeWords))
            }
            "genius" -> encodeOrNull(DesktopLyricsParsers.parseGeniusHtml(body))
            else -> throw IllegalArgumentException("unknown lyrics codec: $operation")
        }
    }

    fun encode(lyrics: DesktopLyrics): String = buildJsonObject {
        put("synced", lyrics.synced)
        put("provider", lyrics.provider)
        lyrics.language?.let { put("language", it) }
        lyrics.translationLanguage?.let { put("translationLanguage", it) }
        put("uncapped", true)
        lyrics.colors?.takeIf { it.size == 3 }?.let { palette ->
            putJsonArray("colors") {
                palette.forEach { add(it) }
            }
        }
        putJsonArray("lines") {
            for (line in lyrics.lines) {
                addJsonObject {
                    put("time", line.startMs)
                    line.endMs?.let { put("end", it) }
                    put("text", line.text)
                    if (line.words.isNotEmpty()) {
                        put("words", encodeWords(line.words))
                    }
                    line.translation?.let { put("translation", it) }
                    line.romanization?.let { put("romanization", it) }
                    line.voice?.let { put("voice", it) }
                    line.background?.let { put("background", it) }
                }
            }
        }
    }.toString()

    private fun encodeOrNull(lyrics: DesktopLyrics?): String =
        if (lyrics == null) "null" else encode(lyrics)

    private fun encodeWords(words: List<DesktopLyricWord>): JsonArray = buildJsonArray {
        for (word in words) {
            addJsonObject {
                put("time", word.startMs)
                word.endMs?.let { put("end", it) }
                put("text", word.text)
            }
        }
    }

    private fun parseJsonObjectOrNull(raw: String): JsonObject? =
        runCatching { JSON.parseToJsonElement(raw) as? JsonObject }.getOrNull()

    private fun str(e: JsonElement?): String? = (e as? JsonPrimitive)?.contentOrNull

    private fun long(e: JsonElement?): Long? =
        (e as? JsonPrimitive)?.let { p -> p.longOrNull ?: p.contentOrNull?.toDoubleOrNull()?.toLong() }

    private fun bool(e: JsonElement?): Boolean? = (e as? JsonPrimitive)?.booleanOrNull
}
