package com.music.spotui.audiobook

import java.text.Normalizer
import java.util.Locale
import kotlin.math.max

/**
 * Normalizes and scores title/author matches between catalog audiobooks
 * and public-domain sources such as LibriVox.
 */
object AudiobookMatch {
    private val noiseSuffix = Regex(
        """\s*[\(\[](?:unabridged|abridged|audiobook|version\s*\d+|dramatic reading|solo reading)[\)\]]\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val combiningMarks = Regex("""\p{M}+""")
    private val nonAlnum = Regex("""[^a-z0-9\s]+""")
    private val multiSpace = Regex("""\s+""")

    fun normalize(raw: String): String {
        val stripped = noiseSuffix.replace(raw, "")
        val ascii = Normalizer.normalize(stripped, Normalizer.Form.NFD)
            .replace(combiningMarks, "")
            .lowercase(Locale.ROOT)
        val cleaned = nonAlnum.replace(ascii, " ")
        return multiSpace.replace(cleaned, " ").trim()
    }

    private fun tokenJaccardNormalized(na: String, nb: String): Double {
        val sa = na.split(' ').filter { it.length > 1 }.toSet()
        val sb = nb.split(' ').filter { it.length > 1 }.toSet()
        if (sa.isEmpty() || sb.isEmpty()) return 0.0
        var inter = 0
        for (token in sa) if (token in sb) inter++
        val union = sa.size + sb.size - inter
        return inter.toDouble() / union.toDouble()
    }

    fun tokenJaccard(a: String, b: String): Double =
        tokenJaccardNormalized(normalize(a), normalize(b))

    fun score(
        queryTitle: String,
        queryAuthor: String?,
        candidateTitle: String,
        candidateAuthors: List<String>,
    ): Double {
        val nt = normalize(queryTitle)
        val ct = normalize(candidateTitle)
        val titleScore = when {
            nt.isBlank() || ct.isBlank() -> 0.0
            nt == ct -> 1.0
            ct.startsWith(nt) || nt.startsWith(ct) -> 0.85
            else -> tokenJaccardNormalized(nt, ct)
        }
        if (queryAuthor.isNullOrBlank() || candidateAuthors.isEmpty()) {
            return titleScore
        }
        val nq = normalize(queryAuthor)
        var authorScore = 0.0
        for (author in candidateAuthors) {
            val na = normalize(author)
            val candidateScore = max(tokenJaccardNormalized(nq, na), if (na.contains(nq)) 0.9 else 0.0)
            if (candidateScore > authorScore) authorScore = candidateScore
        }
        return titleScore * 0.7 + authorScore * 0.3
    }

    fun isStrongMatch(score: Double): Boolean = score >= 0.78
}
