package com.music.spotui.data.local

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.entity.SongsModel
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Indexes audio files inside the user's connected download folder (SAF tree URI or `Download/Revera`),
 * matches them against catalog songs for offline playback, and manages sibling `.lrc` sidecar lyrics.
 */
object MediaLibrary {
    private val scanLock = Mutex()
    private val refreshLock = Any()
    private val started = AtomicBoolean(false)
    private var index by mutableStateOf<MediaLibraryIndex?>(null)
    private var refreshJob: Job? = null

    internal fun legacyFolder(context: Context): File? = MediaLibraryScanner.legacyFolder(context)

    fun hasAccess(context: Context): Boolean = MediaLibraryScanner.activeSource(context) != null

    val hasIndexedTracks: Boolean get() = index?.tracks?.isNotEmpty() == true

    fun start(context: Context) {
        val app = context.applicationContext
        if (started.compareAndSet(false, true)) {
            runCatching {
                app.contentResolver.registerContentObserver(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    true,
                    object : ContentObserver(Handler(Looper.getMainLooper())) {
                        override fun onChange(selfChange: Boolean) {
                            refresh(app)
                        }
                    },
                )
            }
        }
        MyspotiRuntime.scope.launch { tracks(app) }
    }

    fun refresh(context: Context, immediate: Boolean = false) {
        val app = context.applicationContext
        synchronized(refreshLock) {
            refreshJob?.cancel()
            refreshJob = MyspotiRuntime.scope.launch {
                if (!immediate) delay(600)
                tracks(app, refresh = true)
            }
        }
    }

    fun clearIndex() {
        index = null
    }

    /** Indexed files outside the app's managed downloads. */
    fun imported(managedUris: Set<String>, managedNames: Set<String> = emptySet()): List<LocalTrack> =
        MediaLibraryMatcher.imported(index, managedUris, managedNames)

    suspend fun tracks(context: Context, refresh: Boolean = false): List<LocalTrack> = withContext(Dispatchers.IO) {
        scanLock.withLock {
            val source = MediaLibraryScanner.activeSource(context) ?: run {
                index = null
                return@withLock emptyList()
            }
            index?.takeIf { it.source == source && !refresh }?.let { return@withLock it.tracks }

            val scan = MediaLibraryScanner.scan(context, source)
            if (MediaLibraryScanner.activeSource(context) != source) return@withLock emptyList()
            val built = MediaLibraryMatcher.buildIndex(source, scan)
            index = built
            built.tracks
        }
    }

    fun match(song: SongsModel): LocalTrack? = MediaLibraryMatcher.match(index, song)

    /** True when the track at [uri] belongs to the connected folder and has a sibling `.lrc`. */
    fun hasSidecarLrc(uri: Uri): Boolean = MediaLibraryMatcher.metaForUri(index, uri)?.lrcUri != null

    /** Reads a sibling `<basename>.lrc` file for the audio track matching the given metadata. */
    fun readSidecarLrcForMeta(context: Context, title: String, artist: String, durationMs: Long): String? {
        val meta = MediaLibraryMatcher.metaForTrack(index, title, artist, durationMs) ?: return null
        return MediaLibrarySidecar.read(context, meta)
    }

    /** Reads a sibling `<basename>.lrc` file for the given audio track URI. */
    fun readSidecarLrc(context: Context, uri: Uri): String? {
        val meta = MediaLibraryMatcher.metaForUri(index, uri) ?: return null
        return MediaLibrarySidecar.read(context, meta)
    }

    /**
     * Saves [lrcText] as `<basename>.lrc` next to the audio file in the connected folder
     * if it does not already have a sidecar (or when [overwrite] is true).
     */
    fun saveSidecarLrcForMeta(
        context: Context,
        title: String,
        artist: String,
        durationMs: Long,
        lrcText: String,
        overwrite: Boolean = false,
    ): Boolean {
        if (lrcText.isBlank()) return false
        val meta = MediaLibraryMatcher.metaForTrack(index, title, artist, durationMs) ?: return false
        return saveSidecarLrc(context, meta, lrcText, overwrite)
    }

    /** Saves [lrcText] as `<basename>.lrc` next to [uri] in the connected folder. */
    fun saveSidecarLrc(
        context: Context,
        uri: Uri,
        lrcText: String,
        overwrite: Boolean = false,
    ): Boolean {
        if (lrcText.isBlank()) return false
        val meta = MediaLibraryMatcher.metaForUri(index, uri) ?: return false
        return saveSidecarLrc(context, meta, lrcText, overwrite)
    }

    private fun saveSidecarLrc(
        context: Context,
        meta: MediaLibraryTrackMeta,
        lrcText: String,
        overwrite: Boolean,
    ): Boolean {
        val savedUri = MediaLibrarySidecar.save(context, meta, lrcText, overwrite) ?: return false
        val current = index
        if (current != null) {
            val updated = current.metaByUri.toMutableMap()
            updated[meta.uri.toString()] = meta.copy(lrcUri = savedUri)
            index = current.copy(metaByUri = updated)
        }
        return true
    }
}
