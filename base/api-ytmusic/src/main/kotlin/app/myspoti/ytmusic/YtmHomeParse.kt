/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import app.myspoti.api.Image
import app.myspoti.api.Uri
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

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
        val shelves: List<YtmParse.RecommendationShelf>,
        val chips: List<Chip>,
        val continuation: String?,
        val actions: Map<Uri, Actions>,
    )

    private val ACTION_KEYS = setOf("toggleMenuServiceItemRenderer", "menuServiceItemRenderer")
    private val PAGE_KEYS = setOf(
        "chipCloudChipRenderer", "sectionListRenderer", "sectionListContinuation", "gridRenderer",
        "appendContinuationItemsAction", "musicTwoRowItemRenderer", "musicResponsiveListItemRenderer", "musicCarouselShelfRenderer",
    )

    fun browse(endpoint: JsonObject?): Browse? = endpoint?.obj("browseEndpoint")?.let {
        it.str("browseId")?.takeIf(String::isNotBlank)?.let { id -> Browse(id, it.str("params")) }
    }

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
            Chip(title, link, chip.bool("isSelected") == true)
        }.distinctBy { it.browse.key }
        fun continuationInItems(items: JsonArray?): String? = items?.firstNotNullOfOrNull { entry ->
            entry.asObj()?.obj("continuationItemRenderer")?.let(YtmParse::continuation)
        }
        // A card's own continuation is not the home feed's next page.
        val continuation = found["sectionListRenderer"]?.firstNotNullOfOrNull {
            it["continuations"]?.let(YtmParse::continuation) ?: continuationInItems(it.arr("contents"))
        } ?: found["sectionListContinuation"]?.firstNotNullOfOrNull {
            it["continuations"]?.let(YtmParse::continuation) ?: continuationInItems(it.arr("contents"))
        } ?: found["gridRenderer"]?.firstNotNullOfOrNull {
            it["continuations"]?.let(YtmParse::continuation) ?: continuationInItems(it.arr("items"))
        } ?: found["appendContinuationItemsAction"]?.firstNotNullOfOrNull {
            continuationInItems(it.arr("continuationItems"))
        }
        val carousels = YtmParse.homeFromCarousels(found["musicCarouselShelfRenderer"].orEmpty())
        val needFallback = carousels.isEmpty()
        val actionsByUri = linkedMapOf<Uri, Actions>()
        val fallbackCards = if (needFallback) ArrayList<YtmParse.Item>() else null
        val fallbackArtwork = if (needFallback) linkedMapOf<Uri, List<Image>>() else null
        for (renderer in found["musicTwoRowItemRenderer"].orEmpty()) {
            val imgs = YtmParse.images(renderer.obj("thumbnailRenderer"))
            val item = YtmParse.twoRowWithImages(renderer, imgs) ?: continue
            val u = YtmEntityParser.itemKey(item)
            actionsByUri[u] = actions(renderer)
            if (needFallback) {
                fallbackCards?.add(item)
                fallbackArtwork?.set(u, imgs)
            }
        }
        for (renderer in found["musicResponsiveListItemRenderer"].orEmpty()) {
            YtmParse.row(renderer)?.let { actionsByUri[YtmEntityParser.itemKey(it)] = actions(renderer) }
        }
        val shelves = if (!needFallback) carousels else {
            val cards = fallbackCards.orEmpty().ifEmpty { YtmParse.rows(answer) }.distinctBy(YtmEntityParser::itemKey)
            if (cards.isEmpty()) emptyList() else listOf(YtmParse.RecommendationShelf(
                "", cards,
                pinnedUris = actionsByUri.filterValues { it.pinned == true }.keys,
                artwork = fallbackArtwork.orEmpty(),
            ))
        }
        return Page(shelves, chips, continuation, actionsByUri)
    }
}
