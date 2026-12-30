package com.music.spotui.data.entity

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

@kotlinx.serialization.Serializable
data class AlbumsModel(
    val id : Int,
    val artists : String,
    val coverUri : String,
    val name : String,
    // Release date as Spotify gives it: "2024-05-17", or just "2024" when only the year is known.
    // Sorts as text, newest last; [year] is what the compact screens show.
    val time : String,
    // Release kind from Spotify: "album", "single", "compilation"... Empty when unknown.
    val type : String = "",
    // Real Spotify album id (empty when unknown) — the page is loaded by id.
    val spotifyId : String = "",
){
    constructor() : this( -1,"" ,"" ,"", "")

    /** The release year ("2024"), or empty when the date is unknown. */
    val year : String get() = time.take(4)

    /** Full localized release date when day/month are known, otherwise [year]. */
    fun formattedReleaseDate(locale: Locale = Locale.getDefault()): String {
        val raw = time.trim().substringBefore('T')
        if (raw.length <= 4) return raw
        runCatching { LocalDate.parse(raw) }.getOrNull()?.let { date ->
            return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(date)
        }
        val ym = YEAR_MONTH_RE.matchEntire(raw)
        if (ym != null) {
            val y = ym.groupValues[1].toIntOrNull()
            val m = ym.groupValues[2].toIntOrNull()
            if (y != null && m != null && m in 1..12) {
                return DateTimeFormatter.ofPattern("MMM yyyy", locale).format(LocalDate.of(y, m, 1))
            }
        }
        return year
    }

    companion object {
        private val YEAR_MONTH_RE = Regex("""^(\d{4})-(\d{2})$""")
    }
}
