package app.myspoti.extensions

import app.myspoti.api.Blends
import app.myspoti.api.HomeFilter
import app.myspoti.api.LibraryFilter
import app.myspoti.api.LibrarySort
import app.myspoti.api.MyspotiApi
import app.myspoti.api.PlaylistAccess
import app.myspoti.api.PlaylistSort
import app.myspoti.api.Repeat
import app.myspoti.api.TimeRange
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Base64

/**
 * Every method of `myspoti.spotify`, with the right it needs and whether the user is asked before
 * it runs. The one place where that is decided: a method that is not here is refused, and the
 * script's `myspoti.spotify` is built from this table.
 *
 * Reading Spotify's public content is [Action.SPOTIFY_CATALOG]; what belongs to the account is
 * [Action.LIBRARY_READ], what plays and the queue [Action.PLAYBACK_EVENTS]; driving playback is
 * [Action.PLAYBACK_CONTROL], the queue [Action.PLAYBACK_QUEUE]; changing the library and account
 * [Action.LIBRARY_WRITE], playlists and Blends [Action.PLAYLISTS_WRITE]; the raw door is
 * [Action.SPOTIFY_RAW]. They are separate: writing does not give reading. Not exposed: Jam (a live shared session, not a thing to script).
 */
object SpotifyMethods {
    private val CATALOG = Action.SPOTIFY_CATALOG
    private val READ = Action.LIBRARY_READ
    private val NOW = Action.PLAYBACK_EVENTS
    private val CONTROL = Action.PLAYBACK_CONTROL
    private val QUEUE = Action.PLAYBACK_QUEUE
    private val LIBRARY = Action.LIBRARY_WRITE
    private val PLAYLISTS = Action.PLAYLISTS_WRITE
    private val RAW = Action.SPOTIFY_RAW

    private val table = LinkedHashMap<String, SpotifyMethod>()

    fun find(area: String, name: String): SpotifyMethod? = table["$area.$name"]
    fun all(): Collection<SpotifyMethod> = table.values

    /** `{ area: [method, ...] }`, what the script's `myspoti.spotify` is built from. */
    fun names(): Map<String, List<String>> = table.values.groupBy({ it.area }, { it.name })

    private fun add(
        area: String,
        name: String,
        action: Action,
        label: String,
        destructive: (SpotifyArgs, (String) -> Boolean) -> Boolean = { _, _ -> false },
        run: suspend (SpotifyBackend, SpotifyArgs) -> Any?,
    ) {
        val m = SpotifyMethod(area, name, action, label, destructive, run)
        check(table.put(m.key, m) == null) { "${m.key} listed twice" }
    }

    /** A method of the typed API: [body] has the [MyspotiApi] as its receiver. */
    private fun typed(
        area: String,
        name: String,
        action: Action,
        label: String = name,
        destructive: Boolean = false,
        body: suspend MyspotiApi.(SpotifyArgs) -> Any?,
    ) = add(area, name, action, label, { _, _ -> destructive }) { b, a -> b.api.body(a) }

    /** Like [typed], destructive only when [whenArgs] says so for these arguments. */
    private fun typedIf(
        area: String,
        name: String,
        action: Action,
        label: String,
        whenArgs: (SpotifyArgs) -> Boolean,
        body: suspend MyspotiApi.(SpotifyArgs) -> Any?,
    ) = add(area, name, action, label, { a, _ -> whenArgs(a) }) { b, a -> b.api.body(a) }

    private fun raw(b: SpotifyBackend): SpotifyRaw =
        b.raw ?: throw UnsupportedOperationException("this app has no raw Spotify door for extensions")

    init {
        registerPlayer()
        registerSearch()
        registerCatalog()
        registerLibrary()
        registerPlaylists()
        registerHomeAndPodcasts()
        registerUsersAndExtras()
        registerDevicesRecentsBlends()
        registerRaw()
    }

    private fun registerPlayer() {
        typed("player", "state", NOW, "read what is playing") { player.state.value }
        typed("player", "queue", NOW, "read the queue") { player.queue.value }
        typed("player", "volume", NOW, "read the volume") { player.volume() }
        // Also myspoti.spotify.media(trackUri) in the script.
        add("player", "media", NOW, "read a song's media manifest") { b, a ->
            val uri = a.str(0, "trackUri")
            require(uri.startsWith("spotify:track:")) { "spotify.player.media: trackUri must be a spotify:track: uri" }
            val m = b.media ?: throw UnsupportedOperationException("this app has no player media for extensions")
            m.manifest(uri)?.let { JsonObject(mapOf("uri" to JsonPrimitive(uri), "manifest" to it)) }
        }
        typed("player", "play", CONTROL, "start playing something") { a ->
            player.play(
                a.str(0, "contextUri"),
                a.strOrNull(1, "trackUri"),
                a.longOrNull(2, "index")?.toInt(),
                a.longOrNull(3, "positionMs"),
                if (a.size > 4 && a.json(4, "order") !is JsonNull) a.strings(4, "order") else null,
            )
        }
        typed("player", "pause", CONTROL, "pause playback") { player.pause() }
        typed("player", "resume", CONTROL, "resume playback") { player.resume() }
        typed("player", "seek", CONTROL, "move in the song") { a -> player.seek(a.long(0, "positionMs")) }
        typed("player", "next", CONTROL, "skip to the next song") { player.next() }
        typed("player", "previous", CONTROL, "go back to the previous song") { player.previous() }
        typed("player", "setShuffle", CONTROL, "change shuffle") { a -> player.setShuffle(a.bool(0, "on")) }
        typed("player", "setRepeat", CONTROL, "change repeat") { a -> player.setRepeat(a.enum(0, "mode", Repeat.OFF)) }
        typed("player", "addToQueue", QUEUE, "add songs to the queue") { a -> player.addToQueue(a.strings(0, "uris")) }
        typed("player", "playNext", QUEUE, "put songs next in the queue") { a -> player.playNext(a.strings(0, "uris")) }
        typed("player", "removeFromQueue", QUEUE, "remove songs from the queue", destructive = true) { a -> player.removeFromQueue(a.queueItems(0, "items")) }
        typed("player", "clearQueue", QUEUE, "clear the queue", destructive = true) { player.clearQueue() }
        typed("player", "skipTo", CONTROL, "jump to a song of the queue") { a -> player.skipTo(a.queueItem(0, "item")) }
        typed("player", "moveInQueue", QUEUE, "reorder the queue") { a -> player.moveInQueue(a.queueItem(0, "item"), a.queueItem(1, "target"), a.bool(2, "after", false)) }
        typed("player", "setVolume", CONTROL, "change the volume") { a -> player.setVolume(a.double(0, "level")) }
        typed("player", "setSpeed", CONTROL, "change the playback speed") { a -> player.setSpeed(a.double(0, "speed")) }
        typed("player", "setLocalMute", Action.PLAYBACK_MIRROR, "keep playing unheard on this phone") { a -> player.setLocalMute(a.bool(0, "on")) }
    }

    private fun registerSearch() {
        typed("search", "all", CATALOG) { a -> search.all(a.str(0, "query"), a.int(1, "limit", 10)) }
        fun paged(name: String, call: suspend MyspotiApi.(String, Int, Int) -> Any?) =
            typed("search", name, CATALOG) { a -> call(a.str(0, "query"), a.int(1, "offset", 0), a.int(2, "limit", 30)) }
        paged("tracks") { q, o, l -> search.tracks(q, o, l) }
        paged("artists") { q, o, l -> search.artists(q, o, l) }
        paged("albums") { q, o, l -> search.albums(q, o, l) }
        paged("playlists") { q, o, l -> search.playlists(q, o, l) }
        paged("shows") { q, o, l -> search.shows(q, o, l) }
        paged("episodes") { q, o, l -> search.episodes(q, o, l) }
        paged("audiobooks") { q, o, l -> search.audiobooks(q, o, l) }
        paged("users") { q, o, l -> search.users(q, o, l) }
        paged("genres") { q, o, l -> search.genres(q, o, l) }
        typed("search", "suggestions", CATALOG) { a -> search.suggestions(a.str(0, "query"), a.int(1, "limit", 10)) }
        typed("search", "recent", READ, "read the account's recent searches") { search.recent() }
        typed("search", "clearRecent", LIBRARY, "clear the account's recent searches", destructive = true) { search.clearRecent() }
    }

    private fun registerCatalog() {
        typed("catalog", "track", CATALOG) { a -> catalog.track(a.str(0, "uri")) }
        typed("catalog", "album", CATALOG) { a -> catalog.album(a.str(0, "uri")) }
        typed("catalog", "albumTracks", CATALOG) { a -> catalog.albumTracks(a.str(0, "uri"), a.int(1, "offset", 0), a.int(2, "limit", 50)) }
        typed("catalog", "artist", CATALOG) { a -> catalog.artist(a.str(0, "uri")) }
        typed("catalog", "artistTopTracks", CATALOG) { a -> catalog.artistTopTracks(a.str(0, "uri")) }
        typed("catalog", "artistPage", CATALOG) { a -> catalog.artistPage(a.str(0, "uri")) }
        typed("catalog", "isrc", CATALOG) { a -> catalog.isrc(a.str(0, "trackUri")) }
        typed("catalog", "discography", CATALOG) { a -> catalog.discography(a.str(0, "uri"), a.int(1, "offset", 0), a.int(2, "limit", 50)) }
        typed("catalog", "relatedArtists", CATALOG) { a -> catalog.relatedArtists(a.str(0, "uri")) }
        typed("catalog", "appearsOn", CATALOG) { a -> catalog.appearsOn(a.str(0, "uri")) }
        typed("catalog", "similarAlbums", CATALOG) { a -> catalog.similarAlbums(a.str(0, "trackUri"), a.int(1, "limit", 20)) }
    }

    private fun registerLibrary() {
        typed("library", "contains", READ, "check what is in the library") { a -> library.contains(a.strings(0, "uris")) }
        typed("library", "items", READ, "read the library") { a ->
            library.items(a.enum(0, "filter", LibraryFilter.ALL), a.enum(1, "sort", LibrarySort.RECENTS), a.strOrNull(2, "folderUri"), a.int(3, "offset", 0), a.int(4, "limit", 50))
        }
        typed("library", "likedTracks", READ, "read the liked songs") { a -> library.likedTracks(a.int(0, "offset", 0), a.int(1, "limit", 50)) }
        typed("library", "add", LIBRARY, "save to the library") { a -> library.add(a.strings(0, "uris")) }
        typed("library", "remove", LIBRARY, "remove from the library", destructive = true) { a -> library.remove(a.strings(0, "uris")) }
        typed("library", "pin", LIBRARY, "pin in the library") { a -> library.pin(a.str(0, "uri")) }
        typed("library", "unpin", LIBRARY, "unpin from the library") { a -> library.unpin(a.str(0, "uri")) }
        typed("library", "createFolder", LIBRARY, "create a library folder") { a -> library.createFolder(a.str(0, "name"), a.strOrNull(1, "parentFolderUri")) }
        typed("library", "renameFolder", LIBRARY, "rename a library folder") { a -> library.renameFolder(a.str(0, "folderUri"), a.str(1, "name")) }
        typed("library", "deleteFolder", LIBRARY, "delete a library folder", destructive = true) { a -> library.deleteFolder(a.str(0, "folderUri")) }
        typed("library", "moveToFolder", LIBRARY, "move to a library folder") { a -> library.moveToFolder(a.str(0, "uri"), a.strOrNull(1, "folderUri")) }
    }

    private fun registerPlaylists() {
        typed("playlists", "playlist", CATALOG) { a -> playlists.playlist(a.str(0, "uri")) }
        typed("playlists", "tracks", CATALOG) { a -> playlists.tracks(a.str(0, "uri"), a.int(1, "offset", 0), a.int(2, "limit", 100)) }
        typed("playlists", "sortedTracks", CATALOG) { a -> playlists.sortedTracks(a.str(0, "uri"), a.enum(1, "sort", PlaylistSort.CUSTOM), a.bool(2, "descending", false)) }
        typed("playlists", "recommended", CATALOG) { a ->
            playlists.recommended(a.str(0, "uri"), a.int(1, "limit", 10), if (a.size > 2) a.strings(2, "skip") else emptyList())
        }
        typed("playlists", "mine", READ, "read the account's playlists") { playlists.mine() }
        typed("playlists", "editable", READ, "read the playlists it may add to") { playlists.editable() }
        typed("playlists", "access", READ, "read who may see a playlist") { a -> playlists.access(a.str(0, "uri")) }
        typed("playlists", "published", READ, "read whether a playlist is on the profile") { a -> playlists.published(a.str(0, "uri")) }
        typed("playlists", "members", READ, "read who can change a playlist") { a -> playlists.members(a.str(0, "uri")) }
        typed("playlists", "addedBy", READ, "read who added a playlist's songs") { a -> playlists.addedBy(a.str(0, "uri")) }
        typed("playlists", "create", PLAYLISTS, "create a playlist") { a -> playlists.create(a.str(0, "name"), a.strOrNull(1, "folderUri")) }
        typed("playlists", "rename", PLAYLISTS, "rename a playlist") { a -> playlists.rename(a.str(0, "uri"), a.str(1, "name")) }
        typed("playlists", "setDescription", PLAYLISTS, "change a playlist's description") { a -> playlists.setDescription(a.str(0, "uri"), a.str(1, "description")) }
        typed("playlists", "setAccess", PLAYLISTS, "change who may see a playlist") { a -> playlists.setAccess(a.str(0, "uri"), a.enum(1, "access", PlaylistAccess.PUBLIC)) }
        typed("playlists", "setPublished", PLAYLISTS, "show or hide a playlist on the profile") { a -> playlists.setPublished(a.str(0, "uri"), a.bool(1, "published")) }
        typed("playlists", "setPublic", PLAYLISTS, "make a playlist public or private") { a -> playlists.setPublic(a.str(0, "uri"), a.bool(1, "public")) }
        typed("playlists", "setCollaborative", PLAYLISTS, "make a playlist collaborative or not") { a -> playlists.setCollaborative(a.str(0, "uri"), a.bool(1, "collaborative")) }
        typed("playlists", "setCover", PLAYLISTS, "change a playlist's cover") { a ->
            playlists.setCover(a.str(0, "uri"), a.strOrNull(1, "jpegBase64")?.let { s ->
                runCatching { Base64.getDecoder().decode(s) }
                    .getOrElse { throw IllegalArgumentException("spotify.playlists.setCover: jpegBase64 is not base64") }
            })
        }
        typed("playlists", "delete", PLAYLISTS, "delete a playlist", destructive = true) { a -> playlists.delete(a.str(0, "uri")) }
        typed("playlists", "follow", PLAYLISTS, "follow a playlist") { a -> playlists.follow(a.str(0, "uri")) }
        typed("playlists", "unfollow", PLAYLISTS, "unfollow a playlist", destructive = true) { a -> playlists.unfollow(a.str(0, "uri")) }
        typed("playlists", "join", PLAYLISTS, "join a collaborative playlist") { a -> playlists.join(a.str(0, "uri"), a.str(1, "invitationToken")) }
        typed("playlists", "collaboratorInvite", PLAYLISTS, "make an invitation link for a playlist") { a -> playlists.collaboratorInvite(a.str(0, "uri")) }
        typed("playlists", "addTracks", PLAYLISTS, "add songs to a playlist") { a -> playlists.addTracks(a.str(0, "uri"), a.strings(1, "trackUris")) }
        typed("playlists", "removeTracks", PLAYLISTS, "remove songs from a playlist", destructive = true) { a -> playlists.removeTracks(a.str(0, "uri"), a.strings(1, "uids")) }
        typed("playlists", "moveTracks", PLAYLISTS, "reorder a playlist") { a -> playlists.moveTracks(a.str(0, "uri"), a.strings(1, "uids"), a.strOrNull(2, "beforeUid")) }
    }

    private fun registerHomeAndPodcasts() {
        typed("home", "feed", CATALOG) { a -> home.feed(a.enum(0, "filter", HomeFilter.ALL), a.int(1, "itemsPerShelf", 10)) }
        typed("home", "categories", CATALOG) { home.categories() }
        typed("home", "category", CATALOG) { a -> home.category(a.str(0, "uri")) }
        typed("home", "whatsNew", READ, "read the new releases of the artists it follows") { a -> home.whatsNew(a.int(0, "offset", 0), a.int(1, "limit", 50)) }

        typed("podcasts", "show", CATALOG) { a -> podcasts.show(a.str(0, "uri")) }
        typed("podcasts", "episodes", CATALOG) { a -> podcasts.episodes(a.str(0, "uri"), a.int(1, "offset", 0), a.int(2, "limit", 50)) }
        typed("podcasts", "episode", CATALOG) { a -> podcasts.episode(a.str(0, "uri")) }
        typed("podcasts", "audioUrl", CATALOG) { a -> podcasts.audioUrl(a.str(0, "uri")) }
        typed("podcasts", "audiobook", CATALOG) { a -> podcasts.audiobook(a.str(0, "uri")) }
        typed("podcasts", "chapters", CATALOG) { a -> podcasts.chapters(a.str(0, "uri"), a.int(1, "offset", 0), a.int(2, "limit", 50)) }
        typed("podcasts", "savedEpisodes", READ, "read the saved episodes") { a -> podcasts.savedEpisodes(a.int(0, "offset", 0), a.int(1, "limit", 50)) }
        typedIf("podcasts", "setEpisodeSaved", LIBRARY, "save or unsave an episode", whenArgs = { !it.bool(1, "saved") }) { a ->
            podcasts.setEpisodeSaved(a.str(0, "uri"), a.bool(1, "saved"))
        }
    }

    private fun registerUsersAndExtras() {
        typed("users", "me", READ, "read the account") { users.me() }
        typed("users", "profile", READ, "read a profile") { a -> users.profile(a.str(0, "userUri")) }
        typed("users", "followers", READ, "read a user's followers") { a -> users.followers(a.str(0, "userUri")) }
        typed("users", "following", READ, "read who a user follows") { a -> users.following(a.str(0, "userUri")) }
        typed("users", "top", READ, "read the account's top artists and songs") { a -> users.top(a.enum(0, "range", TimeRange.SHORT_TERM), a.int(1, "limit", 10)) }
        typed("users", "isFollowing", READ, "check who it follows") { a -> users.isFollowing(a.strings(0, "userUris")) }
        typed("users", "friendActivity", READ, "read what friends listen to") { users.friendActivity() }
        typed("users", "history", READ, "read the listening history") { users.history() }
        typed("users", "follow", LIBRARY, "follow users") { a -> users.follow(a.strings(0, "userUris")) }
        typed("users", "unfollow", LIBRARY, "unfollow users", destructive = true) { a -> users.unfollow(a.strings(0, "userUris")) }
        typed("users", "setPrivateSession", LIBRARY, "change the private session") { a -> users.setPrivateSession(a.bool(0, "on")) }

        typed("extras", "lyrics", CATALOG) { a -> extras.lyrics(a.str(0, "trackUri")) }
        typed("extras", "canvas", CATALOG) { a -> extras.canvas(a.str(0, "trackUri")) }
        typed("extras", "credits", CATALOG) { a -> extras.credits(a.str(0, "trackUri")) }
        typed("extras", "radio", CATALOG) { a -> extras.radio(a.str(0, "seedUri")) }
        typed("extras", "isExcludedFromTaste", READ, "read which songs are kept out of its taste") { a -> extras.isExcludedFromTaste(a.strings(0, "trackUris")) }
        typed("extras", "isArtistBanned", READ, "read which artists are banned") { a -> extras.isArtistBanned(a.strings(0, "artistUris")) }
        typed("extras", "setExcludedFromTaste", LIBRARY, "keep a song out of its taste") { a -> extras.setExcludedFromTaste(a.str(0, "trackUri"), a.bool(1, "excluded")) }
        typed("extras", "setArtistBanned", LIBRARY, "ban or allow an artist") { a -> extras.setArtistBanned(a.str(0, "artistUri"), a.bool(1, "banned")) }
    }

    private fun registerDevicesRecentsBlends() {
        typed("devices", "list", READ, "read the Spotify Connect devices") { devices.refresh(); devices.devices.value }
        typed("devices", "transfer", CONTROL, "move playback to a device") { a -> devices.transfer(a.str(0, "deviceId"), a.bool(1, "play", true)) }
        typed("devices", "pullHere", CONTROL, "bring playback back to this app") { devices.pullHere() }

        typed("recents", "recentEntries", READ, "read the recently played") { a -> recents.recentEntries(a.int(0, "offset", 0), a.int(1, "limit", 50)) }

        fun blends(name: String, action: Action, label: String, destructive: Boolean = false, body: suspend Blends.(SpotifyArgs) -> Any?) =
            typed("blends", name, action, label, destructive) { a -> blends.body(a) }
        blends("invitation", READ, "read a Blend invitation") { a -> invitation(a.str(0, "linkOrId")) }
        blends("group", READ, "read who is in a Blend") { a -> group(a.str(0, "playlist")) }
        blends("story", READ, "read a Blend's taste match") { a -> story(a.str(0, "playlist")) }
        blends("invite", PLAYLISTS, "make a Blend invitation") { invite() }
        blends("join", PLAYLISTS, "join a Blend") { a -> join(a.str(0, "linkOrId")) }
        blends("rename", PLAYLISTS, "rename a Blend") { a -> rename(a.str(0, "playlist"), a.str(1, "name")) }
        blends("leave", PLAYLISTS, "leave a Blend", destructive = true) { a -> leave(a.str(0, "playlist")) }
    }

    private fun registerRaw() {
        // A GraphQL mutation and any page service call can change the account in ways nothing
        // here can describe: both are confirmed. A GraphQL query and a GET are not.
        add("raw", "operations", RAW, "list the Web Player operations") { b, _ -> raw(b).operations().sorted() }
        add("raw", "gql", RAW, "run a Web Player GraphQL operation", destructive = { a, isMutation -> isMutation(a.str(0, "operation")) }) { b, a ->
            raw(b).gql(a.str(0, "operation"), a.obj(1, "variables"))
        }
        add("raw", "service", RAW, "call a Web Player service", destructive = { _, _ -> true }) { b, a ->
            raw(b).service(a.str(0, "service"), a.str(1, "method"), a.rest(2))
        }
        add("raw", "get", RAW, "read a Spotify address") { b, a -> raw(b).get(a.str(0, "url")) }
        // Any method on a Spotify address: a read runs, anything that may change the account asks.
        add("raw", "request", RAW, "send a request to Spotify", destructive = { a, _ ->
            RawRequest.check(a.str(0, "method"), a.str(1, "url")) !in RawRequest.READS
        }) { b, a ->
            val method = RawRequest.check(a.str(0, "method"), a.str(1, "url"))
            val body = RawRequest.bodyText(a)
            val headers = if (a.size > 3) a.obj(3, "headers").mapValues { (_, v) -> (v as? JsonPrimitive)?.content ?: v.toString() } else emptyMap()
            raw(b).request(method, a.str(1, "url"), body?.let { RawRequest.bytes(it, a) }, headers)
        }
    }
}
