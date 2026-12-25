/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.downloads

import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadState
import java.util.Locale

data class TriedDownloadSource(
    val id: String,
    val name: String,
)

/**
 * Pure failure classification and alternate-source rotation helpers for desktop downloads.
 */
object DesktopDownloadDiagnostics {
    private val HTTP_CODE_RE = Regex("""\bHTTP\s+(\d{3})\b""", RegexOption.IGNORE_CASE)
    private val URL_RE = Regex("""\b\w+://\S+""")
    private val WHITESPACE_RE = Regex("""\s+""")

    fun describeFailure(
        rawMessage: String?,
        triedSources: List<TriedDownloadSource> = emptyList(),
        requiredQuality: String? = null,
        notAnsweringSources: List<String> = emptyList(),
        isUnavailable: Boolean = false,
    ): String {
        val sourceNames = buildSourceLabel(triedSources, notAnsweringSources)
        val detail = classifyDetail(rawMessage, requiredQuality, isUnavailable, sourceNames)
        if (sourceNames.isBlank()) return detail
        if (detail.contains(sourceNames, ignoreCase = true)) return detail
        return "$sourceNames · $detail"
    }

    /**
     * Picks another enabled download source for one-click retry. Prefers a source not yet tried
     * during the failed attempt; if every enabled source was already queried, rotates past
     * [lastUsedSourceId] or the first tried source. Returns null when fewer than 2 sources exist.
     */
    fun pickAlternateSource(
        enabledSources: List<TriedDownloadSource>,
        triedSources: List<TriedDownloadSource>,
        lastUsedSourceId: String? = null,
    ): TriedDownloadSource? {
        val unique = enabledSources.filter { it.id.isNotBlank() }.distinctBy { it.id }
        if (unique.size < 2) return null

        val triedIds = buildSet {
            triedSources.forEach { if (it.id.isNotBlank()) add(it.id) }
            if (!lastUsedSourceId.isNullOrBlank()) add(lastUsedSourceId)
        }
        unique.firstOrNull { it.id !in triedIds }?.let { return it }

        val pivotId = lastUsedSourceId?.takeIf { it.isNotBlank() }
            ?: triedSources.firstOrNull { it.id.isNotBlank() }?.id
            ?: return unique.firstOrNull()
        val idx = unique.indexOfFirst { it.id == pivotId }
        if (idx < 0) return unique.first()
        return unique[(idx + 1) % unique.size]
    }

    fun primaryLogSourceId(
        triedSources: List<TriedDownloadSource>,
        lastUsedSourceId: String?,
        enabledSources: List<TriedDownloadSource>,
    ): String? {
        val installedIds = enabledSources.mapTo(HashSet()) { it.id }
        val candidates = buildList {
            if (!lastUsedSourceId.isNullOrBlank()) add(lastUsedSourceId)
            triedSources.asReversed().forEach { if (it.id.isNotBlank()) add(it.id) }
            enabledSources.forEach { if (it.id.isNotBlank()) add(it.id) }
        }
        return candidates.firstOrNull { it in installedIds } ?: candidates.firstOrNull()
    }

    fun retryableTrackIds(items: Collection<DesktopDownloadItem>): List<String> =
        items.filter { it.state == DesktopDownloadState.FAILED || it.state == DesktopDownloadState.UNAVAILABLE }
            .map { it.trackId }

    fun triedSourcesOf(ids: List<String>, names: List<String>): List<TriedDownloadSource> =
        ids.mapIndexed { idx, id -> TriedDownloadSource(id, names.getOrElse(idx) { id }) }

    private fun buildSourceLabel(
        triedSources: List<TriedDownloadSource>,
        notAnsweringSources: List<String>,
    ): String {
        val names = (triedSources.map { it.name.ifBlank { it.id } } + notAnsweringSources)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        return when {
            names.isEmpty() -> ""
            names.size <= 2 -> names.joinToString(", ")
            else -> "${names[0]}, ${names[1]} +${names.size - 2}"
        }
    }

    private fun classifyDetail(
        rawMessage: String?,
        requiredQuality: String?,
        isUnavailable: Boolean,
        sourceNames: String,
    ): String {
        if (!requiredQuality.isNullOrBlank()) {
            return when (requiredQuality.uppercase(Locale.ROOT)) {
                "HI_RES", "LOSSLESS_ONLY" -> "No Hi-Res FLAC available"
                "CD" -> "No CD FLAC available"
                "SMALL", "COMPACT" -> "Requested quality unavailable"
                else -> "Required quality ($requiredQuality) unavailable"
            }
        }
        val msg = rawMessage?.trim().orEmpty()
        val lower = msg.lowercase(Locale.ROOT)

        HTTP_CODE_RE.find(msg)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { code ->
            return when (code) {
                429 -> "Rate limited (HTTP 429)"
                401, 403 -> "Access denied (HTTP $code)"
                404, 410 -> "File not found (HTTP $code)"
                in 500..599 -> "Server error (HTTP $code)"
                else -> "HTTP $code"
            }
        }

        return when {
            "timeout" in lower || "timed out" in lower -> "Timed out"
            "rate-limit" in lower || "rate_limit" in lower || "rate limit" in lower -> "Rate limited"
            "set aside" in lower -> "Temporarily rate-limited"
            "sign-in" in lower || "sign_in" in lower || "sign in" in lower -> "Sign-in required"
            "server-down" in lower || "server down" in lower || "inactive" in lower -> "Provider unavailable"
            "still starting" in lower -> "Extension still starting"
            "enospc" in lower || "no space" in lower || "could not create" in lower ||
                "could not move" in lower || "storage" in lower -> "Storage write failed"
            "preview" in lower -> "Preview only (wrong length)"
            "another version" in lower || "wrong length" in lower -> "Wrong track length"
            "not send a flac" in lower || "invalid flac" in lower -> "Source did not return FLAC"
            "not send an audio" in lower || "invalid audio" in lower || "could not be read" in lower -> "Invalid audio file"
            "unknownhost" in lower || "connect" in lower || "socket" in lower || "network" in lower -> "Network error"
            isUnavailable && sourceNames.isNotBlank() -> "Not found on $sourceNames"
            isUnavailable -> "No matching recording found"
            msg.isNotBlank() -> cleanSnippet(msg)
            else -> "Download failed"
        }
    }

    private fun cleanSnippet(raw: String): String {
        val cleaned = raw
            .replace(URL_RE, "")
            .replace(WHITESPACE_RE, " ")
            .trim()
        return if (cleaned.length > 72) cleaned.take(69).trimEnd() + "..." else cleaned
    }
}
