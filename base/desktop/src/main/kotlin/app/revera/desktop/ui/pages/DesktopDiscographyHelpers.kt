/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.ui.DesktopDiscographyFilter
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.formatDurationMs
import java.util.Locale

internal enum class DesktopDiscographyViewMode {
    LIST,
    GRID,
}

internal enum class DesktopDiscographySort {
    NEWEST_FIRST,
    OLDEST_FIRST,
}

internal fun normalizeReleaseType(raw: String?): String =
    raw?.trim()?.uppercase(Locale.ROOT).orEmpty()

internal fun isSingleOrEpRelease(item: DesktopMediaItem): Boolean {
    val type = normalizeReleaseType(item.releaseType)
    return type == "SINGLE" || type == "EP"
}

internal fun isCompilationRelease(item: DesktopMediaItem): Boolean =
    normalizeReleaseType(item.releaseType) == "COMPILATION"

internal fun isAlbumRelease(item: DesktopMediaItem): Boolean {
    val type = normalizeReleaseType(item.releaseType)
    return type == "ALBUM" || type.isEmpty()
}

internal fun matchesDiscographyFilter(
    item: DesktopMediaItem,
    filter: DesktopDiscographyFilter,
): Boolean = when (filter) {
    DesktopDiscographyFilter.ALL,
    DesktopDiscographyFilter.POPULAR,
    DesktopDiscographyFilter.APPEARS_ON,
    -> true
    DesktopDiscographyFilter.ALBUMS -> isAlbumRelease(item)
    DesktopDiscographyFilter.SINGLES -> isSingleOrEpRelease(item)
    DesktopDiscographyFilter.COMPILATIONS -> isCompilationRelease(item)
}

internal fun availableArtistShelfFilters(
    releases: List<DesktopMediaItem>,
    popularReleases: List<DesktopMediaItem>,
): List<DesktopDiscographyFilter> {
    if (releases.isEmpty() && popularReleases.isEmpty()) return emptyList()
    val pool = releases.ifEmpty { popularReleases }
    val hasAlbums = pool.any(::isAlbumRelease)
    val hasSingles = pool.any(::isSingleOrEpRelease)
    val hasCompilations = pool.any(::isCompilationRelease)
    val categoryCount = listOf(hasAlbums, hasSingles, hasCompilations).count { it }
    if (categoryCount <= 1) return emptyList()
    return buildList {
        add(DesktopDiscographyFilter.POPULAR)
        if (hasAlbums) add(DesktopDiscographyFilter.ALBUMS)
        if (hasSingles) add(DesktopDiscographyFilter.SINGLES)
        if (hasCompilations) add(DesktopDiscographyFilter.COMPILATIONS)
    }
}

internal fun availableDiscographyPageFilters(
    releases: List<DesktopMediaItem>,
    appearsOn: List<DesktopMediaItem>,
): List<Pair<DesktopDiscographyFilter, Int>> {
    if (releases.isEmpty() && appearsOn.isEmpty()) return emptyList()
    val albumsCount = releases.count(::isAlbumRelease)
    val singlesCount = releases.count(::isSingleOrEpRelease)
    val compilationsCount = releases.count(::isCompilationRelease)
    return buildList {
        if (releases.isNotEmpty()) add(DesktopDiscographyFilter.ALL to releases.size)
        if (albumsCount > 0) add(DesktopDiscographyFilter.ALBUMS to albumsCount)
        if (singlesCount > 0) add(DesktopDiscographyFilter.SINGLES to singlesCount)
        if (compilationsCount > 0) add(DesktopDiscographyFilter.COMPILATIONS to compilationsCount)
        if (appearsOn.isNotEmpty()) add(DesktopDiscographyFilter.APPEARS_ON to appearsOn.size)
    }
}

internal fun selectArtistShelfReleases(
    releases: List<DesktopMediaItem>,
    popularReleases: List<DesktopMediaItem>,
    filter: DesktopDiscographyFilter,
): List<DesktopMediaItem> {
    val base = if (filter == DesktopDiscographyFilter.POPULAR) {
        popularReleases.ifEmpty { releases }
    } else {
        releases.ifEmpty { popularReleases }
    }
    return base.filter { matchesDiscographyFilter(it, filter) }
}

internal fun filterAndSortDiscography(
    releases: List<DesktopMediaItem>,
    appearsOn: List<DesktopMediaItem>,
    filter: DesktopDiscographyFilter,
    sort: DesktopDiscographySort,
): List<DesktopMediaItem> {
    val source = if (filter == DesktopDiscographyFilter.APPEARS_ON) appearsOn else releases
    val filtered = source.filter { matchesDiscographyFilter(it, filter) }
    return when (sort) {
        DesktopDiscographySort.NEWEST_FIRST -> filtered
        DesktopDiscographySort.OLDEST_FIRST -> filtered.sortedWith(
            compareBy<DesktopMediaItem> { releaseSortKey(it.releaseDate, oldestFirst = true) }
                .thenBy { it.title.lowercase(Locale.ROOT) },
        )
    }
}

internal fun findLatestReleaseUri(releases: List<DesktopMediaItem>): String? =
    releases.firstOrNull { !it.releaseDate.isNullOrBlank() }?.uri ?: releases.firstOrNull()?.uri

internal fun formatReleaseYear(raw: String?): String? {
    val trimmed = raw?.trim()?.takeIf { it.length >= 4 } ?: return null
    val year = trimmed.substring(0, 4)
    return year.takeIf { it.all(Char::isDigit) }
}

internal fun formatReleaseTypeLabel(rawType: String?, strings: ReveraStrings): String = when (normalizeReleaseType(rawType)) {
    "SINGLE" -> if (strings.isRussian) "\u0421\u0438\u043D\u0433\u043B" else "Single"
    "EP" -> "EP"
    "COMPILATION" -> if (strings.isRussian) "\u0421\u0431\u043E\u0440\u043D\u0438\u043A" else "Compilation"
    "ALBUM" -> strings.t("kind.album", "Album")
    else -> strings.t("kind.album", "Album")
}

internal fun formatDiscographyFilterLabel(
    filter: DesktopDiscographyFilter,
    strings: ReveraStrings,
): String = when (filter) {
    DesktopDiscographyFilter.ALL -> strings.t("sidebar.all_items", "All")
    DesktopDiscographyFilter.POPULAR -> if (strings.isRussian) {
        "\u041F\u043E\u043F\u0443\u043B\u044F\u0440\u043D\u044B\u0435 \u0440\u0435\u043B\u0438\u0437\u044B"
    } else {
        "Popular releases"
    }
    DesktopDiscographyFilter.ALBUMS -> strings.t("library.tab_albums", "Albums")
    DesktopDiscographyFilter.SINGLES -> if (strings.isRussian) {
        "\u0421\u0438\u043D\u0433\u043B\u044B \u0438 EP"
    } else {
        "Singles & EPs"
    }
    DesktopDiscographyFilter.COMPILATIONS -> if (strings.isRussian) {
        "\u0421\u0431\u043E\u0440\u043D\u0438\u043A\u0438"
    } else {
        "Compilations"
    }
    DesktopDiscographyFilter.APPEARS_ON -> strings.t("hero.appears_on", "Appears on")
}

internal fun discographyMoreLabel(strings: ReveraStrings): String =
    if (strings.isRussian) "\u0411\u043E\u043B\u044C\u0448\u0435" else "Show all"

internal fun discographyLatestLabel(strings: ReveraStrings): String =
    if (strings.isRussian) "\u041F\u043E\u0441\u043B\u0435\u0434\u043D\u0438\u0439 \u0440\u0435\u043B\u0438\u0437" else "Latest release"

internal fun formatReleaseCount(count: Int, strings: ReveraStrings): String {
    val safe = count.coerceAtLeast(0)
    if (!strings.isRussian) return if (safe == 1) "1 release" else "$safe releases"
    val mod100 = safe % 100
    val mod10 = safe % 10
    val word = when {
        mod100 in 11..14 -> "\u0440\u0435\u043B\u0438\u0437\u043E\u0432"
        mod10 == 1 -> "\u0440\u0435\u043B\u0438\u0437"
        mod10 in 2..4 -> "\u0440\u0435\u043B\u0438\u0437\u0430"
        else -> "\u0440\u0435\u043B\u0438\u0437\u043E\u0432"
    }
    return "$safe $word"
}

internal fun formatDiscographyTrackCount(count: Int, strings: ReveraStrings): String {
    val safe = count.coerceAtLeast(0)
    if (!strings.isRussian) return if (safe == 1) "1 track" else "$safe tracks"
    val mod100 = safe % 100
    val mod10 = safe % 10
    val word = when {
        mod100 in 11..14 -> "\u0442\u0440\u0435\u043A\u043E\u0432"
        mod10 == 1 -> "\u0442\u0440\u0435\u043A"
        mod10 in 2..4 -> "\u0442\u0440\u0435\u043A\u0430"
        else -> "\u0442\u0440\u0435\u043A\u043E\u0432"
    }
    return "$safe $word"
}

internal fun formatShelfReleaseSubtitle(
    item: DesktopMediaItem,
    isLatest: Boolean,
    strings: ReveraStrings,
): String {
    val typeLabel = formatReleaseTypeLabel(item.releaseType, strings)
    val year = formatReleaseYear(item.releaseDate)
    val parts = buildList {
        when {
            isLatest -> add(discographyLatestLabel(strings))
            year != null -> add(year)
        }
        if (item.releaseType != null || year != null || isLatest) {
            add(typeLabel)
        }
    }
    if (parts.isNotEmpty()) return parts.joinToString(" · ")
    return item.subtitle?.takeIf { it.isNotBlank() } ?: typeLabel
}

internal fun formatGridReleaseSubtitle(
    item: DesktopMediaItem,
    strings: ReveraStrings,
): String {
    val formattedDate = strings.formatReleaseDate(item.releaseDate)
    val typeLabel = formatReleaseTypeLabel(item.releaseType, strings)
    val parts = buildList {
        if (!formattedDate.isNullOrBlank()) add(formattedDate)
        add(typeLabel)
        if (item.trackCount > 0) add(formatDiscographyTrackCount(item.trackCount, strings))
    }
    return parts.joinToString(" · ")
}

internal fun formatFullReleaseMeta(
    item: DesktopMediaItem,
    strings: ReveraStrings,
    extraReleaseDate: String? = null,
    extraTrackCount: Int = 0,
    extraDurationMs: Long = 0L,
    extraLabel: String? = null,
): List<String> {
    val rawDate = when {
        !extraReleaseDate.isNullOrBlank() && extraReleaseDate.length > item.releaseDate.orEmpty().length -> extraReleaseDate
        !item.releaseDate.isNullOrBlank() -> item.releaseDate
        else -> extraReleaseDate
    }
    val formattedDate = strings.formatReleaseDate(rawDate)
    val effectiveTrackCount = maxOf(item.trackCount, extraTrackCount)
    val effectiveLabel = extraLabel?.trim()?.takeIf { it.isNotEmpty() } ?: item.label?.trim()?.takeIf { it.isNotEmpty() }
    return buildList {
        if (!formattedDate.isNullOrBlank()) add(formattedDate)
        if (effectiveTrackCount > 0) add(formatDiscographyTrackCount(effectiveTrackCount, strings))
        if (extraDurationMs > 0L) add(formatDurationMs(extraDurationMs))
        if (!effectiveLabel.isNullOrBlank()) add(effectiveLabel)
    }
}

private fun releaseSortKey(rawDate: String?, oldestFirst: Boolean): String {
    val trimmed = rawDate?.trim()?.substringBefore('T').orEmpty()
    if (trimmed.isEmpty()) return if (oldestFirst) "9999-99-99" else "0000-00-00"
    return when (trimmed.length) {
        4 -> "$trimmed-00-00"
        7 -> "$trimmed-00"
        else -> trimmed.take(10)
    }
}
