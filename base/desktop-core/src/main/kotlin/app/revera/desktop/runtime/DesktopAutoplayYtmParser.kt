/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Image
import app.myspoti.api.best
import app.myspoti.ytmusic.YtmParse
import app.revera.desktop.audio.DesktopYouTubeMusicParser
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopTrackSource
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Parses YouTube Music `/youtubei/v1/next` watch-next payloads into autoplay candidates,
 * classifying ATV vs OMV vs UGC video types and stripping noisy video suffixes.
 */
internal object DesktopAutoplayYtmParser {
    private val VIDEO_ID_REGEX = Regex("""^[A-Za-z0-9_-]{11}$""")
    private val VIDEO_SUFFIX_REGEX = Regex(
        """\s*[\(\[]\s*(official\s+(music\s+|lyric\s+|audio\s+)?video|official\s+audio|official\s+mv|music\s+video|lyric\s+video|hd|4k)\s*[\)\]]\s*$""",
        RegexOption.IGNORE_CASE,
    )

    fun sanitizeVideoTitle(rawTitle: String): String {
        var cur = rawTitle.trim()
        repeat(2) {
            VIDEO_SUFFIX_REGEX.replace(cur, "").trim().takeIf { it.isNotBlank() && it != cur }?.let { cur = it }
        }
        return cur
    }

    fun parseWatchNextCandidates(root: JsonObject, seedKey: String = ""): List<RawAutoplayCandidate> {
        val out = ArrayList<RawAutoplayCandidate>()
        val seenIds = HashSet<String>()
        for (row in YtmParse.deep(root, "playlistPanelVideoRenderer")) {
            val videoId = row.str("videoId")?.trim() ?: continue
            if (!VIDEO_ID_REGEX.matches(videoId) || !seenIds.add(videoId)) continue
            val rawTitle = YtmParse.text(row["title"] as? JsonObject)?.trim().orEmpty()
            if (rawTitle.isBlank()) continue
            val (artists, album) = parseByline(row["longBylineText"] as? JsonObject)
            val musicVideoType = extractMusicVideoType(row)
            val source = if (musicVideoType.equals(DesktopAutoplayFusionRanker.MUSIC_VIDEO_TYPE_OMV, ignoreCase = true)) {
                AutoplayRecSource.YTM_WATCH_NEXT_OMV
            } else {
                AutoplayRecSource.YTM_WATCH_NEXT_ATV
            }
            val track = DesktopAudioTrack(
                id = videoId,
                uri = "ytmusic:track:$videoId",
                title = sanitizeVideoTitle(rawTitle),
                artist = artists.joinToString(", "),
                artists = artists,
                album = album,
                durationMs = DesktopYouTubeMusicParser.parseDurationMs(
                    YtmParse.text(row["lengthText"] as? JsonObject).orEmpty(),
                ),
                coverUrl = extractBestThumbnailUrl(row["thumbnail"] as? JsonObject),
                source = DesktopTrackSource.YTMUSIC,
            )
            out += RawAutoplayCandidate(track, source, seedKey, out.size, musicVideoType)
        }
        return out
    }

    fun parseWatchNextTracks(root: JsonObject): List<DesktopAudioTrack> =
        parseWatchNextCandidates(root).map { it.track }

    private fun extractMusicVideoType(row: JsonObject): String? =
        (((row["navigationEndpoint"] as? JsonObject)?.get("watchEndpoint") as? JsonObject)
            ?.get("watchEndpointMusicSupportedConfigs") as? JsonObject)
            ?.let { it["watchEndpointMusicConfig"] as? JsonObject }
            ?.str("musicVideoType")

    private fun parseByline(bylineObj: JsonObject?): Pair<List<String>, String> {
        val artists = ArrayList<String>()
        var album = ""
        for (elem in (bylineObj?.get("runs") as? JsonArray).orEmpty()) {
            val run = elem as? JsonObject ?: continue
            val text = run.str("text")?.trim().orEmpty()
            if (text.isEmpty() || text == "•" || text == "·" || text == "&" || text == ",") continue
            val pageType = (((run["navigationEndpoint"] as? JsonObject)?.get("browseEndpoint") as? JsonObject)
                ?.get("browseEndpointContextSupportedConfigs") as? JsonObject)
                ?.let { it["browseEndpointContextMusicConfig"] as? JsonObject }
                ?.str("pageType").orEmpty()
            when {
                pageType.contains("ARTIST", ignoreCase = true) -> artists += text
                pageType.contains("ALBUM", ignoreCase = true) -> if (album.isEmpty()) album = text
            }
        }
        if (artists.isEmpty()) {
            YtmParse.text(bylineObj).orEmpty().substringBefore("•").substringBefore("·").trim()
                .takeIf(String::isNotEmpty)?.let { artists += it }
        }
        return artists.distinct() to album
    }

    private fun extractBestThumbnailUrl(thumbObj: JsonObject?): String? =
        (thumbObj?.get("thumbnails") as? JsonArray).orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val url = obj.str("url")?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                ?: return@mapNotNull null
            val w = (obj["width"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
            val h = (obj["height"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
            Image(url = url, width = w, height = h)
        }.best(544)?.url

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}
