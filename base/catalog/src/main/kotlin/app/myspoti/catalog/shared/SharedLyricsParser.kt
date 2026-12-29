/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.catalog.shared

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.text.Normalizer
import java.util.Base64
import java.util.Locale
import java.util.zip.InflaterInputStream
import kotlin.math.abs

/** Pure-JVM word/syllable timing produced by [SharedLyricsParser]. */
data class ParsedLyricWord(
    val startMs: Long,
    val endMs: Long?,
    val text: String,
)

/** Pure-JVM lyric line produced by [SharedLyricsParser]. */
data class ParsedLyricLine(
    val startMs: Long,
    val endMs: Long? = null,
    val text: String,
    val words: List<ParsedLyricWord> = emptyList(),
    val translation: String? = null,
    val romanization: String? = null,
    val voice: Int? = null,
    val background: String? = null,
    val backgroundWords: List<ParsedLyricWord> = emptyList(),
)

/** Parsed TTML payload containing lines and optional resolved translation language. */
data class ParsedTtmlLyrics(
    val lines: List<ParsedLyricLine>,
    val translationLanguage: String?,
)

/**
 * Pure-JVM lyrics format parsers (TTML, LRC/enhanced LRC, NetEase YRC, KuGou KRC, Genius HTML
 * containers) and track-identity/text-matching helpers shared by Android `:app` and `:desktop-core`.
 *
 * Uses JDK standard [DocumentBuilderFactory] with XXE/DOCTYPE disabled so TTML parsing behaves
 * identically on Android API 26+ and Desktop JVM 17 without `android.util.Xml`.
 */
object SharedLyricsParser {
    private const val MAX_KRC_BYTES = 1024 * 1024
    private val KRC_KEY = intArrayOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, 206, 210, 110, 105)

    private val COMBINING_ACCENTS = Regex("[\\u0300-\\u036f]")
    private val NOT_WORD = Regex("[^\\p{L}\\p{N}\\p{M}]+")
    private val WHITESPACE = Regex("\\s+")
    private val FEAT_TAG = Regex("""\s*[(\[][^)\]]*(feat\.?|ft\.?|with )[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private val BRACKET_TAG = Regex(
        """\s*[(\[][^)\]]*(remaster|remastered|live|version|edit|mono|stereo|deluxe|bonus)[^)\]]*[)\]]""",
        RegexOption.IGNORE_CASE,
    )
    private val GENIUS_ASIDE = Regex("""\s*\([^)]*\)""")
    private val LAST_ASIDE = Regex("""\s*\([^)]*\)\s*$""")

    private val LRC_TAG = Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val WORD_LRC_TAG = Regex("""<(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?>""")
    private val YRC_LINE = Regex("""^\[(\d+),(\d+)]""")
    private val YRC_WORD = Regex("""\((\d+),(\d+),\d+\)([^(]*)""")
    private val KRC_LINE = Regex("""^\[(\d+),(\d+)](.*)$""")
    private val KRC_WORD = Regex("""<(\d+),(\d+),\d+>([^<]*)""")

    private val GENIUS_CONTAINER = Regex("""<div[^>]*data-lyrics-container="true"[^>]*>""", RegexOption.IGNORE_CASE)
    private val GENIUS_HEADER = Regex("""<div[^>]*data-exclude-from-selection="true"[^>]*>""", RegexOption.IGNORE_CASE)
    private val HTML_BREAK = Regex("""<\s*(?:br\s*/?|/\s*(?:p|div|li|h[1-6]))\s*>""", RegexOption.IGNORE_CASE)
    private val HTML_TAG = Regex("""<[^>]+>""")
    private val HTML_NUM_ENTITY = Regex("""&#(x?[0-9a-fA-F]+);""")

    // ── Text normalization & matching ──

    /** Lowercases [text] with [Locale.ROOT], strips combining accents, and folds non-decomposing Latin letters. */
    fun fold(text: String): String {
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD).replace(COMBINING_ACCENTS, "")
        val plain = Normalizer.normalize(decomposed, Normalizer.Form.NFC)
        return plain
            .lowercase(Locale.ROOT)
            .replace("ß", "ss")
            .replace("æ", "ae")
            .replace("œ", "oe")
            .replace("ø", "o")
            .replace("đ", "dj")
            .replace("ł", "l")
    }

    /** Folded letters and digits of [text] only. */
    fun matchKey(text: String): String = fold(text).filter { it.isLetterOrDigit() }

    private fun words(text: String): Set<String> =
        fold(text).split(NOT_WORD).filter { it.isNotEmpty() }.toSet()

    /** True when two artist names share the same folded key or the same unordered set of words. */
    fun sameArtist(first: String, second: String): Boolean {
        val firstKey = matchKey(first)
        return firstKey.isNotEmpty() && (firstKey == matchKey(second) || words(first) == words(second))
    }

    /** Strips trailing "- Remaster", featured-artist brackets, and edition tags from a track title. */
    fun cleanTitle(title: String): String =
        title.substringBefore(" - ").replace(FEAT_TAG, "").replace(BRACKET_TAG, "").trim()

    /** Conservative song identity match with a 3-second duration tolerance when both durations are known. */
    fun isPlausibleMatch(
        candTitle: String,
        candArtist: String,
        candDurationSec: Int,
        title: String,
        artist: String,
        durationSec: Int,
    ): Boolean {
        if (!sameArtist(candArtist, artist)) return false
        val candKey = matchKey(cleanTitle(candTitle))
        val targetKey = matchKey(title)
        if (candKey.isEmpty() || candKey != targetKey) return false
        return durationSec <= 0 || candDurationSec <= 0 || abs(candDurationSec - durationSec) <= 3
    }

    /** Word-timed catalog song match allowing co-artist lists, title prefix extension, and a 4-second tolerance. */
    fun sameSong(
        candTitle: String,
        candArtist: String,
        candDurationMs: Long,
        title: String,
        artist: String,
        durationMs: Long,
    ): Boolean {
        if (matchKey(artist).isEmpty()) return false
        val candidateArtists = candArtist.split(',', '&', '、', '/') + candArtist
        if (candidateArtists.none { sameArtist(it, artist) }) return false
        val targetKey = matchKey(title)
        val candKey = matchKey(cleanTitle(candTitle))
        if (targetKey.isEmpty() || !(candKey == targetKey || candKey.startsWith(targetKey) || targetKey.startsWith(candKey))) {
            return false
        }
        return durationMs <= 0L || candDurationMs <= 0L || abs(candDurationMs - durationMs) <= 4_000L
    }

    /** Genius search candidate match stripping bracketed featured artists and trailing romanized title asides. */
    fun geniusMatch(
        candTitle: String,
        artistNames: String,
        primaryArtist: String,
        title: String,
        artist: String,
    ): Boolean {
        if (matchKey(artist).isEmpty()) return false
        val cleanedNames = artistNames.replace(GENIUS_ASIDE, "")
        val artists = cleanedNames.split(',', '&', '/') + cleanedNames + primaryArtist.replace(GENIUS_ASIDE, "")
        if (artists.none { it.isNotBlank() && sameArtist(it.trim(), artist) }) return false
        fun bare(raw: String): String {
            val cleaned = cleanTitle(raw)
            return matchKey(cleaned.replace(LAST_ASIDE, "")).ifEmpty { matchKey(cleaned) }
        }
        val candBare = bare(candTitle)
        val targetBare = bare(title)
        return candBare.isNotEmpty() && candBare == targetBare
    }

    /** Parses Apple/TTML singer agent ids ("v1" -> 1, "v2" -> 2, "v1000" -> 0 for group). */
    fun voiceOf(agent: String?): Int? =
        agent?.trim()?.removePrefix("v")?.toIntOrNull()?.takeIf { it >= 0 }?.let { if (it >= 1000) 0 else it }

    /** Normalizes backing vocal text by collapsing whitespace and unwrapping surrounding parentheses. */
    fun backingText(text: String): String? =
        text.replace(WHITESPACE, " ").trim().removeSurrounding("(", ")").trim().ifEmpty { null }

    /** Parses TTML clock expressions ("11.859", "11.859s", "1:02.345", "00:01:02.345") to ms, or -1 if invalid. */
    fun parseClockMs(raw: String?): Long {
        if (raw.isNullOrBlank()) return -1L
        val parts = raw.trim().removeSuffix("s").split(':')
        var seconds = 0.0
        for (part in parts) {
            val parsed = part.toDoubleOrNull() ?: return -1L
            seconds = seconds * 60.0 + parsed
        }
        return (seconds * 1000.0).toLong()
    }

    // ── TTML ──

    /**
     * Parses Apple Music / AMLL / BetterLyrics / lrc.red TTML XML into [ParsedTtmlLyrics].
     * Delegates to [SharedTtmlParser] so XML parsing behaves identically on Android and Desktop.
     */
    fun parseTtml(xml: String): ParsedTtmlLyrics? = SharedTtmlParser.parse(xml)

    // ── LRC, YRC, KRC & Genius HTML ──

    /** Parses LRC timestamp components (`mm`, `ss`, optional 1-3 digit fractional part) into milliseconds. */
    fun parseLrcTimestampMs(minStr: String, secStr: String, fracStr: String): Long {
        val minutes = minStr.toLongOrNull() ?: 0L
        val seconds = secStr.toLongOrNull() ?: 0L
        val fracMs = when (fracStr.length) {
            0 -> 0L
            1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
            2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
            else -> fracStr.take(3).toLongOrNull() ?: 0L
        }
        return minutes * 60_000L + seconds * 1_000L + fracMs
    }

    /** Formats a millisecond offset as an LRC clock string (`mm:ss.cc`). */
    fun formatLrcClock(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val minutes = clamped / 60_000L
        val seconds = (clamped % 60_000L) / 1_000L
        val centis = (clamped % 1_000L) / 10L
        return String.format(Locale.ROOT, "%02d:%02d.%02d", minutes, seconds, centis)
    }

    /**
     * Parses standard LRC (`[mm:ss.xx] text`) and optionally enhanced word-timed LRC (`<mm:ss.xx>`).
     * Collapses consecutive empty instrumental lines into a single `"♪"`.
     */
    fun parseLrc(lrc: String, parseEnhancedWords: Boolean = false): List<ParsedLyricLine> {
        val out = ArrayList<ParsedLyricLine>()
        for (rawLine in lrc.lineSequence()) {
            val tags = LRC_TAG.findAll(rawLine).toList()
            if (tags.isEmpty()) continue
            val body = rawLine.substring(tags.last().range.last + 1).trim()
            val wordMatches = if (parseEnhancedWords) WORD_LRC_TAG.findAll(body).toList() else emptyList()
            for (tag in tags) {
                val startMs = parseLrcTimestampMs(tag.groupValues[1], tag.groupValues[2], tag.groupValues[3])
                if (wordMatches.isNotEmpty()) {
                    val words = buildEnhancedLrcWords(body, wordMatches)
                    val joined = words.joinToString("") { it.text }.replace(WHITESPACE, " ").trim()
                    out.add(
                        ParsedLyricLine(
                            startMs = startMs,
                            endMs = words.lastOrNull()?.endMs,
                            text = joined.ifEmpty { "♪" },
                            words = words,
                        ),
                    )
                } else {
                    out.add(ParsedLyricLine(startMs = startMs, text = body.ifEmpty { "♪" }))
                }
            }
        }
        val sorted = out.sortedBy { it.startMs }
        return sorted.filterIndexed { i, line ->
            !(line.text == "♪" && i > 0 && sorted[i - 1].text == "♪")
        }
    }

    private fun buildEnhancedLrcWords(body: String, matches: List<MatchResult>): List<ParsedLyricWord> {
        val out = ArrayList<ParsedLyricWord>(matches.size)
        for (i in matches.indices) {
            val current = matches[i]
            val startMs = parseLrcTimestampMs(current.groupValues[1], current.groupValues[2], current.groupValues[3])
            val next = matches.getOrNull(i + 1)
            val endMs = next?.let { parseLrcTimestampMs(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }
            val textEnd = next?.range?.first ?: body.length
            val text = body.substring(current.range.last + 1, textEnd)
            if (text.isNotEmpty()) {
                out.add(ParsedLyricWord(startMs = startMs, endMs = endMs, text = text))
            }
        }
        return out
    }

    /** Parses NetEase word-timed YRC rows while skipping JSON credit rows and `" : "` metadata lines. */
    fun parseYrc(yrc: String): List<ParsedLyricLine> = yrc.lineSequence().mapNotNull { row ->
        val head = YRC_LINE.find(row) ?: return@mapNotNull null
        val lineStart = head.groupValues[1].toLongOrNull() ?: return@mapNotNull null
        val lineDur = head.groupValues[2].toLongOrNull() ?: 0L
        val words = YRC_WORD.findAll(row, head.range.last + 1).mapNotNull { m ->
            val wordStart = m.groupValues[1].toLongOrNull() ?: return@mapNotNull null
            val wordDur = m.groupValues[2].toLongOrNull() ?: 0L
            val wordText = m.groupValues[3]
            if (wordText.isEmpty()) null else ParsedLyricWord(wordStart, wordStart + wordDur, wordText)
        }.toList()
        val text = words.joinToString("") { it.text }.replace(WHITESPACE, " ").trim()
        if (text.isEmpty() || text.contains(" : ")) {
            null
        } else {
            ParsedLyricLine(
                startMs = lineStart,
                endMs = if (lineDur > 0L) lineStart + lineDur else null,
                text = text,
                words = words,
            )
        }
    }.toList()

    /** Decodes and parses a Base64-encoded XOR+zlib KuGou KRC payload; returns null if invalid or under 3 lines. */
    fun parseKrc(base64Content: String): List<ParsedLyricLine>? {
        val krc = runCatching {
            val raw = Base64.getMimeDecoder().decode(base64Content)
            if (raw.size <= 4) return null
            val xored = ByteArray(raw.size - 4) { i ->
                (raw[i + 4].toInt() xor KRC_KEY[i % KRC_KEY.size]).toByte()
            }
            InflaterInputStream(xored.inputStream()).use { readBounded(it, MAX_KRC_BYTES) }.decodeToString()
        }.getOrNull() ?: return null

        val lines = krc.lineSequence().mapNotNull { raw ->
            val m = KRC_LINE.find(raw.trim()) ?: return@mapNotNull null
            val start = m.groupValues[1].toLongOrNull() ?: return@mapNotNull null
            val dur = m.groupValues[2].toLongOrNull() ?: 0L
            val words = KRC_WORD.findAll(m.groupValues[3]).mapNotNull { w ->
                val offset = w.groupValues[1].toLongOrNull() ?: return@mapNotNull null
                val wDur = w.groupValues[2].toLongOrNull() ?: 0L
                val wStart = start + offset
                ParsedLyricWord(wStart, wStart + wDur, w.groupValues[3])
            }.toList()
            val text = words.joinToString("") { it.text }.trim()
            if (text.isEmpty() || text.contains('：')) {
                null
            } else {
                ParsedLyricLine(
                    startMs = start,
                    endMs = if (dur > 0L) start + dur else null,
                    text = text,
                    words = words,
                )
            }
        }.toList()
        return lines.takeIf { it.size >= 3 }
    }

    /** Extracts the raw inner HTML of every balanced `<div data-lyrics-container="true">` block. */
    fun extractGeniusContainers(html: String): List<String> =
        GENIUS_CONTAINER.findAll(html).mapNotNull { m ->
            val start = m.range.last + 1
            val end = findClosingDiv(html, start)
            if (end >= 0) html.substring(start, end) else null
        }.toList()

    /** Removes Genius's `<div data-exclude-from-selection="true">` header blocks (nested divs balanced). */
    fun withoutGeniusHeader(fragment: String): String {
        var out = fragment
        while (true) {
            val match = GENIUS_HEADER.find(out) ?: return out
            val end = findClosingDiv(out, match.range.last + 1)
            if (end < 0) return out
            val close = out.indexOf('>', end)
            if (close < 0) return out
            out = out.removeRange(match.range.first, close + 1)
        }
    }

    /** Converts an HTML lyrics fragment into plain text with break tags and HTML entities decoded. */
    fun htmlToPlainText(fragment: String): String {
        val withBreaks = HTML_BREAK.replace(fragment, "\n")
        val noTags = HTML_TAG.replace(withBreaks, "")
        return decodeHtmlEntities(noTags)
    }

    private fun findClosingDiv(html: String, from: Int): Int {
        var depth = 1
        var i = from
        while (i < html.length) {
            when {
                html.startsWith("<div", i, ignoreCase = true) -> depth++
                html.startsWith("</div", i, ignoreCase = true) -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return -1
    }

    private fun decodeHtmlEntities(text: String): String {
        val decodedNumeric = HTML_NUM_ENTITY.replace(text) { m ->
            val raw = m.groupValues[1]
            val codePoint = if (raw.startsWith("x", ignoreCase = true)) {
                raw.substring(1).toIntOrNull(16)
            } else {
                raw.toIntOrNull(10)
            }
            if (codePoint != null && Character.isValidCodePoint(codePoint)) {
                String(Character.toChars(codePoint))
            } else {
                m.value
            }
        }
        return decodedNumeric
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
    }

    private fun readBounded(stream: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw IOException("Compressed lyrics exceeded $maxBytes bytes")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
