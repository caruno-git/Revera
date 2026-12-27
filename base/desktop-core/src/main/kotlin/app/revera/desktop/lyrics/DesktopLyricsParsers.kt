/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.myspoti.catalog.shared.ParsedLyricLine
import app.myspoti.catalog.shared.SharedLyricsParser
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

/**
 * Pure-JVM parsers for LRC (standard and enhanced word-synced `<mm:ss.xx>`), NetEase YRC,
 * KuGou KRC, LRCLIB JSON, LyricsPlus JSON, Genius HTML, and TTML (delegated to [SharedLyricsParser]
 * and [DesktopTtmlParser]).
 */
object DesktopLyricsParsers {

    fun parseTtml(xml: String, trackKey: String = ""): DesktopLyrics? =
        DesktopTtmlParser.parse(xml, trackKey)

    fun parseLrc(lrc: String): List<DesktopLyricLine> =
        SharedLyricsParser.parseLrc(lrc, parseEnhancedWords = true).map(::toDesktopLine)

    fun parseYrc(yrc: String): List<DesktopLyricLine> =
        SharedLyricsParser.parseYrc(yrc).map(::toDesktopLine)

    fun parseKugou(content: String, trackKey: String = ""): DesktopLyrics? {
        val lines = SharedLyricsParser.parseKrc(content)?.map(::toDesktopLine) ?: return null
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
        val containers = SharedLyricsParser.extractGeniusContainers(html)
        if (containers.isEmpty()) return null
        val plain = containers.joinToString("\n") {
            SharedLyricsParser.htmlToPlainText(SharedLyricsParser.withoutGeniusHeader(it))
        }.trim()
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
                sb.append('[').append(SharedLyricsParser.formatLrcClock(line.startMs)).append("] ")
                if (line.words.isNotEmpty()) {
                    for (word in line.words) {
                        sb.append('<').append(SharedLyricsParser.formatLrcClock(word.startMs)).append('>').append(word.text)
                    }
                    line.words.lastOrNull()?.endMs?.takeIf { it > 0L }?.let { end ->
                        sb.append('<').append(SharedLyricsParser.formatLrcClock(end)).append('>')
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

    private fun toDesktopLine(line: ParsedLyricLine): DesktopLyricLine = DesktopLyricLine(
        startMs = line.startMs,
        endMs = line.endMs,
        text = line.text,
        words = line.words.map { w -> DesktopLyricWord(w.startMs, w.endMs, w.text) },
        translation = line.translation,
        romanization = line.romanization,
        voice = line.voice,
        background = line.background,
    )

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
