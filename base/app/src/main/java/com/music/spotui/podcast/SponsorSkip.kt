package com.music.spotui.podcast

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.DataSaver
import com.music.spotui.data.preferences.SponsorBlockPref
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * SponsorBlock for podcasts: while an episode plays, the parts the SponsorBlock community marked
 * (sponsor reads, and the other categories chosen in the settings) are skipped, each once, with
 * an Undo ([justSkipped], shown by [SponsorSkipUndo]).
 *
 * The episode is asked by its Spotify id (the server keeps Spotify episodes too), by hash prefix:
 * only 4 hex characters of the id's SHA-256 leave the phone, with no account, key or user id.
 * Results are kept for the session. (No YouTube fallback: it needed a YouTube search.)
 */
object SponsorSkip {
    private const val TAG = "SponsorSkip"
    private const val SERVER = "https://sponsor.ajay.app"
    /** Between checks while an episode with segments plays (a segment is entered within it). */
    private const val CHECK_MS = 500L
    /** Between checks while nothing is to be skipped (off, music, paused, nothing ahead). */
    private const val IDLE_MS = 3_000L
    /** Episodes whose answer is kept. */
    private const val CACHE_SIZE = 48
    /** A failed lookup (no network) is tried again after that. */
    private const val RETRY_MS = 60_000L

    /** The last skip, for the Undo; null once it is shown or dismissed. */
    internal class Skipped(val segment: SponsorSegments.Segment, val from: Long)
    internal var justSkipped by mutableStateOf<Skipped?>(null)

    /** Each episode's segments (all categories; the settings filter them when they are used). */
    private val cache = object : LinkedHashMap<String, List<SponsorSegments.Segment>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<SponsorSegments.Segment>>?) = size > CACHE_SIZE
    }
    private val initialized = AtomicBoolean(false)
    private var lookup: Job? = null
    private var lookupUri = ""
    private var failedAt = 0L
    private var trackerUri = ""
    private var trackerDuration = -1L
    private var trackerCategories: Set<String> = emptySet()
    private var trackerSegmentCount = -1
    private var tracker: SkipTracker? = null

    fun init() {
        if (!initialized.compareAndSet(false, true)) return
        MyspotiRuntime.scope.launch(Dispatchers.Main) {
            while (true) {
                // Off, or no episode playing: nothing to look at until that changes (it looked
                // every 3 s for the life of the process, SponsorBlock on or off).
                snapshotFlow { SponsorBlockPref.on && SongPlayer.nowPlaying.value.uri.startsWith("spotify:episode:") }
                    .first { it }
                val waitMs = try {
                    tick()
                } catch (e: Exception) {
                    Log.w(TAG, "check failed: ${e.message}")
                    IDLE_MS
                }
                delay(waitMs)
            }
        }
    }

    /** One check, on the main thread; returns how long to wait before the next one. */
    private fun tick(): Long {
        if (!SponsorBlockPref.on) return IDLE_MS
        val uri = SongPlayer.nowPlaying.value.uri
        if (!uri.startsWith("spotify:episode:")) return IDLE_MS
        val duration = SongPlayer.getDuration()
        val segments = synchronized(cache) { cache[uri] }
        if (segments == null) {
            startLookup(uri)
            return IDLE_MS
        }
        val categories = SponsorBlockPref.categories()
        // Rebuilt when the episode, its length (known after it starts) or the categories change;
        // the same episode keeps what it skipped.
        if (uri != trackerUri || duration != trackerDuration || categories != trackerCategories || segments.size != trackerSegmentCount) {
            val keep = uri == trackerUri
            val usable = SponsorSegments.usable(segments, duration, categories)
            tracker = if (keep && tracker?.segments == usable) tracker else SkipTracker(usable)
            trackerUri = uri
            trackerDuration = duration
            trackerCategories = categories.toSet()
            trackerSegmentCount = segments.size
        }
        val t = tracker ?: return IDLE_MS
        if (t.segments.isEmpty() || !SongPlayer.isPlaying() || SongPlayer.isBuffering || SongPlayer.adPlaying) return IDLE_MS
        val position = SongPlayer.getCurrentPosition()
        val segment = t.due(position)
        if (segment != null) {
            // The episode's very end ends it: a segment up to there lands just before it.
            val target = if (duration > 0) minOf(segment.endMs, duration - 1_000L) else segment.endMs
            if (target > position) {
                SongPlayer.seekTo(target)
                justSkipped = Skipped(segment, position)
                AppLog.d("sponsorblock: skipped ${segment.category} ${position / 1000}s -> ${target / 1000}s")
            }
            return CHECK_MS
        }
        val next = t.untilNext(position) ?: return IDLE_MS
        return next.coerceIn(CHECK_MS, IDLE_MS)
    }

    /** Goes back to where the last skip started. */
    internal fun undo(skipped: Skipped) {
        SongPlayer.seekTo(skipped.from)
    }

    private fun startLookup(uri: String) {
        if (lookup?.isActive == true && lookupUri == uri) return
        if (uri == lookupUri && failedAt > 0L && SystemClock.elapsedRealtime() - failedAt < RETRY_MS) return
        if (DataSaver.active) return
        lookup?.cancel()
        lookupUri = uri
        failedAt = 0L
        lookup = MyspotiRuntime.scope.launch(Dispatchers.IO) {
            val id = uri.substringAfterLast(':')
            val found = try {
                segmentsFor(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "lookup failed: ${e.message}")
                null
            }
            withContext(Dispatchers.Main) {
                if (found != null) {
                    synchronized(cache) { cache[uri] = found }
                } else if (lookupUri == uri) {
                    failedAt = SystemClock.elapsedRealtime()
                }
            }
        }
    }

    /** The episode's segments by its Spotify id. Null: not asked (no network). */
    private suspend fun segmentsFor(episodeId: String): List<SponsorSegments.Segment>? {
        val spotify = fetch(episodeId, "Spotify") ?: return null
        if (spotify.isNotEmpty()) AppLog.d("sponsorblock: ${spotify.size} segment(s) for the episode")
        return spotify
    }

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addInterceptor(DataSaver.interceptor)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private val categoriesParam: String = SponsorSegments.ALL_CATEGORIES.joinToString(",", "[", "]") { "\"$it\"" }

    /** One hash-prefix request; the entry of [id] in it (empty: none), or null when it failed. */
    private suspend fun fetch(id: String, service: String): List<SponsorSegments.Segment>? {
        val url = HttpUrl.Builder().scheme("https").host(SERVER.removePrefix("https://"))
            .addPathSegments("api/skipSegments").addPathSegment(SponsorSegments.hashPrefix(id))
            .addQueryParameter("service", service)
            .addQueryParameter("categories", categoriesParam)
            .addQueryParameter("actionTypes", "[\"skip\"]")
            .build()
        val request = Request.Builder().url(url).header("X-CLIENT-NAME", "Revera").build()
        return suspendCancellableCoroutine { cont ->
            val call = http.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val parsed: List<SponsorSegments.Segment>? = response.use { r ->
                            when {
                                // No segment for any id of that prefix.
                                r.code == 404 -> emptyList()
                                !r.isSuccessful -> null
                                else -> SponsorSegments.parse(r.body.string(), id)
                            }
                        }
                        if (cont.isActive) cont.resume(parsed)
                    } catch (e: Exception) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }
                }
            })
        }
    }
}
