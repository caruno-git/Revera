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
import kotlin.math.abs
import kotlin.math.log10

/**
 * Pure SoundCloud v2 HTML/JS asset extraction, track JSON parsing (including publisher metadata,
 * verified artist flags, engagement metrics, and fan-archive title/artist splitting), strict
 * anti-variant candidate ranking, and transcoding selection.
 */
internal object DesktopSoundCloudParser {
    const val MIN_FULL_DURATION_MS = 45_000L
    private const val MIN_MATCH_SCORE = 75
    private const val SC_MIN_DURATION_TOLERANCE_MS = 4_500L
    private const val SC_MAX_DURATION_TOLERANCE_MS = 8_000L
    private const val SC_DURATION_TOLERANCE_RATIO = 0.045

    private val ASSET_URL_REGEX = Regex("""https?://[^"'\s<>]+/assets/[^"'\s<>]+\.js""")
    private val SCRIPT_SRC_REGEX = Regex("""<script[^>]+src=["']([^"']+\.js(?:\?[^"']*)?)["']""", RegexOption.IGNORE_CASE)
    private val CLIENT_ID_REGEX = Regex("""client_id\s*[:=]\s*["']([A-Za-z0-9_-]{16,64})["']""")
    private val PRESET_KBPS_REGEX = Regex("""(\d+)k""", RegexOption.IGNORE_CASE)
    private val ARTIST_TITLE_SPLIT_REGEX = Regex("""\s+[-–—]\s+""")

    /**
     * Musical alterations and low-effort edits that must be hard-rejected on SoundCloud unless the
     * requested Spotify/catalog track itself explicitly contains the same variant marker.
     * Matched on Unicode word boundaries so ordinary words ("alive", "credit", "rain") are safe.
     */
    private val HARD_VARIANT_PATTERNS: List<Pair<String, Regex>> = listOf(
        "remix" to wordRegex("""re[- ]?mix(?:es|ed)?|rmx|\u0440\u0435\u043C\u0438\u043A\u0441\p{L}*"""),
        "slowed" to wordRegex("""slow(?:ed)?(?:\s*[+&/]\s*reverb)?|chopped|screwed|\u0437\u0430\u043C\u0435\u0434\u043B\p{L}*"""),
        "reverb" to wordRegex("""reverb(?:ed)?|\u0440\u0435\u0432\u0435\u0440\u0431\p{L}*"""),
        "sped_up" to wordRegex("""sped[- ]?up|speed[- ]?up|fast\s+version|\u0443\u0441\u043A\u043E\u0440\p{L}*"""),
        "nightcore" to wordRegex("""nightcore|daycore|\u043D\u0430\u0439\u0442\u043A\u043E\u0440\p{L}*"""),
        "cover" to wordRegex("""cover(?:ed|s)?|ai\s+cover|\u043A\u0430\u0432\u0435\u0440\p{L}*"""),
        "karaoke" to wordRegex("""karaoke|\u043A\u0430\u0440\u0430\u043E\u043A\u0435"""),
        "instrumental" to wordRegex("""instrumental|type\s+beat|free\s+beat|\u043C\u0438\u043D\u0443\u0441(?:\u043E\u0432\u043A\u0430)?|\u0438\u043D\u0441\u0442\u0440\u0443\u043C\u0435\u043D\u0442\u0430\u043B\p{L}*"""),
        "acapella" to wordRegex("""a\s?cap+el+a|vocals?\s+only|\u0430\u043A\u0430\u043F\u0435\u043B\p{L}*"""),
        "mashup" to wordRegex("""mash[- ]?up|\u043C\u044D\u0448\u0430\u043F\p{L}*|\u043C\u0435\u0448\u0430\u043F\p{L}*"""),
        "bootleg" to wordRegex("""bootleg|\u0431\u0443\u0442\u043B\u0435\u0433\p{L}*"""),
        "flip" to wordRegex("""flip(?:ped)?"""),
        "remake" to wordRegex("""remake|re[- ]?prod(?:uced)?|rework"""),
        "bass_boosted" to wordRegex("""bass\s*boost(?:ed)?|earrape|8d(?:\s+audio)?|16d|3d\s+audio|\u0431\u0430\u0441+\s*\u0431\u0443\u0441\u0442\p{L}*"""),
        "live" to wordRegex("""live(?:\s+(?:at|in|from|session|version|performance))?|concert|unplugged|\u043B\u0430\u0439\u0432|\u043A\u043E\u043D\u0446\u0435\u0440\u0442\p{L}*"""),
        "acoustic" to wordRegex("""acoustic|\u0430\u043A\u0443\u0441\u0442\u0438\u043A\p{L}*"""),
        "pitched" to wordRegex("""pitched|pitch\s*shift(?:ed)?|432\s?hz|396\s?hz|528\s?hz"""),
        "snippet" to wordRegex("""snippet|preview|teaser|trimmed|leaked?|\u0441\u043D\u0438\u043F+\u0435\u0442\p{L}*|\u0441\u043B\u0438\u0432"""),
        "loop" to wordRegex("""\d+\s*(?:hour|hr)s?|loop(?:ed)?|extended\s+(?:mix|version|cut)"""),
        "genre_flip" to wordRegex("""hardstyle|jersey\s+club|drill\s+version|phonk\s+version|lofi\s+version|lo-fi\s+version|piano\s+version|guitar\s+version|orchestral"""),
        "tiktok_edit" to wordRegex("""tiktok\s+(?:version|edit|audio|sound)|edit\s+audio|radio\s+edit|clean\s+version|censored"""),
        "ai_voice" to wordRegex("""ai\s+version|voice\s+ai|ai\s+gen(?:erated)?"""),
    )

    private val UPLOADER_SPAM_REGEX = wordRegex(
        """slowed|nightcore|reverb|bass\s*boost|8d\s*audio|karaoke|instrumental|type\s*beat|remixes|covers|tiktok\s*audio|sped\s*up|speed\s*up""",
    )

    private val SOFT_SC_PENALTIES = listOf(
        "reupload", "re-upload", "extended", "edit", "demo", "mix",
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
        val rawTitle = obj.str("title").orEmpty().trim()
        if (rawTitle.isBlank()) return null
        val userObj = obj["user"] as? JsonObject
        val pubMeta = obj["publisher_metadata"] as? JsonObject
        val pubArtist = pubMeta?.str("artist")?.trim()?.takeIf { it.isNotEmpty() }
        val pubIsrc = pubMeta?.str("isrc")?.trim()?.replace("-", "")?.replace(" ", "")
            ?.uppercase(Locale.ROOT)?.takeIf { it.length >= 8 }
        val pubUpc = pubMeta?.str("upc_or_ean")?.trim()?.takeIf { it.isNotEmpty() }
        val pubAlbum = pubMeta?.str("album_title")?.trim().orEmpty()
        val uploader = userObj?.str("username")?.trim().orEmpty()
        val verified = (userObj?.get("verified") as? JsonPrimitive)?.booleanOrNull ?: false
        val hasPubMeta = pubArtist != null || pubIsrc != null || pubUpc != null
        val playbackCount = (obj["playback_count"] as? JsonPrimitive)?.longOrNull ?: 0L
        val likesCount = (obj["likes_count"] as? JsonPrimitive)?.longOrNull ?: 0L
        val tagList = obj.str("tag_list").orEmpty()
        val genre = obj.str("genre").orEmpty()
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
            rawTitle = rawTitle,
            uploader = uploader,
            verifiedUploader = verified,
            hasPublisherMetadata = hasPubMeta,
            playbackCount = playbackCount,
            likesCount = likesCount,
            tagList = tagList,
            genre = genre,
        )
    }

    fun filterAndRankTracks(
        track: TrackInfo,
        candidates: List<DesktopSoundCloudAudioFallback.SearchTrack>,
        preferCompact: Boolean = false,
    ): List<DesktopSoundCloudAudioFallback.SearchTrack> {
        val wantIsrc = normalizeIsrc(track.isrc)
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
            if (selectPlayableTranscodings(cand.transcodings, preferCompact).isEmpty()) {
                return@mapNotNull null
            }
            val exactIsrc = wantIsrc != null && wantIsrc == normalizeIsrc(cand.isrc)
            if (!exactIsrc) {
                if (!isSoundCloudDurationMatch(track.durationMs, cand.durationMs)) {
                    return@mapNotNull null
                }
                if (!TrackMatchScoring.hasTitleOverlap(track, cand.title)) {
                    return@mapNotNull null
                }
                val artistMatches = TrackMatchScoring.hasArtistOverlap(track, cand.rawTitle, cand.artist) ||
                    TrackMatchScoring.hasArtistOverlap(track, cand.title, cand.uploader)
                if (!artistMatches) {
                    return@mapNotNull null
                }
                if (hasUnrequestedVariant(track, cand)) {
                    return@mapNotNull null
                }
            } else if (!TrackMatchScoring.isStrictDurationMatch(track.durationMs, cand.durationMs)) {
                return@mapNotNull null
            }

            val baseScore = TrackMatchScoring.scoreCandidate(
                track = track,
                candTitle = cand.title,
                candSubtitleOrArtist = cand.artist,
                candDurationMs = cand.durationMs,
                extraPenaltyWords = SOFT_SC_PENALTIES,
            )
            val totalScore = baseScore + authenticityBonus(track, cand, exactIsrc)
            if (!exactIsrc && totalScore < MIN_MATCH_SCORE) return@mapNotNull null
            cand to totalScore
        }
        return scored.sortedByDescending { it.second }.map { it.first }
    }

    internal fun hasUnrequestedVariant(
        track: TrackInfo,
        cand: DesktopSoundCloudAudioFallback.SearchTrack,
    ): Boolean {
        val requestedContext = "${track.title} ${track.album} ${track.artist}".lowercase(Locale.ROOT)
        val candidateTitleContext = "${cand.rawTitle} ${cand.title}".lowercase(Locale.ROOT)
        val candidateTagContext = "${cand.tagList} ${cand.genre}".lowercase(Locale.ROOT)
        val uploaderLower = cand.uploader.lowercase(Locale.ROOT)

        for ((_, regex) in HARD_VARIANT_PATTERNS) {
            if (regex.containsMatchIn(requestedContext)) continue
            if (regex.containsMatchIn(candidateTitleContext)) return true
            if (candidateTagContext.isNotBlank() && regex.containsMatchIn(candidateTagContext)) return true
        }
        if (uploaderLower.isNotBlank() &&
            !TrackMatchScoring.hasArtistOverlap(track, "", cand.uploader) &&
            UPLOADER_SPAM_REGEX.containsMatchIn(uploaderLower) &&
            !UPLOADER_SPAM_REGEX.containsMatchIn(requestedContext)
        ) {
            return true
        }
        return false
    }

    private fun authenticityBonus(
        track: TrackInfo,
        cand: DesktopSoundCloudAudioFallback.SearchTrack,
        exactIsrc: Boolean,
    ): Int {
        var bonus = 0
        if (exactIsrc) bonus += 120

        val uploaderMatchesArtist = cand.uploader.isNotBlank() &&
            TrackMatchScoring.hasArtistOverlap(track, "", cand.uploader)
        if (uploaderMatchesArtist) {
            bonus += 28
            if (cand.verifiedUploader) bonus += 16
        } else if (cand.verifiedUploader && cand.hasPublisherMetadata) {
            bonus += 10
        }
        if (cand.hasPublisherMetadata) {
            bonus += 20
        }
        if (track.durationMs > 0L && cand.durationMs > 0L) {
            val diffMs = abs(track.durationMs - cand.durationMs)
            bonus += when {
                diffMs <= 1_500L -> 15
                diffMs <= 3_000L -> 8
                diffMs > 5_500L -> -12
                else -> 0
            }
        }
        val plays = cand.playbackCount.coerceAtLeast(0L)
        if (plays > 0L) {
            // Smooth 0..22 tie-breaker favoring canonical uploads over 20-play bedroom reuploads.
            bonus += (log10(plays.toDouble() + 1.0) * 3.2).toInt().coerceIn(0, 22)
        }
        val likes = cand.likesCount.coerceAtLeast(0L)
        if (likes >= 100L) {
            bonus += (log10(likes.toDouble()) * 1.5).toInt().coerceIn(0, 8)
        }
        return bonus
    }

    private fun isSoundCloudDurationMatch(targetMs: Long, candidateMs: Long): Boolean {
        if (targetMs <= 0L || candidateMs <= 0L) return true
        val toleranceMs = (targetMs * SC_DURATION_TOLERANCE_RATIO)
            .toLong()
            .coerceIn(SC_MIN_DURATION_TOLERANCE_MS, SC_MAX_DURATION_TOLERANCE_MS)
        return abs(targetMs - candidateMs) <= toleranceMs
    }

    private fun normalizeIsrc(raw: String?): String? =
        raw?.trim()?.replace("-", "")?.replace(" ", "")?.uppercase(Locale.ROOT)?.takeIf { it.length >= 8 }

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

    private fun wordRegex(body: String): Regex =
        Regex("""(?<![\p{L}\p{N}])(?:$body)(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull
}
