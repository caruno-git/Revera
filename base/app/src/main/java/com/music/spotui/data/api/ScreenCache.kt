package com.music.spotui.data.api

import android.util.AtomicFile
import android.util.Log
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The last home feed, library and Liked Songs (and a few playlist and album pages), kept on disk: after a restart the screens
 * show them at once, while the hidden Web Player is still starting, then refresh.
 * Private app storage; cleared on logout ([clear]).
 */
object ScreenCache {
    private const val TAG = "ScreenCache"
    // Bumped when a cached model changes shape.
    private const val DIR = "screen_cache1"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    // One thread: writes and clear() run in call order, so a write already in
    // flight at logout cannot land after the clear and restore the old account.
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val dir: File by lazy { File(Graph.app.filesDir, DIR).also { it.mkdirs() } }

    val ytmHome = Entry("ytm_home", HomeFeedModel.serializer())
    val ytmLibrary = Entry("ytm_library", ListSerializer(LibraryEntry.serializer()))

    val home = Entry("home", HomeFeedModel.serializer())
    val libraryRoot = Entry("library_root", ListSerializer(LibraryEntry.serializer()))
    val liked = Entry("liked", ListSerializer(SongsModel.serializer()))

    /**
     * When Liked Songs were last read in full from Spotify (not just their newest page): the list
     * on storage is trusted for a day after that, see Api.getLikedPage. Null when never.
     */
    fun likedFullAt(): Long? = runCatching { File(dir, "liked_full.stamp").takeIf { it.exists() }?.readText()?.trim()?.toLong() }.getOrNull()

    fun markLikedFull() { io.launch { runCatching { File(dir, "liked_full.stamp").writeText(System.currentTimeMillis().toString()) } } }

    private val SAFE_ID = Regex("^[A-Za-z0-9_-]{1,128}$")

    private fun safeKey(id: String): String {
        if (SAFE_ID.matches(id)) return id
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** An album page opened before, one file per album: it opens whole at once, the network refreshing it behind. */
    fun albumPage(id: String) = Entry("album_page_${safeKey(id)}", com.music.spotui.data.entity.ContextPageModel.serializer())

    /** Keeps the [keep] most recent album pages on storage and deletes the others. */
    fun pruneAlbumPages(keep: Int) = prunePrefixed("album_page_", keep)

    /** A playlist page fetched ahead (see PagePrefetch), one file per playlist. */
    fun page(id: String) = Entry("page_${safeKey(id)}", com.music.spotui.data.entity.ContextPageModel.serializer())

    /**
     * The page of a list downloaded as a whole (see OfflineCollections): cover, details and songs
     * in order, so it opens offline. Never pruned; gone with the list or at logout.
     */
    fun offlinePage(id: String) = Entry("offline_page_${safeKey(id)}", com.music.spotui.data.entity.ContextPageModel.serializer())

    fun dropOfflinePage(id: String) { io.launch { File(dir, "offline_page_${safeKey(id)}.json").delete() } }

    /** When the page of [id] was last saved; null when there is none. */
    fun pageSavedAt(id: String): Long? = File(dir, "page_${safeKey(id)}.json").takeIf { it.exists() }?.lastModified()

    /** Keeps the [keep] most recent pages on storage and deletes the others. */
    fun prunePages(keep: Int) = prunePrefixed("page_", keep)

    private fun prunePrefixed(prefix: String, keep: Int) {
        io.launch {
            val files = dir.listFiles { f -> f.name.startsWith(prefix) && f.name.endsWith(".json") } ?: return@launch
            if (files.size <= keep) return@launch
            files.map { it to it.lastModified() }
                .sortedByDescending { it.second }
                .drop(keep)
                .forEach { (f, _) -> f.delete() }
        }
    }

    class Entry<T>(private val name: String, private val serializer: KSerializer<T>) {
        private val file get() = AtomicFile(File(dir, "$name.json"))

        /** Blocking read: call from a background thread. */
        fun read(): T? = runCatching {
            if (!file.baseFile.exists()) return null
            json.decodeFromString(serializer, file.readFully().decodeToString())
        }.onFailure { Log.w(TAG, "drop unreadable $name: ${it.javaClass.simpleName}"); runCatching { file.delete() } }.getOrNull()

        fun write(value: T) {
            io.launch {
                runCatching {
                    val f = file
                    val out = f.startWrite()
                    var written = false
                    try {
                        out.write(json.encodeToString(serializer, value).encodeToByteArray())
                        f.finishWrite(out)
                        written = true
                    } finally {
                        if (!written) f.failWrite(out)
                    }
                }.onFailure { Log.w(TAG, "could not save $name: ${it.javaClass.simpleName}") }
            }
        }
    }

    /** Logout / account switch. */
    fun clear() { io.launch { dir.listFiles()?.forEach { it.delete() } } }
}
