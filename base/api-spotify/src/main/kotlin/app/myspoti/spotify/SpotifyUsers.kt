package app.myspoti.spotify

import app.myspoti.api.Account
import app.myspoti.api.ArtistRef
import app.myspoti.api.Canvas
import app.myspoti.api.CreditRole
import app.myspoti.api.Credits
import app.myspoti.api.FriendActivity
import app.myspoti.api.HistoryEntry
import app.myspoti.api.Image
import app.myspoti.api.Lyrics
import app.myspoti.api.LyricsLine
import app.myspoti.api.LyricsWord
import app.myspoti.api.MediaKind
import app.myspoti.api.Playlist
import app.myspoti.api.TimeRange
import app.myspoti.api.TopContent
import app.myspoti.api.TrackExtras
import app.myspoti.api.Uri
import app.myspoti.api.UserProfile
import app.myspoti.api.UserRef
import app.myspoti.api.Users
import app.myspoti.spotify.bridge.Bridge
import app.myspoti.spotify.bridge.BridgeException
import app.myspoti.spotify.bridge.service
import app.myspoti.spotify.gql.Gql
import app.myspoti.spotify.gql.GqlException
import app.myspoti.spotify.gql.HttpException
import app.myspoti.spotify.gql.SpotifyHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicLong

class SpotifyUsers(private val gql: Gql, private val bridge: Bridge, private val http: SpotifyHttp) : Users {
    internal companion object {
        val BUDDYLIST_HOSTS = listOf("guc-spclient.spotify.com", "spclient.wg.spotify.com")
        const val LISTENING_FEED_URL = "https://spclient.wg.spotify.com/listening-activity/v1/feed"

        /** `/{me}/is-blocking/{user}` on the social graph; both ids are the usernames, never the uris. */
        fun blockUrl(username: String, userUri: Uri): String {
            require(username.isNotEmpty()) { "no username" }
            val me = URLEncoder.encode(username, "UTF-8").replace("+", "%20")
            val target = URLEncoder.encode(spotifyUriId(userUri), "UTF-8").replace("+", "%20")
            return "https://spclient.wg.spotify.com/socialgraph/v4/$me/is-blocking/$target"
        }

        /** The protobuf `containsResult` (field 1, varint) of the GET, read from the body text: `08 01` is true, an empty body false. */
        fun blockedAnswer(body: String): Boolean = body.length >= 2 && body[0] == '\u0008' && body[1] == '\u0001'
    }

    private data class AccountSnapshot(val generation: Long, val page: Int, val at: Long, val account: Account)
    private val accountGeneration = AtomicLong()
    @Volatile private var accountSnapshot: AccountSnapshot? = null
    private val accountLock = Mutex()

    override suspend fun me(): Account = accountLock.withLock {
        val generation = accountGeneration.get()
        val page = bridge.pagesGone
        val now = System.nanoTime()
        accountSnapshot?.takeIf { it.generation == generation && it.page == page && now - it.at in 0L..5_000_000_000L }
            ?.let { return@withLock it.account }
        val (p, a) = coroutineScope {
            val profile = async { gql.query("profileAttributes", vars()).at("data.me.profile") }
            val attrs = async { gql.query("accountAttributes", vars()).at("data.me.account") }
            profile.await() to attrs.await()
        }
        val account = Account(
            uri = p.str("uri") ?: "",
            username = p.str("username") ?: "",
            name = p.str("name") ?: p.str("username") ?: "",
            images = images(p.list("avatar.sources")),
            premium = a.str("product")?.equals("FREE", ignoreCase = true) == false,
            country = a.str("country"),
        )
        if (generation != accountGeneration.get() || page != bridge.pagesGone) {
            throw BridgeException("account changed while reading profile")
        }
        if (account.username.isNotBlank() && account.uri.isNotBlank()) {
            accountSnapshot = AccountSnapshot(generation, page, System.nanoTime(), account)
        }
        account
    }

    override suspend fun profile(userUri: Uri): UserProfile {
        val id = URLEncoder.encode(spotifyUriId(userUri), "UTF-8")
        val p = http.getJson("https://spclient.wg.spotify.com/user-profile-view/v3/profile/$id?playlist_limit=50&artist_limit=10&episode_limit=10&market=from_token")
            ?: throw GqlException("user-profile-view", "not found")
        return UserProfile(
            uri = p.str("uri") ?: userUri,
            name = p.str("name") ?: spotifyUriId(userUri),
            images = listOfNotNull(p.str("image_url")?.let { Image(it) }),
            followers = p.int("followers_count"),
            following = p.int("following_count"),
            publicPlaylists = p.list("public_playlists").mapNotNull { pl ->
                val uri = pl.str("uri") ?: return@mapNotNull null
                Playlist(
                    uri,
                    pl.str("name") ?: "",
                    null,
                    pl.str("owner_name"),
                    listOfNotNull(pl.str("image_url")?.let { Image(it) }),
                    0,
                )
            },
        )
    }

    override suspend fun followers(userUri: Uri): List<UserRef> = profileList(userUri, "followers")
    override suspend fun following(userUri: Uri): List<UserRef> = profileList(userUri, "following")

    private suspend fun profileList(userUri: Uri, kind: String): List<UserRef> {
        val id = URLEncoder.encode(spotifyUriId(userUri), "UTF-8")
        val r = http.getJson("https://spclient.wg.spotify.com/user-profile-view/v3/profile/$id/$kind?market=from_token") ?: return emptyList()
        return r.list("profiles").mapNotNull { f ->
            val uri = f.str("uri") ?: return@mapNotNull null
            UserRef(uri, f.str("name") ?: spotifyUriId(uri), f.str("image_url"))
        }.distinctBy { it.uri }
    }

    override suspend fun top(range: TimeRange, limit: Int): TopContent {
        val input = mapOf("offset" to 0, "limit" to limit, "sortBy" to "AFFINITY", "timeRange" to range.gqlName)
        return topContent(gql.query("userTopContent", vars(
            "includeTopArtists" to true,
            "topArtistsInput" to input,
            "includeTopTracks" to true,
            "topTracksInput" to input,
        )).at("data.me.profile"))
    }

    override suspend fun follow(userUris: List<Uri>) {
        gql.query("followUsers", vars("usernames" to userUris.map(::spotifyUriId)))
    }

    override suspend fun unfollow(userUris: List<Uri>) {
        gql.query("unfollowUsers", vars("usernames" to userUris.map(::spotifyUriId)))
    }

    override suspend fun isFollowing(userUris: List<Uri>): List<Boolean> {
        val r = gql.query("isFollowingUsers", vars("uris" to userUris))
        val list = r.list("data.users")
        val byUri = HashMap<String, Boolean>(list.size)
        for (el in list) {
            val u = el.str("uri") ?: continue
            byUri.putIfAbsent(u, el.bool("following") ?: false)
        }
        return userUris.map { byUri[it] ?: false }
    }

    override suspend fun isBlocked(userUri: Uri): Boolean {
        val (code, text) = http.send("GET", blockUrl(ownUsername(), userUri), accept = "application/x-protobuf")
        return when (code) {
            200 -> blockedAnswer(text)
            204, 404 -> false
            else -> throw HttpException(code, text.take(200))
        }
    }

    @Volatile private var username: String? = null
    private suspend fun ownUsername(): String = username ?: me().username.also { username = it }

    /** Another page load may be another account: the next [ownUsername] asks again. */
    internal fun forgetUsername() {
        accountGeneration.incrementAndGet()
        accountSnapshot = null
        username = null
    }

    override suspend fun blockUser(userUri: Uri) = writeBlock("POST", userUri)
    override suspend fun unblockUser(userUri: Uri) = writeBlock("DELETE", userUri)

    private suspend fun writeBlock(method: String, userUri: Uri) {
        val (code, text) = http.send(method, blockUrl(ownUsername(), userUri))
        if (code !in 200..299) throw HttpException(code, text.take(200))
    }

    /**
     * The desktop client's buddylist first. Only when it is empty or unanswered, the mobile
     * client's feed, which the page's token reads too.
     */
    override suspend fun friendActivity(): List<FriendActivity> {
        var failure: Exception? = null
        try {
            buddyListActivity().let { if (it.isNotEmpty()) return it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e
        }
        val feed = try {
            listeningFeedActivity()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure?.addSuppressed(e)
            null
        }
        return feed ?: failure?.let { throw it } ?: emptyList()
    }

    private suspend fun listeningFeedActivity(): List<FriendActivity>? {
        val (code, body) = http.sendProto("POST", LISTENING_FEED_URL, proto { varint(1, 1) })
        if (code != 200) return null
        val feed = listeningFeed(body)
        if (feed.isEmpty()) return emptyList()
        val (entities, avatars) = coroutineScope {
            val names = async { lookupEntities(gql, feed.flatMap { listOfNotNull(it.userUri, it.itemUri, it.contextUri) }) }
            val pictures = async {
                try {
                    lookupAvatars(gql, feed.map { it.userUri })
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyMap()
                }
            }
            names.await() to pictures.await()
        }
        return feedActivity(feed, entities, avatars)
    }

    private suspend fun buddyListActivity(): List<FriendActivity> {
        var last: Exception? = null
        for (host in BUDDYLIST_HOSTS) {
            try {
                return buddyList(http.getJson("https://$host/presence-view/v1/buddylist"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IllegalStateException("friend activity unavailable")
    }

    override suspend fun history(): List<HistoryEntry> =
        (bridge.service("RecentlyPlayedAPI", "getContexts") as? JsonArray).orEmpty().mapNotNull { c ->
            val uri = c.str("uri") ?: return@mapNotNull null
            HistoryEntry(
                uri,
                MediaKind.of(uri),
                c.str("name") ?: "",
                c.list("images").mapNotNull { i -> i.str("url")?.let { Image(it, i.int("width"), i.int("height")) } },
                c.long("timestampMs"),
            )
        }

    override suspend fun setPrivateSession(on: Boolean) {
        val supported = bridge.service("PrivateSessionAPI", "getCapabilities").bool("isSupported") ?: false
        if (!supported) throw UnsupportedOperationException("private session is not available in the Web Player")
        bridge.service("PrivateSessionAPI", "setPrivateSession", JsonPrimitive(on))
    }
}

class SpotifyTrackExtras(private val gql: Gql, private val bridge: Bridge, private val http: SpotifyHttp) : TrackExtras {
    override suspend fun lyrics(trackUri: Uri): Lyrics? {
        val r = http.getJson("https://spclient.wg.spotify.com/color-lyrics/v2/track/${spotifyUriId(trackUri)}?format=json&vocalRemoval=false&market=from_token")
            ?: return null
        val l = r.obj("lyrics") ?: return null
        val synced = l.str("syncType") != "UNSYNCED"
        val lines = l.list("lines").map { line ->
            val start = line.long("startTimeMs") ?: 0
            LyricsLine(
                startMs = start,
                endMs = line.long("endTimeMs")?.takeIf { it > 0 },
                text = line.str("words") ?: "",
                words = line.list("syllables").mapNotNull { s -> s.str("words")?.let { LyricsWord(s.long("startTimeMs") ?: start, it) } }.ifEmpty { null },
            )
        }.filter { it.text.isNotBlank() || synced }
        return Lyrics(
            lines,
            synced,
            l.str("language"),
            l.str("providerDisplayName") ?: l.str("provider"),
            r.int("colors.background"),
            r.int("colors.text"),
            r.int("colors.highlightText"),
        )
    }

    override suspend fun canvas(trackUri: Uri): Canvas? {
        val c = gql.query("canvas", vars("trackUri" to trackUri)).obj("data.trackUnion.canvas") ?: return null
        val url = c.str("url") ?: return null
        return Canvas(c.str("uri") ?: "", url, c.str("type") ?: "")
    }

    override suspend fun credits(trackUri: Uri): Credits {
        val contributors = gql.query("queryTrackCreditsGroupedModal", vars("trackUri" to trackUri))
            .list("data.trackUnion.creditsTrait.contributors.items")
        val roles = contributors.groupBy { it.str("role") ?: it.str("roleGroup.name") ?: "" }.map { (role, people) ->
            CreditRole(role, people.map { ArtistRef(it.str("uri") ?: "", it.str("name") ?: "") })
        }
        return Credits(roles)
    }

    override suspend fun radio(seedUri: Uri): Uri? =
        http.getJson("https://spclient.wg.spotify.com/inspiredby-mix/v2/seed_to_playlist/$seedUri?response-format=json")
            ?.list("mediaItems")?.firstOrNull()?.str("uri")

    override suspend fun setExcludedFromTaste(trackUri: Uri, excluded: Boolean) {
        bridge.service("CollectionPlatformAPI", if (excluded) "add" else "remove", JsonPrimitive("ignoreinrecs"), json(listOf(trackUri)))
    }

    override suspend fun isExcludedFromTaste(trackUris: List<Uri>): List<Boolean> = collectionContains("ignoreinrecs", trackUris)

    /** "Don't play this artist" is the `artistban` collection set, written like the taste exclusion. */
    override suspend fun setArtistBanned(artistUri: Uri, banned: Boolean) {
        bridge.service("CollectionPlatformAPI", if (banned) "add" else "remove", JsonPrimitive("artistban"), json(listOf(artistUri)))
    }

    override suspend fun isArtistBanned(artistUris: List<Uri>): List<Boolean> = collectionContains("artistban", artistUris)

    /** Asks the server: the page's own contains() answers from a cache that removals do not clear. */
    private suspend fun collectionContains(set: String, uris: List<Uri>): List<Boolean> {
        if (uris.isEmpty()) return emptyList()
        val username = bridge.service("UserAPI", "getUser").str("username") ?: throw GqlException("collection", "no user")
        val body = json(mapOf("username" to username, "set" to set, "items" to uris.map { mapOf("uri" to it) })).toString()
        val (code, text) = http.send("POST", "https://spclient.wg.spotify.com/collection/v2/contains?market=from_token", body, contentType = "application/json")
        if (code != 200) throw HttpException(code, text.take(200))
        return Bridge.json.parseToJsonElement(text).list("found").map { (it as? JsonPrimitive)?.content == "true" }
    }
}
