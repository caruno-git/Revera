/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.TrackInfo
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.util.Locale

internal data class InnerTubePlayerClient(
    val clientName: String,
    val clientVersion: String,
    val clientId: String,
    val userAgent: String,
    val deviceMake: String? = null,
    val deviceModel: String? = null,
    val osName: String? = null,
    val osVersion: String? = null,
    val androidSdkVersion: Int? = null,
)

/**
 * Pure JSON parsing and strict Songs-only / Symphonia-compatible format selection for YouTube Music InnerTube.
 */
internal object DesktopYouTubeMusicParser {
    private const val MIN_YTM_MATCH_SCORE = 40
    private const val MIN_RELAXED_YTM_MATCH_SCORE = 30
    private val VIDEO_ID_REGEX = Regex("""^[A-Za-z0-9_-]{11}$""")
    private val DURATION_REGEX = Regex("""(\d+):(\d{2})(?::(\d{2}))?""")
    private val YTM_VIDEO_PENALTIES = listOf(
        "official video", "music video", "official mv", "lyric video", "reaction", "concert", "visualizer",
    )

    val PLAYER_CLIENTS: List<InnerTubePlayerClient> = listOf(
        InnerTubePlayerClient(
            "IOS_PRODUCER", "0.147.945", "92",
            "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            "Apple", "iPhone16,2", "iPhone", "18.3.2.22D82",
        ),
        InnerTubePlayerClient(
            "VISIONOS", "1.02", "101",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
            "Apple", "RealityDevice17,1", "visionOS", "26.5.23O471",
        ),
        InnerTubePlayerClient(
            "IOS", "21.26.4", "5",
            "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            "Apple", "iPhone16,2", "iPhone", "18.3.2.22D82",
        ),
        InnerTubePlayerClient(
            "ANDROID_VR", "1.65.10", "28",
            "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            "Oculus", "Quest 3", "Android", "12L", androidSdkVersion = 32,
        ),
    )

    fun extractDirectVideoId(track: TrackInfo): String? {
        if (track.uri.startsWith("ytmusic:track:")) {
            val id = track.uri.removePrefix("ytmusic:track:").trim()
            if (VIDEO_ID_REGEX.matches(id)) return id
        }
        if (track.uri.startsWith("https://music.youtube.com/watch") ||
            track.uri.startsWith("https://www.youtube.com/watch")
        ) {
            val v = track.uri.substringAfter("v=", "").substringBefore('&').trim()
            if (VIDEO_ID_REGEX.matches(v)) return v
        }
        return null
    }

    fun buildSearchQuery(track: TrackInfo): String {
        val primaryArtist = track.artists.firstOrNull()?.trim().orEmpty()
            .ifBlank { track.artist.substringBefore(',').trim() }
        val title = track.title.trim()
        return listOf(primaryArtist, title).filter { it.isNotBlank() }.joinToString(" ")
    }

    fun parseSearchCandidates(root: JsonObject): List<DesktopBuiltinAudioResolver.SearchCandidate> {
        val out = ArrayList<DesktopBuiltinAudioResolver.SearchCandidate>()
        val seen = HashSet<String>()
        fun walk(node: JsonElement) {
            when (node) {
                is JsonArray -> node.forEach(::walk)
                is JsonObject -> {
                    val renderer = node["musicResponsiveListItemRenderer"] as? JsonObject
                    if (renderer != null) {
                        extractRendererCandidate(renderer)?.let { cand ->
                            if (seen.add(cand.videoId)) out += cand
                        }
                    }
                    node.values.forEach(::walk)
                }
                else -> Unit
            }
        }
        walk(root)
        return out
    }

    fun rankCandidates(
        track: TrackInfo,
        candidates: List<DesktopBuiltinAudioResolver.SearchCandidate>,
        relaxed: Boolean = false,
    ): List<DesktopBuiltinAudioResolver.SearchCandidate> {
        val minScore = if (relaxed) MIN_RELAXED_YTM_MATCH_SCORE else MIN_YTM_MATCH_SCORE
        val scored = candidates.mapNotNull { cand ->
            val durationOk = if (relaxed) {
                TrackMatchScoring.isRelaxedDurationMatch(track.durationMs, cand.durationMs)
            } else {
                TrackMatchScoring.isStrictDurationMatch(track.durationMs, cand.durationMs)
            }
            if (!durationOk) {
                return@mapNotNull null
            }
            if (!TrackMatchScoring.hasTitleOverlap(track, cand.title)) {
                return@mapNotNull null
            }
            val score = TrackMatchScoring.scoreCandidate(
                track = track,
                candTitle = cand.title,
                candSubtitleOrArtist = cand.subtitle,
                candDurationMs = cand.durationMs,
                extraPenaltyWords = YTM_VIDEO_PENALTIES,
            )
            if (score < minScore) null else (cand to score)
        }
        return scored.sortedByDescending { it.second }.map { it.first }
    }

    fun parseAudioFormats(root: JsonObject): List<DesktopBuiltinAudioResolver.AudioFormatCandidate> {
        val adaptive = ((root["streamingData"] as? JsonObject)?.get("adaptiveFormats") as? JsonArray).orEmpty()
        val out = ArrayList<DesktopBuiltinAudioResolver.AudioFormatCandidate>(adaptive.size)
        for (elem in adaptive) {
            val obj = elem as? JsonObject ?: continue
            val mime = obj.str("mimeType").orEmpty()
            if (!mime.startsWith("audio/", ignoreCase = true)) continue
            val url = obj.str("url")?.takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: continue
            val itag = (obj["itag"] as? JsonPrimitive)?.intOrNull ?: 0
            val bitrate = (obj["averageBitrate"] as? JsonPrimitive)?.intOrNull
                ?: (obj["bitrate"] as? JsonPrimitive)?.intOrNull ?: 0
            out += DesktopBuiltinAudioResolver.AudioFormatCandidate(
                itag = itag,
                url = url,
                mimeType = mime,
                bitrate = bitrate,
                sampleRateHz = obj.str("audioSampleRate")?.toIntOrNull(),
                durationMs = obj.str("approxDurationMs")?.toLongOrNull(),
            )
        }
        return out
    }

    fun selectSymphoniaCompatibleFormat(
        formats: List<DesktopBuiltinAudioResolver.AudioFormatCandidate>,
        preferCompact: Boolean,
    ): DesktopBuiltinAudioResolver.AudioFormatCandidate? {
        if (formats.isEmpty()) return null
        val mp4Aac = formats.filter {
            val m = it.mimeType.lowercase(Locale.ROOT)
            m.contains("audio/mp4") || m.contains("mp4a")
        }
        if (mp4Aac.isNotEmpty()) {
            return if (preferCompact) {
                mp4Aac.firstOrNull { it.itag == 139 } ?: mp4Aac.minByOrNull { it.bitrate }
            } else {
                mp4Aac.maxByOrNull { it.bitrate }
            }
        }
        val vorbis = formats.filter { it.mimeType.lowercase(Locale.ROOT).contains("vorbis") }
        if (vorbis.isNotEmpty()) {
            return if (preferCompact) vorbis.minByOrNull { it.bitrate } else vorbis.maxByOrNull { it.bitrate }
        }
        return null
    }

    fun inferCodecLabel(mimeType: String): String {
        val m = mimeType.lowercase(Locale.ROOT)
        return when {
            m.contains("mp4a") || m.contains("aac") || m.contains("audio/mp4") -> "aac"
            m.contains("vorbis") -> "vorbis"
            m.contains("flac") -> "flac"
            else -> "audio"
        }
    }

    fun parseDurationMs(text: String): Long {
        val m = DURATION_REGEX.find(text) ?: return 0L
        val a = m.groupValues[1].toLongOrNull() ?: return 0L
        val b = m.groupValues[2].toLongOrNull() ?: return 0L
        val c = m.groupValues[3].toLongOrNull()
        return if (c != null) (a * 3600L + b * 60L + c) * 1000L else (a * 60L + b) * 1000L
    }

    private fun extractRendererCandidate(renderer: JsonObject): DesktopBuiltinAudioResolver.SearchCandidate? {
        val videoId = findFirstVideoId(renderer) ?: return null
        val columns = (renderer["flexColumns"] as? JsonArray).orEmpty()
        val colTexts = columns.mapNotNull { col ->
            val textObj = ((col as? JsonObject)
                ?.get("musicResponsiveListItemFlexColumnRenderer") as? JsonObject)
                ?.get("text") as? JsonObject
            runsText(textObj).takeIf { it.isNotBlank() }
        }
        val title = colTexts.firstOrNull().orEmpty()
        val subtitle = colTexts.drop(1).joinToString(" · ")
        val durationMs = parseDurationMs(subtitle)
        return DesktopBuiltinAudioResolver.SearchCandidate(videoId, title, subtitle, durationMs)
    }

    private fun findFirstVideoId(node: JsonElement): String? {
        when (node) {
            is JsonArray -> node.forEach { findFirstVideoId(it)?.let { id -> return id } }
            is JsonObject -> {
                val direct = node.str("videoId")
                if (direct != null && VIDEO_ID_REGEX.matches(direct)) return direct
                node.values.forEach { findFirstVideoId(it)?.let { id -> return id } }
            }
            else -> Unit
        }
        return null
    }

    private fun runsText(obj: JsonObject?): String {
        if (obj == null) return ""
        obj.str("simpleText")?.let { return it }
        val runs = (obj["runs"] as? JsonArray).orEmpty()
        return runs.mapNotNull { (it as? JsonObject)?.str("text") }.joinToString("")
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull
}
