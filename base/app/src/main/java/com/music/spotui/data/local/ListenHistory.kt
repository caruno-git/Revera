package com.music.spotui.data.local

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Every listen on this phone, whatever the source (Spotify, downloads, local files), for the
 * in-app recap. Stays on the phone; nothing is reported to Spotify or anyone else.
 * A listen counts after 30 s, like most services.
 */
object ListenHistory {
    enum class Source { SPOTIFY, DOWNLOAD, LOCAL }

    data class Listen(
        val atMs: Long,
        val key: String,
        val title: String,
        val artist: String,
        val album: String,
        val cover: String,
        val playedMs: Long,
        val source: Source,
        /** Each credited artist on its own, for the top artists; just the line's first one for older listens. */
        val artists: List<String> = listOf(artist.substringBefore(",").trim()),
    )

    /**
     * The artists of a song credited as [line] ("A, B") with [ids] artist ids: split only when the
     * names and the ids agree in number, so a name with a comma in it ("Tyler, The Creator", one id)
     * stays whole.
     */
    fun artistsOf(line: String, ids: List<String>): List<String> {
        val names = line.split(", ").map { it.trim() }.filter { it.isNotEmpty() }
        return if (ids.size > 1 && names.size == ids.size) names else listOf(line.trim()).filter { it.isNotEmpty() }
    }

    const val MIN_PLAYED_MS = 30_000L
    private const val MAX_RETAINED_LISTENS = 25_000
    private val SAFE_KEY = Regex("^[A-Za-z0-9_-]{1,128}$")
    private var file: File? = null
    private val lock = Any()
    private val ioExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "ListenHistory-IO").apply { isDaemon = true }
    }

    private fun safeKey(key: String): String {
        if (SAFE_KEY.matches(key)) return key
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun drainIo() {
        runCatching { ioExecutor.submit {}.get() }
    }

    fun init(context: Context) {
        file = File(context.filesDir, "listen_history.jsonl")
    }

    fun record(listen: Listen) {
        if (listen.playedMs < MIN_PLAYED_MS || listen.title.isBlank()) return
        val f = file ?: return
        val line = JSONObject()
            .put("at", listen.atMs).put("key", listen.key).put("title", listen.title).put("artist", listen.artist)
            .put("album", listen.album).put("cover", listen.cover).put("ms", listen.playedMs).put("src", listen.source.name)
            .put("artists", org.json.JSONArray(listen.artists))
            .toString()
        synchronized(lock) {
            loaded?.let { list ->
                list.add(listen)
                if (list.size > MAX_RETAINED_LISTENS) list.removeAt(0)
            }
            ioExecutor.execute {
                runCatching { f.appendText(line + "\n") }
            }
        }
    }

    /** The history as last read, kept while the file only grows by [record]: not read again for every screen. */
    private var loaded: MutableList<Listen>? = null

    fun all(): List<Listen> {
        return synchronized(lock) {
            loaded?.let { return@synchronized it.toList() }
            drainIo()
            val f = file?.takeIf { it.exists() } ?: return@synchronized emptyList()
            val list = ArrayList<Listen>()
            runCatching {
                f.useLines { lines ->
                    for (line in lines) {
                        val item = runCatching {
                            val o = JSONObject(line)
                            val artist = o.optString("artist")
                            val artists = o.optJSONArray("artists")?.let { a -> List(a.length()) { a.getString(it) } }?.filter { it.isNotBlank() }
                            Listen(o.getLong("at"), o.getString("key"), o.getString("title"), artist, o.optString("album"),
                                o.optString("cover"), o.getLong("ms"), Source.valueOf(o.optString("src", "SPOTIFY")),
                                artists?.ifEmpty { null } ?: listOf(artist.substringBefore(",").trim()))
                        }.getOrNull() ?: continue
                        list.add(item)
                    }
                }
            }
            if (list.size > MAX_RETAINED_LISTENS) {
                val trimCount = list.size - MAX_RETAINED_LISTENS
                list.subList(0, trimCount).clear()
            }
            loaded = list
            list.toList()
        }
    }

    fun clear() {
        synchronized(lock) { drainIo(); loaded = null; file?.delete(); owner()?.delete() }
    }

    /*
     * The history belongs to the account it was heard on, as the downloads do (OfflineAccounts): on an
     * account switch it is put aside under that account's key (`listen-history/<key>.jsonl`) and the
     * next account's comes back. A history from before has no owner and goes to the first account read.
     */
    private fun owner(): File? = file?.let { File(it.parentFile, "listen_history.owner") }
    private fun parked(key: String): File? = file?.let { File(it.parentFile, "listen-history/${safeKey(key)}.jsonl") }
    private fun ownerKey(): String? = owner()?.takeIf { it.isFile }?.let { runCatching { it.readText().trim() }.getOrNull() }?.ifBlank { null }

    /** [from] is put after what [to] already holds (a copy left by an earlier move that went wrong), then removed. */
    private fun moveInto(from: File, to: File) {
        to.parentFile?.mkdirs()
        if (!to.exists() && from.renameTo(to)) return
        from.inputStream().use { input ->
            java.io.FileOutputStream(to, true).use { output ->
                input.copyTo(output)
            }
        }
        from.delete()
    }

    /** Leaving the account [key] (its stamp wins): its history goes aside, the next account starts with none. */
    fun park(key: String?) {
        synchronized(lock) {
            drainIo()
            val f = file ?: return@synchronized
            val owner = ownerKey() ?: key ?: "unclaimed-${System.currentTimeMillis()}"
            runCatching { if (f.exists()) parked(owner)?.let { moveInto(f, it) } }
            owner()?.delete()
            loaded = null
        }
    }

    /** The account [key] is signed in: its own history is the one shown; one with no owner yet becomes its own. */
    fun claim(key: String) {
        synchronized(lock) {
            drainIo()
            val f = file ?: return@synchronized
            val owner = ownerKey()
            if (owner == key) return@synchronized
            runCatching {
                if (owner != null && f.exists()) parked(owner)?.let { moveInto(f, it) }
                parked(key)?.takeIf { it.exists() }?.let { moveInto(it, f) }
                owner()?.writeText(key)
            }
            loaded = null
        }
    }

    /** The account [key] is removed from the phone: its history put aside goes with it. */
    fun forget(key: String) {
        synchronized(lock) { drainIo(); parked(key)?.delete(); Unit }
    }

    data class Ranked(val name: String, val subtitle: String, val cover: String, val count: Int, val minutes: Long)

    data class Recap(
        val listens: Int,
        val minutes: Long,
        val bySource: Map<Source, Long>,
        val topTracks: List<Ranked>,
        val topArtists: List<Ranked>,
        val topAlbums: List<Ranked>,
    )

    /** One calendar week of listening: its first day (local midnight, epoch ms) and the minutes played in it. */
    data class Week(val startMs: Long, val minutes: Long)

    /** Minutes per week over the last [weeks] calendar weeks, oldest first, the current week last. */
    fun weekly(weeks: Int = 8, nowMs: Long = System.currentTimeMillis()): List<Week> = weekly(all(), weeks, nowMs)

    /**
     * Groups [listens] by calendar week (weeks start on the locale's first day, in [zone]); the
     * current, unfinished week is last. Weeks without listens count 0.
     */
    fun weekly(
        listens: List<Listen>,
        weeks: Int,
        nowMs: Long,
        zone: java.util.TimeZone = java.util.TimeZone.getDefault(),
        firstDayOfWeek: Int = java.util.Calendar.getInstance().firstDayOfWeek,
    ): List<Week> {
        val cal = java.util.Calendar.getInstance(zone).apply {
            this.firstDayOfWeek = firstDayOfWeek
            timeInMillis = nowMs
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
            while (get(java.util.Calendar.DAY_OF_WEEK) != firstDayOfWeek) add(java.util.Calendar.DAY_OF_MONTH, -1)
        }
        // Week starts, newest first; calendar arithmetic keeps daylight-saving weeks right.
        val starts = LongArray(weeks)
        for (i in 0 until weeks) {
            if (i > 0) cal.add(java.util.Calendar.WEEK_OF_YEAR, -1)
            starts[weeks - 1 - i] = cal.timeInMillis
        }
        val bucketMs = LongArray(weeks)
        val firstStart = if (weeks > 0) starts[0] else Long.MAX_VALUE
        for (l in listens) {
            val at = l.atMs
            if (at < firstStart || at > nowMs) continue
            var lo = 0
            var hi = weeks - 1
            while (lo < hi) {
                val mid = (lo + hi + 1) ushr 1
                if (starts[mid] <= at) lo = mid else hi = mid - 1
            }
            bucketMs[lo] += l.playedMs
        }
        return List(weeks) { i -> Week(starts[i], bucketMs[i] / 60_000) }
    }

    private class RankAcc(val name: String, val subtitle: String, val cover: String) {
        var count: Int = 0
        var playedMs: Long = 0L
    }

    private fun finishRanking(acc: Map<String, RankAcc>): List<Ranked> = acc.values
        .map { Ranked(it.name, it.subtitle, it.cover, it.count, it.playedMs / 60_000) }
        .sortedWith(compareByDescending<Ranked> { it.count }.thenByDescending { it.minutes })
        .take(10)

    /** Every credited artist of a listen counts it, not only the first one on the line. */
    internal fun rankArtists(list: List<Listen>): List<Ranked> {
        val acc = HashMap<String, RankAcc>()
        for (l in list) {
            for (artist in l.artists) {
                if (artist.isBlank()) continue
                val entry = acc.getOrPut(artist) { RankAcc(artist, "", l.cover) }
                entry.count++
                entry.playedMs += l.playedMs
            }
        }
        return finishRanking(acc)
    }

    /** Totals and top lists for listens since [sinceMs]. */
    fun recap(sinceMs: Long): Recap {
        val list = all().filter { it.atMs >= sinceMs }
        fun rank(group: (Listen) -> String, subtitle: (Listen) -> String): List<Ranked> {
            val acc = HashMap<String, RankAcc>()
            for (l in list) {
                val key = group(l)
                if (key.isBlank()) continue
                val entry = acc.getOrPut(key) { RankAcc(key, subtitle(l), l.cover) }
                entry.count++
                entry.playedMs += l.playedMs
            }
            return finishRanking(acc)
        }
        var totalMs = 0L
        val bySourceMs = java.util.EnumMap<Source, Long>(Source::class.java)
        for (l in list) {
            totalMs += l.playedMs
            bySourceMs[l.source] = (bySourceMs[l.source] ?: 0L) + l.playedMs
        }
        return Recap(
            listens = list.size,
            minutes = totalMs / 60_000,
            bySource = bySourceMs.mapValues { (_, ms) -> ms / 60_000 },
            topTracks = rank({ it.title + "\u0000" + it.artist }, { it.artist }).map { it.copy(name = it.name.substringBefore('\u0000')) },
            topArtists = rankArtists(list),
            topAlbums = rank({ it.album }, { it.artist }),
        )
    }
}
