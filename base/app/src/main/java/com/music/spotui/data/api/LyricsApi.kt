package com.music.spotui.data.api

import android.util.Log
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.LyricWord
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.entity.LyricsColors
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.io.IOException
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
            com.music.spotui.data.offline.OfflineSongKey.ytmUri(offlineKey) ?:
            listOf(title, artist, album).joinToString(prefix = "metadata:", postfix = ":$durationMs") {
                val value = it.trim().lowercase()
                "${value.length}:$value"
            }
        }
    }

    // Cache by track: re-opening the lyrics (card + full screen ask for the same
    // track) is instant. A miss is cached too, but only for MISS_RETRY_MS — a
    // "not found" is often just a timeout, not a fact.
    private class Miss(val at: Long = System.currentTimeMillis(), val retryMs: Long = MISS_RETRY_MS)
    private const val MISS_RETRY_MS = 120_000L
    // The lyrics found while an extension had still not answered (cut short behind its other calls):
    // shown, not stored, and the song asked again after MISS_RETRY_MS, when it may answer.
    private class Partial(val lyrics: Lyrics, val at: Long = System.currentTimeMillis())
    // Newest MEMORY_MAX tracks only; the older ones are on storage (LyricsDisk) or asked for again.
    private const val MEMORY_MAX = 100
    private val cache: MutableMap<String, Any> = java.util.Collections.synchronizedMap( // Lyrics | Partial | Miss
        object : LinkedHashMap<String, Any>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Any>) = size > MEMORY_MAX
        }
    )
    private val inFlight = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<Lyrics?>>()
    private val health = LyricsHealth()
    // Set while one provider is asked by hand ([fetchFrom]): it is asked even when set aside.
    private val bypass = ThreadLocal<Boolean>()
    private val scope =
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    /** Set by the settings: also ask NetEase and Genius when nothing better is found. */
    @Volatile var extraSources: Boolean = false

    /**
     * Set by the settings: the user turned the extra sources off by hand. Until then Genius is still
     * asked as the last resort, when no other source (extensions included) has any lyrics.
     */
    @Volatile var extraSourcesOff: Boolean = false

    /** Genius on in the settings ([com.music.spotui.data.preferences.GeniusPref]): off, it is never asked. */
    private val geniusOn get() = com.music.spotui.data.preferences.GeniusPref.on

    /** Set by the settings: lyrics timed word by word first (karaoke), line by line otherwise. */
    @Volatile var wordSync: Boolean = true

    /** How long a word-synced source is waited for before the line-synced ones answer instead. */
    private val WORD_WAIT_MS: Long
        get() = if (app.myspoti.extensions.SafeNet.localAccessAllowed()) 20_000L else 4_000L

    /**
     * The last lyrics shown while better ones are looked for (track key → the app's own lines); read
     * a song's own with [earlyFor]: the next song's prefetch publishes its own a moment later.
     */
    val early = kotlinx.coroutines.flow.MutableStateFlow<Pair<String, Lyrics>?>(null)
    private val earlyByKey = java.util.concurrent.ConcurrentHashMap<String, Lyrics>()

    /** What [track] can show while its lyrics are still looked for, or null. */
    fun earlyFor(track: Track): Lyrics? = earlyByKey[track.key]

    /** Lyrics of song [key] that got romanizations from an extension after they were shown: [before] became [after]. */
    data class Romanized(val key: String, val before: Lyrics, val after: Lyrics)

    /** The last [Romanized]: an open lyrics view still showing [Romanized.before] swaps it for [Romanized.after]. */
    val romanized = kotlinx.coroutines.flow.MutableStateFlow<Romanized?>(null)


    private fun showEarly(track: Track, lyrics: Lyrics) {
        earlyByKey[track.key] = lyrics
        early.value = track.key to lyrics
    }

    fun cached(track: Track): Lyrics? = when (val c = cache[track.key]) {
        is Lyrics -> c
        is Partial -> c.lyrics
        else -> null
    }

    /** Whether [track]'s lyrics were found with every source's answer: nothing better is to come. */
    fun settled(track: Track): Boolean = cache[track.key] is Lyrics

    private fun wanted(track: Track): Boolean {
        if (track.title.isBlank() && track.trackId.isBlank()) return false
        return when (val c = cache[track.key]) {
            is Lyrics -> false
            is Miss -> System.currentTimeMillis() - c.at >= c.retryMs
            is Partial -> System.currentTimeMillis() - c.at >= MISS_RETRY_MS
            else -> true
        }
    }

    private val after = java.util.concurrent.ConcurrentHashMap<String, Track>()
    private val tier2Limiter = kotlinx.coroutines.sync.Semaphore(2)

    fun prefetch(track: Track, then: Track? = null) {
        if (app.myspoti.host.android.Car.isCar(com.music.spotui.di.Graph.app)) return // a car shows no lyrics
        if (!wanted(track)) { after.remove(track.key); then?.let { prefetch(it) }; return }
        if (then != null) after[track.key] = then
        if (inFlight.containsKey(track.key)) return
        scope.launch { runCatching { fetch(track) }; after.remove(track.key)?.let { prefetch(it) } }
    }

    fun forget(track: Track) { cache.remove(track.key); health.forgetTrack(track.key); scope.launch { LyricsDisk.drop(track.key) } }

    /** A setting changed what is looked for: every song is read again when next shown. */
    fun forgetAll() { cache.clear(); health.forgetAll(); scope.launch { LyricsDisk.clear() } }

    /** Bumped when the lyrics extensions changed and the cache was dropped: an open lyrics view reads its song again. */
    val sourcesTick = kotlinx.coroutines.flow.MutableStateFlow(0L)

    /**
     * The lyrics extensions changed (one installed, turned on or off, updated, removed): the songs
     * not found are asked again, and, but for [keepFound] (the ones on at launch just loaded), the
     * lyrics found too, from memory and storage, so the new set of sources answers. Off the main thread.
     */
    fun sourcesChanged(keepFound: Boolean) {
        if (keepFound) synchronized(cache) { cache.values.removeAll { it is Miss || it is Partial } }
        else { cache.clear(); LyricsDisk.clear() }
        health.forgetAll()
        sourcesTick.value++
    }

    /** What is already here for [track], from memory or storage, whole: asks no one. */
    fun known(track: Track): Lyrics? {
        val found = when (val c = cache[track.key]) {
            is Lyrics -> c
            is Partial -> null
            is Miss -> null
            else -> LyricsDisk.read(track.key)
        }
        return found?.takeIf { it.synced && it.uncapped && !it.isEmpty }
    }

    suspend fun fetch(track: Track): Lyrics? {
        when (val c = cache[track.key]) {
            is Lyrics -> return c
            is Partial -> if (System.currentTimeMillis() - c.at < MISS_RETRY_MS) return c.lyrics
            is Miss -> {
                kept(track)?.let { return it }
                if (online() && System.currentTimeMillis() - c.at < c.retryMs) return null
            }
        }
        // One request per track even when the card and the full screen ask together.
        val job = synchronized(inFlight) {
            inFlight[track.key] ?: scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                // Read on an earlier run: from storage, not asked for again. A downloaded song's own
                // (see [keepForOffline]) when there is no connection, or when nothing else had any.
                (LyricsDisk.read(track.key)?.also { cache[track.key] = it }
                    ?: kept(track)
                    ?: com.music.spotui.data.local.MediaLibraryLyrics.readSidecar(track)?.also { cache[track.key] = Partial(it) }
                    ?: if (com.music.spotui.data.NetworkStatus.awaitOnline()) try {
                        com.music.spotui.data.NetworkStatus.read { resolve(track) }
                    } catch (_: com.music.spotui.data.NoInternetConnection) { null } else null)
                    ?.also {
                        com.music.spotui.data.local.MediaLibraryLyrics.saveSidecarIfMissing(track, it)
                        if (online()) romanizeLater(track, it)
                    }
            }.also { created ->
                inFlight[track.key] = created
                created.invokeOnCompletion {
                    inFlight.remove(track.key, created)
                    after.remove(track.key)?.let { prefetch(it) }
                }
                created.start()
            }
        }
        // A cancelled card only stops waiting; the shared request owns cleanup.
        return job.await()
    }

    /**
     * A provider that can be asked for a song by hand ("Try another source"). [id] goes to
     * [fetchFrom]; [name] is shown as it is (a brand, not translated); [words]: it can time the
     * words; [setAside]: why it is not asked by itself for now (a run of failures), null when it is.
     */
    data class Source(val id: String, val name: String, val words: Boolean = false, val setAside: String? = null)

    private fun allSetAside(vararg ids: String): String? = ids.map { health.reason(it) }.takeIf { r -> r.all { it != null } }?.first()

    private val WORD_SOURCES = setOf("amll", "betterlyrics", "lyricsplus", "lrcred", "netease", "kugou")

    /** The providers that can be tried for [track], in the user's configured lyrics source order. */
    fun sources(track: Track): List<Source> {
        val order = LyricsOrder.current()
        val list = buildList {
            if (track.trackId.isNotBlank()) add(Source("spotify", "Spotify", words = true))
            if (track.trackId.isNotBlank()) add(Source("amll", "AMLL TTML DB", true, allSetAside("amll")))
            add(Source("betterlyrics", "BetterLyrics", true, allSetAside("betterlyrics")))
            add(Source("lyricsplus", "LyricsPlus", true, allSetAside("lyricsplus")))
            add(Source("lrcred", "lrc.red", true, allSetAside("lrcred")))
            add(Source("kugou", "Kugou", true, allSetAside("kugou")))
            add(Source("lrclib", "LRCLIB", false, allSetAside("lrclib")))
            add(Source("netease", "NetEase", true, allSetAside("netease")))
            if (geniusOn) add(Source("genius", "Genius", false, allSetAside("genius")))
            removeAll { !com.music.spotui.extensions.BuiltinExtensions.enabled(it.id) }
            runCatching { com.music.spotui.extensions.Extensions.lyricsSources() }.getOrDefault(emptyList())
                .forEach { (id, name) -> add(Source("ext:$id", name)) }
        }
        return LyricsOrder.sortByOrder(list, order) { it.id }
    }

    /** The [Source.id] the shown [lyrics] came from, or null when it cannot tell (an extension's own provider name). */
    fun sourceOf(lyrics: Lyrics): String? {
        val p = lyrics.provider.orEmpty().lowercase()
        return when {
            "amll" in p -> "amll"
            "betterlyrics" in p -> "betterlyrics"
            "lyricsplus" in p -> "lyricsplus"
            "lrc.red" in p -> "lrcred"
            "kugou" in p -> "kugou"
            "lrclib" in p -> "lrclib"
            "netease" in p -> "netease"
            "genius" in p -> "genius"
            lyrics.colors != null -> "spotify"
            else -> null
        }
    }

    /**
     * The lyrics of [track] from the provider [sourceId] alone ([Source.id]), asked at once (a
     * set-aside provider, a cached "no lyrics" and the cache of the song do not count). What it gives
     * replaces the song's lyrics in memory and storage; null (nothing changes) when it has none.
     */
    suspend fun fetchFrom(track: Track, sourceId: String): Lyrics? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        if (!com.music.spotui.data.NetworkStatus.awaitOnline()) return@withContext kept(track) ?: cached(track)
        val asked = track.title.trim()
        val title = cleanTitle(track.title)
        val artist = track.artist.substringBefore(",").trim()
        val durationMs = track.durationMs
        val durationSec = (durationMs / 1000).toInt()
        fun <T> byHand(block: () -> T): T { bypass.set(true); try { return block() } finally { bypass.remove() } }
        val spotify = if (sourceId in WORD_SOURCES) runCatching { fromSpotify(track) }.getOrNull() else null
        val found = try {
            when {
                sourceId == "spotify" -> fromSpotify(track)
                sourceId.startsWith("ext:") -> com.music.spotui.extensions.Extensions.lyricsFromExtension(
                    sourceId.removePrefix("ext:"), track.trackId, track.title, track.artist, track.album, durationMs, track.coverUrl)
                sourceId == "amll" -> byHand { fromAmll(track.trackId) }
                sourceId == "betterlyrics" -> byHand { fromBetterLyrics(asked, artist, durationMs) }
                sourceId == "lyricsplus" -> byHand { fromLyricsPlus(asked, title, artist, durationMs) }
                sourceId == "lrcred" -> byHand { fromLrcRed(asked, title, artist, durationMs) }
                sourceId == "kugou" -> byHand { fromKugou(title, artist, durationMs) }
                sourceId == "lrclib" -> byHand {
                    lrclibGet(title, artist, track.album, durationSec)
                        ?: lrclibSearch(true, title, artist, durationSec)
                        ?: lrclibSearch(false, title, artist, durationSec)
                }
                sourceId == "netease" -> byHand { fromNetEaseWords(title, artist, durationMs) ?: fromNetEase(title, artist, durationSec) }
                sourceId == "genius" -> byHand { fromGenius(title, artist) }
                else -> null
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Log.d("LyricsApi", "$sourceId by hand: ${e.javaClass.simpleName}"); null }
        val lyrics = found?.takeIf { !it.isEmpty } ?: return@withContext null
        // Words from another recording follow Spotify's own timing when that can be checked, and keep its colours.
        val chosen = if (lyrics.wordSynced && spotify != null) (alignTo(lyrics, spotify) ?: lyrics).copy(colors = spotify.colors) else lyrics
        cache[track.key] = chosen
        LyricsDisk.write(track.key, chosen)
        Log.d("LyricsApi", "${track.title}: ${chosen.lines.size} lines from ${chosen.provider} (chosen: $sourceId)")
        romanizeLater(track, chosen)
        chosen
    }

    /**
     * Asks the romanizing extensions, off the caller's path, for the lines of [lyrics] (just found
     * or read from storage) that their source left in another script than Latin without a
     * romanization: the lyrics show at once and the romanizations follow ([romanized]). They are
     * kept, in memory and storage, only while [lyrics] are still the song's.
     */
    private fun romanizeLater(track: Track, lyrics: Lyrics) {
        val wanted = LyricsRomanize.wanted(lyrics)
        if (wanted.isEmpty() || !runCatching { com.music.spotui.extensions.Extensions.hasRomanizer() }.getOrDefault(false)) return
        scope.launch {
            val found = runCatching {
                com.music.spotui.extensions.Extensions.romanizeFor(
                    track.trackId, track.title, track.artist, track.album, track.durationMs, track.coverUrl, lyrics.language, wanted)
            }.getOrDefault(emptyMap())
            val updated = LyricsRomanize.apply(lyrics, found)
            if (updated === lyrics) return@launch
            // Another source picked or the song forgotten meanwhile: these were for lyrics no longer shown.
            if (!cache.replace(track.key, lyrics, updated)) return@launch
            LyricsDisk.write(track.key, updated)
            romanized.value = Romanized(track.key, lyrics, updated)
        }
    }

    private suspend fun resolve(track: Track): Lyrics? = try { coroutineScope {
        val lostBefore = health.lostCount()
        // Extensions that provide lyrics are asked at the same time as the app's own sources
        // (each within its time limit); the better answer is kept (LyricsMerge), Spotify's own
        // complete lyrics first at the same level. Only when those have backing vocals too are
        // the extensions not waited for. A failure: they did not answer in time (null: none had lyrics).
        val ext = if (extensionsAsked()) async {
            runCatching {
                com.music.spotui.extensions.Extensions.lyricsFor(track.trackId, track.title, track.artist, track.album, track.durationMs, track.coverUrl)
            }
        } else null
        val own = if (wordSync) wordFirst(track) else fromSpotify(track) ?: lineFallbacks(track)
        val answer = when {
            ext == null -> null
            own != null && com.music.spotui.extensions.LyricsMerge.level(own) == 3 && com.music.spotui.extensions.LyricsMerge.isSpotifyComplete(own) &&
                LyricsExtras.hasBacks(own) -> { ext.cancel(); null }
            else -> {
                // An extension's time counts from when its call runs, which can be a while behind its
                // other calls: the app's own lines are shown meanwhile (reported: lyrics only after a refresh).
                own?.let { showEarly(track, it) }
                ext.await()
            }
        }
        var result = com.music.spotui.extensions.LyricsMerge.choose(own, answer?.getOrNull())
        // Nothing anywhere: Genius's plain text, unless the user turned the extra sources off.
        if (result == null && !extraSources && !extraSourcesOff && geniusOn)
            result = asking("genius", track) { fromGenius(cleanTitle(track.title), track.artist.substringBefore(",").trim()) }
        val pending = answer?.isFailure == true
        cache[track.key] = when {
            result == null -> Miss(retryMs = if (health.lostCount() > lostBefore) LyricsHealth.NETWORK_RETRY_MS else MISS_RETRY_MS)
            pending -> Partial(result)
            else -> result
        }
        result?.let {
            // A slow extension must not prevent usable complete lines from surviving a restart.
            LyricsDisk.write(track.key, it)
            keepIfDownloaded(track, it)
        }
        Log.d("LyricsApi", "${track.title}: ${result?.let { "${it.lines.size} lines from ${it.provider}, synced=${it.synced}, words=${it.wordSynced}" } ?: "none"}" +
            if (pending) " (the extensions did not answer in time)" else "")
        result
    } } finally {
        earlyByKey.remove(track.key)
    }

    /**
     * The lyrics of the last [MAX_FILES] tracks, one file each in private storage, so a song heard
     * before is not looked up again after a restart. Complete plain or synced lyrics are kept
     * for [MAX_AGE_MS]; a Free account preview is never persisted.
     * The oldest file by last use goes first. Every call copes with there being no app (unit tests).
     */
    private object LyricsDisk {
        private const val MAX_FILES = 300
        private const val MAX_AGE_MS = 14 * 24 * 3_600_000L
        private val dir: java.io.File? by lazy {
            runCatching {
                val files = com.music.spotui.di.Graph.app.filesDir
                // lyrics_cache1 kept word timings moved by a wrong pairing (God's Plan off by 74 s): dropped once.
                java.io.File(files, "lyrics_cache1").takeIf { it.exists() }?.deleteRecursively()
                java.io.File(files, "lyrics_cache2").also { it.mkdirs() }
            }.getOrNull()
        }
        private var writes = 0

        private fun file(key: String): java.io.File? {
            val sha = java.security.MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
            return dir?.let { java.io.File(it, sha.joinToString("") { b -> "%02x".format(b) } + ".json") }
        }

        fun read(key: String): Lyrics? = runCatching {
            val f = file(key)?.takeIf { it.exists() } ?: return null
            val o = JSONObject(f.readText())
            if (o.getString("key") != key) return null
            if (System.currentTimeMillis() - o.getLong("at") > MAX_AGE_MS) { f.delete(); return null }
            f.setLastModified(System.currentTimeMillis()) // used just now: it stays
            decode(o)
        }.onFailure { Log.w("LyricsApi", "unreadable lyrics file: ${it.javaClass.simpleName}") }.getOrNull()

        fun write(key: String, lyrics: Lyrics) {
            if (!keepable(lyrics)) return
            runCatching {
                val f = file(key) ?: return
                val o = encode(lyrics).put("key", key).put("at", System.currentTimeMillis())
                com.music.spotui.data.writeTextSafely(f, o.toString(), sync = false)
                if (++writes % 20 == 0) prune()
            }.onFailure { Log.w("LyricsApi", "could not keep lyrics: ${it.javaClass.simpleName}") }
        }

        fun drop(key: String) { runCatching { file(key)?.delete() } }

        fun clear() { runCatching { dir?.listFiles()?.forEach { it.delete() } } }

        private fun prune() {
            dir?.listFiles { f -> f.name.endsWith(".json") }
                ?.sortedByDescending { it.lastModified() }?.drop(MAX_FILES)?.forEach { it.delete() }
        }

        fun encode(l: Lyrics) = JSONObject()
            .put("synced", l.synced).put("language", l.language).put("provider", l.provider)
            .put("trl", l.translationLanguage)
            .put("colors", l.colors?.let { JSONArray(listOf(it.background, it.text, it.highlight)) })
            .put("lines", JSONArray().also { arr ->
                l.lines.forEach { line ->
                    arr.put(JSONObject().put("t", line.timeMs).put("x", line.text).also { lo ->
                        line.words?.let { ws -> lo.put("w", wordsJson(ws)) }
                        line.translation?.let { lo.put("tr", it) }
                        line.romanization?.let { lo.put("ro", it) }
                        line.voice?.let { lo.put("v", it) }
                        line.background?.let { lo.put("bg", it) }
                        line.backgroundWords?.let { lo.put("bw", wordsJson(it)) }
                    })
                }
            })

        private fun wordsJson(ws: List<LyricWord>) = JSONArray().also { wa -> ws.forEach { w -> wa.put(JSONArray(listOf(w.startMs, w.endMs, w.text))) } }

        private fun wordsOf(wa: JSONArray?) = wa?.let { List(it.length()) { j -> it.getJSONArray(j).let { w -> LyricWord(w.getLong(0), w.getLong(1), w.getString(2)) } } }

        // Entries written before translations, voices and backing vocals existed lack their keys: they read as none.
        fun decode(o: JSONObject): Lyrics {
            val colors = o.optJSONArray("colors")?.let { LyricsColors(it.getInt(0), it.getInt(1), it.getInt(2)) }
            val lines = o.getJSONArray("lines").let { arr ->
                List(arr.length()) { i ->
                    val lo = arr.getJSONObject(i)
                    LyricLine(lo.getLong("t"), lo.getString("x"), wordsOf(lo.optJSONArray("w")),
                        translation = lo.optString("tr").ifEmpty { null }, romanization = lo.optString("ro").ifEmpty { null },
                        voice = if (lo.has("v")) lo.optInt("v") else null, background = lo.optString("bg").ifEmpty { null },
                        backgroundWords = wordsOf(lo.optJSONArray("bw")))
                }
            }
            return Lyrics(lines, o.getBoolean("synced"), o.optString("language").takeIf { it.isNotEmpty() && it != "null" },
                o.optString("provider").takeIf { it.isNotEmpty() && it != "null" }, colors,
                translationLanguage = o.optString("trl").takeIf { it.isNotEmpty() && it != "null" })
        }
    }

    /**
     * The lyrics kept with a downloaded song (OfflineStore.lyricsFile), for as long as the song is:
     * read when there is no connection or no source had any, and written again when found anew.
     * Shown as a [Partial]: the song is looked up again a while later, when there may be a connection.
     */
    internal fun decodeKept(o: JSONObject): Lyrics? = LyricsDisk.decode(o)

    private fun kept(track: Track): Lyrics? = runCatching {
        val f = com.music.spotui.data.offline.OfflineStore.lyricsFile(track.offlineKey)?.takeIf { it.isFile } ?: return null
        LyricsDisk.decode(JSONObject(f.readText()))
    }.getOrNull()?.takeUnless { it.isEmpty }?.also {
        cache[track.key] = Partial(it)
        Log.d("LyricsApi", "${track.title}: ${it.lines.size} lines kept with the download")
    }

    /** What can be kept with a download: lyrics with lines, not a Free account's cut-short preview. */
    internal fun keepable(lyrics: Lyrics): Boolean = !lyrics.isEmpty && lyrics.uncapped

    private fun keep(track: Track, lyrics: Lyrics) {
        if (!keepable(lyrics)) return
        runCatching {
            val f = com.music.spotui.data.offline.OfflineStore.lyricsFile(track.offlineKey) ?: return
            f.parentFile?.mkdirs()
            com.music.spotui.data.writeTextSafely(f, LyricsDisk.encode(lyrics).toString(), sync = false)
        }.onFailure { Log.w("LyricsApi", "could not keep lyrics with the download: ${it.javaClass.simpleName}") }
        com.music.spotui.data.local.MediaLibraryLyrics.saveSidecarIfMissing(track, lyrics)
    }

    /** Lyrics found for a downloaded song replace the ones kept with it (the setting on). */
    private fun keepIfDownloaded(track: Track, lyrics: Lyrics) {
        if (!runCatching { com.music.spotui.data.preferences.LyricsOfflinePref.on &&
                com.music.spotui.data.offline.OfflineStore.isDownloaded(track.offlineKey) }.getOrDefault(false)) return
        keep(track, lyrics)
    }

    // Downloads ask for their lyrics one song at a time, behind what is shown: an extension answers one call at a time.
    private val keeping = kotlinx.coroutines.sync.Mutex()

    /**
     * A song was just downloaded ("Download lyrics with songs" on): its lyrics are looked up the usual
     * way ([fetch], the lyrics extensions included) and kept with the download, for playing offline.
     */
    fun keepForOffline(track: Track) {
        if (track.offlineKey.isBlank()) return
        scope.launch {
            keeping.lock()
            try {
                val lyrics = runCatching { fetch(track) }.getOrNull() ?: return@launch
                keep(track, lyrics)
            } finally { keeping.unlock() }
        }
    }

    private fun online(): Boolean =
        runCatching { com.music.spotui.data.offline.OfflineStore.isOnline(com.music.spotui.di.Graph.app) }.getOrDefault(true)

    /** Whether lyrics extensions are installed and running (false in unit tests: no app). */
    private fun extensionsAsked(): Boolean = runCatching { com.music.spotui.extensions.Extensions.hasLyrics() }.getOrDefault(false)

    /**
     * [block] (blocking requests) waited for [ms] at most: a request going on past it is left to end
     * on its own, its answer unused. A time limit around the request itself never cut it (nothing
     * in it suspends), so a slow source held the lines of the next ones for up to 20 s.
     */
    private suspend fun <T> within(ms: Long, block: () -> T?): T? =
        kotlinx.coroutines.withTimeoutOrNull(ms) { scope.async { block() }.await() }

    /**
     * [to] with the backing vocals (and the singers) of the first of [asked] that has them, put on
     * the same lines, when [to] has none: Spotify never times them apart, LyricsPlus and lrc.red
     * (Apple Music's) do, and they are asked anyway.
     */
    internal suspend fun withBacks(to: Lyrics, vararg asked: kotlinx.coroutines.Deferred<Lyrics?>): Lyrics {
        var enriched = to
        for (source in asked) {
            enriched = LyricsExtras.carry(enriched, source.await())
        }
        return enriched
    }

    /**
     * "Word by word" (the setting): the sources with each word's time come first — Spotify's own
     * when it has them, then LyricsPlus, lrc.red and Kugou, asked together; the line-synced
     * chain after them. Spotify's colours are kept whoever gives the words.
     */
    private suspend fun wordFirst(track: Track): Lyrics? = coroutineScope {
        val order = LyricsOrder.current()
        val asked = track.title.trim()
        val title = cleanTitle(track.title)
        val artist = track.artist.substringBefore(",").trim()
        val durationMs = track.durationMs

        val spotify = async { fromSpotify(track) }
        val amll = if (track.trackId.isNotBlank()) {
            async { within(WORD_WAIT_MS) { asking("amll", track) { fromAmll(track.trackId) } } }
        } else null
        val sp = spotify.await()
        if (sp != null) showEarly(track, sp)
        val lines = if (sp == null) async {
            lineFallbacks(track)?.also { showEarly(track, it) }
        } else null
        val spUncappedWords = sp != null && sp.wordSynced && sp.uncapped
        if (spUncappedWords && LyricsOrder.spotifyWinsWordEarly(order)) {
            if (LyricsExtras.hasBacks(sp) || amll == null) {
                amll?.cancel()
                return@coroutineScope sp
            }
            return@coroutineScope withBacks(sp, amll)
        }
        val amllWords = amll?.await()?.takeIf { it.wordSynced }
        if (amllWords != null && LyricsOrder.amllWinsWordEarly(order, spUncappedWords)) {
            val aligned = alignTo(amllWords, sp)?.copy(colors = sp?.colors)
            if (aligned != null) return@coroutineScope aligned
        }
        val better = async { tier2Limiter.acquire(); try { within(WORD_WAIT_MS) { asking("betterlyrics", track) { fromBetterLyrics(asked, artist, durationMs) } } } finally { tier2Limiter.release() } }
        val plus = async { tier2Limiter.acquire(); try { within(WORD_WAIT_MS) { asking("lyricsplus", track) { fromLyricsPlus(asked, title, artist, durationMs) } } } finally { tier2Limiter.release() } }
        val red = async { tier2Limiter.acquire(); try { within(WORD_WAIT_MS) { asking("lrcred", track) { fromLrcRed(asked, title, artist, durationMs) } } } finally { tier2Limiter.release() } }
        val kugou = async { tier2Limiter.acquire(); try { within(WORD_WAIT_MS) { asking("kugou", track) { fromKugou(title, artist, durationMs) } } } finally { tier2Limiter.release() } }
        val netease = async { tier2Limiter.acquire(); try { within(WORD_WAIT_MS) { asking("netease", track) { fromNetEaseWords(title, artist, durationMs) } } } finally { tier2Limiter.release() } }

        val candidates = listOf(
            "spotify" to sp?.takeIf { it.wordSynced && it.uncapped },
            "amll" to amllWords,
            "betterlyrics" to better.await()?.takeIf { it.wordSynced },
            "lyricsplus" to plus.await()?.takeIf { it.wordSynced },
            "lrcred" to red.await()?.takeIf { it.wordSynced },
            "netease" to netease.await()?.takeIf { it.wordSynced },
            "kugou" to kugou.await()?.takeIf { it.wordSynced },
        )
        val winner = LyricsOrder.pickPreferred(candidates, order)
        when {
            winner != null && winner.first == "spotify" -> withBacks(winner.second, better, plus, red)
            winner != null -> alignTo(winner.second, sp)?.copy(colors = sp?.colors)?.let { withBacks(it, better, plus, red) } ?: sp
            sp != null && LyricsOrder.preferSpotifyOverLrclib(order) -> sp
            else -> lines?.await() ?: sp
        }
    }

    /**
     * Word timings come from another recording's catalogue (Apple Music, Kugou): its intro can be
     * a little longer or shorter than Spotify's (reported: "mal synchro"). When Spotify times the
     * same lines, the words are moved by the usual gap between the two (the median of the lines
     * found in both, in order), so they follow Spotify's own audio.
     *
     * Only lines that appear once on each side are paired: a chorus sung five times paired its
     * first copy with a later one (God's Plan was moved by 74 s on three such lines). The gaps
     * must agree and stay within an intro's length; otherwise the words are not trusted (null)
     * and Spotify's own lines are shown.
     */
    private fun alignTo(words: Lyrics, spotify: Lyrics?): Lyrics? {
        if (spotify == null || !spotify.synced) return words
        fun uniqueKeys(lines: List<com.music.spotui.data.entity.LyricLine>) =
            lines.map { matchKey(it.text) }.filter { it.length >= 6 }.groupingBy { it }.eachCount().filterValues { it == 1 }.keys
        val theirs = spotify.lines.filter { it.timeMs > 0 && matchKey(it.text).length >= 6 }
        val shared = uniqueKeys(theirs) intersect uniqueKeys(words.lines)
        val theirAt = theirs.associateBy { matchKey(it.text) }
        val gaps = words.lines.mapNotNull { l -> theirAt[matchKey(l.text)]?.takeIf { matchKey(l.text) in shared }?.let { it.timeMs - l.timeMs } }
        if (gaps.size < 3) {
            if (gaps.isEmpty()) return words
            Log.d("LyricsApi", "${words.provider}: only ${gaps.size} lines to compare with Spotify's timing, Spotify's lines kept")
            return null
        }
        val shift = gaps.sorted()[gaps.size / 2]
        val agreeing = gaps.count { kotlin.math.abs(it - shift) <= ALIGN_TOLERANCE_MS }
        if (agreeing < maxOf(3, (gaps.size * 0.6).toInt()) || kotlin.math.abs(shift) > MAX_ALIGN_SHIFT_MS) {
            Log.d("LyricsApi", "${words.provider}: timing off Spotify's by $shift ms, $agreeing of ${gaps.size} lines agree: Spotify's lines kept")
            return null
        }
        if (kotlin.math.abs(shift) < 60) return words
        Log.d("LyricsApi", "${words.provider}: moved by $shift ms to Spotify's timing ($agreeing of ${gaps.size} lines)")
        return words.copy(lines = words.lines.map { l ->
            l.copy(timeMs = (l.timeMs + shift).coerceAtLeast(0), words = l.words?.map { w ->
                w.copy(startMs = (w.startMs + shift).coerceAtLeast(0), endMs = if (w.endMs > 0) (w.endMs + shift).coerceAtLeast(0) else 0)
            })
        })
    }

    /** How far a paired line may sit from the usual gap and still agree with it. */
    private const val ALIGN_TOLERANCE_MS = 1_500L

    /** The most two recordings' intros are taken to differ by; more is another cut or a wrong pairing. */
    private const val MAX_ALIGN_SHIFT_MS = 20_000L

    /** Nothing from Spotify: LRCLIB, then (opt-in) NetEase and Genius, then Kugou. */
    private suspend fun lineFallbacks(track: Track): Lyrics? = coroutineScope {
            val order = LyricsOrder.current()
            val title = cleanTitle(track.title)
            val artist = track.artist.substringBefore(",").trim()
            val durationSec = (track.durationMs / 1000).toInt()
            val netease = if (LyricsOrder.shouldQueryOptIn("netease", extraSources, order)) async { asking("netease", track) { fromNetEase(title, artist, durationSec) } } else null
            val genius = if (LyricsOrder.shouldQueryOptIn("genius", extraSources, order) && geniusOn) async { asking("genius", track) { fromGenius(title, artist) } } else null
            val lrclib = asking("lrclib", track) {
                val exact = async { lrclibGet(title, artist, track.album, durationSec) }
                val fuzzy = async { lrclibSearch(true, title, artist, durationSec) }
                exact.await() ?: fuzzy.await()
                    ?: lrclibSearch(false, title, artist, durationSec)
            }
            val ne = netease?.await()
            val bestSynced = LyricsOrder.pickPreferred(
                listOf("lrclib" to lrclib?.takeIf { it.synced }, "netease" to ne?.takeIf { it.synced }),
                order,
            )
            when {
                bestSynced != null && bestSynced.first == "lrclib" -> LyricsExtras.carry(bestSynced.second, ne)
                bestSynced != null -> bestSynced.second
                else -> asking("kugou", track) { fromKugou(title, artist, track.durationMs) } ?: lrclib ?: ne ?: genius?.await()
            }
    }

    // ── 1. Spotify color-lyrics ──
    private suspend fun fromSpotify(track: Track): Lyrics? = builtin("spotify", track)

    private fun builtin(source: String, track: Track, mode: String = "default"): Lyrics? {
        if (bypass.get() != true && health.reason(source) != null) return null
        return com.music.spotui.extensions.Extensions.builtinLyrics(source, track, mode)
    }

    internal fun builtinOutcome(source: String, outcome: app.myspoti.extensions.Outcome) {
        when (outcome) {
            app.myspoti.extensions.Outcome.Found, app.myspoti.extensions.Outcome.NotFound -> health.answered(source)
            is app.myspoti.extensions.Outcome.Skipped, is app.myspoti.extensions.Outcome.SignIn -> health.skipped()
            else -> health.failed(source, network = outcome is app.myspoti.extensions.Outcome.Network)
        }
    }

    // ── 4. NetEase Cloud Music (line-synced LRC) ──
    private fun fromNetEase(title: String, artist: String, durationSec: Int): Lyrics? =
        builtin("netease", Track("", title, artist, "", durationSec * 1000L), "line")

    // ── Word by word: AMLL TTML DB (community-made syllable timings, CC0, on GitHub) ──

    /** The song's TTML in the AMLL database, by its Spotify id ([folder] "spotify-lyrics") or its NetEase id ("ncm-lyrics"). */
    private fun fromAmll(id: String, folder: String = "spotify-lyrics"): Lyrics? =
        builtin("amll", Track(id, "", "", "", 0), folder)

    // ── Word by word: NetEase Cloud Music (its YRC, else the AMLL file of the same NetEase song) ──
    private fun fromNetEaseWords(title: String, artist: String, durationMs: Long): Lyrics? =
        builtin("netease", Track("", title, artist, "", durationMs), "word")

    /**
     * NetEase's word-timed lyrics (YRC): a line per row, `[start,length]` in ms then each word as
     * `(start,length,0)text`. Rows of credits are JSON objects (`{"t":…}`) and are left out, as are
     * the "作词 : …" credit lines.
     */
    internal fun parseYrc(yrc: String): List<LyricLine> = yrc.lineSequence().mapNotNull { row ->
        val head = yrcLine.find(row) ?: return@mapNotNull null
        val words = yrcWord.findAll(row, head.range.last + 1).map { m ->
            val start = m.groupValues[1].toLong()
            LyricWord(start, start + m.groupValues[2].toLong(), m.groupValues[3])
        }.filter { it.text.isNotEmpty() }.toList()
        val text = words.joinToString("") { it.text }.replace(spaces, " ").trim()
        if (text.isEmpty() || text.contains(" : ")) null
        else LyricLine(head.groupValues[1].toLong(), text, words)
    }.toList()

    private val yrcLine = Regex("""^\[(\d+),(\d+)]""")
    private val yrcWord = Regex("""\((\d+),(\d+),\d+\)([^(]*)""")

    // ── 5. Genius (plain text from the song page) ──
    private fun fromGenius(title: String, artist: String): Lyrics? =
        if (geniusOn) builtin("genius", Track("", title, artist, "", 0)) else null

    /**
     * A Genius hit is the song: one of its artists is ours and its title is ours, either without
     * what Genius adds in brackets ("Kendrick Lamar (Ft. Rihanna)", "IU (아이유)", a romanized title
     * "夜に駆ける (Yoru Ni Kakeru)") or co-artists ("Stromae & Pomme"). The titles must still be the
     * same ("Hello Again" is not "Hello"): Genius gives no length to tell two songs apart.
     */
    internal fun geniusMatch(candTitle: String, artistNames: String, primaryArtist: String, title: String, artist: String): Boolean {
        val names = artistNames.replace(geniusAside, "")
        val artists = names.split(',', '&', '/') + names + primaryArtist.replace(geniusAside, "")
        if (matchKey(artist).isEmpty() || artists.none { it.isNotBlank() && LyricsMatch.sameArtist(it.trim(), artist) }) return false
        fun bare(t: String) = cleanTitle(t).let { c -> matchKey(c.replace(lastAside, "")).ifEmpty { matchKey(c) } }
        return overlaps(bare(candTitle), bare(title))
    }

    private val geniusAside = Regex("""\s*\([^)]*\)""")
    private val lastAside = Regex("""\s*\([^)]*\)\s*$""")

    private val geniusContainer = Regex("<div[^>]*data-lyrics-container=\"true\"[^>]*>", RegexOption.IGNORE_CASE)
    // Above the lyrics, in the first container: the contributors, the translations and the song's description.
    private val geniusHeader = Regex("<div[^>]*data-exclude-from-selection=\"true\"[^>]*>", RegexOption.IGNORE_CASE)
    // Built once: tidy() runs on every line of a parsed song and every word of a word-synced one.
    private val spaces = Regex("\\s+")

    /** Where the div whose content starts at [from] closes (nested divs balanced), or -1. */
    private fun divEnd(html: String, from: Int): Int {
        var depth = 1
        var i = from
        while (i < html.length) {
            when {
                html.startsWith("<div", i, ignoreCase = true) -> depth++
                html.startsWith("</div", i, ignoreCase = true) -> { depth--; if (depth == 0) return i }
            }
            i++
        }
        return -1
    }

    /** [part] without Genius's header blocks (see [geniusHeader]). */
    internal fun withoutGeniusHeader(part: String): String {
        var out = part
        while (true) {
            val m = geniusHeader.find(out) ?: return out
            val end = divEnd(out, m.range.last + 1).takeIf { it >= 0 } ?: return out
            val close = out.indexOf('>', end).takeIf { it >= 0 } ?: return out
            out = out.removeRange(m.range.first, close + 1)
        }
    }

    /** The lyrics containers of a Genius song page, as plain text (nested divs balanced). */
    internal fun geniusText(html: String): String? {
        val parts = geniusContainer.findAll(html).mapNotNull { m ->
            val start = m.range.last + 1
            divEnd(html, start).takeIf { it >= 0 }?.let { html.substring(start, it) }
        }.toList()
        if (parts.isEmpty()) return null
        return parts.joinToString("\n") { part ->
            androidx.core.text.HtmlCompat.fromHtml(withoutGeniusHeader(part), androidx.core.text.HtmlCompat.FROM_HTML_MODE_LEGACY)
                .toString()
        }.trim().takeIf { it.isNotEmpty() }
    }

    // ── 2. LRCLIB ──
    private fun lrclibGet(title: String, artist: String, album: String, durationSec: Int): Lyrics? =
        builtin("lrclib", Track("", title, artist, album, durationSec * 1000L), "exact")

    private fun lrclibSearch(withArtist: Boolean, title: String, artist: String, durationSec: Int): Lyrics? =
        builtin("lrclib", Track("", title, artist, "", durationSec * 1000L), if (withArtist) "search" else "title")

    internal fun parseLrclib(o: JSONObject): Lyrics? {
        val synced = o.optString("syncedLyrics").takeIf { it.isNotBlank() && !o.isNull("syncedLyrics") }
        if (synced != null) {
            val lines = parseLrc(synced)
            if (lines.isNotEmpty()) return Lyrics(lines, synced = true, provider = "LRCLIB")
        }
        val plain = o.optString("plainLyrics").takeIf { it.isNotBlank() && !o.isNull("plainLyrics") } ?: return null
        return Lyrics(plain.split("\n").map { LyricLine(0L, it) }, synced = false, provider = "LRCLIB")
    }

    // ── Word by word: LyricsPlus (Apple Music's timing, by title / artist / length) ──

    private fun fromLyricsPlus(asked: String, title: String, artist: String, durationMs: Long): Lyrics? =
        builtin("lyricsplus", Track("", asked, artist, "", durationMs))

    /**
     * LyricsPlus's answer as lyrics. A line's backing vocals (`isBackground` syllables) are kept
     * apart from its words, `element.singer` ("v1", "v2") says who sings, and `translation` /
     * `transliteration` (a text, or an object with a `text`) are taken when a line has them.
     */
    internal fun lyricsPlusLines(o: JSONObject): Lyrics? {
        val meta = o.optJSONObject("metadata")
        val arr = o.optJSONArray("lyrics") ?: return null
        var translationLanguage: String? = null
        val lines = ArrayList<LyricLine>()
        for (i in 0 until arr.length()) {
            val l = arr.optJSONObject(i) ?: continue
            val syl = l.optJSONArray("syllabus")
            val all = syl?.let { s -> (0 until s.length()).mapNotNull { j -> s.optJSONObject(j) } }.orEmpty()
            fun word(w: JSONObject): LyricWord { val t = w.optLong("time"); return LyricWord(t, t + w.optLong("duration"), w.optString("text")) }
            var words = all.filterNot { it.optBoolean("isBackground") }.map(::word).takeIf { it.isNotEmpty() }
            var back = all.filter { it.optBoolean("isBackground") }.map(::word).takeIf { it.isNotEmpty() }
            // A line of backing vocals only is a line of its own.
            if (words == null && back != null) { words = back; back = null }
            val text = words?.joinToString("") { it.text }?.trim() ?: l.optString("text").trim()
            if (text.isEmpty()) continue
            val tr = l.opt("translation")
            val translation = textOf(tr)?.takeIf { LyricsMatch.key(it) != LyricsMatch.key(text) }
            if (translation != null && translationLanguage == null) translationLanguage = (tr as? JSONObject)?.optString("lang")?.ifBlank { null }
            val roman = textOf(l.opt("transliteration"))?.takeIf { LyricsMatch.key(it) != LyricsMatch.key(text) }
            lines += LyricLine(l.optLong("time"), text, words, translation, roman,
                voice = voiceOf(l.optJSONObject("element")?.optString("singer")),
                background = back?.joinToString("") { it.text }?.let(::backingText), backgroundWords = back)
        }
        if (lines.isEmpty()) return null
        val source = meta?.optString("source").orEmpty()
        return Lyrics(lines, synced = true, language = meta?.optString("language")?.takeIf { it.isNotBlank() },
            provider = if (source.contains("apple", true)) "Apple Music · LyricsPlus" else "LyricsPlus",
            translationLanguage = translationLanguage.takeIf { lines.any { it.translation != null } })
    }

    /** A string, or the `text` of an object: what a source gives as a translation or a romanization. */
    private fun textOf(v: Any?): String? =
        when (v) { is String -> v; is JSONObject -> v.optString("text"); else -> null }?.trim()?.ifEmpty { null }

    /** "v1" → 1, "v2" → 2; Apple's "v1000" (everyone) → 0; anything else is unknown. */
    internal fun voiceOf(agent: String?): Int? =
        agent?.trim()?.removePrefix("v")?.toIntOrNull()?.takeIf { it >= 0 }?.let { if (it >= 1000) 0 else it }

    /** Backing vocals as plain text: "(Woo-hoo)" → "Woo-hoo". */
    private fun backingText(s: String): String? = s.replace(spaces, " ").trim().removeSurrounding("(", ")").trim().ifEmpty { null }

    internal fun parseBetterLyricsJson(
        body: String,
        newParser: () -> org.xmlpull.v1.XmlPullParser = { android.util.Xml.newPullParser() },
    ): Lyrics? {
        val ttml = runCatching { JSONObject(body).optString("ttml") }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        return parseTtml(ttml, newParser)?.copy(provider = "BetterLyrics")
    }

    private fun fromBetterLyrics(asked: String, artist: String, durationMs: Long): Lyrics? =
        builtin("betterlyrics", Track("", asked, artist, "", durationMs))

    // ── Word by word: lrc.red (Apple Music TTML, found by ISRC) ──
    private fun fromLrcRed(asked: String, title: String, artist: String, durationMs: Long): Lyrics? =
        builtin("lrcred", Track("", asked, artist, "", durationMs))

    /**
     * Apple Music's TTML: a <p> per line (its `ttm:agent` says who sings), a timed <span> per word,
     * backing vocals in a `ttm:role="x-bg"` span (kept apart from the line), and a translation and a
     * romanization either in the head (`translation` / `transliteration`, a `text for="L1"` per line,
     * the line's `*:key`) or inside the line (`x-translation` / `x-roman` spans). [newParser]: a pull
     * parser without namespace processing (tests bring their own).
     */
    internal fun parseTtml(xml: String, newParser: () -> org.xmlpull.v1.XmlPullParser = { android.util.Xml.newPullParser() }): Lyrics? = runCatching {
        val p = newParser()
        p.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(java.io.StringReader(xml))
        fun attr(name: String) = p.getAttributeValue(null, name)
        fun lineKey() = (0 until p.attributeCount).firstOrNull { p.getAttributeName(it).let { n -> n == "key" || n.endsWith(":key") } }?.let { p.getAttributeValue(it) }
        fun tidy(sb: CharSequence) = sb.toString().replace(spaces, " ").trim()
        // Head: only the first translation and the first transliteration, text by line key.
        val headTranslation = HashMap<String, String>(); val headRoman = HashMap<String, String>()
        var translationLanguage: String? = null
        var headKind = 0; var headSeenTr = false; var headSeenRo = false
        var headKey: String? = null; var headText = StringBuilder(); var headSkip = 0
        // Body
        val lines = ArrayList<LyricLine>()
        var lineStart = -1L
        var words: MutableList<LyricWord>? = null
        var plain = StringBuilder()
        var wordStart = -1L; var wordEnd = 0L; var word = StringBuilder()
        var role: String? = null; var roleDepth = 0
        var key: String? = null; var voice: Int? = null
        var bgWords = ArrayList<LyricWord>(); var bgPlain = StringBuilder()
        var bgStart = -1L; var bgEnd = 0L; var bgWord = StringBuilder(); var bgSpan = longArrayOf(-1, 0)
        var inTr = StringBuilder(); var inRo = StringBuilder()
        var inBody = false
        while (true) {
            when (p.next()) {
                org.xmlpull.v1.XmlPullParser.END_DOCUMENT -> break
                org.xmlpull.v1.XmlPullParser.START_TAG -> when {
                    p.name == "body" -> inBody = true
                    !inBody -> when {
                        headKey != null -> if (headSkip > 0) headSkip++ else if (attr("ttm:role")?.startsWith("x-") == true) headSkip = 1
                        p.name == "translation" -> if (!headSeenTr) { headSeenTr = true; headKind = 1; translationLanguage = attr("xml:lang") } else headKind = -1
                        p.name == "transliteration" -> if (!headSeenRo) { headSeenRo = true; headKind = 2 } else headKind = -1
                        p.name == "text" && headKind > 0 -> { headKey = attr("for"); headText = StringBuilder(); headSkip = 0 }
                    }
                    role != null -> {
                        roleDepth++
                        if (role == "x-bg" && p.name == "span" && roleDepth == 2) { bgStart = clock(attr("begin")); bgEnd = clock(attr("end")); bgWord = StringBuilder() }
                    }
                    attr("ttm:role")?.startsWith("x-") == true -> {
                        role = attr("ttm:role"); roleDepth = 1
                        if (role == "x-bg") bgSpan = longArrayOf(clock(attr("begin")), clock(attr("end")))
                        if (role == "x-translation" && translationLanguage == null) translationLanguage = attr("xml:lang")
                    }
                    p.name == "p" -> {
                        lineStart = clock(attr("begin")); words = ArrayList(); plain = StringBuilder()
                        key = lineKey(); voice = voiceOf(attr("ttm:agent"))
                        bgWords = ArrayList(); bgPlain = StringBuilder(); bgStart = -1; inTr = StringBuilder(); inRo = StringBuilder()
                    }
                    p.name == "span" && words != null -> {
                        wordStart = clock(attr("begin")); wordEnd = clock(attr("end")); word = StringBuilder()
                    }
                }
                org.xmlpull.v1.XmlPullParser.TEXT -> {
                    val t = p.text
                    if (!inBody) { if (headKey != null && headSkip == 0) headText.append(t) }
                    else if (words != null) when (role) {
                        null -> {
                            if (wordStart >= 0) word.append(t)
                            // Text between two words (a space): it belongs to the word before it.
                            else if (words!!.isNotEmpty()) words!![words!!.lastIndex] = words!!.last().let { it.copy(text = it.text + t) }
                            plain.append(t)
                        }
                        "x-bg" -> {
                            bgPlain.append(t)
                            if (bgStart >= 0) bgWord.append(t)
                            else if (bgWords.isNotEmpty()) bgWords[bgWords.lastIndex] = bgWords.last().let { it.copy(text = it.text + t) }
                        }
                        "x-translation" -> inTr.append(t)
                        "x-roman" -> inRo.append(t)
                    }
                }
                org.xmlpull.v1.XmlPullParser.END_TAG -> when {
                    !inBody -> when {
                        headKey != null && headSkip > 0 -> headSkip--
                        headKey != null && p.name == "text" -> {
                            val text = tidy(headText).ifEmpty { null }
                            if (text != null) (if (headKind == 1) headTranslation else headRoman)[headKey!!] = text
                            headKey = null
                        }
                        p.name == "translation" || p.name == "transliteration" -> headKind = 0
                    }
                    role != null -> {
                        if (role == "x-bg" && roleDepth == 2 && p.name == "span" && bgStart >= 0) { bgWords.add(LyricWord(bgStart, bgEnd, bgWord.toString())); bgStart = -1 }
                        roleDepth--
                        if (roleDepth == 0) {
                            // One span of backing vocals with no span of words inside: it is the one word.
                            if (role == "x-bg" && bgWords.isEmpty() && bgSpan[0] >= 0 && bgPlain.isNotBlank()) bgWords.add(LyricWord(bgSpan[0], bgSpan[1], bgPlain.toString()))
                            role = null
                        }
                    }
                    p.name == "span" && wordStart >= 0 -> { words?.add(LyricWord(wordStart, wordEnd, word.toString())); wordStart = -1 }
                    p.name == "p" && words != null -> {
                        var text = tidy(plain)
                        var foreground: List<LyricWord>? = words!!.takeIf { it.isNotEmpty() }
                        var back: List<LyricWord>? = bgWords.takeIf { it.isNotEmpty() }
                        var backText = backingText(tidy(bgPlain))
                        // A line of backing vocals only is a line of its own.
                        if (text.isEmpty() && backText != null) { text = backText; foreground = back; back = null; backText = null }
                        if (text.isNotEmpty() && lineStart >= 0) {
                            val tr = tidy(inTr).ifEmpty { null } ?: key?.let(headTranslation::get)
                            val ro = tidy(inRo).ifEmpty { null } ?: key?.let(headRoman::get)
                            lines += LyricLine(lineStart, text, foreground,
                                translation = tr?.takeIf { LyricsMatch.key(it) != LyricsMatch.key(text) },
                                romanization = ro?.takeIf { LyricsMatch.key(it) != LyricsMatch.key(text) },
                                voice = voice, background = backText, backgroundWords = back)
                        }
                        words = null
                    }
                }
            }
        }
        if (lines.isEmpty()) null
        else Lyrics(lines, synced = true, translationLanguage = translationLanguage.takeIf { lines.any { it.translation != null } })
    }.getOrNull()

    /** TTML times: "11.859", "1:02.345" or "00:01:02.345" → ms. */
    private fun clock(v: String?): Long {
        if (v.isNullOrBlank()) return -1
        val parts = v.trim().removeSuffix("s").split(':')
        var ms = 0.0
        for (part in parts) ms = ms * 60 + (part.toDoubleOrNull() ?: return -1)
        return (ms * 1000).toLong()
    }
    private fun parseClock(v: String?): Long = clock(v).coerceAtLeast(0)

    // ── Word by word: Kugou (its own catalogue, strong in Asian music; KRC, encrypted) ──
    private val KRC_KEY = intArrayOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, 206, 210, 110, 105)
    private val krcLine = Regex("""^\[(\d+),(\d+)](.*)$""")
    private val krcWord = Regex("""<(\d+),(\d+),\d+>([^<]*)""")

    private fun fromKugou(title: String, artist: String, durationMs: Long): Lyrics? =
        builtin("kugou", Track("", title, artist, "", durationMs))

    /**
     * The same song for the word-timed sources: one of its artists is ours, the title is ours
     * (asides left out, either may be longer), and the length is within 4 s when both are known.
     */
    internal fun sameSong(candTitle: String, candArtist: String, candDurationMs: Long, title: String, artist: String, durationMs: Long): Boolean {
        if (matchKey(artist).isEmpty() || (candArtist.split(',', '&', '、', '/') + candArtist).none { LyricsMatch.sameArtist(it, artist) }) return false
        val t = matchKey(title); val ct = matchKey(cleanTitle(candTitle))
        if (t.isEmpty() || !(ct == t || ct.startsWith(t) || t.startsWith(ct))) return false
        return durationMs <= 0 || candDurationMs <= 0 || kotlin.math.abs(candDurationMs - durationMs) <= 4_000
    }

    internal fun parseKugou(content: String): Lyrics? {
        val krc = runCatching {
            val raw = android.util.Base64.decode(content, android.util.Base64.DEFAULT)
            if (raw.size <= 4) return null
            val x = ByteArray(raw.size - 4) { i -> (raw[i + 4].toInt() xor KRC_KEY[i % KRC_KEY.size]).toByte() }
            java.util.zip.InflaterInputStream(x.inputStream()).use { readBounded(it, MAX_KRC_BYTES) }.decodeToString()
        }.getOrNull() ?: return null
        val lines = krc.lines().mapNotNull { raw ->
            val m = krcLine.find(raw.trim()) ?: return@mapNotNull null
            val start = m.groupValues[1].toLong()
            val words = krcWord.findAll(m.groupValues[3]).map { w ->
                val s = start + w.groupValues[1].toLong(); LyricWord(s, s + w.groupValues[2].toLong(), w.groupValues[3])
            }.toList()
            val text = words.joinToString("") { it.text }.trim()
            // Kugou opens with credit lines ("作词：…"): not lyrics.
            if (text.isEmpty() || text.contains('：')) null else LyricLine(start, text, words.takeIf { it.isNotEmpty() })
        }
        if (lines.size < 3) return null
        return Lyrics(lines, synced = true, provider = "Kugou")
    }

    // ── Matching ──
    // Strip the noise Spotify puts in titles that other catalogues don't have:
    // "Song - 2011 Remaster", "Song (feat. X)", "Song [Bonus Track]".
    private val featTag = Regex("""\s*[(\[][^)\]]*(feat\.?|ft\.?|with )[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private val bracketTag = Regex("""\s*[(\[][^)\]]*(remaster|remastered|live|version|edit|mono|stereo|deluxe|bonus)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    internal fun cleanTitle(title: String) =
        title.substringBefore(" - ").replace(featTag, "").replace(bracketTag, "").trim()

    // Letters and digits only, accents and case folded away ("Rosalía" is "rosalia").
    internal fun matchKey(s: String) = LyricsMatch.key(s)
    // Exact normalized identity is conservative: ambiguous fallbacks are rejected.
    private fun overlaps(a: String, b: String) = a.isNotEmpty() && a == b

    /**
     * Fallback hits are only used when they are the same song: same artist (accents and the
     * order of its words aside), same title (either may carry extras), and a similar length
     * when both are known.
     */
    internal fun isPlausibleMatch(
        candTitle: String, candArtist: String, candDurationSec: Int,
        title: String, artist: String, durationSec: Int,
    ): Boolean {
        if (!LyricsMatch.sameArtist(candArtist, artist)) return false
        if (!overlaps(matchKey(cleanTitle(candTitle)), matchKey(title))) return false
        return durationSec <= 0 || candDurationSec <= 0 || kotlin.math.abs(candDurationSec - durationSec) <= 3
    }

    // LRC: each line is "[mm:ss.xx] text" (a line may carry multiple timestamps).
    private val lrcTag = Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?]""")
    @JvmName("parseLrc")
    internal fun parseLrc(lrc: String): List<LyricLine> {
        val out = ArrayList<LyricLine>()
        for (raw in lrc.split("\n")) {
            val tags = lrcTag.findAll(raw).toList()
            if (tags.isEmpty()) continue
            val text = raw.substring(tags.last().range.last + 1).trim().ifEmpty { "♪" }
            for (m in tags) {
                val frac = m.groupValues[3]
                val ms = when (frac.length) {
                    0 -> 0L
                    1 -> frac.toLong() * 100
                    2 -> frac.toLong() * 10
                    else -> frac.take(3).toLong()
                }
                out.add(LyricLine(m.groupValues[1].toLong() * 60_000 + m.groupValues[2].toLong() * 1_000 + ms, text))
            }
        }
        // Collapse runs of empty (instrumental) lines into one ♪.
        val sorted = out.sortedBy { it.timeMs }
        return sorted.filterIndexed { i, l -> !(l.text == "♪" && i > 0 && sorted[i - 1].text == "♪") }
    }


    private const val MAX_KRC_BYTES = 1024 * 1024

    internal val http: OkHttpClient by lazy {
        // Built-in lyrics honor the same user-granted VPN/local access as extension sources.
        // The shared DNS, socket and pooled-route checks also enforce permission withdrawal.
        app.myspoti.extensions.SafeNet.client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(com.music.spotui.data.DataSaver.interceptor)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    private fun readBounded(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw IOException("Response exceeded $maxBytes bytes")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /**
     * [provider]'s answer for [track]: not asked again for [LyricsHealth.MISSING_MS] after it had
     * no lyrics (a failed or skipped request is not "no lyrics": it is asked again).
     */
    private inline fun asking(provider: String, track: Track, block: () -> Lyrics?): Lyrics? {
        if (health.isMissing(track.key, provider)) return null
        val lostBefore = health.lostCount()
        val found = block()
        if (found == null && health.lostCount() == lostBefore) health.noteMissing(track.key, provider)
        return found
    }
}
