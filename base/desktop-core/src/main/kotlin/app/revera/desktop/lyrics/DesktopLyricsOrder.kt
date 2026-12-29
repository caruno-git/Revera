/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

/**
 * Pure lyrics provider ordering helpers matching Revera's provider ranking contract.
 */
object DesktopLyricsOrder {
    val DEFAULT_ORDER: List<String> = listOf(
        "spotify",
        "amll",
        "betterlyrics",
        "lyricsplus",
        "lrcred",
        "kugou",
        "lrclib",
        "netease",
        "genius",
    )

    val WORD_TIER2_IDS: List<String> = listOf("betterlyrics", "lyricsplus", "lrcred", "kugou", "netease")

    fun rank(sourceId: String, order: List<String>): Int {
        val idx = order.indexOf(sourceId)
        return if (idx >= 0) idx else Int.MAX_VALUE
    }

    fun <T> sortByOrder(items: List<T>, order: List<String>, idOf: (T) -> String): List<T> =
        if (order.isEmpty()) items else items.sortedBy { rank(idOf(it), order) }

    fun <T> pickPreferred(candidates: List<Pair<String, T?>>, order: List<String>): Pair<String, T>? =
        sortByOrder(candidates, order) { it.first }
            .firstNotNullOfOrNull { (id, found) -> found?.let { id to it } }

    fun spotifyWinsWordEarly(order: List<String>, tier2Ids: List<String> = WORD_TIER2_IDS): Boolean {
        val spotifyRank = rank("spotify", order)
        val amllRank = rank("amll", order)
        val tier2MinRank = tier2Ids.minOf { rank(it, order) }
        return spotifyRank <= amllRank && spotifyRank <= tier2MinRank
    }

    fun amllWinsWordEarly(
        order: List<String>,
        spotifyHasUncappedWords: Boolean,
        tier2Ids: List<String> = WORD_TIER2_IDS,
    ): Boolean {
        val amllRank = rank("amll", order)
        val spotifyRank = rank("spotify", order)
        val tier2MinRank = tier2Ids.minOf { rank(it, order) }
        return amllRank <= tier2MinRank && (!spotifyHasUncappedWords || amllRank < spotifyRank)
    }

    fun preferSpotifyOverLrclib(order: List<String>): Boolean =
        order.isEmpty() || rank("spotify", order) <= rank("lrclib", order)

    fun shouldQueryOptIn(sourceId: String, extraSources: Boolean, order: List<String>): Boolean {
        if (extraSources) return true
        if (order == DEFAULT_ORDER) return false
        return rank(sourceId, order) < Int.MAX_VALUE
    }
}
