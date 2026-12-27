package com.music.spotui.audiobook

import kotlinx.coroutines.CancellationException

/**
 * Facade for resolving free public-domain audiobooks matching a catalog title/author.
 */
class FreeAudiobooks(
    private val libriVox: LibriVox = LibriVox(),
) {
    data class Chapter(
        val id: String,
        val title: String,
        val streamUrl: String,
        val durationSeconds: Long,
    )

    data class MatchedBook(
        val source: String,
        val id: String,
        val title: String,
        val authors: List<String>,
        val language: String,
        val pageUrl: String,
        val matchScore: Double,
        val chapters: List<Chapter>,
    )

    suspend fun findBestMatch(title: String, author: String? = null): MatchedBook? {
        val candidates = try {
            libriVox.searchByTitle(title, limit = 10)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        var bestBook: LibriVox.Book? = null
        var bestAuthors: List<String> = emptyList()
        var bestScore = -1.0

        for (book in candidates) {
            if (book.sections.isEmpty()) continue
            val authorNames = book.authors.map { it.fullName() }.filter { it.isNotBlank() }
            val s = AudiobookMatch.score(title, author, book.title, authorNames)
            if (bestBook == null || s > bestScore) {
                bestBook = book
                bestAuthors = authorNames
                bestScore = s
            }
        }

        val book = bestBook ?: return null
        val score = bestScore
        if (!AudiobookMatch.isStrongMatch(score)) return null

        val chapters = book.sections
            .filter { it.listenUrl.startsWith("https://") || it.listenUrl.startsWith("http://") }
            .map { sec ->
                Chapter(
                    id = sec.id.ifBlank { sec.sectionNumber },
                    title = sec.title.ifBlank { "Chapter ${sec.sectionNumber}" },
                    streamUrl = sec.listenUrl,
                    durationSeconds = sec.durationSeconds(),
                )
            }
        if (chapters.isEmpty()) return null

        return MatchedBook(
            source = "librivox",
            id = book.id,
            title = book.title,
            authors = bestAuthors,
            language = book.language,
            pageUrl = book.urlLibriVox,
            matchScore = score,
            chapters = chapters,
        )
    }
}
