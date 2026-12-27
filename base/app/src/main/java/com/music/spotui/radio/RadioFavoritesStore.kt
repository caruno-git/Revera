package com.music.spotui.radio

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.snapshots.SnapshotStateMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** A saved station, with when it was saved (the order the favorites show in). */
data class RadioFavorite(val station: RadioStation, val addedAt: Long)

/**
 * Stations saved as favorites, kept on this phone only (radio-browser.info has no account to
 * sync them to). Same JSON-file-on-disk pattern as [com.music.spotui.data.local.LocalPlaylists].
 */
object RadioFavoritesStore {
    private const val VERSION = 1
    private var file: File? = null
    private val lock = Any()
    private var started = false
    @Volatile private var asyncPersist = false
    @OptIn(ExperimentalCoroutinesApi::class)
    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** stationUuid → the station, as it was when favorited (the directory's own copy may change). */
    val favorites: SnapshotStateMap<String, RadioFavorite> = mutableStateMapOf()

    /**
     * The favorites' ids in the order they show in: newest saved first until the user moves them
     * (see [reorder]), then that order, which is saved with the favorites. Holds exactly [favorites]' keys.
     */
    private val order: SnapshotStateList<String> = mutableStateListOf()

    fun init(context: Context) {
        val f = synchronized(lock) {
            if (started) return
            started = true
            asyncPersist = true
            File(context.filesDir, "radio_favorites.json")
        }
        persistScope.launch { loadInternal(f, async = true) }
    }

    /** The favorites become [f]'s, and every change is saved to it from then on; [init] does it off the main thread. */
    internal fun load(f: File) = loadInternal(f, async = false)

    private fun loadInternal(f: File, async: Boolean) {
        synchronized(lock) {
            asyncPersist = async
            favorites.clear()
            order.clear()
            if (f.exists()) runCatching { read(f.readText()) }
            file = f
        }
    }

    fun isFavorite(stationUuid: String): Boolean = favorites.containsKey(stationUuid)

    fun toggle(station: RadioStation) {
        if (favorites.containsKey(station.stationUuid)) remove(station.stationUuid) else add(station)
    }

    /** A station this app cannot play (see [RadioBrowserApi.playable]) is not kept. */
    fun add(station: RadioStation, now: Long = System.currentTimeMillis()) {
        if (!RadioBrowserApi.playable(station.streamUrl)) return
        update {
            if (favorites.containsKey(station.stationUuid)) return@update
            favorites[station.stationUuid] = RadioFavorite(station, now)
            // On top, but below anything saved later than it (only a clock set back, or a test, has that).
            val at = order.indexOfFirst { (favorites[it]?.addedAt ?: 0L) <= now }
            order.add(if (at < 0) order.size else at, station.stationUuid)
        }
    }

    fun remove(stationUuid: String) = update { favorites.remove(stationUuid); order.remove(stationUuid) }

    /** The favorites in their saved order: newest-added first until they are moved by hand. */
    fun list(): List<RadioStation> = order.mapNotNull { favorites[it]?.station }

    /**
     * Puts the favorites in the order [ids] say and saves it. Only an order that names exactly the
     * favorites there are is taken (a favorite added or removed meanwhile makes it stale); returns whether it was.
     */
    fun reorder(ids: List<String>): Boolean {
        var taken = false
        update {
            if (ids.size == favorites.size && ids.toSet() == favorites.keys) {
                order.clear(); order.addAll(ids); taken = true
            }
        }
        return taken
    }

    private fun update(change: () -> Unit) {
        val f: File
        val payload: String
        val async: Boolean
        synchronized(lock) {
            change()
            f = file ?: return
            payload = write()
            async = asyncPersist
        }
        if (async) {
            persistScope.launch { writeAtomically(f, payload) }
        } else {
            synchronized(lock) { writeAtomically(f, payload) }
        }
    }

    private fun writeAtomically(f: File, payload: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        try {
            f.parentFile?.mkdirs()
            tmp.writeText(payload)
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            tmp.delete()
        }
    }

    private fun favoriteJson(fav: RadioFavorite) = fav.station.let { s ->
        JSONObject()
            .put("uuid", s.stationUuid).put("name", s.name).put("url", s.streamUrl).put("homepage", s.homepage)
            .put("favicon", s.favicon).put("tags", JSONArray(s.tags)).put("country", s.country)
            .put("countrycode", s.countryCode).put("language", s.language).put("codec", s.codec)
            .put("bitrate", s.bitrateKbps).put("votes", s.votes).put("clicks", s.clickCount).put("ok", s.lastCheckOk).put("hls", s.hls)
            .put("added", fav.addedAt)
    }

    private fun favoriteOf(o: JSONObject): RadioFavorite {
        val tagsArray = o.optJSONArray("tags")
        val station = RadioStation(
            stationUuid = o.getString("uuid"), name = o.optString("name"), streamUrl = o.optString("url"),
            homepage = o.optString("homepage"), favicon = o.optString("favicon"),
            tags = tagsArray?.let { arr -> (0 until arr.length()).map { arr.getString(it) } }.orEmpty(),
            country = o.optString("country"), countryCode = o.optString("countrycode"),
            language = o.optString("language"), codec = o.optString("codec"),
            bitrateKbps = o.optInt("bitrate"), votes = o.optInt("votes"), clickCount = o.optInt("clicks"),
            lastCheckOk = o.optBoolean("ok", true),
            hls = o.optBoolean("hls") || RadioBrowserApi.looksHls(o.optString("url")),
        )
        return RadioFavorite(station, o.optLong("added"))
    }

    internal fun write(): String {
        val arr = JSONArray()
        favorites.values.forEach { arr.put(favoriteJson(it)) }
        return JSONObject().put("version", VERSION).put("favorites", arr).put("order", JSONArray(order.toList())).toString()
    }

    /** Adds the favorites of [text]; one that is unreadable or no longer playable is left out. */
    internal fun read(text: String) {
        val o = JSONObject(text)
        if (o.optInt("version") != VERSION) return
        val arr = o.optJSONArray("favorites") ?: JSONArray()
        for (i in 0 until arr.length()) {
            runCatching { favoriteOf(arr.getJSONObject(i)) }.getOrNull()
                ?.takeIf { RadioBrowserApi.playable(it.station.streamUrl) }
                ?.let { favorites[it.station.stationUuid] = it }
        }
        // The saved order (a file from before it had none: newest first); a favorite it does not name goes by when it was saved.
        val saved = o.optJSONArray("order")
        val named = saved?.let { arr -> (0 until arr.length()).mapNotNull { arr.optString(it) } }
            .orEmpty().filter { favorites.containsKey(it) }.distinct()
        val namedSet = named.toHashSet()
        val rest = favorites.values.filter { it.station.stationUuid !in namedSet }.sortedByDescending { it.addedAt }.map { it.station.stationUuid }
        order.clear()
        order.addAll(rest + named)
    }
}
