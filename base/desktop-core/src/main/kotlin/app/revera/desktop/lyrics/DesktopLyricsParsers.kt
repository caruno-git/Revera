/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyricWord
import app.revera.desktop.contracts.DesktopLyrics
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Base64
import java.util.Locale
import java.util.zip.InflaterInputStream

/**
 * Pure-JVM parsers for LRC (standard and enhanced word-synced `<mm:ss.xx>`), NetEase YRC,
 * KuGou KRC, LRCLIB JSON, LyricsPlus JSON, Genius HTML, and TTML (delegated to [DesktopTtmlParser]).
 */
object DesktopLyricsParsers {
    private const val MAX_KRC_BYTES = 1024 * 1024
    private val KRC_KEY = intArrayOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, 206, 210, 110, 105)

    private val WHITESPACE = Regex("\\s+")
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

    fun parseTtml(xml: String, trackKey: String = ""): DesktopLyrics? =
        DesktopTtmlParser.parse(xml, trackKey)

    fun parseLrc(lrc: String): List<DesktopLyricLine> {
        val out = ArrayList<DesktopLyricLine>()
        for (rawLine in lrc.lineSequence()) {
            val tags = LRC_TAG.findAll(rawLine).toList()
            if (tags.isEmpty()) continue
            val body = rawLine.substring(tags.last().range.last + 1).trim()
            val wordMatches = WORD_LRC_TAG.findAll(body).toList()
            for (tag in tags) {
                val startMs = parseTimestampMs(tag.groupValues[1], tag.groupValues[2], tag.groupValues[3])
                if (wordMatches.isNotEmpty()) {
                    val words = buildEnhancedWords(body, wordMatches)
                    val joined = words.joinToString("") { it.text }.replace(WHITESPACE, " ").trim()
                    val text = joined.ifEmpty { "♪" }
                    val endMs = words.lastOrNull()?.endMs
                    out.add(DesktopLyricLine(startMs = startMs, endMs = endMs, text = text, words = words))
                } else {
                    out.add(DesktopLyricLine(startMs = startMs, text = body.ifEmpty { "♪" }))
                }
            }
        }
        val sorted = out.sortedBy { it.startMs }
        return sorted.filterIndexed { i, line ->
            !(line.text == "♪" && i > 0 && sorted[i - 1].text == "♪")
        }
    }

    private fun buildEnhancedWords(body: String, matches: List<MatchResult>): List<DesktopLyricWord> {
        val out = ArrayList<DesktopLyricWord>(matches.size)
        for (i in matches.indices) {
            val current = matches[i]
            val startMs = parseTimestampMs(current.groupValues[1], current.groupValues[2], current.groupValues[3])
            val next = matches.getOrNull(i + 1)
            val endMs = next?.let { parseTimestampMs(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }
            val textEnd = next?.range?.first ?: body.length
            val text = body.substring(current.range.last + 1, textEnd)
            if (text.isNotEmpty()) {
                out.add(DesktopLyricWord(startMs = startMs, endMs = endMs, text = text))
            }
        }
        return out
    }

    private fun parseTimestampMs(minStr: String, secStr: String, fracStr: String): Long {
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

    fun parseYrc(yrc: String): List<DesktopLyricLine> = yrc.lineSequence().mapNotNull { row ->
        val head = YRC_LINE.find(row) ?: return@mapNotNull null
        val lineStart = head.groupValues[1].toLongOrNull() ?: return@mapNotNull null
        val lineDur = head.groupValues[2].toLongOrNull() ?: 0L
        val words = YRC_WORD.findAll(row, head.range.last + 1).mapNotNull { m ->
            val wordStart = m.groupValues[1].toLongOrNull() ?: return@mapNotNull null
            val wordDur = m.groupValues[2].toLongOrNull() ?: 0L
            val wordText = m.groupValues[3]
            if (wordText.isEmpty()) null else DesktopLyricWord(wordStart, wordStart + wordDur, wordText)
        }.toList()
        val text = words.joinToString("") { it.text }.replace(WHITESPACE, " ").trim()
        if (text.isEmpty() || text.contains(" : ")) {
            null
        } else {
            DesktopLyricLine(
                startMs = lineStart,
                endMs = if (lineDur > 0L) lineStart + lineDur else null,
                text = text,
                words = words,
            )
        }
    }.toList()

    fun parseKugou(content: String, trackKey: String = ""): DesktopLyrics? {
        val krc = runCatching {
            val raw = Base64.getMimeDecoder().decode(content)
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
                DesktopLyricWord(wStart, wStart + wDur, w.groupValues[3])
            }.toList()
            val text = words.joinToString("") { it.text }.trim()
            if (text.isEmpty() || text.contains('：')) {
                null
            } else {
                DesktopLyricLine(
                    startMs = start,
                    endMs = if (dur > 0L) start + dur else null,
                    text = text,
                    words = words,
                )
            }
        }.toList()
        if (lines.size < 3) return null
        return DesktopLyrics(
            trackKey = trackKey,
            provider = "Kugou",
            synced = true,
            wordSynced = lines.any { it.words.isNotEmpty() },
            lines = lines,
        )
    }

    fun parseLrclib(obj: JsonObject, trackKey: String = ""): DesktopLyrics? {
        val synced = str(obj["syncedLyrics"])?.takeIf { it.isNotBlank() }
        if (synced != null) {
            val lines = parseLrc(synced)
            if (lines.isNotEmpty()) {
                return DesktopLyrics(
                    trackKey = trackKey,
                    provider = "LRCLIB",
                    synced = true,
                    wordSynced = lines.any { it.words.isNotEmpty() },
                    lines = lines,
                )
            }
        }
        val plain = str(obj["plainLyrics"])?.takeIf { it.isNotBlank() } ?: return null
        val lines = plain.split("\n").map { DesktopLyricLine(0L, text = it) }
        return DesktopLyrics(
            trackKey = trackKey,
            provider = "LRCLIB",
            synced = false,
            wordSynced = false,
            lines = lines,
        )
    }

    fun parseLyricsPlus(obj: JsonObject, trackKey: String = ""): DesktopLyrics? {
        val meta = obj["metadata"] as? JsonObject
        val arr = obj["lyrics"] as? JsonArray ?: return null
        var translationLanguage: String? = null
        val lines = ArrayList<DesktopLyricLine>()
        for (item in arr) {
            val lineObj = item as? JsonObject ?: continue
            val syllables = (lineObj["syllabus"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            fun toWord(w: JsonObject): DesktopLyricWord {
                val start = long(w["time"]) ?: 0L
                val dur = long(w["duration"]) ?: 0L
                return DesktopLyricWord(start, start + dur, str(w["text"]).orEmpty())
            }
            var fgWords = syllables.filterNot { bool(it["isBackground"]) == true }.map(::toWord)
            var bgWords = syllables.filter { bool(it["isBackground"]) == true }.map(::toWord)
            if (fgWords.isEmpty() && bgWords.isNotEmpty()) {
                fgWords = bgWords
                bgWords = emptyList()
            }
            val text = if (fgWords.isNotEmpty()) {
                fgWords.joinToString("") { it.text }.trim()
            } else {
                str(lineObj["text"]).orEmpty().trim()
            }
            if (text.isEmpty()) continue
            val textKey = DesktopLyricsMatch.key(text)
            val trElem = lineObj["translation"]
            val translation = textOf(trElem)?.takeIf { DesktopLyricsMatch.key(it) != textKey }
            if (translation != null && translationLanguage == null) {
                translationLanguage = (trElem as? JsonObject)?.let { str(it["lang"]) }?.ifBlank { null }
            }
            val roman = textOf(lineObj["transliteration"])?.takeIf { DesktopLyricsMatch.key(it) != textKey }
            val elementObj = lineObj["element"] as? JsonObject
            val singer = elementObj?.let { str(it["singer"]) }
            val bgText = bgWords.takeIf { it.isNotEmpty() }
                ?.joinToString("") { it.text }
                ?.let(DesktopLyricsMatch::backingText)

            val startMs = long(lineObj["time"]) ?: 0L
            lines += DesktopLyricLine(
                startMs = startMs,
                endMs = long(lineObj["duration"])?.let { startMs + it },
                text = text,
                words = fgWords,
                translation = translation,
                romanization = roman,
                voice = DesktopLyricsMatch.voiceOf(singer),
                background = bgText,
            )
        }
        if (lines.isEmpty()) return null
        val lyricsType = str(obj["type"]).orEmpty()
        val hasTimestamps = lines.any { line ->
            line.startMs > 0L || (line.endMs != null && line.endMs > 0L) || line.words.any { it.startMs > 0L }
        }
        val synced = !lyricsType.equals("None", ignoreCase = true) &&
            !lyricsType.equals("Unsynced", ignoreCase = true) &&
            hasTimestamps
        val finalLines = if (synced) {
            lines
        } else {
            lines.map { it.copy(startMs = 0L, endMs = null, words = emptyList()) }
        }
        val source = meta?.let { str(it["source"]) }.orEmpty()
        val provider = if (source.contains("apple", ignoreCase = true)) "Apple Music · LyricsPlus" else "LyricsPlus"
        return DesktopLyrics(
            trackKey = trackKey,
            provider = provider,
            synced = synced,
            wordSynced = synced && finalLines.any { it.words.isNotEmpty() },
            lines = finalLines,
            language = meta?.let { str(it["language"]) }?.takeIf { it.isNotBlank() },
            translationLanguage = translationLanguage.takeIf { finalLines.any { l -> l.translation != null } },
        )
    }

    fun parseNetease(obj: JsonObject, includeWords: Boolean, trackKey: String = ""): DesktopLyrics? {
        val yrcText = (obj["yrc"] as? JsonObject)?.let { str(it["lyric"]) }.orEmpty()
        val lrcText = (obj["lrc"] as? JsonObject)?.let { str(it["lyric"]) }.orEmpty()
        val trText = (obj["tlyric"] as? JsonObject)?.let { str(it["lyric"]) }.orEmpty()
        val roText = (obj["romalrc"] as? JsonObject)?.let { str(it["lyric"]) }.orEmpty()

        val wordLines = if (includeWords && yrcText.isNotBlank()) parseYrc(yrcText) else emptyList()
        val baseLines = wordLines.ifEmpty { parseLrc(lrcText).filter { !it.text.contains(" : ") } }
        val merged = DesktopLyricsMatch.attachExtras(baseLines, parseLrc(trText), parseLrc(roText))
        if (merged.isEmpty()) return null
        val synced = merged.any { it.startMs > 0L }
        return DesktopLyrics(
            trackKey = trackKey,
            provider = "NetEase Cloud Music",
            synced = synced,
            wordSynced = synced && merged.any { it.words.isNotEmpty() },
            lines = merged,
            translationLanguage = if (merged.any { it.translation != null }) "zh" else null,
        )
    }

    fun parseGeniusHtml(html: String, trackKey: String = ""): DesktopLyrics? {
        val containers = GENIUS_CONTAINER.findAll(html).mapNotNull { m ->
            val start = m.range.last + 1
            val end = findClosingDiv(html, start)
            if (end >= 0) html.substring(start, end) else null
        }.toList()
        if (containers.isEmpty()) return null
        val plain = containers.joinToString("\n") { htmlToText(stripGeniusHeaders(it)) }.trim()
        val lines = plain.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !(it.startsWith('[') && it.endsWith(']')) }
            .map { DesktopLyricLine(0L, text = it) }
            .toList()
        if (lines.isEmpty()) return null
        return DesktopLyrics(
            trackKey = trackKey,
            provider = "Genius",
            synced = false,
            wordSynced = false,
            lines = lines,
        )
    }

    fun formatLrc(lyrics: DesktopLyrics): String {
        val sb = StringBuilder()
        for (line in lyrics.lines) {
            if (lyrics.synced) {
                sb.append('[').append(formatLrcClock(line.startMs)).append("] ")
                if (line.words.isNotEmpty()) {
                    for (word in line.words) {
                        sb.append('<').append(formatLrcClock(word.startMs)).append('>').append(word.text)
                    }
                    line.words.lastOrNull()?.endMs?.takeIf { it > 0L }?.let { end ->
                        sb.append('<').append(formatLrcClock(end)).append('>')
                    }
                } else {
                    sb.append(line.text)
                }
            } else {
                sb.append(line.text)
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    private fun formatLrcClock(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val minutes = clamped / 60_000L
        val seconds = (clamped % 60_000L) / 1_000L
        val centis = (clamped % 1_000L) / 10L
        return String.format(Locale.ROOT, "%02d:%02d.%02d", minutes, seconds, centis)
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

    private fun stripGeniusHeaders(fragment: String): String {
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

    private fun htmlToText(fragment: String): String {
        val withBreaks = HTML_BREAK.replace(fragment, "\n")
        val noTags = HTML_TAG.replace(withBreaks, "")
        return decodeHtmlEntities(noTags)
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

    private fun str(e: JsonElement?): String? = (e as? JsonPrimitive)?.contentOrNull

    private fun long(e: JsonElement?): Long? =
        (e as? JsonPrimitive)?.let { p -> p.longOrNull ?: p.contentOrNull?.toDoubleOrNull()?.toLong() }

    private fun bool(e: JsonElement?): Boolean? = (e as? JsonPrimitive)?.booleanOrNull

    private fun textOf(e: JsonElement?): String? = when (e) {
        is JsonPrimitive -> e.contentOrNull
        is JsonObject -> str(e["text"])
        else -> null
    }?.trim()?.ifEmpty { null }
}
