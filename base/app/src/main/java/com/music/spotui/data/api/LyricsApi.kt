package com.music.spotui.data.api

import android.util.Xml
import app.myspoti.extensions.Outcome
import app.myspoti.extensions.SafeNet
import com.music.spotui.data.DataSaver
import com.music.spotui.data.NetworkStatus
import com.music.spotui.data.NoInternetConnection
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.local.MediaLibraryLyrics
import com.music.spotui.data.offline.OfflineSongKey
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Lyrics resolver, in the order of the spec (SPEC-V1 §5), with the provider map of
 * LiriQo / Syncanto (MIT, AlFarrizi-Studio / alfzcore) as reference:
 *
 * 1. Spotify's own color-lyrics, by track id: exactly what the official app shows,
 *    with its colours and credits.
 * 2. LRCLIB (lrclib.net, open API for third-party apps), line-synced or plain.
 * 3. Opt-in ("sources supplémentaires"): NetEase Cloud Music (line-synced LRC) and
 *    Genius (plain text). Off by default.
 *
 * Fallback results are only kept when title, artist and length match the track.
 * A provider failing in a row is set aside and a "no lyrics" answer is kept for a while
 * ([LyricsHealth]); [sources] and [fetchFrom] let the user pick one by hand.
 * LRCLIB asks clients to send a descriptive User-Agent; we oblige.
 */
object LyricsApi {

    /** What the resolver needs to know about a track. */
    data class Track(
        val trackId: String,
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long,
        val coverUrl: String = "",
        val offlineKey: String = trackId,
    ) {
        val key: String get() = trackId.ifBlank {
            OfflineSongKey.ytmUri(offlineKey) ?: listOf(title, artist, album)
                .joinToString(prefix = "metadata:", postfix = ":$durationMs") {
                    val value = it.trim().lowercase()
                    "${value.length}:$value"
                }
        }
    }

    /**
     * A provider that can be asked for a song by hand ("Try another source"). [id] goes to
     * [fetchFrom]; [name] is shown as it is (a brand, not translated); [words]: it can time the
     * words; [setAside]: why it is not asked by itself for now (a run of failures), null when it is.
     */
    data class Source(val id: String, val name: String, val words: Boolean = false, val setAside: String? = null)

    /** Lyrics of song [key] that got romanizations from an extension after they were shown: [before] became [after]. */
    data class Romanized(val key: String, val before: Lyrics, val after: Lyrics)

    private val inFlight = ConcurrentHashMap<String, Deferred<Lyrics?>>()

    internal fun inFlightForTest(key: String): Deferred<Lyrics?>? = inFlight[key]

    internal fun putInFlightForTest(key: String, request: Deferred<Lyrics?>): Deferred<Lyrics?>? =
        inFlight.put(key, request)

    internal fun clearInFlightForTest(key: String, restore: Deferred<Lyrics?>? = null) {
        if (restore == null) inFlight.remove(key) else inFlight[key] = restore
    }

    /** Set by the settings: also ask NetEase and Genius when nothing better is found. */
    @Volatile var extraSources: Boolean = false

    /**
     * Set by the settings: the user turned the extra sources off by hand. Until then Genius is still
     * asked as the last resort, when no other source (extensions included) has any lyrics.
     */
    @Volatile var extraSourcesOff: Boolean = false

    /** Set by the settings: lyrics timed word by word first (karaoke), line by line otherwise. */
    @Volatile var wordSync: Boolean = true

    /**
     * The last lyrics shown while better ones are looked for (track key -> the app's own lines); read
     * a song's own with [earlyFor]: the next song's prefetch publishes its own a moment later.
     */
    val early = MutableStateFlow<Pair<String, Lyrics>?>(null)

    /** The last [Romanized]: an open lyrics view still showing [Romanized.before] swaps it for [Romanized.after]. */
    val romanized = MutableStateFlow<Romanized?>(null)

    /** Bumped when the lyrics extensions changed and the cache was dropped: an open lyrics view reads its song again. */
    val sourcesTick = MutableStateFlow(0L)

    /** What [track] can show while its lyrics are still looked for, or null. */
    fun earlyFor(track: Track): Lyrics? = LyricsResolver.earlyFor(track)

    fun cached(track: Track): Lyrics? = LyricsDiskCache.cached(track.key)

    /** Whether [track]'s lyrics were found with every source's answer: nothing better is to come. */
    fun settled(track: Track): Boolean = LyricsDiskCache.settled(track.key)

    fun prefetch(track: Track, then: Track? = null) {
        if (!LyricsDiskCache.wanted(track)) {
            LyricsResolver.after.remove(track.key)
            then?.let { prefetch(it) }
            return
        }
        if (then != null) LyricsResolver.after[track.key] = then
        if (inFlight.containsKey(track.key)) return
        LyricsResolver.scope.launch {
            apiCatching { fetch(track) }
            LyricsResolver.after.remove(track.key)?.let { prefetch(it) }
        }
    }

    fun forget(track: Track) {
        LyricsDiskCache.remove(track.key)
        LyricsResolver.health.forgetTrack(track.key)
        LyricsResolver.scope.launch { LyricsDiskCache.dropDisk(track.key) }
    }

    /** A setting changed what is looked for: every song is read again when next shown. */
    fun forgetAll() {
        LyricsDiskCache.clearMemory()
        LyricsResolver.health.forgetAll()
        LyricsResolver.scope.launch { LyricsDiskCache.clearDisk() }
    }

    /**
     * The lyrics extensions changed (one installed, turned on or off, updated, removed): the songs
     * not found are asked again, and, but for [keepFound] (the ones on at launch just loaded), the
     * lyrics found too, from memory and storage, so the new set of sources answers. Off the main thread.
     */
    fun sourcesChanged(keepFound: Boolean) {
        if (keepFound) {
            LyricsDiskCache.dropIncompleteMemory()
        } else {
            LyricsDiskCache.clearMemory()
            LyricsDiskCache.clearDisk()
        }
        LyricsResolver.health.forgetAll()
        sourcesTick.value++
    }

    /** What is already here for [track], from memory or storage, whole: asks no one. */
    fun known(track: Track): Lyrics? = LyricsDiskCache.known(track)

    suspend fun fetch(track: Track): Lyrics? {
        when (val c = LyricsDiskCache.get(track.key)) {
            is LyricsCacheEntry.Full -> return c.lyrics
            is LyricsCacheEntry.Partial -> if (System.currentTimeMillis() - c.at < LYRICS_MISS_RETRY_MS) return c.lyrics
            is LyricsCacheEntry.Miss -> {
                LyricsDiskCache.readKept(track)?.let { return it }
                if (LyricsResolver.online() && System.currentTimeMillis() - c.at < c.retryMs) return null
            }
            null -> Unit
        }
        // One request per track even when the card and the full screen ask together.
        val job = synchronized(inFlight) {
            inFlight[track.key] ?: LyricsResolver.scope.async(start = CoroutineStart.LAZY) {
                // Read on an earlier run: from storage, not asked for again. A downloaded song's own
                // (see [keepForOffline]) when there is no connection, or when nothing else had any.
                (LyricsDiskCache.readDisk(track.key)?.also { LyricsDiskCache.putFull(track.key, it) }
                    ?: LyricsDiskCache.readKept(track)
                    ?: MediaLibraryLyrics.readSidecar(track)?.also { LyricsDiskCache.putPartial(track.key, it) }
                    ?: if (NetworkStatus.awaitOnline()) try {
                        NetworkStatus.read { LyricsResolver.resolve(track) }
                    } catch (_: NoInternetConnection) {
                        null
                    } else null)
                    ?.also {
                        MediaLibraryLyrics.saveSidecarIfMissing(track, it)
                        if (LyricsResolver.online()) LyricsResolver.romanizeLater(track, it)
                    }
            }.also { created ->
                inFlight[track.key] = created
                created.invokeOnCompletion {
                    inFlight.remove(track.key, created)
                    LyricsResolver.after.remove(track.key)?.let { prefetch(it) }
                }
                created.start()
            }
        }
        // A cancelled card only stops waiting; the shared request owns cleanup.
        return job.await()
    }

    /** The providers that can be tried for [track], in the user's configured lyrics source order. */
    fun sources(track: Track): List<Source> = LyricsResolver.sources(track)

    /** The [Source.id] the shown [lyrics] came from, or null when it cannot tell (an extension's own provider name). */
    fun sourceOf(lyrics: Lyrics): String? = LyricsResolver.sourceOf(lyrics)

    /**
     * The lyrics of [track] from the provider [sourceId] alone ([Source.id]), asked at once (a
     * set-aside provider, a cached "no lyrics" and the cache of the song do not count). What it gives
     * replaces the song's lyrics in memory and storage; null (nothing changes) when it has none.
     */
    suspend fun fetchFrom(track: Track, sourceId: String): Lyrics? = LyricsResolver.fetchFrom(track, sourceId)

    /**
     * A song was just downloaded ("Download lyrics with songs" on): its lyrics are looked up the usual
     * way ([fetch], the lyrics extensions included) and kept with the download, for playing offline.
     */
    fun keepForOffline(track: Track) = LyricsResolver.keepForOffline(track)

    // ── Internal facades preserved for tests, codecs, offline storage, and extensions ──

    internal fun decodeKept(o: JSONObject): Lyrics? = LyricsDiskCache.decode(o)

    internal fun keepable(lyrics: Lyrics): Boolean = LyricsDiskCache.keepable(lyrics)

    internal suspend fun withBacks(to: Lyrics, vararg asked: Deferred<Lyrics?>): Lyrics =
        LyricsResolver.withBacks(to, *asked)

    internal fun builtinOutcome(source: String, outcome: Outcome) =
        LyricsResolver.builtinOutcome(source, outcome)

    internal fun parseYrc(yrc: String): List<LyricLine> = LyricsFormats.parseYrc(yrc)

    internal fun geniusMatch(
        candTitle: String,
        artistNames: String,
        primaryArtist: String,
        title: String,
        artist: String,
    ): Boolean = LyricsFormats.geniusMatch(candTitle, artistNames, primaryArtist, title, artist)

    internal fun withoutGeniusHeader(part: String): String = LyricsFormats.withoutGeniusHeader(part)

    internal fun geniusText(html: String): String? = LyricsFormats.geniusText(html)

    internal fun parseLrclib(o: JSONObject): Lyrics? = LyricsFormats.parseLrclib(o)

    internal fun lyricsPlusLines(o: JSONObject): Lyrics? = LyricsFormats.lyricsPlusLines(o)

    internal fun voiceOf(agent: String?): Int? = LyricsFormats.voiceOf(agent)

    internal fun parseBetterLyricsJson(
        body: String,
        newParser: () -> XmlPullParser = { Xml.newPullParser() },
    ): Lyrics? = LyricsFormats.parseBetterLyricsJson(body, newParser)

    internal fun parseTtml(
        xml: String,
        newParser: () -> XmlPullParser = { Xml.newPullParser() },
    ): Lyrics? = LyricsFormats.parseTtml(xml, newParser)

    internal fun sameSong(
        candTitle: String,
        candArtist: String,
        candDurationMs: Long,
        title: String,
        artist: String,
        durationMs: Long,
    ): Boolean = LyricsFormats.sameSong(candTitle, candArtist, candDurationMs, title, artist, durationMs)

    internal fun parseKugou(content: String): Lyrics? = LyricsFormats.parseKugou(content)

    internal fun cleanTitle(title: String): String = LyricsFormats.cleanTitle(title)

    internal fun matchKey(s: String): String = LyricsFormats.matchKey(s)

    internal fun isPlausibleMatch(
        candTitle: String,
        candArtist: String,
        candDurationSec: Int,
        title: String,
        artist: String,
        durationSec: Int,
    ): Boolean = LyricsFormats.isPlausibleMatch(candTitle, candArtist, candDurationSec, title, artist, durationSec)

    @JvmName("parseLrc")
    internal fun parseLrc(lrc: String): List<LyricLine> = LyricsFormats.parseLrc(lrc)

    internal val http: OkHttpClient by lazy {
        // Built-in lyrics honor the same user-granted VPN/local access as extension sources.
        // The shared DNS, socket and pooled-route checks also enforce permission withdrawal.
        SafeNet.client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(DataSaver.interceptor)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }
}
