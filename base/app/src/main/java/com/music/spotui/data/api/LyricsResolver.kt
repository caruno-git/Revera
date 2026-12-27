package com.music.spotui.data.api

import android.util.Log
import app.myspoti.extensions.Outcome
import app.myspoti.extensions.SafeNet
import com.music.spotui.data.NetworkStatus
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.GeniusPref
import com.music.spotui.di.Graph
import com.music.spotui.extensions.BuiltinExtensions
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.LyricsMerge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Provider resolution, health tracking, word-first/line-fallback routing, manual provider lookup,
 * backing-vocal enrichment, and background romanization for [LyricsApi].
 */
internal object LyricsResolver {
    private const val TAG = "LyricsApi"

    val health = LyricsHealth()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val earlyByKey = ConcurrentHashMap<String, Lyrics>()
    val after = ConcurrentHashMap<String, LyricsApi.Track>()

    // Set while one provider is asked by hand ([fetchFrom]): it is asked even when set aside.
    private val bypass = ThreadLocal<Boolean>()
    private val tier2Limiter = Semaphore(2)

    // Downloads ask for their lyrics one song at a time, behind what is shown: an extension answers one call at a time.
    private val keeping = Mutex()

    private val wordSources = setOf("amll", "betterlyrics", "lyricsplus", "lrcred", "netease", "kugou")

    /** Genius on in the settings ([GeniusPref]): off, it is never asked. */
    private val geniusOn: Boolean get() = GeniusPref.on

    /** How long a word-synced source is waited for before the line-synced ones answer instead. */
    private val wordWaitMs: Long
        get() = if (SafeNet.localAccessAllowed()) 20_000L else 4_000L

    fun earlyFor(track: LyricsApi.Track): Lyrics? = earlyByKey[track.key]

    fun showEarly(track: LyricsApi.Track, lyrics: Lyrics) {
        earlyByKey[track.key] = lyrics
        LyricsApi.early.value = track.key to lyrics
    }

    fun online(): Boolean = runCatching { OfflineStore.isOnline(Graph.app) }.getOrDefault(true)

    /** Whether lyrics extensions are installed and running (false in unit tests: no app). */
    private fun extensionsAsked(): Boolean = runCatching { Extensions.hasLyrics() }.getOrDefault(false)

    private fun allSetAside(vararg ids: String): String? =
        ids.map { health.reason(it) }.takeIf { r -> r.all { it != null } }?.first()

    /** The providers that can be tried for [track], in the user's configured lyrics source order. */
    fun sources(track: LyricsApi.Track): List<LyricsApi.Source> {
        val order = LyricsOrder.current()
        val list = buildList {
            if (track.trackId.isNotBlank()) add(LyricsApi.Source("spotify", "Spotify", words = true))
            if (track.trackId.isNotBlank()) add(LyricsApi.Source("amll", "AMLL TTML DB", true, allSetAside("amll")))
            add(LyricsApi.Source("betterlyrics", "BetterLyrics", true, allSetAside("betterlyrics")))
            add(LyricsApi.Source("lyricsplus", "LyricsPlus", true, allSetAside("lyricsplus")))
            add(LyricsApi.Source("lrcred", "lrc.red", true, allSetAside("lrcred")))
            add(LyricsApi.Source("kugou", "Kugou", true, allSetAside("kugou")))
            add(LyricsApi.Source("lrclib", "LRCLIB", false, allSetAside("lrclib")))
            add(LyricsApi.Source("netease", "NetEase", true, allSetAside("netease")))
            if (geniusOn) add(LyricsApi.Source("genius", "Genius", false, allSetAside("genius")))
            removeAll { !BuiltinExtensions.enabled(it.id) }
            runCatching { Extensions.lyricsSources() }.getOrDefault(emptyList())
                .forEach { (id, name) -> add(LyricsApi.Source("ext:$id", name)) }
        }
        return LyricsOrder.sortByOrder(list, order) { it.id }
    }

    /** The [LyricsApi.Source.id] the shown [lyrics] came from, or null when it cannot tell (an extension's own provider name). */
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
     * The lyrics of [track] from the provider [sourceId] alone ([LyricsApi.Source.id]), asked at once (a
     * set-aside provider, a cached "no lyrics" and the cache of the song do not count). What it gives
     * replaces the song's lyrics in memory and storage; null (nothing changes) when it has none.
     */
    suspend fun fetchFrom(track: LyricsApi.Track, sourceId: String): Lyrics? = withContext(Dispatchers.IO) {
        if (!NetworkStatus.awaitOnline()) {
            return@withContext LyricsDiskCache.readKept(track) ?: LyricsDiskCache.cached(track.key)
        }
        val asked = track.title.trim()
        val title = LyricsFormats.cleanTitle(track.title)
        val artist = track.artist.substringBefore(",").trim()
        val durationMs = track.durationMs
        val durationSec = (durationMs / 1000).toInt()
        fun <T> byHand(block: () -> T): T {
            bypass.set(true)
            try {
                return block()
            } finally {
                bypass.remove()
            }
        }
        val spotify = if (sourceId in wordSources) apiCatching { fromSpotify(track) }.getOrNull() else null
        val found = try {
            when {
                sourceId == "spotify" -> fromSpotify(track)
                sourceId.startsWith("ext:") -> Extensions.lyricsFromExtension(
                    sourceId.removePrefix("ext:"),
                    track.trackId,
                    track.title,
                    track.artist,
                    track.album,
                    durationMs,
                    track.coverUrl,
                )
                sourceId == "amll" -> byHand { fromAmll(track.trackId) }
                sourceId == "betterlyrics" -> byHand { fromBetterLyrics(asked, artist, durationMs) }
                sourceId == "lyricsplus" -> byHand { fromLyricsPlus(asked, artist, durationMs) }
                sourceId == "lrcred" -> byHand { fromLrcRed(asked, artist, durationMs) }
                sourceId == "kugou" -> byHand { fromKugou(title, artist, durationMs) }
                sourceId == "lrclib" -> byHand {
                    lrclibGet(title, artist, track.album, durationSec)
                        ?: lrclibSearch(true, title, artist, durationSec)
                        ?: lrclibSearch(false, title, artist, durationSec)
                }
                sourceId == "netease" -> byHand {
                    fromNetEaseWords(title, artist, durationMs) ?: fromNetEase(title, artist, durationSec)
                }
                sourceId == "genius" -> byHand { fromGenius(title, artist) }
                else -> null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "$sourceId by hand: ${e.javaClass.simpleName}")
            null
        }
        val lyrics = found?.takeIf { !it.isEmpty } ?: return@withContext null
        // Words from another recording follow Spotify's own timing when that can be checked, and keep its colours.
        val chosen = if (lyrics.wordSynced && spotify != null) {
            (LyricsFormats.alignTo(lyrics, spotify) ?: lyrics).copy(colors = spotify.colors)
        } else {
            lyrics
        }
        LyricsDiskCache.putFull(track.key, chosen)
        LyricsDiskCache.writeDisk(track.key, chosen)
        Log.d(TAG, "${track.title}: ${chosen.lines.size} lines from ${chosen.provider} (chosen: $sourceId)")
        romanizeLater(track, chosen)
        chosen
    }

    /**
     * Asks the romanizing extensions, off the caller's path, for the lines of [lyrics] (just found
     * or read from storage) that their source left in another script than Latin without a
     * romanization: the lyrics show at once and the romanizations follow ([LyricsApi.romanized]). They are
     * kept, in memory and storage, only while [lyrics] are still the song's.
     */
    fun romanizeLater(track: LyricsApi.Track, lyrics: Lyrics) {
        val wanted = LyricsRomanize.wanted(lyrics)
        if (wanted.isEmpty() || !runCatching { Extensions.hasRomanizer() }.getOrDefault(false)) return
        scope.launch {
            val found = apiCatching {
                Extensions.romanizeFor(
                    track.trackId,
                    track.title,
                    track.artist,
                    track.album,
                    track.durationMs,
                    track.coverUrl,
                    lyrics.language,
                    wanted,
                )
            }.getOrDefault(emptyMap())
            val updated = LyricsRomanize.apply(lyrics, found)
            if (updated === lyrics) return@launch
            // Another source picked or the song forgotten meanwhile: these were for lyrics no longer shown.
            if (!LyricsDiskCache.replaceFull(track.key, lyrics, updated)) return@launch
            LyricsDiskCache.writeDisk(track.key, updated)
            LyricsApi.romanized.value = LyricsApi.Romanized(track.key, lyrics, updated)
        }
    }

    /**
     * A song was just downloaded ("Download lyrics with songs" on): its lyrics are looked up the usual
     * way ([LyricsApi.fetch], the lyrics extensions included) and kept with the download, for playing offline.
     */
    fun keepForOffline(track: LyricsApi.Track) {
        if (track.offlineKey.isBlank()) return
        scope.launch {
            keeping.withLock {
                val lyrics = apiCatching { LyricsApi.fetch(track) }.getOrNull() ?: return@withLock
                LyricsDiskCache.keep(track, lyrics)
            }
        }
    }

    suspend fun resolve(track: LyricsApi.Track): Lyrics? = try {
        coroutineScope {
            val lostBefore = health.lostCount()
            // Extensions that provide lyrics are asked at the same time as the app's own sources
            // (each within its time limit); the better answer is kept (LyricsMerge), Spotify's own
            // complete lyrics first at the same level. Only when those have backing vocals too are
            // the extensions not waited for. A failure: they did not answer in time (null: none had lyrics).
            val ext = if (extensionsAsked()) {
                async {
                    apiCatching {
                        Extensions.lyricsFor(
                            track.trackId,
                            track.title,
                            track.artist,
                            track.album,
                            track.durationMs,
                            track.coverUrl,
                        )
                    }
                }
            } else {
                null
            }
            val own = if (LyricsApi.wordSync) wordFirst(track) else fromSpotify(track) ?: lineFallbacks(track)
            val answer = when {
                ext == null -> null
                own != null && LyricsMerge.level(own) == 3 && LyricsMerge.isSpotifyComplete(own) &&
                    LyricsExtras.hasBacks(own) -> {
                    ext.cancel()
                    null
                }
                else -> {
                    // An extension's time counts from when its call runs, which can be a while behind its
                    // other calls: the app's own lines are shown meanwhile (reported: lyrics only after a refresh).
                    own?.let { showEarly(track, it) }
                    ext.await()
                }
            }
            var result = LyricsMerge.choose(own, answer?.getOrNull())
            // Nothing anywhere: Genius's plain text, unless the user turned the extra sources off.
            if (result == null && !LyricsApi.extraSources && !LyricsApi.extraSourcesOff && geniusOn) {
                result = asking("genius", track) {
                    fromGenius(LyricsFormats.cleanTitle(track.title), track.artist.substringBefore(",").trim())
                }
            }
            val pending = answer?.isFailure == true
            when {
                result == null -> LyricsDiskCache.putMiss(
                    track.key,
                    retryMs = if (health.lostCount() > lostBefore) LyricsHealth.NETWORK_RETRY_MS else LYRICS_MISS_RETRY_MS,
                )
                pending -> LyricsDiskCache.putPartial(track.key, result)
                else -> LyricsDiskCache.putFull(track.key, result)
            }
            result?.let {
                // A slow extension must not prevent usable complete lines from surviving a restart.
                LyricsDiskCache.writeDisk(track.key, it)
                LyricsDiskCache.keepIfDownloaded(track, it)
            }
            Log.d(
                TAG,
                "${track.title}: ${
                    result?.let { "${it.lines.size} lines from ${it.provider}, synced=${it.synced}, words=${it.wordSynced}" }
                        ?: "none"
                }" + if (pending) " (the extensions did not answer in time)" else "",
            )
            result
        }
    } finally {
        earlyByKey.remove(track.key)
    }

    /**
     * [block] (blocking requests) waited for [ms] at most: a request going on past it is left to end
     * on its own, its answer unused. A time limit around the request itself never cut it (nothing
     * in it suspends), so a slow source held the lines of the next ones for up to 20 s.
     */
    private suspend fun <T> within(ms: Long, block: () -> T?): T? =
        withTimeoutOrNull(ms) { scope.async { block() }.await() }

    /**
     * [to] with the backing vocals (and the singers) of the first of [asked] that has them, put on
     * the same lines, when [to] has none: Spotify never times them apart, LyricsPlus and lrc.red
     * (Apple Music's) do, and they are asked anyway.
     */
    suspend fun withBacks(to: Lyrics, vararg asked: Deferred<Lyrics?>): Lyrics {
        var enriched = to
        for (source in asked) {
            enriched = LyricsExtras.carry(enriched, source.await())
        }
        return enriched
    }

    private fun CoroutineScope.queryTier2(
        provider: String,
        track: LyricsApi.Track,
        block: () -> Lyrics?,
    ): Deferred<Lyrics?> = async {
        tier2Limiter.withPermit {
            within(wordWaitMs) { asking(provider, track, block) }
        }
    }

    /**
     * "Word by word" (the setting): the sources with each word's time come first - Spotify's own
     * when it has them, then LyricsPlus, lrc.red and Kugou, asked together; the line-synced
     * chain after them. Spotify's colours are kept whoever gives the words.
     */
    private suspend fun wordFirst(track: LyricsApi.Track): Lyrics? = coroutineScope {
        val order = LyricsOrder.current()
        val asked = track.title.trim()
        val title = LyricsFormats.cleanTitle(track.title)
        val artist = track.artist.substringBefore(",").trim()
        val durationMs = track.durationMs

        val spotify = async { fromSpotify(track) }
        val amll = if (track.trackId.isNotBlank()) {
            async { within(wordWaitMs) { asking("amll", track) { fromAmll(track.trackId) } } }
        } else {
            null
        }
        val sp = spotify.await()
        if (sp != null) showEarly(track, sp)
        val lines = if (sp == null) {
            async { lineFallbacks(track)?.also { showEarly(track, it) } }
        } else {
            null
        }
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
            val aligned = LyricsFormats.alignTo(amllWords, sp)?.copy(colors = sp?.colors)
            if (aligned != null) return@coroutineScope aligned
        }
        val better = queryTier2("betterlyrics", track) { fromBetterLyrics(asked, artist, durationMs) }
        val plus = queryTier2("lyricsplus", track) { fromLyricsPlus(asked, artist, durationMs) }
        val red = queryTier2("lrcred", track) { fromLrcRed(asked, artist, durationMs) }
        val kugou = queryTier2("kugou", track) { fromKugou(title, artist, durationMs) }
        val netease = queryTier2("netease", track) { fromNetEaseWords(title, artist, durationMs) }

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
            winner != null -> LyricsFormats.alignTo(winner.second, sp)?.copy(colors = sp?.colors)
                ?.let { withBacks(it, better, plus, red) } ?: sp
            sp != null && LyricsOrder.preferSpotifyOverLrclib(order) -> sp
            else -> lines?.await() ?: sp
        }
    }

    /** Nothing from Spotify: LRCLIB, then (opt-in) NetEase and Genius, then Kugou. */
    private suspend fun lineFallbacks(track: LyricsApi.Track): Lyrics? = coroutineScope {
        val order = LyricsOrder.current()
        val title = LyricsFormats.cleanTitle(track.title)
        val artist = track.artist.substringBefore(",").trim()
        val durationSec = (track.durationMs / 1000).toInt()
        val netease = if (LyricsOrder.shouldQueryOptIn("netease", LyricsApi.extraSources, order)) {
            async { asking("netease", track) { fromNetEase(title, artist, durationSec) } }
        } else {
            null
        }
        val genius = if (LyricsOrder.shouldQueryOptIn("genius", LyricsApi.extraSources, order) && geniusOn) {
            async { asking("genius", track) { fromGenius(title, artist) } }
        } else {
            null
        }
        val lrclib = asking("lrclib", track) {
            val exact = async { lrclibGet(title, artist, track.album, durationSec) }
            val fuzzy = async { lrclibSearch(true, title, artist, durationSec) }
            exact.await() ?: fuzzy.await() ?: lrclibSearch(false, title, artist, durationSec)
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

    // ── Built-in provider dispatch ──

    private fun fromSpotify(track: LyricsApi.Track): Lyrics? = builtin("spotify", track)

    private fun builtin(source: String, track: LyricsApi.Track, mode: String = "default"): Lyrics? {
        if (bypass.get() != true && health.reason(source) != null) return null
        return Extensions.builtinLyrics(source, track, mode)
    }

    fun builtinOutcome(source: String, outcome: Outcome) {
        when (outcome) {
            Outcome.Found, Outcome.NotFound -> health.answered(source)
            is Outcome.Skipped, is Outcome.SignIn -> health.skipped()
            else -> health.failed(source, network = outcome is Outcome.Network)
        }
    }

    private fun fromNetEase(title: String, artist: String, durationSec: Int): Lyrics? =
        builtin("netease", LyricsApi.Track("", title, artist, "", durationSec * 1000L), "line")

    private fun fromAmll(id: String, folder: String = "spotify-lyrics"): Lyrics? =
        builtin("amll", LyricsApi.Track(id, "", "", "", 0), folder)

    private fun fromNetEaseWords(title: String, artist: String, durationMs: Long): Lyrics? =
        builtin("netease", LyricsApi.Track("", title, artist, "", durationMs), "word")

    private fun fromGenius(title: String, artist: String): Lyrics? =
        if (geniusOn) builtin("genius", LyricsApi.Track("", title, artist, "", 0)) else null

    private fun lrclibGet(title: String, artist: String, album: String, durationSec: Int): Lyrics? =
        builtin("lrclib", LyricsApi.Track("", title, artist, album, durationSec * 1000L), "exact")

    private fun lrclibSearch(withArtist: Boolean, title: String, artist: String, durationSec: Int): Lyrics? =
        builtin("lrclib", LyricsApi.Track("", title, artist, "", durationSec * 1000L), if (withArtist) "search" else "title")

    private fun fromLyricsPlus(asked: String, artist: String, durationMs: Long): Lyrics? =
        builtin("lyricsplus", LyricsApi.Track("", asked, artist, "", durationMs))

    private fun fromBetterLyrics(asked: String, artist: String, durationMs: Long): Lyrics? =
        builtin("betterlyrics", LyricsApi.Track("", asked, artist, "", durationMs))

    private fun fromLrcRed(asked: String, artist: String, durationMs: Long): Lyrics? =
        builtin("lrcred", LyricsApi.Track("", asked, artist, "", durationMs))

    private fun fromKugou(title: String, artist: String, durationMs: Long): Lyrics? =
        builtin("kugou", LyricsApi.Track("", title, artist, "", durationMs))

    /**
     * [provider]'s answer for [track]: not asked again for [LyricsHealth.MISSING_MS] after it had
     * no lyrics (a failed or skipped request is not "no lyrics": it is asked again).
     */
    private inline fun asking(provider: String, track: LyricsApi.Track, block: () -> Lyrics?): Lyrics? {
        if (health.isMissing(track.key, provider)) return null
        val lostBefore = health.lostCount()
        val found = block()
        if (found == null && health.lostCount() == lostBefore) health.noteMissing(track.key, provider)
        return found
    }
}
