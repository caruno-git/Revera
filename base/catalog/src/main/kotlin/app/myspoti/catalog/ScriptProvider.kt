/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.catalog

import app.myspoti.api.Album
import app.myspoti.api.AlbumRef
import app.myspoti.api.Artist
import app.myspoti.api.Page
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A metadata script bundled with the app: which one, where it may go and what it calls its search kinds. */
data class ScriptSpec(
    val id: String,
    val hosts: Set<String>,
    val tracks: String,
    val albums: String,
    val artists: String,
) {
    companion object {
        val DEEZER = ScriptSpec("deezer", setOf("api.deezer.com", "www.deezer.com", "link.deezer.com"), "track", "album", "artist")
        val TIDAL = ScriptSpec("tidal", setOf("tidal.com", "resources.tidal.com"), "track", "album", "artist")
        val YOUTUBE_MUSIC = ScriptSpec("ytmusic", setOf("music.youtube.com", "www.youtube.com", "i.ytimg.com"), "tracks", "albums", "artists")
    }
}

/**
 * A provider whose knowledge lives in a script, so a service that changes is mended without a new version of the app.
 * What it answers is read by field name, the same for every script.
 *
 * [fallback]: the bundled script, when [source] is a downloaded one. A downloaded script that fails by itself (an
 * error, an answer that is not one) is set aside for the bundled one until the app restarts, and the call is asked
 * again of the bundled one; one that only ran too long gives that one call to the bundled script. When the bundled
 * script fails too, the provider is down and the chain moves on.
 */
class ScriptProvider(
    private val spec: ScriptSpec,
    private val http: ScriptHttp,
    private val userAgent: String,
    source: String = bundledScript(spec.id),
    settings: Map<String, String> = emptyMap(),
    private val fallback: String? = null,
    /** How long one run of the script may last. */
    private val runMs: Long = 25_000,
) : MetadataProvider {
    override val id = spec.id
    private val mapper = CatalogScriptMapper(spec.id)

    /** One script and whether it was started. Used on [thread] only. */
    private inner class Runner(source: String) {
        val engine = ScriptEngine(spec.id, source, spec.hosts, http, userAgent, runMs)
        var started = false

        fun run(function: String, args: Array<out JsonElement>): JsonElement? {
            if (!started) {
                engine.call("initialize", startup)
                started = true
            }
            return engine.call(function, *args)
        }
    }

    private data class AskOutcome(val value: JsonElement, val networkFailed: Boolean)

    private val startup = JsonObject(settings.mapValues { JsonPrimitive(it.value) })
    private val primary = Runner(source)
    private val bundled by lazy { fallback?.let { Runner(it) } }
    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "metadata-${spec.id}").apply { isDaemon = true } }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + thread)

    /** Why the downloaded script was set aside for the bundled one; null while it is used, or with no downloaded script. */
    @Volatile var setAside: String? = null
        private set

    /** Whether the script answering is a downloaded one. */
    val downloaded: Boolean get() = fallback != null && setAside == null

    private val runningJob = AtomicReference<Job?>(null)
    private val activeRunner = AtomicReference<Runner?>(null)

    private data class CachedAnswer(val value: JsonObject, val expiresAtMs: Long)
    private val answerCache = ConcurrentHashMap<String, CachedAnswer>()
    private val keyLocks = Array(16) { Mutex() }

    private suspend fun cachedObject(cacheKey: String, fetch: suspend () -> JsonObject): JsonObject {
        val now = System.currentTimeMillis()
        answerCache[cacheKey]?.takeIf { it.expiresAtMs > now }?.let { return it.value }
        val lock = keyLocks[(cacheKey.hashCode() and 0x7fffffff) % keyLocks.size]
        return lock.withLock {
            val t = System.currentTimeMillis()
            answerCache[cacheKey]?.takeIf { it.expiresAtMs > t }?.let { return@withLock it.value }
            fetch().also { obj ->
                if (answerCache.size >= CACHE_MAX_ENTRIES) {
                    answerCache.entries.removeIf { it.value.expiresAtMs <= t }
                    if (answerCache.size >= CACHE_MAX_ENTRIES) answerCache.clear()
                }
                answerCache[cacheKey] = CachedAnswer(obj, System.currentTimeMillis() + CACHE_TTL_MS)
            }
        }
    }

    /** Not `withContext`: a caller that stops waiting cancels both the queued job and any in-flight script/HTTP work. */
    private suspend fun askOutcome(function: String, what: String, vararg args: JsonElement): AskOutcome {
        val deferred = scope.async(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            runningJob.set(self)
            try {
                var active = if (setAside == null) primary else (bundled ?: primary)
                activeRunner.set(active)
                val out = try {
                    active.run(function, args)
                } catch (e: ScriptFailed) {
                    coroutineContext.ensureActive()
                    val other = bundled?.takeIf { setAside == null } ?: throw e
                    if (e.definite) setAside = e.message ?: "failed"
                    active = other
                    activeRunner.set(other)
                    other.run(function, args)
                }
                val failedNetwork = active.engine.networkFailed
                val answer = out ?: if (failedNetwork) throw ProviderDown(id, "$what: no answer") else throw NotFound(id, what)
                AskOutcome(answer, failedNetwork)
            } finally {
                activeRunner.set(null)
                runningJob.compareAndSet(self, null)
            }
        }
        return try {
            deferred.await()
        } catch (e: CancellationException) {
            if (runningJob.get() === deferred) {
                activeRunner.get()?.engine?.cancel()
            }
            deferred.cancel(e)
            throw e
        }
    }

    private suspend fun ask(function: String, what: String, vararg args: JsonElement): JsonElement =
        askOutcome(function, what, *args).value

    private suspend fun search(query: String, filter: String, limit: Int): List<JsonObject> {
        val options = JsonObject(mapOf("limit" to JsonPrimitive(limit), "filter" to JsonPrimitive(filter)))
        val outcome = askOutcome("customSearch", "search", JsonPrimitive(query), options)
        val out = outcome.value as? JsonArray
        if ((out == null || out.isEmpty()) && outcome.networkFailed) throw ProviderDown(id, "search: no answer")
        return out.objects()
    }

    /** The scripts search from the top only. */
    private fun <T> onePage(items: List<T>, offset: Int) = Page(if (offset == 0) items else emptyList(), offset, items.size, null)

    override suspend fun searchTracks(query: String, offset: Int, limit: Int): Page<Hit> =
        onePage(search(query, spec.tracks, limit).filter { mapper.kindOf(it, "track") }.mapNotNull(mapper::hit), offset)

    override suspend fun searchAlbums(query: String, offset: Int, limit: Int): Page<Album> =
        onePage(search(query, spec.albums, limit).filter { mapper.kindOf(it, "album") }.mapNotNull(mapper::album), offset)

    override suspend fun searchArtists(query: String, offset: Int, limit: Int): Page<Artist> =
        onePage(search(query, spec.artists, limit).filter { mapper.kindOf(it, "artist") }.mapNotNull(mapper::artist), offset)

    override suspend fun find(title: String, artist: String, limit: Int): List<Hit> = searchTracks("$artist $title", 0, limit).items

    override suspend fun byIsrc(isrc: String): List<Hit> = try {
        val asked = JsonObject(mapOf("isrc" to JsonPrimitive(isrc)))
        val o = ask("enrichTrack", "isrc $isrc", asked) as? JsonObject
        // A script that cannot tell gives back what it was given.
        listOfNotNull(o?.let(mapper::hit)).filter { Match.isrc(it.isrc) == Match.isrc(isrc) }
    } catch (_: NotFound) {
        emptyList()
    }

    override suspend fun track(id: String): Hit =
        (ask("getTrack", "track $id", JsonPrimitive(id)) as? JsonObject)?.let(mapper::hit) ?: throw NotFound(this.id, "track $id")

    private suspend fun albumAnswer(id: String): JsonObject = cachedObject("album:$id") {
        ask("getAlbum", "album $id", JsonPrimitive(id)) as? JsonObject ?: throw NotFound(this.id, "album $id")
    }

    /** A name without an id of its own, from a credit, stands for the first result of that name. */
    private suspend fun albumId(id: String): String {
        if (!id.startsWith("~")) return id
        val name = id.drop(1)
        val found = searchAlbums(name, 0, 10).items.firstOrNull { Match.similar(Match.title(it.name), Match.title(name)) >= SAME_NAME }
        return ItemUri.parse(found?.uri ?: throw NotFound(this.id, "album $name")).id
    }

    private suspend fun artistId(id: String): String {
        if (!id.startsWith("~")) return id
        val name = id.drop(1)
        val found = searchArtists(name, 0, 10).items.firstOrNull { Match.similar(Match.name(it.name), Match.name(name)) >= SAME_NAME }
        return ItemUri.parse(found?.uri ?: throw NotFound(this.id, "artist $name")).id
    }

    override suspend fun album(id: String): Album {
        val o = albumAnswer(albumId(id))
        val a = mapper.album(mapper.albumInfo(o)) ?: throw NotFound(this.id, "album $id")
        return if (a.trackCount > 0) a else a.copy(trackCount = mapper.trackList(o).size)
    }

    override suspend fun albumTracks(id: String, offset: Int, limit: Int): Page<Hit> {
        val o = albumAnswer(albumId(id))
        val info = mapper.album(mapper.albumInfo(o))
        val all = mapper.trackList(o).mapNotNull(mapper::hit).map { h ->
            if (h.track.album != null || info == null) h
            else h.copy(track = h.track.copy(album = AlbumRef(info.uri, info.name, info.images)))
        }
        return pageOf(all.drop(offset).take(limit), offset, all.size, limit)
    }

    private suspend fun artistAnswer(id: String): JsonObject = cachedObject("artist:$id") {
        ask("getArtist", "artist $id", JsonPrimitive(id)) as? JsonObject ?: throw NotFound(this.id, "artist $id")
    }

    override suspend fun artist(id: String): Artist {
        val raw = artistId(id)
        return mapper.artist(mapper.artistInfo(artistAnswer(raw))) ?: throw NotFound(this.id, "artist $raw")
    }

    /** Not every service has them on the artist's page: its best results under that name say about the same. */
    override suspend fun topTracks(id: String): List<Hit> {
        val o = artistAnswer(artistId(id))
        val listed = o.objects("top_tracks").ifEmpty { o.objects("tracks") }.mapNotNull(mapper::hit)
        if (listed.isNotEmpty()) return listed
        val name = mapper.artistInfo(o).str("name") ?: return emptyList()
        return searchTracks(name, 0, 20).items.filter { h ->
            h.track.artists.any { Match.similar(Match.name(it.name), Match.name(name)) >= SAME_NAME }
        }
    }

    override suspend fun discography(id: String, offset: Int, limit: Int): Page<Album> {
        val all = artistAnswer(artistId(id)).objects("albums").mapNotNull(mapper::album).sortedByDescending { it.releaseDate.orEmpty() }
        return pageOf(all.drop(offset).take(limit), offset, all.size, limit)
    }

    /** None of the scripts knows related artists: MusicBrainz answers for them further down the chain. */
    override suspend fun related(id: String): List<Artist> = emptyList()

    private companion object {
        const val SAME_NAME = 0.9
        const val CACHE_TTL_MS = 30_000L
        const val CACHE_MAX_ENTRIES = 32
    }
}

/** The script of [id] bundled with the app. */
fun bundledScript(id: String): String =
    requireNotNull(ScriptProvider::class.java.getResource("metadata/$id.js")) {
        "Missing bundled metadata script: $id"
    }.readText()
