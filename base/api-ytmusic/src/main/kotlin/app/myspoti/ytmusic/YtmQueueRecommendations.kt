/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import app.myspoti.api.Track
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** YTM's queue filter commands; labels and opaque watch parameters come from the server. */
class YtmQueueRecommendations(private val api: InnerTube) {
    data class Filter(val id: String, val title: String, val selected: Boolean, val sourceUri: String, internal val watch: JsonObject)
    data class Page(val tracks: List<Track>, val filters: List<Filter>)

    suspend fun load(source: String, filter: Filter? = null): Page {
        val uri = source.removePrefix("catalog:")
        val video = YtmLibrary.idOf(uri, "track").also { require(Ytm.isVideoId(it)) }
        require(filter == null || filter.sourceUri == uri) { "Queue filter belongs to another seed" }
        val watch = filter?.watch ?: buildJsonObject { put("videoId", video); put("playlistId", "RDAMVM$video") }
        val answer = api.request("next", buildJsonObject {
            watch.forEach { (key, value) -> put(key, value) }
            put("isAudioOnly", true)
        })
        return parse(uri, answer)
    }

    companion object {
        private val PARSE_KEYS = setOf("playlistPanelVideoRenderer", "chipCloudChipRenderer")
        private val WATCH_KEYS = setOf("playlistId", "params", "videoId", "index", "playlistSetVideoId")

        internal fun parse(uri: String, answer: JsonElement): Page {
            val found = YtmParse.deepMulti(answer, PARSE_KEYS)
            val tracks = found["playlistPanelVideoRenderer"].orEmpty().mapNotNull { row ->
                row.str("videoId")?.let { id -> YtmParse.watchNextTrackFromRenderer(id, row) }
            }.distinctBy { it.uri }
            val filters = found["chipCloudChipRenderer"].orEmpty().mapNotNull { chip ->
                val command = chip.obj("navigationEndpoint")?.obj("queueUpdateCommand") ?: return@mapNotNull null
                val watch = command.obj("fetchContentsCommand")?.obj("watchEndpoint") ?: return@mapNotNull null
                val playlist = watch.str("playlistId")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val title = YtmParse.text(chip.obj("text"))?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val params = watch.str("params").orEmpty()
                // Keep the watch request, not the unrelated client logging / UI commands.
                val payload = JsonObject(watch.filterKeys { it in WATCH_KEYS })
                Filter("$playlist|$params", title, chip.bool("isSelected") == true, uri, payload)
            }.distinctBy { it.id }
            return Page(tracks, filters)
        }
    }
}
