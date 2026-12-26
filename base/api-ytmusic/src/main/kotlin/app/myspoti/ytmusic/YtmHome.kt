/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import app.myspoti.api.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** Browse links and service commands are server data; opaque action tokens stay in this session. */
object YtmHomeParse {
    data class Browse(val id: String, val params: String? = null) {
        val key: String get() = "$id|${params.orEmpty()}"
    }
    data class Chip(val title: String, val browse: Browse, val selected: Boolean)
    data class Actions(
        val pinned: Boolean? = null, val pin: JsonObject? = null, val unpin: JsonObject? = null,
        val saved: Boolean? = null, val save: JsonObject? = null, val unsave: JsonObject? = null,
        val liked: Boolean? = null, val like: JsonObject? = null, val unlike: JsonObject? = null,
        val hide: JsonObject? = null,
    )
    data class Page(
        val shelves: List<YtmParse.RecommendationShelf>, val chips: List<Chip>, val continuation: String?,
        val actions: Map<Uri, Actions>,
    )
    private fun JsonObject.obj(key: String) = this[key] as? JsonObject
    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun uri(item: YtmParse.Item): Uri = when (item) {
        is YtmParse.Item.Song -> item.track.uri
        is YtmParse.Item.AlbumItem -> item.album.uri
        is YtmParse.Item.ArtistItem -> item.artist.uri
        is YtmParse.Item.PlaylistItem -> item.playlist.uri
    }
    fun browse(endpoint: JsonObject?): Browse? = endpoint?.obj("browseEndpoint")?.let {
        it.str("browseId")?.takeIf(String::isNotBlank)?.let { id -> Browse(id, it.str("params")) }
    }
    private val ACTION_KEYS = setOf("toggleMenuServiceItemRenderer", "menuServiceItemRenderer")
    private val PAGE_KEYS = setOf(
        "chipCloudChipRenderer", "sectionListRenderer", "sectionListContinuation", "gridRenderer",
        "appendContinuationItemsAction", "musicTwoRowItemRenderer", "musicResponsiveListItemRenderer", "musicCarouselShelfRenderer",
    )

    fun actions(renderer: JsonObject): Actions {
        val found = YtmParse.deepMulti(renderer, ACTION_KEYS)
        var pinned: Boolean? = null; var pin: JsonObject? = null; var unpin: JsonObject? = null
        var saved: Boolean? = null; var save: JsonObject? = null; var unsave: JsonObject? = null
        var liked: Boolean? = null; var like: JsonObject? = null; var unlike: JsonObject? = null
        for (toggle in found["toggleMenuServiceItemRenderer"].orEmpty()) {
            val icon = toggle.obj("defaultIcon")?.str("iconType")
            val default = toggle.obj("defaultServiceEndpoint")
            val opposite = toggle.obj("toggledServiceEndpoint")
            when (icon) {
                "KEEP_OFF" -> { pinned = true; pin = opposite; unpin = default }
                "KEEP" -> { pinned = false; pin = default; unpin = opposite }
                "BOOKMARK", "LIBRARY_SAVED", "LIBRARY_REMOVE" -> { saved = true; save = opposite; unsave = default }
                "BOOKMARK_BORDER", "LIBRARY_ADD" -> { saved = false; save = default; unsave = opposite }
                "UNFAVORITE" -> { liked = true; like = opposite; unlike = default }
                "FAVORITE" -> { liked = false; like = default; unlike = opposite }
            }
        }
        val hide = found["menuServiceItemRenderer"]?.firstOrNull {
            it.obj("icon")?.str("iconType") == "NOT_INTERESTED" && it.obj("serviceEndpoint")?.obj("feedbackEndpoint") != null
        }?.obj("serviceEndpoint")
        return Actions(pinned, pin, unpin, saved, save, unsave, liked, like, unlike, hide)
    }

    fun page(answer: JsonElement): Page {
        val found = YtmParse.deepMulti(answer, PAGE_KEYS)
        val chips = found["chipCloudChipRenderer"].orEmpty().mapNotNull { chip ->
            val title = YtmParse.text(chip.obj("text")) ?: return@mapNotNull null
            val link = browse(chip.obj("navigationEndpoint")) ?: return@mapNotNull null
            Chip(title, link, (chip["isSelected"] as? JsonPrimitive)?.booleanOrNull == true)
        }.distinctBy { it.browse.key }
        fun continuationInItems(items: JsonArray?): String? = items?.firstNotNullOfOrNull { entry ->
            (entry as? JsonObject)?.obj("continuationItemRenderer")?.let(YtmParse::continuation)
        }
        // A card's own continuation is not the home feed's next page.
        val continuation = found["sectionListRenderer"]?.firstNotNullOfOrNull {
            it["continuations"]?.let(YtmParse::continuation) ?: continuationInItems(it["contents"] as? JsonArray)
        } ?: found["sectionListContinuation"]?.firstNotNullOfOrNull {
            it["continuations"]?.let(YtmParse::continuation) ?: continuationInItems(it["contents"] as? JsonArray)
        } ?: found["gridRenderer"]?.firstNotNullOfOrNull {
            it["continuations"]?.let(YtmParse::continuation) ?: continuationInItems(it["items"] as? JsonArray)
        } ?: found["appendContinuationItemsAction"]?.firstNotNullOfOrNull {
            continuationInItems(it["continuationItems"] as? JsonArray)
        }
        val carousels = YtmParse.homeFromCarousels(found["musicCarouselShelfRenderer"].orEmpty())
        val needFallback = carousels.isEmpty()
        val actionsByUri = linkedMapOf<Uri, Actions>()
        val fallbackCards = if (needFallback) ArrayList<YtmParse.Item>() else null
        val fallbackArtwork = if (needFallback) linkedMapOf<Uri, List<app.myspoti.api.Image>>() else null
        for (renderer in found["musicTwoRowItemRenderer"].orEmpty()) {
            val imgs = YtmParse.images(renderer.obj("thumbnailRenderer"))
            val item = YtmParse.twoRowWithImages(renderer, imgs) ?: continue
            val u = uri(item)
            actionsByUri[u] = actions(renderer)
            if (needFallback) {
                fallbackCards?.add(item)
                fallbackArtwork?.set(u, imgs)
            }
        }
        for (renderer in found["musicResponsiveListItemRenderer"].orEmpty()) {
            YtmParse.row(renderer)?.let { actionsByUri[uri(it)] = actions(renderer) }
        }
        val shelves = if (!needFallback) carousels else {
            val cards = fallbackCards.orEmpty().ifEmpty { YtmParse.rows(answer) }.distinctBy(::uri)
            if (cards.isEmpty()) emptyList() else listOf(YtmParse.RecommendationShelf("", cards,
                pinnedUris = actionsByUri.filterValues { it.pinned == true }.keys, artwork = fallbackArtwork.orEmpty()))
        }
        return Page(shelves, chips, continuation, actionsByUri)
    }
}

/** A single account's home browsing and menu actions, independent of Spotify and the playback engine. */
class YtmHome(private val api: InnerTube) {
    private val commands = java.util.concurrent.ConcurrentHashMap<Uri, YtmHomeParse.Actions>()
    private val filters = java.util.concurrent.ConcurrentHashMap<String, YtmHomeParse.Browse>()
    private val writes = Mutex()
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version

    suspend fun page(filter: String = "", continuation: String? = null, browse: YtmHomeParse.Browse? = null): YtmHomeParse.Page {
        val link = browse ?: if (filter.isBlank()) YtmHomeParse.Browse("FEmusic_home") else
            filters[filter] ?: throw IllegalArgumentException("YouTube Music filter expired; refresh Home")
        val answer = if (continuation == null) api.browse(link.id, link.params) else api.browseMore(continuation)
        return remember(answer)
    }

    fun remember(answer: JsonElement): YtmHomeParse.Page = YtmHomeParse.page(answer).also { page ->
        commands.putAll(page.actions)
        page.chips.forEach { filters[it.browse.key] = it.browse }
    }
    fun cachedActions(uri: Uri): YtmHomeParse.Actions? = commands[uri]

    suspend fun actions(uri: Uri): YtmHomeParse.Actions {
        commands[uri]?.let { return it }
        if (uri.startsWith("ytmusic:track:")) {
            val id = YtmLibrary.idOf(uri, "track")
            val answer = api.next(id)
            val renderer = YtmParse.deepFirst(answer, "playlistPanelVideoRenderer") {
                (it["videoId"] as? JsonPrimitive)?.contentOrNull == id
            }
            return renderer?.let(YtmHomeParse::actions)?.also { commands[uri] = it } ?: YtmHomeParse.Actions()
        }
        val browse = when {
            uri.startsWith("ytmusic:playlist:") -> "VL" + uri.removePrefix("ytmusic:playlist:")
            uri.startsWith("ytmusic:album:") -> uri.removePrefix("ytmusic:album:")
            uri.startsWith("ytmusic:artist:") -> uri.removePrefix("ytmusic:artist:")
            else -> return YtmHomeParse.Actions()
        }
        val answer = api.browse(browse)
        val header = YtmParse.deepFirst(answer, "musicDetailHeaderRenderer")
            ?: YtmParse.deepFirst(answer, "musicResponsiveHeaderRenderer")
        return header?.let(YtmHomeParse::actions)?.also { commands[uri] = it } ?: YtmHomeParse.Actions()
    }

    enum class Action { PIN, UNPIN, SAVE, UNSAVE, LIKE, UNLIKE, HIDE }
    suspend fun act(uri: Uri, action: Action) = writes.withLock {
        val state = actions(uri)
        val command = when (action) {
            Action.PIN -> state.pin; Action.UNPIN -> state.unpin
            Action.SAVE -> state.save; Action.UNSAVE -> state.unsave
            Action.LIKE -> state.like; Action.UNLIKE -> state.unlike; Action.HIDE -> state.hide
        } ?: throw IllegalStateException("YouTube Music did not offer this action")
        api.execute(command)
        commands[uri] = when (action) {
            Action.PIN -> state.copy(pinned = true); Action.UNPIN -> state.copy(pinned = false)
            Action.SAVE -> state.copy(saved = true); Action.UNSAVE -> state.copy(saved = false)
            Action.LIKE -> state.copy(liked = true); Action.UNLIKE -> state.copy(liked = false)
            Action.HIDE -> state
        }
        _version.value++
    }
    fun changed() { _version.value++ }
    fun clear() { commands.clear(); filters.clear(); _version.value++ }
}
