/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.myspoti.extensions.GitHubRepo
import app.revera.desktop.contracts.DesktopExtensionCatalogEntry
import app.revera.desktop.contracts.DesktopExtensionRecord
import java.util.Locale

enum class DesktopExtensionCategoryFilter {
    ALL,
    AUDIO,
    DOWNLOADS,
    LYRICS,
    DISCOVERY,
    TOOLS,
}

enum class DesktopInstalledExtensionFilter {
    ALL,
    ENABLED,
    BUILTIN,
    CUSTOM,
    AUDIO,
    LYRICS,
}

/**
 * Pure, deterministic search, ranking, and filtering engine for Revera Desktop extensions.
 * Supports multi-token queries, camelCase and punctuation normalization, bilingual EN/RU domain
 * aliases, RU-to-EN keyboard layout recovery, Cyrillic transliteration, initials matching,
 * bounded Damerau-Levenshtein typo tolerance, and direct repository URL/slug matching.
 */
object DesktopExtensionSearch {

    private val DIRECT_HTTP_ARCHIVE = Regex("^https?://.+\\.(zip|json)(\\?.*)?$", RegexOption.IGNORE_CASE)

    fun matchesCategory(
        entry: DesktopExtensionCatalogEntry,
        filter: DesktopExtensionCategoryFilter,
    ): Boolean = when (filter) {
        DesktopExtensionCategoryFilter.ALL -> true
        DesktopExtensionCategoryFilter.AUDIO -> entry.providesAudio
        DesktopExtensionCategoryFilter.DOWNLOADS -> entry.providesDownloads
        DesktopExtensionCategoryFilter.LYRICS -> entry.providesLyrics
        DesktopExtensionCategoryFilter.DISCOVERY -> entry.providesDiscovery
        DesktopExtensionCategoryFilter.TOOLS ->
            !entry.providesAudio && !entry.providesDownloads && !entry.providesLyrics && !entry.providesDiscovery
    }

    fun matchesInstalledFilter(
        record: DesktopExtensionRecord,
        filter: DesktopInstalledExtensionFilter,
    ): Boolean = when (filter) {
        DesktopInstalledExtensionFilter.ALL -> true
        DesktopInstalledExtensionFilter.ENABLED -> record.enabled
        DesktopInstalledExtensionFilter.BUILTIN -> record.builtin
        DesktopInstalledExtensionFilter.CUSTOM -> !record.builtin
        DesktopInstalledExtensionFilter.AUDIO ->
            "audio.source" in record.actions || "download.source" in record.actions || "provider.api" in record.actions
        DesktopInstalledExtensionFilter.LYRICS ->
            "lyrics.provide" in record.actions || "lyrics.romanize" in record.actions
    }

    fun extractDirectRepoReference(rawQuery: String): GitHubRepo? {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty() || trimmed.contains(' ')) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.endsWith(".zip") || lower.endsWith(".json")) return null
        val looksLikeRepo = trimmed.contains('/') ||
            lower.startsWith("github:") ||
            lower.startsWith("gitlab:") ||
            lower.startsWith("codeberg:")
        if (!looksLikeRepo) return null
        return GitHubRepo.parse(trimmed)
    }

    fun isDirectZipUrl(rawQuery: String): Boolean {
        val trimmed = rawQuery.trim()
        return trimmed.startsWith("https://", ignoreCase = true) &&
            trimmed.substringBefore('?').endsWith(".zip", ignoreCase = true)
    }

    fun isDirectIndexUrl(rawQuery: String): Boolean {
        val trimmed = rawQuery.trim()
        return trimmed.startsWith("https://", ignoreCase = true) &&
            trimmed.substringBefore('?').endsWith(".json", ignoreCase = true)
    }

    fun isDirectPackageOrIndexUrl(rawQuery: String): Boolean =
        DIRECT_HTTP_ARCHIVE.matches(rawQuery.trim())

    /**
     * Produces clean ASCII/Latin search keywords for remote GitHub search from an arbitrary
     * user query (translating Russian concepts and recovering mistyped RU keyboard layouts).
     */
    fun remoteSearchTerms(rawQuery: String): String {
        val directRepo = extractDirectRepoReference(rawQuery)
        if (directRepo != null) return directRepo.slug
        val tokens = DesktopExtensionSearchLexicon.tokenize(rawQuery)
        if (tokens.isEmpty()) return ""
        val mapped = linkedSetOf<String>()
        for (token in tokens) {
            if (DesktopExtensionSearchLexicon.containsCyrillic(token)) {
                val aliases = DesktopExtensionSearchLexicon.aliasesFor(token)
                if (aliases.isNotEmpty()) {
                    mapped.add(aliases.first().replace('.', ' '))
                } else {
                    val layout = DesktopExtensionSearchLexicon.ruToEnKeyboard(token)
                    val translit = DesktopExtensionSearchLexicon.transliterateCyrillic(token)
                    val preferred = if (DesktopExtensionSearchLexicon.isKnownLatinWord(layout)) layout else translit
                    if (preferred.isNotBlank()) mapped.add(preferred)
                }
            } else {
                val expanded = DesktopExtensionSearchLexicon.remoteAbbrev(token) ?: token
                mapped.add(expanded)
            }
        }
        return mapped
            .flatMap { it.split(' ') }
            .map { it.replace(Regex("[^a-z0-9-]"), "") }
            .filter { it.length >= 2 }
            .distinct()
            .take(5)
            .joinToString(" ")
    }

    fun searchCatalog(
        entries: List<DesktopExtensionCatalogEntry>,
        query: String,
        filter: DesktopExtensionCategoryFilter = DesktopExtensionCategoryFilter.ALL,
        includeHiddenWhenEmpty: Boolean = false,
    ): List<DesktopExtensionCatalogEntry> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return entries.filter { entry ->
                (includeHiddenWhenEmpty || entry.hiddenReason == null) && matchesCategory(entry, filter)
            }
        }
        val parsedQuery = parseQuery(trimmed)
        if (parsedQuery.tokens.isEmpty() && parsedQuery.directRepoSlug == null) {
            return entries.filter { entry ->
                (includeHiddenWhenEmpty || entry.hiddenReason == null) && matchesCategory(entry, filter)
            }
        }
        return entries.asSequence()
            .filter { matchesCategory(it, filter) }
            .mapNotNull { entry ->
                val score = scoreCatalogEntry(entry, parsedQuery)
                if (score > 0) ScoredItem(entry, score) else null
            }
            .sortedWith(
                compareByDescending<ScoredItem<DesktopExtensionCatalogEntry>> { it.score }
                    .thenByDescending { it.item.official }
                    .thenBy { it.item.hiddenReason != null }
                    .thenByDescending { it.item.ratingStars ?: 0.0 }
                    .thenByDescending { it.item.updatedAt.orEmpty() }
                    .thenBy { it.item.name.lowercase(Locale.ROOT) },
            )
            .map { it.item }
            .toList()
    }

    fun countCatalogByCategory(
        entries: List<DesktopExtensionCatalogEntry>,
        query: String,
        includeHiddenWhenEmpty: Boolean = false,
    ): Map<DesktopExtensionCategoryFilter, Int> {
        val matchedAll = searchCatalog(
            entries = entries,
            query = query,
            filter = DesktopExtensionCategoryFilter.ALL,
            includeHiddenWhenEmpty = includeHiddenWhenEmpty,
        )
        return DesktopExtensionCategoryFilter.entries.associateWith { filter ->
            if (filter == DesktopExtensionCategoryFilter.ALL) matchedAll.size
            else matchedAll.count { matchesCategory(it, filter) }
        }
    }

    fun searchInstalled(
        records: List<DesktopExtensionRecord>,
        query: String,
        filter: DesktopInstalledExtensionFilter = DesktopInstalledExtensionFilter.ALL,
    ): List<DesktopExtensionRecord> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return records.filter { matchesInstalledFilter(it, filter) }
        }
        val parsedQuery = parseQuery(trimmed)
        if (parsedQuery.tokens.isEmpty()) {
            return records.filter { matchesInstalledFilter(it, filter) }
        }
        return records.asSequence()
            .filter { matchesInstalledFilter(it, filter) }
            .mapNotNull { record ->
                val score = scoreInstalledRecord(record, parsedQuery)
                if (score > 0) ScoredItem(record, score) else null
            }
            .sortedWith(
                compareByDescending<ScoredItem<DesktopExtensionRecord>> { it.score }
                    .thenByDescending { it.item.enabled }
                    .thenBy { it.item.builtin }
                    .thenBy { it.item.name.lowercase(Locale.ROOT) },
            )
            .map { it.item }
            .toList()
    }

    fun countInstalledByFilter(
        records: List<DesktopExtensionRecord>,
        query: String,
    ): Map<DesktopInstalledExtensionFilter, Int> {
        val matchedAll = searchInstalled(
            records = records,
            query = query,
            filter = DesktopInstalledExtensionFilter.ALL,
        )
        return DesktopInstalledExtensionFilter.entries.associateWith { filter ->
            if (filter == DesktopInstalledExtensionFilter.ALL) matchedAll.size
            else matchedAll.count { matchesInstalledFilter(it, filter) }
        }
    }

    private data class ScoredItem<T>(val item: T, val score: Int)

    private data class QueryVariant(
        val text: String,
        val weight: Double,
        val allowFuzzy: Boolean,
    )

    private data class QueryToken(
        val raw: String,
        val variants: List<QueryVariant>,
    )

    private data class ParsedQuery(
        val normalizedPhrase: String,
        val compactPhrase: String,
        val directRepoSlug: String?,
        val tokens: List<QueryToken>,
    )

    private data class IndexedDocument(
        val normalizedName: String,
        val compactName: String,
        val nameTokens: List<String>,
        val nameInitials: String,
        val idCompact: String,
        val repoSlug: String,
        val highTokens: List<String>,
        val mediumTokens: List<String>,
        val lowTokens: List<String>,
        val compactAll: String,
    )

    private fun parseQuery(rawQuery: String): ParsedQuery {
        val directRepo = extractDirectRepoReference(rawQuery)?.slug?.lowercase(Locale.ROOT)
        val normalized = DesktopExtensionSearchLexicon.normalize(rawQuery)
        val rawTokens = DesktopExtensionSearchLexicon.tokenize(rawQuery)
        val compact = DesktopExtensionSearchLexicon.compactAlnum(rawQuery)
        val queryTokens = rawTokens.map { token ->
            val variants = ArrayList<QueryVariant>(6)
            val seen = HashSet<String>(8)
            fun addVariant(value: String, weight: Double, allowFuzzy: Boolean) {
                if (value.isNotEmpty() && seen.add(value)) {
                    variants.add(QueryVariant(value, weight, allowFuzzy))
                }
            }
            addVariant(token, 1.0, allowFuzzy = true)
            DesktopExtensionSearchLexicon.aliasesFor(token).forEach { alias ->
                val compactAlias = DesktopExtensionSearchLexicon.compactAlnum(alias)
                if (compactAlias.isNotEmpty()) {
                    addVariant(compactAlias, 0.86, allowFuzzy = false)
                }
            }
            if (DesktopExtensionSearchLexicon.containsCyrillic(token)) {
                val layout = DesktopExtensionSearchLexicon.ruToEnKeyboard(token)
                if (layout.isNotBlank() && layout != token) {
                    addVariant(layout, 0.82, allowFuzzy = true)
                    DesktopExtensionSearchLexicon.aliasesFor(layout).forEach { alias ->
                        val compactAlias = DesktopExtensionSearchLexicon.compactAlnum(alias)
                        if (compactAlias.isNotEmpty()) {
                            addVariant(compactAlias, 0.76, allowFuzzy = false)
                        }
                    }
                }
                val translit = DesktopExtensionSearchLexicon.transliterateCyrillic(token)
                if (translit.isNotBlank() && translit != token) {
                    addVariant(translit, 0.78, allowFuzzy = true)
                }
            }
            QueryToken(raw = token, variants = variants)
        }
        return ParsedQuery(
            normalizedPhrase = normalized,
            compactPhrase = compact,
            directRepoSlug = directRepo,
            tokens = queryTokens,
        )
    }

    private fun indexCatalogEntry(entry: DesktopExtensionCatalogEntry): IndexedDocument {
        val normalizedName = DesktopExtensionSearchLexicon.normalize(entry.name)
        val compactName = DesktopExtensionSearchLexicon.compactAlnum(entry.name)
        val nameTokens = DesktopExtensionSearchLexicon.tokenize(entry.name)
        val initials = nameTokens.mapNotNull { it.firstOrNull() }.joinToString("")
        val repoSlug = entry.repo?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val highTokens = buildList {
            addAll(DesktopExtensionSearchLexicon.tokenize(entry.id))
            addAll(DesktopExtensionSearchLexicon.tokenize(repoSlug))
            entry.tags.forEach { addAll(DesktopExtensionSearchLexicon.tokenize(it)) }
            entry.tags.forEach { DesktopExtensionSearchLexicon.compactAlnum(it).takeIf(String::isNotEmpty)?.let(::add) }
        }.distinct()
        val capabilityWords = DesktopExtensionSearchLexicon.buildCapabilityKeywords(entry.actionNames, entry.categoryKey)
        val mediumTokens = buildList {
            addAll(DesktopExtensionSearchLexicon.tokenize(entry.author))
            addAll(DesktopExtensionSearchLexicon.tokenize(entry.categoryKey))
            entry.actionNames.forEach { addAll(DesktopExtensionSearchLexicon.tokenize(it)) }
            addAll(capabilityWords)
            if (entry.official) add("official")
            if (entry.community) add("community")
        }.distinct()
        val lowTokens = buildList {
            addAll(DesktopExtensionSearchLexicon.tokenize(entry.description))
            addAll(DesktopExtensionSearchLexicon.tokenize(entry.sourceName))
            addAll(DesktopExtensionSearchLexicon.tokenize(entry.homepage.orEmpty()))
            addAll(DesktopExtensionSearchLexicon.tokenize(entry.changelog))
        }.distinct()
        val compactAll = buildString {
            append(compactName).append(' ')
            append(DesktopExtensionSearchLexicon.compactAlnum(entry.id)).append(' ')
            append(DesktopExtensionSearchLexicon.compactAlnum(repoSlug)).append(' ')
            append(DesktopExtensionSearchLexicon.compactAlnum(entry.author)).append(' ')
            entry.tags.forEach { append(DesktopExtensionSearchLexicon.compactAlnum(it)).append(' ') }
            append(DesktopExtensionSearchLexicon.compactAlnum(entry.description))
        }
        return IndexedDocument(
            normalizedName = normalizedName,
            compactName = compactName,
            nameTokens = nameTokens,
            nameInitials = initials,
            idCompact = DesktopExtensionSearchLexicon.compactAlnum(entry.id),
            repoSlug = repoSlug,
            highTokens = highTokens,
            mediumTokens = mediumTokens,
            lowTokens = lowTokens,
            compactAll = compactAll,
        )
    }

    private fun indexInstalledRecord(record: DesktopExtensionRecord): IndexedDocument {
        val normalizedName = DesktopExtensionSearchLexicon.normalize(record.name)
        val compactName = DesktopExtensionSearchLexicon.compactAlnum(record.name)
        val nameTokens = DesktopExtensionSearchLexicon.tokenize(record.name)
        val initials = nameTokens.mapNotNull { it.firstOrNull() }.joinToString("")
        val highTokens = buildList {
            addAll(DesktopExtensionSearchLexicon.tokenize(record.id))
            if (record.builtin) {
                add("builtin")
                add("built")
            }
            add("installed")
        }.distinct()
        val mediumTokens = buildList {
            addAll(DesktopExtensionSearchLexicon.tokenize(record.author))
            record.actions.forEach { addAll(DesktopExtensionSearchLexicon.tokenize(it)) }
            addAll(DesktopExtensionSearchLexicon.buildCapabilityKeywords(record.actions, ""))
            add(if (record.enabled) "enabled" else "disabled")
        }.distinct()
        val lowTokens = DesktopExtensionSearchLexicon.tokenize(record.description).distinct()
        val compactAll = buildString {
            append(compactName).append(' ')
            append(DesktopExtensionSearchLexicon.compactAlnum(record.id)).append(' ')
            append(DesktopExtensionSearchLexicon.compactAlnum(record.author)).append(' ')
            append(DesktopExtensionSearchLexicon.compactAlnum(record.description))
        }
        return IndexedDocument(
            normalizedName = normalizedName,
            compactName = compactName,
            nameTokens = nameTokens,
            nameInitials = initials,
            idCompact = DesktopExtensionSearchLexicon.compactAlnum(record.id),
            repoSlug = "",
            highTokens = highTokens,
            mediumTokens = mediumTokens,
            lowTokens = lowTokens,
            compactAll = compactAll,
        )
    }

    private fun scoreCatalogEntry(entry: DesktopExtensionCatalogEntry, query: ParsedQuery): Int {
        val base = scoreDocument(indexCatalogEntry(entry), query)
        if (base <= 0) return 0
        return when (entry.hiddenReason) {
            "blocked" -> (base * 0.45).toInt().coerceAtLeast(1)
            null -> base
            else -> (base * 0.85).toInt().coerceAtLeast(1)
        }
    }

    private fun scoreInstalledRecord(record: DesktopExtensionRecord, query: ParsedQuery): Int =
        scoreDocument(indexInstalledRecord(record), query)

    private fun scoreDocument(doc: IndexedDocument, query: ParsedQuery): Int {
        if (query.directRepoSlug != null && doc.repoSlug.isNotEmpty() && doc.repoSlug == query.directRepoSlug) {
            return 1600
        }
        var total = 0
        val phrase = query.normalizedPhrase
        val compact = query.compactPhrase

        if (phrase.isNotEmpty()) {
            when {
                doc.normalizedName == phrase || (compact.isNotEmpty() && doc.compactName == compact) -> total += 1000
                doc.idCompact == compact && compact.isNotEmpty() -> total += 950
                doc.normalizedName.startsWith(phrase) || (compact.length >= 2 && doc.compactName.startsWith(compact)) -> total += 580
                doc.normalizedName.contains(phrase) -> total += 380
                compact.length >= 3 && doc.compactName.contains(compact) -> total += 340
                compact.length >= 4 && doc.compactAll.contains(compact) -> total += 220
            }
        }

        var acronymBonus = 0
        if (compact.length in 2..5 && doc.nameInitials.isNotEmpty() && doc.nameTokens.size >= 2) {
            if (doc.nameInitials == compact) acronymBonus = 260
            else if (compact.length >= 3 && doc.nameInitials.startsWith(compact)) acronymBonus = 160
        }
        total += acronymBonus

        if (query.tokens.isEmpty()) return total

        var tokenSum = 0
        for (token in query.tokens) {
            val best = scoreToken(doc, token)
            if (best <= 0) {
                if (query.tokens.size == 1 && acronymBonus > 0) {
                    continue
                } else if (compact.length >= 4 && doc.compactName.contains(compact)) {
                    tokenSum += 90
                } else if (compact.length >= 5 && doc.compactAll.contains(compact)) {
                    tokenSum += 60
                } else {
                    return 0
                }
            } else {
                tokenSum += best
            }
        }
        return total + tokenSum
    }

    private fun scoreToken(doc: IndexedDocument, token: QueryToken): Int {
        var best = 0
        for (variant in token.variants) {
            val rawScore = scoreSingleVariant(doc, variant.text, variant.allowFuzzy)
            val weighted = (rawScore * variant.weight).toInt()
            if (weighted > best) best = weighted
        }
        return best
    }

    private fun scoreSingleVariant(doc: IndexedDocument, q: String, allowFuzzy: Boolean): Int {
        if (q.isEmpty()) return 0
        var best = 0

        for (t in doc.nameTokens) {
            val s = when {
                t == q -> 320
                t.startsWith(q) -> 235
                q.length >= 3 && t.contains(q) -> 165
                allowFuzzy -> fuzzyScore(q, t, maxDist1 = 135, maxDist2 = 90)
                else -> 0
            }
            if (s > best) best = s
        }
        if (q.length >= 3 && doc.compactName.contains(q)) {
            val s = if (doc.compactName.startsWith(q)) 250 else 170
            if (s > best) best = s
        }
        for (t in doc.highTokens) {
            val s = when {
                t == q -> 215
                t.startsWith(q) -> 160
                q.length >= 3 && t.contains(q) -> 115
                allowFuzzy -> fuzzyScore(q, t, maxDist1 = 110, maxDist2 = 75)
                else -> 0
            }
            if (s > best) best = s
        }
        for (t in doc.mediumTokens) {
            val s = when {
                t == q -> 140
                t.startsWith(q) -> 105
                q.length >= 3 && t.contains(q) -> 80
                allowFuzzy -> fuzzyScore(q, t, maxDist1 = 75, maxDist2 = 0)
                else -> 0
            }
            if (s > best) best = s
        }
        for (t in doc.lowTokens) {
            val s = when {
                t == q -> 95
                t.startsWith(q) -> 70
                q.length >= 4 && t.contains(q) -> 50
                allowFuzzy && q.length >= 5 -> fuzzyScore(q, t, maxDist1 = 55, maxDist2 = 0)
                else -> 0
            }
            if (s > best) best = s
        }
        return best
    }

    private fun fuzzyScore(q: String, target: String, maxDist1: Int, maxDist2: Int): Int {
        val qLen = q.length
        val tLen = target.length
        if (qLen < 4 || tLen < 3) return 0
        val maxAllowed = if (qLen >= 6 && maxDist2 > 0) 2 else 1
        val lenDiff = kotlin.math.abs(qLen - tLen)
        if (lenDiff > maxAllowed) return 0
        if (qLen == 4 && q[0] != target[0] && !(q[0] == target[1] && q[1] == target[0])) return 0
        val dist = DesktopExtensionSearchLexicon.damerauLevenshtein(q, target, maxAllowed)
        if (dist > maxAllowed) return 0
        return when {
            dist == 1 -> maxDist1
            dist == 2 && maxDist2 > 0 -> maxDist2
            else -> 0
        }
    }
}
