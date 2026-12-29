package app.myspoti.spotify

import app.myspoti.api.Album
import app.myspoti.api.Audiobook
import app.myspoti.api.BrowsePage
import app.myspoti.api.Category
import app.myspoti.api.Episode
import app.myspoti.api.EpisodeAudio
import app.myspoti.api.Home
import app.myspoti.api.HomeChip
import app.myspoti.api.HomeFeed
import app.myspoti.api.HomeFilter
import app.myspoti.api.Page
import app.myspoti.api.Podcasts
import app.myspoti.api.Shelf
import app.myspoti.api.Show
import app.myspoti.api.Uri
import app.myspoti.api.WhatsNewContent
import app.myspoti.api.WhatsNewItem
import app.myspoti.spotify.bridge.Bridge
import app.myspoti.spotify.bridge.service
import app.myspoti.spotify.gql.Gql
import app.myspoti.spotify.gql.GqlException
import app.myspoti.spotify.gql.SpotifyHttp
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.util.TimeZone

internal fun spotifyUriId(uri: Uri): String = uri.substringAfterLast(':')

/**
 * A soundfinder response read into [EpisodeAudio]. Only `passthroughUrl` is usable: `url[]`
 * is the Widevine-encrypted copy, so it is never returned. "MANDATORY" wants the publisher
 * file as much as "ALLOWED" (the Web Player's format mapping is inconsistent there), so only
 * "NONE" means there is no clear file.
 */
internal fun episodeAudio(json: JsonElement): EpisodeAudio {
    val pass = json.str("passthrough")?.uppercase().orEmpty()
    val passUrl = json.str("passthroughUrl")?.takeIf { it.isNotBlank() }
    return EpisodeAudio(
        url = passUrl?.takeIf { pass != "NONE" },
        passthrough = pass.ifBlank { "NONE" },
        format = json.str("format").orEmpty(),
    )
}

private val PROMOTION_RE = Regex("Promotion|Sponsor|Advert|(^|[a-z])Ad([A-Z]|$)")

/** Promotions and ads (HomePromotionShelf, sponsored cards...): never shown as content. */
internal fun isPromotion(typename: String?): Boolean =
    typename != null && PROMOTION_RE.containsMatchIn(typename)

private fun shelf(section: JsonElement): Shelf? {
    if (isPromotion(section.at("data").typename()) || isPromotion(section.typename())) return null
    val items = section.list("sectionItems.items")
        .filterNot { isPromotion(it.at("content").typename()) || isPromotion(it.at("content.data").typename()) }
        .mapNotNull { card(it.at("content")) }
    if (items.isEmpty()) return null
    return Shelf(
        uri = section.str("uri"),
        title = section.str("data.title.transformedLabel") ?: section.str("data.title.text"),
        items = items,
        total = section.int("sectionItems.totalCount") ?: items.size,
    )
}

class SpotifyHome(private val gql: Gql) : Home {
    override suspend fun feed(filter: HomeFilter, itemsPerShelf: Int): HomeFeed = feed(filter.facet, itemsPerShelf)

    override suspend fun feed(facet: String, itemsPerShelf: Int): HomeFeed {
        val home = gql.query("home", vars(
            "timeZone" to TimeZone.getDefault().id,
            "sp_t" to "",
            "facet" to facet,
            "sectionItemsLimit" to itemsPerShelf,
            "homeEndUserIntegration" to "INTEGRATION_WEB_PLAYER",
            "includeEpisodeContentRatingsV2" to true,
            "includeHomeChapterVideoCards" to false,
        )).entity("data.home", "home")
        val filters = home.list("homeChips").mapNotNull { chip -> HomeFilter.entries.firstOrNull { it.facet == chip.str("id") } }
        return HomeFeed(
            greeting = home.str("greeting.transformedLabel") ?: "",
            filters = listOf(HomeFilter.ALL) + filters,
            shelves = home.list("sectionContainer.sections.items").mapNotNull(::shelf),
            chips = home.list("homeChips").mapNotNull(::homeChip),
        )
    }

    /** {id, label.transformedLabel, subChips[]}, as the Web Player reads it (a chip with no label is not shown there). */
    private fun homeChip(c: JsonElement): HomeChip? {
        val id = c.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val label = c.str("label.transformedLabel")?.takeIf { it.isNotBlank() } ?: return null
        return HomeChip(id, label, c.list("subChips").mapNotNull(::homeChip))
    }

    override suspend fun categories(): List<Category> =
        gql.query("browseAll", vars(
            "pagePagination" to mapOf("offset" to 0, "limit" to 10),
            "sectionPagination" to mapOf("offset" to 0, "limit" to 99),
            "browseEndUserIntegration" to "INTEGRATION_WEB_PLAYER",
        )).list("data.browseStart.sections.items").flatMap { it.list("sectionItems.items") }.mapNotNull { item ->
            val c = item.obj("content.data.data.cardRepresentation") ?: item.obj("content.data.cardRepresentation") ?: return@mapNotNull null
            val uri = item.str("uri") ?: return@mapNotNull null
            Category(uri, c.str("title.transformedLabel") ?: "", images(c.list("artwork.sources")), c.str("backgroundColor.hex"))
        }

    override suspend fun whatsNew(offset: Int, limit: Int): Page<Album> {
        val feed = gql.query("queryWhatsNewFeed", vars("offset" to offset, "limit" to limit, "onlyUnPlayedItems" to false))
            .at("data.whatsNewFeedItems")
        return page(feed, offset) { item ->
            val d = item.at("content.data")
            album(d)?.let { a ->
                val albumType = d.str("albumType")
                if (a.type == "ALBUM" && albumType != null) a.copy(type = albumType) else a
            }
        }
    }

    override suspend fun whatsNewFeed(offset: Int, limit: Int, content: WhatsNewContent): Page<WhatsNewItem> {
        val feed = gql.query("queryWhatsNewFeed", vars(
            "offset" to offset,
            "limit" to limit,
            "onlyUnPlayedItems" to false,
            "includedContentTypes" to when (content) {
                WhatsNewContent.ALL -> emptyList()
                WhatsNewContent.MUSIC -> listOf("ALBUM")
                WhatsNewContent.PODCASTS -> listOf("EPISODE")
            },
            "includeEpisodeContentRatingsV2" to true,
        )).at("data.whatsNewFeedItems")
        return page(feed, offset, ::whatsNewItem)
    }

    override suspend fun markWhatsNewSeen(ids: List<String>) {
        if (ids.isEmpty()) return
        gql.query("SetItemsStateInWhatsNewFeed", vars("items" to mapOf("items" to ids.map { mapOf("id" to it, "state" to "SEEN") })))
    }

    override suspend fun category(uri: Uri): BrowsePage {
        val page = gql.query("browsePage", vars(
            "uri" to uri,
            "pagePagination" to mapOf("offset" to 0, "limit" to 10),
            "sectionPagination" to mapOf("offset" to 0, "limit" to 20),
            "browseEndUserIntegration" to "INTEGRATION_WEB_PLAYER",
            "includeEpisodeContentRatingsV2" to true,
        )).entity("data.browse", "browsePage")
        return BrowsePage(uri, page.str("header.title.transformedLabel") ?: "", page.list("sections.items").mapNotNull(::shelf))
    }
}

class SpotifyPodcasts(private val gql: Gql, private val bridge: Bridge, private val http: SpotifyHttp) : Podcasts {
    private suspend fun showUnion(uri: Uri) = gql.query("queryShowMetadataV2", vars(
        "uri" to uri,
        "includeContentCapabilityTrait" to true,
        "includeEpisodeContentRatingsV2" to true,
    )).entity("data.podcastUnionV2", "queryShowMetadataV2")

    override suspend fun show(uri: Uri): Show = show(showUnion(uri)) ?: throw GqlException("queryShowMetadataV2", "bad show")

    override suspend fun audioUrl(uri: Uri): EpisodeAudio {
        val id = spotifyUriId(uri)
        val json = http.getJson("https://spclient.wg.spotify.com/soundfinder/v1/unauth/episode/$id/com.widevine.alpha")
            ?: return EpisodeAudio(null, "NONE", "")
        return episodeAudio(json)
    }

    override suspend fun episodes(uri: Uri, offset: Int, limit: Int): Page<Episode> {
        val e = gql.query("queryPodcastEpisodes", vars("uri" to uri, "offset" to offset, "limit" to limit, "includeEpisodeContentRatingsV2" to true))
            .entity("data.podcastUnionV2", "queryPodcastEpisodes").at("episodesV2")
        return page(e, offset) { episode(it.at("entity.data")) }
    }

    override suspend fun episode(uri: Uri): Episode =
        episode(gql.query("getEpisodeOrChapter", vars("uri" to uri, "includeEpisodeContentRatingsV2" to true))
            .entity("data.episodeUnionV2", "getEpisodeOrChapter")) ?: throw GqlException("getEpisodeOrChapter", "bad episode")

    override suspend fun audiobook(uri: Uri): Audiobook {
        val d = showUnion(uri)
        return Audiobook(
            uri = d.str("uri") ?: uri,
            name = d.str("name") ?: "",
            authors = d.list("authorsV2").mapNotNull { it.str("name") }.ifEmpty { d.list("authors").mapNotNull { it.str("name") } },
            narrators = d.list("narrators.items").mapNotNull { it.str("name") },
            description = d.str("description"),
            images = images(d.list("coverArt.sources")),
            chapterCount = d.int("chaptersV2.totalCount") ?: d.int("episodesV2.totalCount") ?: 0,
        )
    }

    override suspend fun chapters(uri: Uri, offset: Int, limit: Int): Page<Episode> {
        val d = gql.query("queryBookChapters", vars("uri" to uri, "offset" to offset, "limit" to limit))
            .entity("data.podcastUnionV2", "queryBookChapters")
        val list = d.at("chaptersV2") ?: d.at("episodesV2")
        return page(list, offset) { episode(it.at("entity.data") ?: it.at("data")) }
    }

    /** "Your Episodes" is the `listenlater` collection set; details are loaded in parallel. */
    override suspend fun savedEpisodes(offset: Int, limit: Int): Page<Episode> {
        val raw = runCatching { bridge.service("CollectionPlatformAPI", "get", JsonPrimitive("listenlater")) }.getOrNull()
        val saved = (raw as? JsonArray).orEmpty()
            .sortedByDescending { it.long("addTime") ?: 0 }
            .mapNotNull { it.str("uri") }
        val slice = saved.drop(offset).take(limit)
        val items = coroutineScope {
            slice.map { uri -> async { runCatching { episode(uri) }.getOrNull() } }.map { it.await() }
        }.filterNotNull()
        return Page(items, offset, saved.size, (offset + slice.size).takeIf { it < saved.size })
    }

    /** Saves or unsaves an episode in the `listenlater` set that [savedEpisodes] reads. */
    override suspend fun setEpisodeSaved(uri: Uri, saved: Boolean) {
        bridge.service("CollectionPlatformAPI", if (saved) "add" else "remove", JsonPrimitive("listenlater"), json(listOf(uri)))
    }
}
