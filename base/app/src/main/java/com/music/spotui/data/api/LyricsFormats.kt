package com.music.spotui.data.api

import android.util.Log
import android.util.Xml
import androidx.core.text.HtmlCompat
import app.myspoti.catalog.shared.SharedLyricsParser
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.LyricWord
import com.music.spotui.data.entity.Lyrics
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import kotlin.math.abs

/**
 * Pure lyrics parsing, formatting, track-identity matching, and word-timing alignment helpers
 * shared across [LyricsApi], [LyricsResolver], and [LyricsCodec].
 *
 * Delegates pure-JVM format parsing and matching rules to [SharedLyricsParser].
 */
internal object LyricsFormats {
    private const val TAG = "LyricsApi"

    /** How far a paired line may sit from the usual gap and still agree with it. */
    private const val ALIGN_TOLERANCE_MS = 1_500L

    /** The most two recordings' intros are taken to differ by; more is another cut or a wrong pairing. */
    private const val MAX_ALIGN_SHIFT_MS = 20_000L

    // ── Alignment ──

    /**
     * Word timings come from another recording's catalogue (Apple Music, Kugou): its intro can be
     * a little longer or shorter than Spotify's (reported: "mal synchro"). When Spotify times the
     * same lines, the words are moved by the usual gap between the two (the median of the lines
     * found in both, in order), so they follow Spotify's own audio.
     *
     * Only lines that appear once on each side are paired: a chorus sung five times paired its
     * first copy with a later one (God's Plan was moved by 74 s on three such lines). The gaps
     * must agree and stay within an intro's length; otherwise the words are not trusted (null)
     * and Spotify's own lines are shown.
     */
    fun alignTo(words: Lyrics, spotify: Lyrics?): Lyrics? {
        if (spotify == null || !spotify.synced) return words
        fun uniqueKeys(lines: List<LyricLine>) =
            lines.map { matchKey(it.text) }.filter { it.length >= 6 }.groupingBy { it }.eachCount()
                .filterValues { it == 1 }.keys
        val theirs = spotify.lines.filter { it.timeMs > 0 && matchKey(it.text).length >= 6 }
        val shared = uniqueKeys(theirs) intersect uniqueKeys(words.lines)
        val theirAt = theirs.associateBy { matchKey(it.text) }
        val gaps = words.lines.mapNotNull { l ->
            theirAt[matchKey(l.text)]?.takeIf { matchKey(l.text) in shared }?.let { it.timeMs - l.timeMs }
        }
        if (gaps.size < 3) {
            if (gaps.isEmpty()) return words
            Log.d(TAG, "${words.provider}: only ${gaps.size} lines to compare with Spotify's timing, Spotify's lines kept")
            return null
        }
        val shift = gaps.sorted()[gaps.size / 2]
        val agreeing = gaps.count { abs(it - shift) <= ALIGN_TOLERANCE_MS }
        if (agreeing < maxOf(3, (gaps.size * 0.6).toInt()) || abs(shift) > MAX_ALIGN_SHIFT_MS) {
            Log.d(TAG, "${words.provider}: timing off Spotify's by $shift ms, $agreeing of ${gaps.size} lines agree: Spotify's lines kept")
            return null
        }
        if (abs(shift) < 60) return words
        Log.d(TAG, "${words.provider}: moved by $shift ms to Spotify's timing ($agreeing of ${gaps.size} lines)")
        return words.copy(
            lines = words.lines.map { l ->
                l.copy(
                    timeMs = (l.timeMs + shift).coerceAtLeast(0),
                    words = l.words?.map { w ->
                        w.copy(
                            startMs = (w.startMs + shift).coerceAtLeast(0),
                            endMs = if (w.endMs > 0) (w.endMs + shift).coerceAtLeast(0) else 0,
                        )
                    },
                )
            },
        )
    }

    // ── NetEase YRC ──

    /**
     * NetEase's word-timed lyrics (YRC): a line per row, `[start,length]` in ms then each word as
     * `(start,length,0)text`. Rows of credits are JSON objects (`{"t":...}`) and are left out, as are
     * the "作词 : ..." credit lines.
     */
    fun parseYrc(yrc: String): List<LyricLine> = SharedLyricsParser.parseYrc(yrc).map { line ->
        LyricLine(
            timeMs = line.startMs,
            text = line.text,
            words = line.words.map { w -> LyricWord(w.startMs, w.endMs ?: 0L, w.text) },
        )
    }

    // ── Genius HTML & matching ──

    /**
     * A Genius hit is the song: one of its artists is ours and its title is ours, either without
     * what Genius adds in brackets ("Kendrick Lamar (Ft. Rihanna)", "IU (아이유)", a romanized title
     * "夜に駆ける (Yoru Ni Kakeru)") or co-artists ("Stromae & Pomme"). The titles must still be the
     * same ("Hello Again" is not "Hello"): Genius gives no length to tell two songs apart.
     */
    fun geniusMatch(
        candTitle: String,
        artistNames: String,
        primaryArtist: String,
        title: String,
        artist: String,
    ): Boolean = SharedLyricsParser.geniusMatch(candTitle, artistNames, primaryArtist, title, artist)

    /** [part] without Genius's header blocks. */
    fun withoutGeniusHeader(part: String): String = SharedLyricsParser.withoutGeniusHeader(part)

    /** The lyrics containers of a Genius song page, as plain text (nested divs balanced). */
    fun geniusText(html: String): String? {
        val parts = SharedLyricsParser.extractGeniusContainers(html)
        if (parts.isEmpty()) return null
        return parts.joinToString("\n") { part ->
            HtmlCompat.fromHtml(SharedLyricsParser.withoutGeniusHeader(part), HtmlCompat.FROM_HTML_MODE_LEGACY).toString()
        }.trim().takeIf { it.isNotEmpty() }
    }

    // ── LRCLIB & LyricsPlus ──

    fun parseLrclib(o: JSONObject): Lyrics? {
        val synced = o.optString("syncedLyrics").takeIf { it.isNotBlank() && !o.isNull("syncedLyrics") }
        if (synced != null) {
            val lines = parseLrc(synced)
            if (lines.isNotEmpty()) return Lyrics(lines, synced = true, provider = "LRCLIB")
        }
        val plain = o.optString("plainLyrics").takeIf { it.isNotBlank() && !o.isNull("plainLyrics") } ?: return null
        return Lyrics(plain.split("\n").map { LyricLine(0L, it) }, synced = false, provider = "LRCLIB")
    }

    /**
     * LyricsPlus's answer as lyrics. A line's backing vocals (`isBackground` syllables) are kept
     * apart from its words, `element.singer` ("v1", "v2") says who sings, and `translation` /
     * `transliteration` (a text, or an object with a `text`) are taken when a line has them.
     */
    fun lyricsPlusLines(o: JSONObject): Lyrics? {
        val meta = o.optJSONObject("metadata")
        val arr = o.optJSONArray("lyrics") ?: return null
        var translationLanguage: String? = null
        val lines = ArrayList<LyricLine>()
        for (i in 0 until arr.length()) {
            val l = arr.optJSONObject(i) ?: continue
            val syl = l.optJSONArray("syllabus")
            val all = syl?.let { s -> (0 until s.length()).mapNotNull { j -> s.optJSONObject(j) } }.orEmpty()
            fun word(w: JSONObject): LyricWord {
                val t = w.optLong("time")
                return LyricWord(t, t + w.optLong("duration"), w.optString("text"))
            }
            var words = all.filterNot { it.optBoolean("isBackground") }.map(::word).takeIf { it.isNotEmpty() }
            var back = all.filter { it.optBoolean("isBackground") }.map(::word).takeIf { it.isNotEmpty() }
            // A line of backing vocals only is a line of its own.
            if (words == null && back != null) {
                words = back
                back = null
            }
            val text = words?.joinToString("") { it.text }?.trim() ?: l.optString("text").trim()
            if (text.isEmpty()) continue
            val tr = l.opt("translation")
            val translation = textOf(tr)?.takeIf { LyricsMatch.key(it) != LyricsMatch.key(text) }
            if (translation != null && translationLanguage == null) {
                translationLanguage = (tr as? JSONObject)?.optString("lang")?.ifBlank { null }
            }
            val roman = textOf(l.opt("transliteration"))?.takeIf { LyricsMatch.key(it) != LyricsMatch.key(text) }
            lines += LyricLine(
                timeMs = l.optLong("time"),
                text = text,
                words = words,
                translation = translation,
                romanization = roman,
                voice = voiceOf(l.optJSONObject("element")?.optString("singer")),
                background = back?.joinToString("") { it.text }?.let(::backingText),
                backgroundWords = back,
            )
        }
        if (lines.isEmpty()) return null
        val source = meta?.optString("source").orEmpty()
        return Lyrics(
            lines = lines,
            synced = true,
            language = meta?.optString("language")?.takeIf { it.isNotBlank() },
            provider = if (source.contains("apple", true)) "Apple Music · LyricsPlus" else "LyricsPlus",
            translationLanguage = translationLanguage.takeIf { lines.any { it.translation != null } },
        )
    }

    /** A string, or the `text` of an object: what a source gives as a translation or a romanization. */
    private fun textOf(v: Any?): String? =
        when (v) {
            is String -> v
            is JSONObject -> v.optString("text")
            else -> null
        }?.trim()?.ifEmpty { null }

    /** "v1" -> 1, "v2" -> 2; Apple's "v1000" (everyone) -> 0; anything else is unknown. */
    fun voiceOf(agent: String?): Int? = SharedLyricsParser.voiceOf(agent)

    /** Backing vocals as plain text: "(Woo-hoo)" -> "Woo-hoo". */
    fun backingText(s: String): String? = SharedLyricsParser.backingText(s)

    // ── BetterLyrics & Apple Music TTML ──

    fun parseBetterLyricsJson(
        body: String,
        newParser: () -> XmlPullParser = { Xml.newPullParser() },
    ): Lyrics? {
        val ttml = runCatching { JSONObject(body).optString("ttml") }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return null
        return parseTtml(ttml, newParser)?.copy(provider = "BetterLyrics")
    }

    fun parseTtml(
        xml: String,
        newParser: () -> XmlPullParser = { Xml.newPullParser() },
    ): Lyrics? = LyricsTtmlParser.parse(xml, newParser)

    fun parseClock(v: String?): Long = SharedLyricsParser.parseClockMs(v).coerceAtLeast(0)

    // ── Kugou KRC ──

    /**
     * The same song for the word-timed sources: one of its artists is ours, the title is ours
     * (asides left out, either may be longer), and the length is within 4 s when both are known.
     */
    fun sameSong(
        candTitle: String,
        candArtist: String,
        candDurationMs: Long,
        title: String,
        artist: String,
        durationMs: Long,
    ): Boolean = SharedLyricsParser.sameSong(candTitle, candArtist, candDurationMs, title, artist, durationMs)

    fun parseKugou(content: String): Lyrics? {
        val parsed = SharedLyricsParser.parseKrc(content) ?: return null
        val lines = parsed.map { line ->
            LyricLine(
                timeMs = line.startMs,
                text = line.text,
                words = line.words.takeIf { it.isNotEmpty() }?.map { w ->
                    LyricWord(w.startMs, w.endMs ?: 0L, w.text)
                },
            )
        }
        return Lyrics(lines, synced = true, provider = "Kugou")
    }

    // ── Matching & LRC ──

    fun cleanTitle(title: String): String = SharedLyricsParser.cleanTitle(title)

    // Letters and digits only, accents and case folded away ("Rosalía" is "rosalia").
    fun matchKey(s: String): String = LyricsMatch.key(s)

    /**
     * Fallback hits are only used when they are the same song: same artist (accents and the
     * order of its words aside), same title (either may carry extras), and a similar length
     * when both are known.
     */
    fun isPlausibleMatch(
        candTitle: String,
        candArtist: String,
        candDurationSec: Int,
        title: String,
        artist: String,
        durationSec: Int,
    ): Boolean = SharedLyricsParser.isPlausibleMatch(candTitle, candArtist, candDurationSec, title, artist, durationSec)

    fun parseLrc(lrc: String): List<LyricLine> =
        SharedLyricsParser.parseLrc(lrc, parseEnhancedWords = false).map { line ->
            LyricLine(line.startMs, line.text)
        }
}
