package app.myspoti.extensions

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.util.Base64
import java.util.Locale

/** Where a song's audio is, as an audio-source extension gives it. */
data class AudioStream(
    val url: String,
    val headers: Map<String, String>,
    val mimeType: String?,
    val durationMs: Long?,
    /** The id of the extension that answered (set by the app, never read from the answer). */
    val providerId: String? = null,
    /**
     * Instead of [url] (then empty): an MPEG-DASH manifest, base64, of FLAC in fragmented MP4
     * (as `dash-flac` downloads); the app plays its segments in order, seekable.
     */
    val manifest: String? = null,
    /** How long the answer stays good, ms (its address expires): the app asks again after it. */
    val expiresInMs: Long? = null,
    /** The quality the extension announces, shown as it is: bits per sample, Hz, codec ("flac"). */
    val bitDepth: Int? = null,
    val sampleRate: Int? = null,
    val codec: String? = null,
    /**
     * Free text the player shows of the audio when the fields above say nothing ("FLAC · 16-bit ·
     * 44.1 kHz"), 80 characters at most.
     */
    val source: String? = null,
    val transform: FileTransform? = null,
    /** Provider-scoped identity of the exact recording and playback timeline, stable across encodings. */
    val recordingId: String? = null,
    /** App-owned web transport. Never accepted from extension JSON; no media URL or bytes to cache. */
    val webVideoId: String? = null,
) {
    /** How long the app keeps this answer: [expiresInMs], at most [maxMs]. */
    fun keepMs(maxMs: Long): Long = expiresInMs?.coerceIn(0, maxMs) ?: maxMs

    /**
     * "FLAC · 24-bit · 96 kHz" from what the extension announced (its fields, else its [source]
     * text); null when it said nothing.
     */
    fun qualityLabel(): String? = listOfNotNull(
        codec?.uppercase(),
        bitDepth?.let { "$it-bit" },
        sampleRate?.let { hz -> (if (hz % 1000 == 0) "${hz / 1000}" else "%.1f".format(Locale.ROOT, hz / 1000.0)) + " kHz" },
    ).takeIf { it.isNotEmpty() }?.joinToString(" · ") ?: source

    companion object {
        private const val MAX_MANIFEST = 1024 * 1024
        private const val MAX_SOURCE = 80
        private val WHITESPACE = Regex("\\s+")
        private val CODEC = Regex("[a-z0-9.+-]{1,16}")
        private val WEB_VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

        /**
         * `{ url | manifest, headers?, mimeType?, durationMs?, expiresInMs?, bitDepth?, sampleRate?, codec?, source?, recordingId? }`;
         * null when the extension has no audio for it. [allowWebVideoId] is reserved for the app's
         * own trusted built-in provider bridge and is never enabled for third-party extensions.
         */
        fun parse(json: String, allowWebVideoId: Boolean = false): AudioStream? {
            val o = runCatching { ExtJson.parseToJsonElement(json).jsonObject }.getOrNull()
                ?: throw ExtensionException("audio-source: not an object")
            fun long(k: String) = (o[k] as? JsonPrimitive)?.let { p -> p.longOrNull ?: p.contentOrNull?.toDoubleOrNull()?.toLong() }
            val mime = (o["mimeType"] as? JsonPrimitive)?.contentOrNull
            val duration = (o["durationMs"] as? JsonPrimitive)?.longOrNull
            val source = (o["source"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.replace(WHITESPACE, " ")?.trim()
                ?.take(MAX_SOURCE)?.ifBlank { null }
            val recordingId = (o["recordingId"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.takeIf { it.length in 1..128 && it.none { c -> c.isWhitespace() || c.isISOControl() } }
            val base = AudioStream(
                "",
                headersOf(o["headers"]),
                mime,
                duration,
                source = source,
                recordingId = recordingId,
                expiresInMs = long("expiresInMs")?.coerceAtLeast(0),
                bitDepth = long("bitDepth")?.toInt()?.takeIf { it in 8..32 },
                sampleRate = long("sampleRate")?.toInt()?.takeIf { it in 8_000..768_000 },
                codec = (o["codec"] as? JsonPrimitive)?.contentOrNull?.lowercase()?.takeIf { CODEC.matches(it) },
            )
            if (allowWebVideoId) {
                val videoId = (o["webVideoId"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?.takeIf { WEB_VIDEO_ID.matches(it) }
                if (videoId != null) {
                    return base.copy(url = "", webVideoId = videoId)
                }
            }
            val manifest = (o["manifest"] as? JsonPrimitive)?.contentOrNull
            if (manifest != null) {
                if (o["transform"] != null) throw ExtensionException("transform: not for DASH")
                if (manifest.length > MAX_MANIFEST) throw ExtensionException("audio-source: manifest over 1 MB")
                val mpd = runCatching { String(Base64.getMimeDecoder().decode(manifest)) }.getOrNull()
                if (mpd == null || !mpd.contains("<MPD")) {
                    throw ExtensionException("audio-source: manifest is not a base64 MPEG-DASH manifest")
                }
                extractMpdUrls(mpd).forEach { checkUrl("audio-source", it) }
                return base.copy(manifest = manifest)
            }
            val url = (o["url"] as? JsonPrimitive)?.contentOrNull ?: return null
            checkUrl("audio-source", url)
            return base.copy(url = url, transform = parseFileTransform(o["transform"]))
        }
    }
}

/**
 * What an `audio-source` extension is asked: the song, and `ahead` (true when the app asks before
 * the song plays, to have it ready: the answer is kept and played as given when the song comes).
 */
object AudioQuery {
    fun toJson(track: TrackInfo, ahead: Boolean): String {
        val o = ExtJson.encodeToJsonElement(TrackInfo.serializer(), track).jsonObject
        return JsonObject(o + ("ahead" to JsonPrimitive(ahead))).toString()
    }
}

/**
 * What a `download-source` extension is asked: the song, and the quality the user wants
 * ([QUALITIES]: `hi-res` = the best there is, `cd` = 16-bit lossless, `small` = a small lossy file).
 */
object DownloadQuery {
    val QUALITIES = listOf("hi-res", "cd", "small")

    fun toJson(track: TrackInfo, quality: String): String {
        require(quality in QUALITIES) { "quality $quality" }
        val o = ExtJson.encodeToJsonElement(TrackInfo.serializer(), track).jsonObject
        return JsonObject(o + ("quality" to JsonPrimitive(quality))).toString()
    }
}

/**
 * One file a `download-source` extension offers for a song. Either [url] (a file to fetch) or,
 * for `dash-flac`, [manifest] (an MPEG-DASH manifest, base64, of FLAC in fragmented MP4: the app
 * joins the segments into one FLAC file). Finding and matching the file is the extension's job;
 * the app only checks that it is real audio of the song's length.
 */
data class DownloadFile(
    val url: String?,
    val manifest: String?,
    val headers: Map<String, String>,
    /** One of [FORMATS]. */
    val format: String,
    val bitDepth: Int?,
    val sampleRate: Int?,
    /** Bytes, as the extension expects them (for the progress bar only). */
    val sizeHint: Long?,
    /** Shown in the Downloaded list ("where it came from"), 40 characters. */
    val provider: String?,
    /** The extension found this file by the song's ISRC (the exact recording). */
    val isrcMatched: Boolean,
    val transform: FileTransform? = null,
) {
    val lossless get() = format == "flac" || format == "dash-flac"

    companion object {
        val FORMATS = setOf("flac", "dash-flac", "m4a", "mp3")
        const val MAX_FILES = 10
        private const val MAX_MANIFEST = 1024 * 1024

        /**
         * `[file, ...]`, `{ files: [file, ...] }` or one `file`, each
         * `{ url | manifest, format, headers?, bitDepth?, sampleRate?, sizeHint?, provider?, isrcMatched? }`.
         * In the extension's order (best first); empty when it has nothing.
         */
        fun parseList(json: String): List<DownloadFile> {
            val root = runCatching { ExtJson.parseToJsonElement(json) }.getOrNull()
                ?: throw ExtensionException("download-source: not JSON")
            val items = when (root) {
                is JsonArray -> root
                is JsonObject -> (root["files"] as? JsonArray) ?: JsonArray(listOf(root))
                else -> throw ExtensionException("download-source: a list of files")
            }
            if (items.size > MAX_FILES) throw ExtensionException("download-source: more than $MAX_FILES files")
            return items.mapNotNull { e ->
                val o = e as? JsonObject ?: throw ExtensionException("download-source: each file is an object { url, format }")
                parse(o)
            }
        }

        private fun parse(o: JsonObject): DownloadFile? {
            fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            fun int(k: String) = (o[k] as? JsonPrimitive)?.longOrNull
            val format = str("format")?.lowercase() ?: throw ExtensionException("download-source: \"format\" (${FORMATS.joinToString()})")
            if (format !in FORMATS) throw ExtensionException("download-source: format \"$format\" unknown (${FORMATS.joinToString()})")
            val url = str("url")?.takeIf { it.isNotBlank() }
            val manifest = str("manifest")?.takeIf { it.isNotBlank() }
            if (format == "dash-flac") {
                if (manifest == null) throw ExtensionException("download-source: dash-flac needs \"manifest\" (base64)")
                if (manifest.length > MAX_MANIFEST) throw ExtensionException("download-source: manifest over 1 MB")
                val mpd = runCatching { String(Base64.getMimeDecoder().decode(manifest)) }.getOrNull()
                if (mpd != null && mpd.contains("<MPD")) {
                    extractMpdUrls(mpd).forEach { checkUrl("download-source", it) }
                }
            } else {
                url ?: return null
                checkUrl("download-source", url)
            }
            val transform = parseFileTransform(o["transform"])
            if (transform != null && format == "dash-flac") throw ExtensionException("transform: not for DASH")
            return DownloadFile(
                url = if (format == "dash-flac") null else url,
                manifest = if (format == "dash-flac") manifest else null,
                headers = headersOf(o["headers"]),
                format = format,
                bitDepth = int("bitDepth")?.toInt()?.takeIf { it in 8..32 },
                sampleRate = int("sampleRate")?.toInt()?.takeIf { it in 8_000..768_000 },
                sizeHint = int("sizeHint")?.takeIf { it > 0 },
                provider = str("provider")?.take(40)?.ifBlank { null },
                isrcMatched = (o["isrcMatched"] as? JsonPrimitive)?.booleanOrNull ?: false,
                transform = transform,
            )
        }
    }
}
