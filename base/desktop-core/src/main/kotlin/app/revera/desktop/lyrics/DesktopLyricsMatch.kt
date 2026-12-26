/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyricWord
import app.revera.desktop.contracts.DesktopLyrics
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Pure-JVM lyrics text normalization, song-matching, and extra-layer (translation, romanization,
 * backing vocal, duet voice) alignment helpers.
 */
object DesktopLyricsMatch {
    private const val ATTACH_TOLERANCE_MS = 500L
    private const val ALIGN_TOLERANCE_MS = 1_500L
    private const val MAX_ALIGN_SHIFT_MS = 20_000L

    private val COMBINING_ACCENTS = Regex("[\\u0300-\\u036f]")
    private val NOT_WORD = Regex("[^\\p{L}\\p{N}\\p{M}]+")
    private val FEAT_TAG = Regex("""\s*[(\[][^)\]]*(feat\.?|ft\.?|with )[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private val BRACKET_TAG = Regex(
        """\s*[(\[][^)\]]*(remaster|remastered|live|version|edit|mono|stereo|deluxe|bonus)[^)\]]*[)\]]""",
        RegexOption.IGNORE_CASE,
    )
    private val GENIUS_ASIDE = Regex("""\s*\([^)]*\)""")
    private val LAST_ASIDE = Regex("""\s*\([^)]*\)\s*$""")
    private val PAREN_ASIDE = Regex("""\s*\([^()]*\)""")
    private val WHITESPACE = Regex("\\s+")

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

    fun key(text: String): String = fold(text).filter { it.isLetterOrDigit() }

    private fun words(text: String): Set<String> =
        fold(text).split(NOT_WORD).filter { it.isNotEmpty() }.toSet()

    fun sameArtist(first: String, second: String): Boolean {
        val firstKey = key(first)
        return firstKey.isNotEmpty() && (firstKey == key(second) || words(first) == words(second))
    }

    fun cleanTitle(title: String): String =
        title.substringBefore(" - ").replace(FEAT_TAG, "").replace(BRACKET_TAG, "").trim()

    fun isPlausibleMatch(
        candTitle: String,
        candArtist: String,
        candDurationSec: Int,
        title: String,
        artist: String,
        durationSec: Int,
    ): Boolean {
        if (!sameArtist(candArtist, artist)) return false
        val candKey = key(cleanTitle(candTitle))
        val targetKey = key(title)
        if (candKey.isEmpty() || candKey != targetKey) return false
        return durationSec <= 0 || candDurationSec <= 0 || abs(candDurationSec - durationSec) <= 3
    }

    fun sameSong(
        candTitle: String,
        candArtist: String,
        candDurationMs: Long,
        title: String,
        artist: String,
        durationMs: Long,
    ): Boolean {
        if (key(artist).isEmpty()) return false
        val candidateArtists = candArtist.split(',', '&', '、', '/') + candArtist
        if (candidateArtists.none { sameArtist(it, artist) }) return false
        val targetKey = key(title)
        val candKey = key(cleanTitle(candTitle))
        if (targetKey.isEmpty() || !(candKey == targetKey || candKey.startsWith(targetKey) || targetKey.startsWith(candKey))) {
            return false
        }
        return durationMs <= 0L || candDurationMs <= 0L || abs(candDurationMs - durationMs) <= 4_000L
    }

    fun geniusMatch(
        candTitle: String,
        artistNames: String,
        primaryArtist: String,
        title: String,
        artist: String,
    ): Boolean {
        if (key(artist).isEmpty()) return false
        val cleanedNames = artistNames.replace(GENIUS_ASIDE, "")
        val artists = cleanedNames.split(',', '&', '/') + cleanedNames + primaryArtist.replace(GENIUS_ASIDE, "")
        if (artists.none { it.isNotBlank() && sameArtist(it.trim(), artist) }) return false
        fun bare(raw: String): String {
            val cleaned = cleanTitle(raw)
            return key(cleaned.replace(LAST_ASIDE, "")).ifEmpty { key(cleaned) }
        }
        val candBare = bare(candTitle)
        val targetBare = bare(title)
        return candBare.isNotEmpty() && candBare == targetBare
    }

    fun voiceOf(agent: String?): Int? =
        agent?.trim()?.removePrefix("v")?.toIntOrNull()?.takeIf { it >= 0 }?.let { if (it >= 1000) 0 else it }

    fun backingText(text: String): String? =
        text.replace(WHITESPACE, " ").trim().removeSurrounding("(", ")").trim().ifEmpty { null }

    /** Parses TTML clock strings ("11.859", "11.859s", "1:02.345", "00:01:02.345") into milliseconds, or -1 if invalid. */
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

    fun attachExtras(
        lines: List<DesktopLyricLine>,
        translations: List<DesktopLyricLine>,
        romanizations: List<DesktopLyricLine>,
    ): List<DesktopLyricLine> {
        if (translations.isEmpty() && romanizations.isEmpty()) return lines
        fun nearest(from: List<DesktopLyricLine>, targetMs: Long): String? =
            from.minByOrNull { abs(it.startMs - targetMs) }
                ?.takeIf { abs(it.startMs - targetMs) <= ATTACH_TOLERANCE_MS }
                ?.text
                ?.trim()
                ?.takeIf { it.isNotEmpty() && it != "♪" && it != "//" }

        return lines.map { line ->
            if (line.text == "♪") {
                line
            } else {
                line.copy(
                    translation = nearest(translations, line.startMs) ?: line.translation,
                    romanization = nearest(romanizations, line.startMs) ?: line.romanization,
                )
            }
        }
    }

    fun hasBackingVocals(lyrics: DesktopLyrics): Boolean =
        lyrics.lines.any { !it.background.isNullOrBlank() }

    fun hasDuetVoices(lyrics: DesktopLyrics): Boolean =
        lyrics.lines.mapNotNull { it.voice }.distinct().size >= 2

    fun carryExtras(target: DesktopLyrics, source: DesktopLyrics?): DesktopLyrics {
        if (source == null || target.lines.isEmpty() || source.lines.isEmpty()) return target
        val wantsTranslation = target.lines.none { it.translation != null } && source.lines.any { it.translation != null }
        val wantsRomanization = target.lines.none { it.romanization != null } && source.lines.any { it.romanization != null }
        val wantsBacks = !hasBackingVocals(target) && hasBackingVocals(source)
        val wantsVoices = target.lines.all { it.voice == null } && hasDuetVoices(source)
        if (!wantsTranslation && !wantsRomanization && !wantsBacks && !wantsVoices) return target

        val pairs = pairLines(target, source)
        var out = target
        if (wantsTranslation || wantsRomanization) {
            out = carryTextExtras(out, source, pairs, wantsTranslation, wantsRomanization)
        }
        if (pairs.count { it != null } * 3 < target.lines.size) return out
        if (wantsBacks) {
            out = carryBackingVocals(out, pairs)
        }
        if (wantsVoices) {
            out = out.copy(
                lines = out.lines.mapIndexed { idx, line ->
                    pairs[idx]?.voice?.let { line.copy(voice = it) } ?: line
                },
            )
        }
        return out
    }

    /** Shifts word-synced timings to match a reference synced recording when at least 3 unique lines agree. */
    fun alignToReference(words: DesktopLyrics, reference: DesktopLyrics?): DesktopLyrics? {
        if (reference == null || !reference.synced) return words
        fun uniqueKeys(lines: List<DesktopLyricLine>): Set<String> =
            lines.map { key(it.text) }.filter { it.length >= 6 }.groupingBy { it }.eachCount().filterValues { it == 1 }.keys

        val refLines = reference.lines.filter { it.startMs > 0L && key(it.text).length >= 6 }
        val shared = uniqueKeys(refLines) intersect uniqueKeys(words.lines)
        val refByKey = refLines.associateBy { key(it.text) }
        val gaps = words.lines.mapNotNull { line ->
            val lineKey = key(line.text)
            if (lineKey !in shared) null else refByKey[lineKey]?.let { it.startMs - line.startMs }
        }
        if (gaps.size < 3) return if (gaps.isEmpty()) words else null
        val shift = gaps.sorted()[gaps.size / 2]
        val agreeing = gaps.count { abs(it - shift) <= ALIGN_TOLERANCE_MS }
        if (agreeing < maxOf(3, (gaps.size * 0.6).toInt()) || abs(shift) > MAX_ALIGN_SHIFT_MS) return null
        if (abs(shift) < 60L) return words
        return words.copy(
            lines = words.lines.map { line ->
                line.copy(
                    startMs = (line.startMs + shift).coerceAtLeast(0L),
                    endMs = line.endMs?.let { (it + shift).coerceAtLeast(0L) },
                    words = line.words.map { w ->
                        w.copy(
                            startMs = (w.startMs + shift).coerceAtLeast(0L),
                            endMs = w.endMs?.let { if (it > 0L) (it + shift).coerceAtLeast(0L) else 0L },
                        )
                    },
                )
            },
        )
    }

    private fun pairLines(target: DesktopLyrics, source: DesktopLyrics): List<DesktopLyricLine?> {
        val byText = HashMap<String, MutableList<DesktopLyricLine>>()
        for (line in source.lines) {
            val lineKey = key(line.text)
            if (lineKey.isNotEmpty()) {
                byText.getOrPut(lineKey) { ArrayList() }.add(line)
            }
        }
        val seen = HashMap<String, Int>()
        return target.lines.map { line ->
            val matchedKey = key(line.text).takeIf { it in byText }
                ?: key(line.text.replace(PAREN_ASIDE, "")).takeIf { it in byText }
                ?: return@map null
            val occurrence = (seen[matchedKey] ?: 0)
            seen[matchedKey] = occurrence + 1
            val bucket = byText[matchedKey] ?: return@map null
            bucket.getOrNull(occurrence) ?: bucket.lastOrNull()
        }
    }

    private fun carryTextExtras(
        target: DesktopLyrics,
        source: DesktopLyrics,
        pairs: List<DesktopLyricLine?>,
        translate: Boolean,
        romanize: Boolean,
    ): DesktopLyrics {
        var hits = 0
        val updated = target.lines.mapIndexed { idx, line ->
            val match = pairs[idx]?.takeIf {
                (translate && it.translation != null) || (romanize && it.romanization != null)
            }
            if (match == null) {
                line
            } else {
                hits++
                line.copy(
                    translation = if (translate) match.translation else line.translation,
                    romanization = if (romanize) match.romanization else line.romanization,
                )
            }
        }
        if (hits * 3 < target.lines.size) return target
        val trLang = if (translate && updated.any { it.translation != null }) {
            source.translationLanguage
        } else {
            target.translationLanguage
        }
        return target.copy(lines = updated, translationLanguage = trLang)
    }

    private fun carryBackingVocals(target: DesktopLyrics, pairs: List<DesktopLyricLine?>): DesktopLyrics {
        var changed = false
        val updated = target.lines.mapIndexed { idx, line ->
            val match = pairs[idx]?.takeIf { !it.background.isNullOrBlank() } ?: return@mapIndexed line
            val sungInBrackets = PAREN_ASIDE.findAll(line.text).joinToString("") { it.value }
            if (sungInBrackets.isNotEmpty() && key(sungInBrackets) != key(match.background.orEmpty())) {
                return@mapIndexed line
            }
            changed = true
            val strippedText = if (sungInBrackets.isEmpty()) {
                line.text
            } else {
                line.text.replace(PAREN_ASIDE, "").replace(WHITESPACE, " ").trim()
            }
            val strippedWords = if (sungInBrackets.isEmpty() || line.words.isEmpty()) {
                line.words
            } else {
                outsideBrackets(line.words).ifEmpty { line.words }
            }
            line.copy(text = strippedText, words = strippedWords, background = match.background)
        }
        return if (changed) target.copy(lines = updated) else target
    }

    private fun outsideBrackets(words: List<DesktopLyricWord>): List<DesktopLyricWord> {
        val out = ArrayList<DesktopLyricWord>()
        var depth = 0
        for (word in words) {
            val before = depth
            depth = (depth + word.text.count { it == '(' } - word.text.count { it == ')' }).coerceAtLeast(0)
            val kept = when {
                before == 0 && '(' !in word.text -> word.text
                before == 0 -> word.text.substringBefore('(')
                depth == 0 -> word.text.substringAfterLast(')')
                else -> ""
            }
            if (kept.isNotBlank()) {
                out += word.copy(text = kept)
            }
        }
        return out
    }
}
