package com.music.spotui.data.api

import android.util.Xml
import app.myspoti.catalog.shared.SharedLyricsParser
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.LyricWord
import com.music.spotui.data.entity.Lyrics
import org.xmlpull.v1.XmlPullParser

/**
 * Apple Music TTML parser shared by AMLL, BetterLyrics, and lrc.red.
 *
 * Delegates pure-JVM XML/timing parsing to [SharedLyricsParser] and maps results to Android
 * [Lyrics] models while keeping the existing [newParser] signature for call-site compatibility.
 */
internal object LyricsTtmlParser {
    /** [newParser]: retained for signature compatibility with existing callers and tests. */
    fun parse(
        xml: String,
        newParser: () -> XmlPullParser = { Xml.newPullParser() },
    ): Lyrics? {
        val parsed = SharedLyricsParser.parseTtml(xml) ?: return null
        val lines = parsed.lines.map { line ->
            LyricLine(
                timeMs = line.startMs,
                text = line.text,
                words = line.words.takeIf { it.isNotEmpty() }?.map { w ->
                    LyricWord(w.startMs, w.endMs ?: 0L, w.text)
                },
                translation = line.translation,
                romanization = line.romanization,
                voice = line.voice,
                background = line.background,
                backgroundWords = line.backgroundWords.takeIf { it.isNotEmpty() }?.map { w ->
                    LyricWord(w.startMs, w.endMs ?: 0L, w.text)
                },
            )
        }
        return Lyrics(
            lines = lines,
            synced = true,
            translationLanguage = parsed.translationLanguage,
        )
    }

    /** TTML times: "11.859", "1:02.345" or "00:01:02.345" -> ms. */
    fun clock(v: String?): Long = SharedLyricsParser.parseClockMs(v)
}
