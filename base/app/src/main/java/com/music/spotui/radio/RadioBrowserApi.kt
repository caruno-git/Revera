package com.music.spotui.radio

import app.myspoti.catalog.shared.SharedRadioBrowser
import app.myspoti.catalog.shared.SharedRadioStation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * One station, as the public radio-browser.info directory (https://www.radio-browser.info,
 * API at https://api.radio-browser.info) describes it. Only the fields this module actually
 * shows are kept; the server sends many more.
 */
data class RadioStation(
    val stationUuid: String,
    val name: String,
    val streamUrl: String,
    val homepage: String,
    val favicon: String,
    val tags: List<String>,
    val country: String,
    val countryCode: String,
    val language: String,
    val codec: String,
    val bitrateKbps: Int,
    val votes: Int,
    val clickCount: Int,
    val lastCheckOk: Boolean,
    /** An HLS (.m3u8) stream: the player is told so, as its address does not always end in .m3u8. */
    val hls: Boolean = false,
)

data class RadioTag(val name: String, val stationCount: Int)

/**
 * A search's answer: the stations the app plays, and how many more matched that it cannot (an
 * unencrypted stream, see [RadioBrowserApi.playable]). Without that count a station listed
 * on the directory's site looked missing (BUG-40).
 */
data class RadioResults(val stations: List<RadioStation>, val unplayable: Int)

/**
 * A thin client for the radio-browser.info directory: a free, community-run index of public
 * internet radio streams (no account, no key). Delegates mirror discovery, URL path building,
 * playability checks, and JSON parsing to [SharedRadioBrowser].
 */
object RadioBrowserApi {
    private const val USER_AGENT = "Revera/1.0 (Live Radio module; +https://github.com/caruno-git/Revera)"

    private val http by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }
    /** For asking a stream whether it answers: a station that takes longer than this to is not worth waiting for. */
    private val probe by lazy {
        http.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    @Volatile private var resolvedHost: String? = null
    private val hostLock = Any()

    private suspend fun host(): String {
        resolvedHost?.let { return it }
        return withContext(Dispatchers.IO) {
            synchronized(hostLock) {
                resolvedHost?.let { return@withContext it }
                val chosen = SharedRadioBrowser.discoverMirrorHost()
                resolvedHost = chosen
                chosen
            }
        }
    }

    /** A mirror turned out unreachable: the next call resolves again instead of retrying it. */
    private fun forgetHost() { resolvedHost = null }

    /**
     * Stations matching [query] (name search) and/or [tag]; [limit] at most, ordered by vote
     * count (the directory's own measure of a station's popularity), broken streams and the
     * ones this app cannot play (see [playable]) left out. An empty [query] with a [tag] browses
     * that tag. Throws an [java.io.IOException] when no mirror of the directory answers.
     */
    suspend fun search(
        query: String = "",
        tag: String = "",
        limit: Int = 40,
        order: String = "votes",
    ): RadioResults = withContext(Dispatchers.IO) {
        results(getArray(SharedRadioBrowser.searchPath(query = query, tag = tag, limit = limit, order = order)), limit)
    }

    /**
     * [limit] stations drawn at random from the whole directory (the server's own `order=random`), only
     * working ones this app can play, none twice (by id nor by name). A new draw each call. Throws an
     * [java.io.IOException] when no mirror of the directory answers.
     */
    suspend fun randomStations(limit: Int = 20): List<RadioStation> = withContext(Dispatchers.IO) {
        // is_https: only what plays is asked for, a few more than shown to make up for the duplicates dropped.
        val array = getArray(SharedRadioBrowser.randomDrawPath(limit + 15))
        val out = ArrayList<RadioStation>(limit)
        val seenIds = HashSet<String>(limit * 2)
        val seenNames = HashSet<String>(limit * 2)
        for (el in array) {
            val st = station(el) ?: continue
            if (seenIds.add(st.stationUuid) && seenNames.add(st.name.trim().lowercase(Locale.ROOT))) {
                out.add(st)
                if (out.size >= limit) break
            }
        }
        out
    }

    /**
     * A random working station of the whole directory that answers right now, or null when none does
     * within [attempts] streams tried (so a bad run ends instead of looping). Stations in [tried] are not
     * picked again, and each one tried is added to it. Directory errors are thrown as [java.io.IOException].
     */
    suspend fun randomReachable(
        tried: MutableSet<String> = HashSet(),
        attempts: Int = SharedRadioBrowser.SHUFFLE_ATTEMPTS,
    ): RadioStation? {
        var left = attempts
        repeat(SharedRadioBrowser.SHUFFLE_DRAWS) {
            // A station with a few votes at least has been listened to by someone; the unvoted only when nothing else is left.
            val drawn = withContext(Dispatchers.IO) {
                stations(getArray(SharedRadioBrowser.randomDrawPath(SharedRadioBrowser.SHUFFLE_POOL)))
            }.filter { it.stationUuid !in tried }.shuffled()
            for (station in drawn.sortedByDescending { it.votes >= SharedRadioBrowser.SHUFFLE_MIN_VOTES }) {
                if (left <= 0) return null
                left--
                tried += station.stationUuid
                if (reachable(station.streamUrl)) return station
            }
        }
        return null
    }

    /**
     * Whether [streamUrl] answers like a stream: a success status and an audio (or HLS playlist)
     * content type. Only the headers are read; the body of a live stream is never.
     */
    internal suspend fun reachable(streamUrl: String): Boolean = withContext(Dispatchers.IO) {
        if (!playable(streamUrl)) return@withContext false
        try {
            val req = Request.Builder().url(streamUrl.trim()).header("User-Agent", USER_AGENT).header("Icy-MetaData", "0").build()
            probe.executeCancellable(req) { r -> r.isSuccessful && audioContentType(r.header("Content-Type")) }
        } catch (_: IOException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    /** Whether a Content-Type names something a radio player plays (a missing one is not trusted). */
    internal fun audioContentType(contentType: String?): Boolean =
        SharedRadioBrowser.isAudioContentType(contentType)

    /** The station [uuid] names (the id the directory's site shows); none if it has no such station. */
    suspend fun byUuid(uuid: String): RadioResults = withContext(Dispatchers.IO) {
        results(getArray(SharedRadioBrowser.byUuidPath(uuid)), limit = 1)
    }

    /** [query], trimmed, when it is a station's uuid, pasted from the directory's site. */
    fun asStationUuid(query: String): String? = SharedRadioBrowser.asStationUuid(query)

    /** Every tag (genre, mood, format…) the directory knows, most used first. */
    suspend fun tags(limit: Int = 60): List<RadioTag> = withContext(Dispatchers.IO) {
        SharedRadioBrowser.parseTagArray(getArray(SharedRadioBrowser.tagsPath(limit)))
            .map { RadioTag(it.name, it.stationCount) }
    }

    /**
     * Tells the directory a station was played (its "click count", how it ranks stations by
     * popularity). Best-effort: a station someone actually listens to should count even if this
     * single call fails, so errors are swallowed. The curated stations are not in the directory.
     */
    suspend fun reportClick(stationUuid: String) {
        if (stationUuid.isBlank() || stationUuid.startsWith(SharedRadioBrowser.CURATED_PREFIX)) return
        withContext<Unit>(Dispatchers.IO) {
            try {
                get(SharedRadioBrowser.clickPath(stationUuid))
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                return@withContext
            }
        }
    }

    /**
     * Whether this app can play [streamUrl]: https only (the app allows no cleartext traffic,
     * and a station is no reason to relax that). HLS plays too (media3-exoplayer-hls).
     */
    internal fun playable(streamUrl: String): Boolean = SharedRadioBrowser.isPlayableUrl(streamUrl)

    /** Whether [streamUrl] is an HLS playlist by its address alone (.m3u8, any case, query left aside). */
    internal fun looksHls(streamUrl: String): Boolean = SharedRadioBrowser.looksHls(streamUrl)

    /** The directory's station list, without the ones [playable] turns down. */
    internal fun stations(array: JsonArray): List<RadioStation> =
        SharedRadioBrowser.parseStationArray(array).stations.map(::toRadioStation)

    /** [array]'s first [limit] playable stations, and how many it holds that the app cannot play. */
    internal fun results(array: JsonArray, limit: Int): RadioResults {
        val page = SharedRadioBrowser.parseStationArray(array, limit = limit)
        return RadioResults(page.stations.map(::toRadioStation), unplayable = page.unplayable)
    }

    private fun station(e: JsonElement): RadioStation? =
        SharedRadioBrowser.parseStationElement(e)?.let(::toRadioStation)

    private fun toRadioStation(s: SharedRadioStation): RadioStation = RadioStation(
        stationUuid = s.stationUuid,
        name = s.name,
        streamUrl = s.streamUrl,
        homepage = s.homepage,
        favicon = s.favicon,
        tags = s.tags,
        country = s.country,
        countryCode = s.countryCode,
        language = s.language,
        codec = s.codec,
        bitrateKbps = s.bitrateKbps,
        votes = s.votes,
        clickCount = s.clickCount,
        lastCheckOk = s.lastCheckOk,
        hls = s.hls,
    )

    private suspend fun getArray(path: String): JsonArray =
        get(path) as? JsonArray ?: throw IOException("radio-browser.info: $path is not a list")

    /**
     * One GET, tried once more against a freshly resolved mirror if the first one fails; throws
     * the last failure when neither answers, so a screen can say the directory is unreachable.
     */
    private suspend fun get(path: String): JsonElement {
        var failure: Exception? = null
        repeat(SharedRadioBrowser.MIRROR_ATTEMPTS) {
            val base = host()
            val req = Request.Builder().url(base + path)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build()
            try {
                return http.executeCancellable(req) { r ->
                    if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                    SharedRadioBrowser.parseJsonElement(r.body.string())
                }
            } catch (e: IOException) {
                failure = e
            } catch (e: IllegalArgumentException) {
                // Not JSON (a captive portal's page): kotlinx' SerializationException is one.
                failure = e
            }
            forgetHost()
        }
        throw IOException("radio-browser.info did not answer", failure)
    }

    private suspend fun <T> OkHttpClient.executeCancellable(
        request: Request,
        handle: (Response) -> T,
    ): T = suspendCancellableCoroutine { cont ->
        val call = newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val value = response.use(handle)
                    if (cont.isActive) cont.resume(value)
                } catch (e: Exception) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }
        })
    }
}
