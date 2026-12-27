package app.myspoti.spotify

import app.myspoti.api.Library
import app.myspoti.api.LibraryFilter
import app.myspoti.api.LibraryItem
import app.myspoti.api.LibrarySort
import app.myspoti.api.MediaKind
import app.myspoti.api.Page
import app.myspoti.api.SavedTrack
import app.myspoti.api.Uri
import app.myspoti.spotify.bridge.Bridge
import app.myspoti.spotify.bridge.BridgeException
import app.myspoti.spotify.bridge.service
import app.myspoti.spotify.gql.Gql
import app.myspoti.spotify.gql.GqlException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive

private fun urisObject(list: List<Uri>): JsonObject = vars("uris" to list)

/** Waits briefly for the page bridge to become ready before calling a bridge-backed library service. */
internal suspend fun Bridge.awaitReadyOrThrow(what: String) {
    if (ready.value) return
    onCallUnready?.invoke()
    if (withTimeoutOrNull(5_000L) { ready.first { it } } == null) {
        throw BridgeException("$what: bridge not ready")
    }
}

/**
 * The id of the shows filter among the [offered] ids of the library (`availableFilters`: the ids are
 * fixed words, the names are localised). "Podcasts" when none offered looks like one: that is the
 * id the app sent before, and an id the server does not know fails the whole list (#136).
 */
internal fun podcastFilterId(offered: List<String>): String =
    offered.firstOrNull { it.equals("Podcasts", ignoreCase = true) }
        ?: offered.firstOrNull { it.contains("podcast", ignoreCase = true) || it.contains("show", ignoreCase = true) }
        ?: "Podcasts"

class SpotifyLibrary(private val bridge: Bridge, private val gql: Gql, private val invalidatePlaylists: () -> Unit = {}) : Library {
    private suspend fun <T> rootlistWrite(write: suspend () -> T): T {
        invalidatePlaylists()
        try {
            return write()
        } finally {
            invalidatePlaylists()
        }
    }

    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    override val changes: SharedFlow<Unit> = _changes
    private fun changed() {
        _changes.tryEmit(Unit)
    }

    private companion object {
        /** Items per library.contains call. */
        const val CONTAINS_BATCH = 50
        val LIBRARY_V3_FEATURES = listOf("LIKED_SONGS", "YOUR_EPISODES_V2", "PRERELEASES", "PRERELEASES_V2", "CLIPS", "EVENTS")
    }

    /**
     * The page's LibraryAPI rejects the whole list ("Unknown URI type!") as soon as it holds a
     * playlist: playlists are asked to the rootlist (the followed / own playlists), the rest to
     * the library, and the answers come back in the order of [uris].
     */
    override suspend fun contains(uris: List<Uri>): List<Boolean> {
        if (uris.isEmpty()) return emptyList()
        bridge.awaitReadyOrThrow("library.contains")
        val unique = uris.distinct()
        if (unique.size != uris.size) {
            val flags = contains(unique)
            check(flags.size == unique.size) { "library.contains: incomplete deduplicated response" }
            val answers = unique.zip(flags).toMap()
            return uris.map { answers.getValue(it) }
        }
        val (lists, others) = uris.withIndex().partition { it.value.contains(":playlist:") }
        val out = BooleanArray(uris.size)
        for (batch in others.chunked(CONTAINS_BATCH)) {
            val flags = bridge.call("library.contains", urisObject(batch.map { it.value })) as JsonArray
            if (flags.size != batch.size) throw IllegalStateException("library.contains: ${flags.size} answers for ${batch.size} items")
            batch.forEachIndexed { i, v -> out[v.index] = flags[i].jsonPrimitive.boolean }
        }
        if (lists.isNotEmpty()) {
            val arg = JsonArray(lists.map { JsonPrimitive(it.value) })
            val flags = bridge.service("RootlistAPI", "contains", arg) as? JsonArray
                ?: throw IllegalStateException("RootlistAPI.contains: no answer")
            if (flags.size != lists.size) throw IllegalStateException("RootlistAPI.contains: ${flags.size} answers for ${lists.size} items")
            lists.forEachIndexed { i, v -> out[v.index] = flags[i].jsonPrimitive.boolean }
        }
        return out.toList()
    }

    override suspend fun add(uris: List<Uri>) {
        if (uris.any { ":playlist:" in it }) rootlistWrite {
            bridge.call("library.add", urisObject(uris))
            changed()
        } else {
            bridge.call("library.add", urisObject(uris))
            changed()
        }
    }

    override suspend fun remove(uris: List<Uri>) {
        if (uris.any { ":playlist:" in it }) rootlistWrite {
            bridge.call("library.remove", urisObject(uris))
            changed()
        } else {
            bridge.call("library.remove", urisObject(uris))
            changed()
        }
    }

    /** The filter ids the account's library offers, from its last list answer (`availableFilters`). */
    @Volatile private var offeredFilters: List<String>? = null

    private suspend fun libraryV3(filters: List<String>, sort: LibrarySort, folderUri: Uri?, offset: Int, limit: Int): JsonElement {
        val lib = gql.query("libraryV3", vars(
            "filters" to filters,
            "order" to sort.id,
            "textFilter" to "",
            "features" to LIBRARY_V3_FEATURES,
            "limit" to limit,
            "offset" to offset,
            "flatten" to false,
            "expandedFolders" to emptyList<String>(),
            "folderUri" to folderUri,
            "includeFoldersWhenFlattening" to true,
        )).entity("data.me.libraryV3", "libraryV3")
        offeredFilters = lib.list("availableFilters").mapNotNull { it.str("id") }
        return lib
    }

    /** The offered filter ids; one short unfiltered read when no list answer was seen yet. */
    private suspend fun offeredFilterIds(): List<String> {
        offeredFilters?.let { return it }
        libraryV3(emptyList(), LibrarySort.RECENTS, null, 0, 1)
        return offeredFilters.orEmpty()
    }

    override suspend fun items(filter: LibraryFilter, sort: LibrarySort, folderUri: Uri?, offset: Int, limit: Int): Page<LibraryItem> {
        val filterId = if (filter == LibraryFilter.PODCASTS) podcastFilterId(offeredFilterIds()) else filter.id
        val lib = libraryV3(listOfNotNull(filterId), sort, folderUri, offset, limit)
        val rows = lib.list("items")
        val items = rows.mapNotNull { row ->
            val c = card(row.at("item")) ?: return@mapNotNull null
            val d = row.at("item.data")
            val kind = if (d.typename() == "Folder") MediaKind.FOLDER else c.kind
            LibraryItem(
                uri = if (kind == MediaKind.FOLDER) stableFolderUri(c.uri) else c.uri,
                kind = kind,
                name = c.title,
                subtitle = c.subtitle,
                images = c.images,
                pinned = row.bool("pinned") ?: false,
                addedAt = row.str("addedAt.isoString"),
                count = d.int("playlistCount")?.plus(d.int("folderCount") ?: 0) ?: d.int("count"),
                ownerUri = d.str("ownerV2.data.uri"),
            )
        }
        val total = lib.int("totalCount") ?: items.size
        return Page(items, offset, total, (offset + rows.size).takeIf { rows.isNotEmpty() && it < total })
    }

    override suspend fun likedTracks(offset: Int, limit: Int): Page<SavedTrack> {
        val page = gql.query("fetchLibraryTracks", vars("offset" to offset, "limit" to limit)).at("data.me.library.tracks")
        val rows = page.list("items")
        val items = rows.mapNotNull { row ->
            val trackNode = row.obj("track")
            val data = trackNode.obj("data")
            track(data, uriOverride = trackNode.str("_uri"))?.let { SavedTrack(it, row.str("addedAt.isoString")) }
        }
        val total = page.int("totalCount") ?: items.size
        return Page(items, offset, total, (offset + rows.size).takeIf { rows.isNotEmpty() && it < total })
    }

    override suspend fun pin(uri: Uri): Unit = rootlistWrite {
        gql.query("pinLibraryItem", vars("pinnableItemUri" to uri))
        changed()
    }

    override suspend fun unpin(uri: Uri): Unit = rootlistWrite {
        gql.query("unpinLibraryItem", vars("pinnableItemUri" to uri))
        changed()
    }

    private fun stableFolderUri(uri: Uri): Uri {
        val i = uri.indexOf(":folder:")
        if (i < 0) return uri
        val rest = uri.substring(i + ":folder:".length)
        return uri.substring(0, i) + ":folder:" + rest.substringBefore(':')
    }

    private suspend fun rootlistFolderUri(uri: Uri): Uri {
        val stable = stableFolderUri(uri)
        fun find(items: List<JsonElement>): Uri? {
            for (item in items) {
                if (item.str("type") != "folder") continue
                val u = item.str("uri") ?: continue
                if (stableFolderUri(u) == stable) return u
                find(item.list("items"))?.let { return it }
            }
            return null
        }
        return find(bridge.service("RootlistAPI", "getContents").list("items")) ?: throw GqlException("folder", "no folder $stable")
    }

    override suspend fun createFolder(name: String, parentFolderUri: Uri?): Uri = rootlistWrite {
        val r = bridge.service("RootlistAPI", "createFolder", JsonPrimitive(name), json(mapOf("before" to "start")))
        val uri = stableFolderUri(r.str("uri") ?: throw GqlException("createFolder", "no uri"))
        if (parentFolderUri != null) moveToFolder(uri, parentFolderUri)
        changed()
        return@rootlistWrite uri
    }

    override suspend fun renameFolder(folderUri: Uri, name: String): Unit = rootlistWrite {
        bridge.service("RootlistAPI", "renameFolder", json(mapOf("uri" to rootlistFolderUri(folderUri))), JsonPrimitive(name))
        changed()
    }

    override suspend fun deleteFolder(folderUri: Uri): Unit = rootlistWrite {
        bridge.service("RootlistAPI", "removeFolder", JsonPrimitive(rootlistFolderUri(folderUri)))
        changed()
    }

    override suspend fun moveToFolder(uri: Uri, folderUri: Uri?): Unit = rootlistWrite {
        val to = json(folderUri?.let { mapOf("after" to mapOf("uri" to rootlistFolderUri(it))) } ?: mapOf("before" to "start"))
        if (":folder:" in uri) bridge.service("RootlistAPI", "moveFolder", json(mapOf("uri" to rootlistFolderUri(uri))), to)
        else bridge.service("RootlistAPI", "move", json(listOf(mapOf("uri" to uri))), to)
        changed()
    }
}
