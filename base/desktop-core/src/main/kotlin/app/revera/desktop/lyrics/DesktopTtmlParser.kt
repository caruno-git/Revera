/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.myspoti.catalog.shared.SharedLyricsParser
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyricWord
import app.revera.desktop.contracts.DesktopLyrics

/**
 * Desktop TTML parser delegating XXE-hardened XML/timing extraction to [SharedLyricsParser]
 * and mapping results into [DesktopLyrics].
 */
internal object DesktopTtmlParser {
    fun parse(xml: String, trackKey: String = ""): DesktopLyrics? {
        val parsed = SharedLyricsParser.parseTtml(xml) ?: return null
        val lines = parsed.lines.map { line ->
            DesktopLyricLine(
                startMs = line.startMs,
                endMs = line.endMs,
                text = line.text,
                words = line.words.map { w -> DesktopLyricWord(w.startMs, w.endMs, w.text) },
                translation = line.translation,
                romanization = line.romanization,
                voice = line.voice,
                background = line.background,
            )
        }
        val synced = lines.size <= 1 || lines.any { line ->
            line.startMs > 0L || (line.endMs != null && line.endMs > 0L) || line.words.any { it.startMs > 0L }
        }
        val hasTranslation = lines.any { it.translation != null }
        return DesktopLyrics(
            trackKey = trackKey,
            provider = "TTML",
            synced = synced,
            wordSynced = synced && lines.any { it.words.isNotEmpty() },
            lines = lines,
            translationLanguage = if (hasTranslation) parsed.translationLanguage else null,
        )
    }
}
