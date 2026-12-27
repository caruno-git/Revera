/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.TrackInfo
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.util.Locale

/**
 * Pure SoundCloud v2 HTML/JS asset extraction, track JSON parsing (including publisher metadata
 * and fan-archive title/artist splitting), candidate ranking, and transcoding selection.
 */
internal object DesktopSoundCloudParser {
    const val MIN_FULL_DURATION_MS = 45_000L
    private const val MIN_MATCH_SCORE = 50

    private val ASSET_URL_REGEX = Regex("""https?://[^"'\s<>]+/assets/[^"'\s<>]+\.js""")
    private val SCRIPT_SRC_REGEX = Regex("""<script[^>]+src=["']([^"']+\.js(?:\?[^"']*)?)["']""", RegexOption.IGNORE_CASE)
    private val CLIENT_ID_REGEX = Regex("""client_id\s*[:=]\s*["']([A-Za-z0-9_-]{16,64})["']""")
    private val PRESET_KBPS_REGEX = Regex("""(\d+)k""", RegexOption.IGNORE_CASE)
    private val ARTIST_TITLE_SPLIT_REGEX = Regex("""\s+[-–—]\s+""")
    private val EXTRA_SC_PENALTIES = listOf(
        "mashup", "bootleg", "remake", "extended", "reupload", "edit",
    )

    fun extractAssetScriptUrls(html: String, baseUrl: String): List<String> {
        val ordered = LinkedHashSet<String>()
        for (m in ASSET_URL_REGEX.findAll(html)) {
            ordered += m.value
        }
        for (m in SCRIPT_SRC_REGEX.findAll(html)) {
            val resolved = DesktopHlsAudioFetcher.resolveUrl(baseUrl, m.groupValues[1])
            if (resolved.contains("/assets/", ignoreCase = true) || ordered.isEmpty()) {
                ordered += resolved
            }
        }
        return ordered.toList()
    }

    fun extractClientIdFromJs(js: String): String? =
        CLIENT_ID_REGEX.find(js)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }

    fun extractDirectTrackId(track: TrackInfo): Long? {
        if (!track.uri.startsWith("soundcloud:track:")) return null
        return track.uri.removePrefix("soundcloud:track:").trim().toLongOrNull()
    }

    fun parseSearchTracks(root: JsonObject): List<DesktopSoundCloudAudioFallback.SearchTrack> =
        (root["collection"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::parseTrackObject) }

    fun resolveTrackTitleAndArtist(
        rawTitle: String,
        uploader: String,
        pubArtist: String?,
    ): Pair<String, String> {
        val trimmedTitle = rawTitle.trim()
        if (!pubArtist.isNullOrBlank()) return trimmedTitle to pubArtist.trim()
        val match = ARTIST_TITLE_SPLIT_REGEX.find(trimmedTitle)
        if (match != null) {
            val left = trimmedTitle.substring(0, match.range.first).trim()
            val right = trimmedTitle.substring(match.range.last + 1).trim()
            val normLeft = TrackMatchScoring.normalizeText(left)
            val normUp = TrackMatchScoring.normalizeText(uploader)
            val fanArchive = normUp.isEmpty() || (!normUp.contains(normLeft) && !normLeft.contains(normUp))
            if (left.length in 2..60 && right.length >= 2 &&
                !left.startsWith("(") && !left.startsWith("[") &&
                normLeft.isNotEmpty() && fanArchive
            ) {
                return right to left
            }
        }
        return trimmedTitle to uploader
    }

    fun parseTrackObject(obj: JsonObject): DesktopSoundCloudAudioFallback.SearchTrack? {
        val id = (obj["id"] as? JsonPrimitive)?.longOrNull ?: return null
        val rawTitle = obj.str("title").orEmpty()
        if (rawTitle.isBlank()) return null
        val userObj = obj["user"] as? JsonObject
        val pubMeta = obj["publisher_metadata"] as? JsonObject
        val pubArtist = pubMeta?.str("artist")?.trim()?.takeIf { it.isNotEmpty() }
        val pubIsrc = pubMeta?.str("isrc")?.trim()?.replace("-", "")?.replace(" ", "")
            ?.uppercase(Locale.ROOT)?.takeIf { it.length >= 8 }
        val pubAlbum = pubMeta?.str("album_title")?.trim().orEmpty()
        val uploader = userObj?.str("username")?.trim().orEmpty()
        val (title, artist) = resolveTrackTitleAndArtist(rawTitle, uploader, pubArtist)
        val durationMs = (obj["duration"] as? JsonPrimitive)?.longOrNull ?: 0L
        val fullDurationMs = (obj["full_duration"] as? JsonPrimitive)?.longOrNull ?: durationMs
        val policy = obj.str("policy").orEmpty()
        val trackAuth = obj.str("track_authorization")
        val transcodingsArr = ((obj["media"] as? JsonObject)?.get("transcodings") as? JsonArray).orEmpty()
        val transcodings = transcodingsArr.mapNotNull { tElem ->
            val tObj = tElem as? JsonObject ?: return@mapNotNull null
            val url = tObj.str("url")?.takeIf {
                it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
            } ?: return@mapNotNull null
            val fmt = tObj["format"] as? JsonObject
            DesktopSoundCloudAudioFallback.Transcoding(
                url = url,
                protocol = fmt?.str("protocol").orEmpty(),
                mimeType = fmt?.str("mime_type").orEmpty(),
                snipped = (tObj["snipped"] as? JsonPrimitive)?.booleanOrNull ?: false,
                preset = tObj.str("preset").orEmpty(),
            )
        }
        val artworkUrl = obj.str("artwork_url")?.replace("-large", "-t500x500")
            ?: userObj?.str("avatar_url")?.replace("-large", "-t500x500")
        return DesktopSoundCloudAudioFallback.SearchTrack(
            id = id,
            title = title,
            artist = artist,
            durationMs = durationMs,
            fullDurationMs = fullDurationMs,
            policy = policy,
            trackAuthorization = trackAuth,
            transcodings = transcodings,
            artworkUrl = artworkUrl,
            isrc = pubIsrc,
            album = pubAlbum,
        )
    }

    fun filterAndRankTracks(
        track: TrackInfo,
        candidates: List<DesktopSoundCloudAudioFallback.SearchTrack>,
        preferCompact: Boolean = false,
    ): List<DesktopSoundCloudAudioFallback.SearchTrack> {
        val scored = candidates.mapNotNull { cand ->
            if (cand.policy.equals("SNIP", ignoreCase = true) ||
                cand.policy.equals("BLOCK", ignoreCase = true)
            ) {
                return@mapNotNull null
            }
            val isPreviewByRequest = track.durationMs > MIN_FULL_DURATION_MS &&
                cand.durationMs in 1L until MIN_FULL_DURATION_MS
            val isTruncatedPreview = cand.fullDurationMs >= MIN_FULL_DURATION_MS &&
                cand.durationMs in 1L until MIN_FULL_DURATION_MS
            if (isPreviewByRequest || isTruncatedPreview) {
                return@mapNotNull null
            }
            if (!TrackMatchScoring.isStrictDurationMatch(track.durationMs, cand.durationMs)) {
                return@mapNotNull null
            }
            if (!TrackMatchScoring.hasTitleOverlap(track, cand.title)) {
                return@mapNotNull null
            }
            if (selectPlayableTranscodings(cand.transcodings, preferCompact).isEmpty()) {
                return@mapNotNull null
            }
            val baseScore = TrackMatchScoring.scoreCandidate(
                track = track,
                candTitle = cand.title,
                candSubtitleOrArtist = cand.artist,
                candDurationMs = cand.durationMs,
                extraPenaltyWords = EXTRA_SC_PENALTIES,
            )
            if (baseScore < MIN_MATCH_SCORE) return@mapNotNull null
            val hasProgressiveMp3 = cand.transcodings.any { isProgressiveMp3(it) }
            cand to (baseScore + if (hasProgressiveMp3) 10 else 0)
        }
        return scored.sortedByDescending { it.second }.map { it.first }
    }

    fun selectPlayableTranscodings(
        transcodings: List<DesktopSoundCloudAudioFallback.Transcoding>,
        preferCompact: Boolean = false,
    ): List<DesktopSoundCloudAudioFallback.Transcoding> {
        val usable = transcodings.filter { !it.snipped }
        if (usable.isEmpty()) return emptyList()

        val progressiveMp3 = usable.filter { isProgressiveMp3(it) }
        val hlsAac = usable.filter { isHlsAac(it) }.sortedByDescending { tc ->
            val kbps = extractPresetKbps(tc.preset)
            if (preferCompact) -kbps else kbps
        }
        val hlsMp3 = usable.filter { isHlsMp3(it) }
        return progressiveMp3 + hlsAac + hlsMp3
    }

    private fun isProgressiveMp3(tc: DesktopSoundCloudAudioFallback.Transcoding): Boolean =
        !tc.snipped &&
            tc.protocol.equals("progressive", ignoreCase = true) &&
            tc.mimeType.lowercase(Locale.ROOT).contains("mpeg")

    private fun isHlsAac(tc: DesktopSoundCloudAudioFallback.Transcoding): Boolean {
        if (tc.snipped || !tc.protocol.equals("hls", ignoreCase = true)) return false
        val m = tc.mimeType.lowercase(Locale.ROOT)
        return m.contains("mp4") || m.contains("aac")
    }

    private fun isHlsMp3(tc: DesktopSoundCloudAudioFallback.Transcoding): Boolean {
        if (tc.snipped || !tc.protocol.equals("hls", ignoreCase = true)) return false
        val m = tc.mimeType.lowercase(Locale.ROOT)
        return m.contains("mpeg") && !m.contains("mpegurl")
    }

    private fun extractPresetKbps(preset: String): Int =
        PRESET_KBPS_REGEX.find(preset)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 128

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull
}
