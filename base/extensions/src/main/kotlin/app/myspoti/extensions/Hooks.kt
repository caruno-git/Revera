package app.myspoti.extensions

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/** A song or an episode as every hook and event receives it. */
@Serializable
data class TrackInfo(
    /** Spotify's track id ("4uLU6hMCjMI75M1A2tKUQC"), empty for a local file. */
    val id: String,
    val uri: String,
    val title: String,
    /** The first artist. */
    val artist: String,
    val artists: List<String>,
    val album: String,
    val durationMs: Long,
    val isrc: String? = null,
    val cover: String? = null,
    /** "track", "episode" (a podcast episode or an audiobook chapter) or "ad". */
    val kind: String = "track",
) {
    fun toJson(): String = ExtJson.encodeToString(serializer(), this)
}

/**
 * An extension's lyrics, checked: at most [MAX_LINES] lines, times in milliseconds. A line may add
 * a [Line.translation] (in [translationLanguage]), a [Line.romanization], who sings it
 * ([Line.voice]) and backing vocals ([Line.background]); a wrong type for one of them is ignored,
 * never an error.
 */
data class LyricsResult(
    val provider: String,
    val synced: Boolean,
    val lines: List<Line>,
    val translationLanguage: String? = null,
    val language: String? = null,
    val colors: List<Int>? = null,
    val uncapped: Boolean = true,
) {
    data class Line(
        val startMs: Long,
        val endMs: Long?,
        val text: String,
        val words: List<Word>?,
        val translation: String? = null,
        val romanization: String? = null,
        val voice: Int? = null,
        val background: String? = null,
        val backgroundWords: List<Word>? = null,
    )

    data class Word(val startMs: Long, val endMs: Long?, val text: String)

    val wordSynced: Boolean get() = synced && lines.any { !it.words.isNullOrEmpty() }

    companion object {
        const val MAX_LINES = 3_000
        private val LANGUAGE = Regex("[A-Za-z]{2,3}([-_][A-Za-z0-9]{2,8}){0,2}")

        /**
         * `{ provider?, synced?, translationLanguage?, lines: [{ time?, end?, text, words?: [{ time, end?, text }],
         * translation?, romanization?, voice?, background? }] }`, or `{ provider?, plain: "text" }`.
         * Null when there is nothing to show.
         */
        fun parse(json: String, fallbackProvider: String): LyricsResult? {
            val o = runCatching { ExtJson.parseToJsonElement(json).jsonObject }.getOrNull()
                ?: throw ExtensionException("lyrics: not an object")
            val provider = (o["provider"] as? JsonPrimitive)?.contentOrNull?.take(40)?.ifBlank { null } ?: fallbackProvider
            val plain = (o["plain"] as? JsonPrimitive)?.contentOrNull
            if (o["lines"] == null && plain != null) {
                val lines = plain.lines().take(MAX_LINES).map { Line(0, null, it.take(500), null) }
                return LyricsResult(provider, false, lines).takeIf { lines.any { it.text.isNotBlank() } }
            }
            val raw = (o["lines"] as? JsonArray) ?: throw ExtensionException("lyrics: \"lines\" (an array) or \"plain\" (a text)")
            if (raw.size > MAX_LINES) throw ExtensionException("lyrics: more than $MAX_LINES lines")
            val lines = raw.map { e ->
                val l = e as? JsonObject ?: throw ExtensionException("lyrics: each line is an object { time, text }")
                val words = (l["words"] as? JsonArray)?.take(200)?.map { w ->
                    val wo = w.jsonObject
                    Word(ms(wo["time"]) ?: throw ExtensionException("lyrics: a word without its time"), ms(wo["end"]), text(wo["text"]))
                }
                Line(
                    ms(l["time"]) ?: 0,
                    ms(l["end"]),
                    text(l["text"]),
                    words?.takeIf { it.isNotEmpty() },
                    translation = optText(l["translation"]),
                    romanization = optText(l["romanization"]),
                    voice = voice(l["voice"]),
                    background = optText(l["background"]),
                    backgroundWords = (l["backgroundWords"] as? JsonArray)?.take(200)?.mapNotNull { w ->
                        val wo = w as? JsonObject ?: return@mapNotNull null
                        val time = ms(wo["time"]) ?: return@mapNotNull null
                        Word(time, ms(wo["end"]), text(wo["text"]))
                    }?.takeIf { it.isNotEmpty() },
                )
            }
            val synced = (o["synced"] as? JsonPrimitive)?.booleanOrNull ?: raw.any { (it as JsonObject)["time"] != null }
            val language = (o["translationLanguage"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { LANGUAGE.matches(it) }
            val colors = (o["colors"] as? JsonArray)?.takeIf { it.size == 3 }
                ?.mapNotNull { (it as? JsonPrimitive)?.longOrNull?.takeIf { n -> n in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }?.toInt() }
                ?.takeIf { it.size == 3 }
            val sourceLanguage = (o["language"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { LANGUAGE.matches(it) }
            val uncapped = (o["uncapped"] as? JsonPrimitive)?.booleanOrNull ?: true
            return LyricsResult(provider, synced, lines, language, sourceLanguage, colors, uncapped).takeIf { lines.any { it.text.isNotBlank() } }
        }

        /** An optional text: a string, trimmed, 500 characters at most; anything else is none. */
        private fun optText(e: JsonElement?): String? =
            (e as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.take(500)?.ifBlank { null }

        /** Who sings: 1, 2... (0: together) as a number, "2" or "v2"; anything else is unknown. */
        private fun voice(e: JsonElement?): Int? {
            val p = e as? JsonPrimitive ?: return null
            val n = p.longOrNull ?: p.contentOrNull?.trim()?.removePrefix("v")?.toLongOrNull() ?: return null
            return n.takeIf { it in 0..99 }?.toInt()
        }

        private fun ms(e: JsonElement?): Long? =
            (e as? JsonPrimitive)?.let { p -> p.longOrNull ?: p.contentOrNull?.toDoubleOrNull()?.toLong() }?.coerceAtLeast(0)

        private fun text(e: JsonElement?): String = (e as? JsonPrimitive)?.contentOrNull?.take(500).orEmpty()
    }
}

/**
 * One `playback` event (docs/extensions/API.md §3): what happened to the song playing, in
 * Myspoti's own player (`source = "local"`: downloads, local files, extensions' audio) or the
 * Spotify Web Player (`"spotify"`).
 */
@Serializable
data class PlaybackEvent(
    /** One of [TYPES]. */
    val type: String,
    val track: TrackInfo,
    /** Where in the song, ms. */
    val positionMs: Long,
    val durationMs: Long,
    /** When it happened, ms since 1970 (UTC). */
    val timestamp: Long,
    val source: String,
    /** The list, album or artist it plays from; empty when unknown (a local file, a single song). */
    val contextUri: String = "",
    val shuffle: Boolean = false,
    /** See [TYPES]; null for progress, pause and resume. */
    val reason: String? = null,
    /** The time actually played of this song so far (seeks and pauses excluded), ms. */
    val playedMs: Long = 0,
    /** Where the audio comes from: one of [ORIGINS]. */
    val origin: String = ORIGIN_SPOTIFY,
    /** The id of the extension that supplied the file or the stream; null for Spotify (or unknown). */
    val providerId: String? = null,
) {
    /** Every field present (`reason: null`, `shuffle: false`, `playedMs: 0`), as documented. */
    fun toJson(): String = FULL.encodeToString(serializer(), this)

    companion object {
        private val FULL = Json { encodeDefaults = true; explicitNulls = true }

        /**
         * start (reason: `play` the first song, `next` after one ended, `skip` after one was skipped),
         * progress (every 10 s played), pause, resume, seek (reason `forward` / `backward`),
         * skip (reason `forward` / `backward` / `other`: the song left before its end),
         * end (reason `finished`: played to the end, `stop`: playback stopped or switched to another player).
         * A song that started leaves with exactly one `skip` or `end`.
         */
        val TYPES = listOf("start", "progress", "pause", "resume", "seek", "skip", "end")
        const val LOCAL = "local"
        const val SPOTIFY = "spotify"

        /** Spotify's own stream (the Web Player, or Spotify Connect). */
        const val ORIGIN_SPOTIFY = "spotify"
        /** A song downloaded with a download-source extension. */
        const val ORIGIN_DOWNLOAD = "download"
        /** A stream an audio-source extension gave. */
        const val ORIGIN_AUDIO_SOURCE = "audio-source"
        /** A file on the phone (the device's music, not a download). */
        const val ORIGIN_LOCAL_FILE = "local-file"
        val ORIGINS = listOf(ORIGIN_SPOTIFY, ORIGIN_DOWNLOAD, ORIGIN_AUDIO_SOURCE, ORIGIN_LOCAL_FILE)

        /**
         * The `track` event: the song's fields ([TrackInfo]) and where its audio comes from,
         * `origin` and `providerId` (always present, `providerId: null` for Spotify).
         */
        fun trackEventJson(track: TrackInfo, origin: String, providerId: String?): String {
            val o = FULL.encodeToJsonElement(TrackInfo.serializer(), track).jsonObject
            return JsonObject(o + mapOf("origin" to JsonPrimitive(origin), "providerId" to JsonPrimitive(providerId))).toString()
        }
    }
}
