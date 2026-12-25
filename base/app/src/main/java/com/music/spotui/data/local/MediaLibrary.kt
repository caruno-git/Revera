package com.music.spotui.data.local

import android.content.Context
import android.database.ContentObserver
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineSongKey
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.SafDownloadDir
import com.music.spotui.data.preferences.DownloadFolderPref
import com.music.spotui.data.preferences.isPublicDownloads
import com.music.spotui.data.writeTextSafely
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Indexes audio files inside the user's connected download folder (SAF tree URI or `Download/Revera`),
 * matches them against catalog songs for offline playback, and manages sibling `.lrc` sidecar lyrics.
 */
object MediaLibrary {
    private sealed interface Source {
        data class Saf(val treeUri: Uri) : Source
        data class PublicDir(val directory: File) : Source
    }

    private const val LEGACY_PREFS = "media_library"
    private const val LEGACY_KEY = "folder"

    internal fun legacyFolder(context: Context): File? =
        context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
            .getString(LEGACY_KEY, null)?.takeIf { it.isNotBlank() }?.let(::File)

    private data class CachedEntry(
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val track: LocalTrack,
    )

    private data class TrackMeta(
        val uri: Uri,
        val displayName: String,
        val treeUri: Uri? = null,
        val parentDocId: String? = null,
        val lrcUri: Uri? = null,
        val file: File? = null,
    )

    private data class Index(
        val source: Source,
        val tracks: List<LocalTrack>,
        val byTitle: Map<String, List<LocalTrack>>,
        val byCatalogKey: Map<String, LocalTrack>,
        val byUri: Map<String, LocalTrack>,
        val byFileName: Map<String, LocalTrack>,
        val metaByUri: Map<String, TrackMeta>,
    )

    private val bracketKeyRegex = Regex("""\[([A-Za-z0-9_-]{8,64})]""")

    private fun extractCatalogKey(displayName: String): String? =
        bracketKeyRegex.findAll(displayName).lastOrNull()?.groupValues?.get(1)

    private val scanLock = Mutex()
    private val tagCache = ConcurrentHashMap<String, CachedEntry>()
    private var index by mutableStateOf<Index?>(null)
    private var refreshJob: Job? = null

    private val audioExtensions = setOf(
        "aac", "aiff", "aif", "alac", "amr", "ape", "flac", "m4a",
        "m4b", "mp3", "oga", "ogg", "opus", "wav", "wma", "wv", "mp4", "mka", "webm", "3gp",
    )

    private fun normalized(value: String): String = value.lowercase().filter(Char::isLetterOrDigit)

    private fun activeSource(context: Context): Source? {
        val rawTree = DownloadFolderPref.treeUri?.takeIf { it.isNotBlank() }
        if (rawTree != null) {
            val uri = Uri.parse(rawTree)
            // Prefer direct filesystem + MediaStore scan when the SAF tree maps to a readable path (50x faster than SAF IPC).
            val direct = SafDownloadDir.treeToFile(uri)
            if (direct != null && direct.isDirectory && direct.canRead()) {
                return Source.PublicDir(direct)
            }
            if (SafDownloadDir.hasReadAccess(context, uri)) return Source.Saf(uri)
        }
        legacyFolder(context)?.takeIf { it.isDirectory && OfflineStore.canWritePublic(context) }?.let {
            return Source.PublicDir(it)
        }
        if (isPublicDownloads(context) && OfflineStore.canWritePublic(context)) {
            val dir = OfflineStore.publicSongDir
            if (dir.isDirectory) return Source.PublicDir(dir)
        }
        return null
    }

    fun hasAccess(context: Context): Boolean = activeSource(context) != null

    val hasIndexedTracks: Boolean get() = index?.tracks?.isNotEmpty() == true

    fun start(context: Context) {
        val app = context.applicationContext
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
        MyspotiRuntime.scope.launch { tracks(app) }
    }

    fun refresh(context: Context, immediate: Boolean = false) {
        val app = context.applicationContext
        MyspotiRuntime.scope.launch {
            refreshJob?.cancel()
            refreshJob = launch {
                if (!immediate) delay(600)
                tracks(app, refresh = true)
            }
        }
    }

    fun clearIndex() {
        index = null
    }

    /** Indexed files outside the app's managed downloads. */
    fun imported(managedUris: Set<String>, managedNames: Set<String> = emptySet()): List<LocalTrack> {
        val current = index ?: return emptyList()
        return current.tracks.filter { track ->
            val key = track.uri.toString()
            if (key in managedUris) return@filter false
            val meta = current.metaByUri[key]
            if (meta != null && meta.displayName in managedNames && track.uri.scheme == "file") return@filter false
            true
        }
    }

    suspend fun tracks(context: Context, refresh: Boolean = false): List<LocalTrack> = withContext(Dispatchers.IO) {
        scanLock.withLock {
            val source = activeSource(context) ?: run {
                index = null
                return@withLock emptyList()
            }
            index?.takeIf { it.source == source && !refresh }?.let { return@withLock it.tracks }

            val entries = LinkedHashMap<String, LocalTrack>()
            val metas = LinkedHashMap<String, TrackMeta>()
            when (source) {
                is Source.Saf -> scanSaf(context, source.treeUri, entries, metas)
                is Source.PublicDir -> scanPublicDir(context, source.directory, entries, metas)
            }

            if (activeSource(context) != source) return@withLock emptyList()
            val sortedTracks = entries.values.sortedBy { it.title.lowercase() }
            val byUri = sortedTracks.associateBy { it.uri.toString() }
            val byFileName = LinkedHashMap<String, LocalTrack>(sortedTracks.size)
            val byCatalogKey = LinkedHashMap<String, LocalTrack>(sortedTracks.size)
            for (t in sortedTracks) {
                metas[t.uri.toString()]?.displayName?.let { name ->
                    byFileName.putIfAbsent(name, t)
                    extractCatalogKey(name)?.let { key -> byCatalogKey.putIfAbsent(key, t) }
                }
            }
            index = Index(
                source = source,
                tracks = sortedTracks,
                byTitle = sortedTracks.filterNot { it.speech }.groupBy { normalized(it.title) },
                byCatalogKey = byCatalogKey,
                byUri = byUri,
                byFileName = byFileName,
                metaByUri = metas,
            )
            sortedTracks
        }
    }

    private suspend fun scanSaf(
        context: Context,
        treeUri: Uri,
        entries: MutableMap<String, LocalTrack>,
        metas: MutableMap<String, TrackMeta>,
    ) {
        val docs = SafDownloadDir.listAudioDocuments(context, treeUri, audioExtensions)
        val liveKeys = HashSet<String>(docs.size)
        for (doc in docs) {
            currentCoroutineContext().ensureActive()
            val uriKey = doc.uri.toString()
            liveKeys.add(uriKey)
            val cached = tagCache[uriKey]?.takeIf {
                it.sizeBytes == doc.sizeBytes && it.lastModifiedMs == doc.lastModifiedMs
            }
            val track = cached?.track ?: readTagsFromUri(context, doc)?.also {
                tagCache[uriKey] = CachedEntry(doc.sizeBytes, doc.lastModifiedMs, it)
            }
            if (track != null) {
                entries[uriKey] = track
                metas[uriKey] = TrackMeta(
                    uri = doc.uri,
                    displayName = doc.displayName,
                    treeUri = doc.treeUri,
                    parentDocId = doc.parentDocId,
                    lrcUri = doc.lrcUri,
                )
            }
        }
        tagCache.keys.removeAll { it.startsWith(treeUri.toString()) && it !in liveKeys }
    }

    private suspend fun scanPublicDir(
        context: Context,
        directory: File,
        entries: MutableMap<String, LocalTrack>,
        metas: MutableMap<String, TrackMeta>,
    ) {
        val indexed = try {
            LocalMusic.readMediaStore(context, directory.path + "/").toMap()
        } catch (_: SecurityException) {
            emptyMap()
        } catch (_: IllegalArgumentException) {
            emptyMap()
        } catch (_: android.database.SQLException) {
            emptyMap()
        }
        if (directory.list() == null) {
            for ((path, track) in indexed) {
                if (path.isBlank()) continue
                val file = File(path)
                val uriKey = track.uri.toString()
                val lrcFile = File(file.parentFile, "${file.nameWithoutExtension}.lrc").takeIf { it.isFile }
                entries[uriKey] = track
                metas[uriKey] = TrackMeta(
                    uri = track.uri,
                    displayName = file.name,
                    lrcUri = lrcFile?.let(Uri::fromFile),
                    file = file,
                )
            }
            return
        }
        for (file in directory.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }) {
            currentCoroutineContext().ensureActive()
            if (!file.isFile || Files.isSymbolicLink(file.toPath())) continue
            if (file.extension.lowercase() !in audioExtensions) continue
            val size = file.length()
            val mod = file.lastModified()
            val cacheKey = file.path
            val rawTrack = indexed[file.path]
                ?: tagCache[cacheKey]?.takeIf { it.sizeBytes == size && it.lastModifiedMs == mod }?.track
                ?: readTagsFromFile(file, directory)?.also {
                    tagCache[cacheKey] = CachedEntry(size, mod, it)
                }
            val track = rawTrack?.let { if (it.fileBytes <= 0L) it.copy(fileBytes = size) else it }
            if (track != null) {
                val uriKey = track.uri.toString()
                val lrcFile = File(file.parentFile, "${file.nameWithoutExtension}.lrc").takeIf { it.isFile }
                entries[uriKey] = track
                metas[uriKey] = TrackMeta(
                    uri = track.uri,
                    displayName = file.name,
                    lrcUri = lrcFile?.let(Uri::fromFile),
                    file = file,
                )
            }
        }
    }

    private fun stableId(key: String): Long =
        Long.MIN_VALUE / 2 + (UUID.nameUUIDFromBytes(key.toByteArray()).mostSignificantBits and 0x3fffffffffffffffL)

    private fun readTagsFromUri(context: Context, doc: SafDownloadDir.AudioDocument): LocalTrack? {
        val tags = MediaMetadataRetriever()
        return try {
            tags.setDataSource(context, doc.uri)
            if (tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != "yes") return null
            val fallbackTitle = doc.displayName.substringBeforeLast('.', doc.displayName)
            LocalTrack(
                id = stableId(doc.uri.toString()),
                uri = doc.uri,
                fileBytes = doc.sizeBytes,
                title = tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty().ifBlank { fallbackTitle },
                artist = tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty(),
                album = tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty(),
                durationMs = tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                artUri = Uri.EMPTY,
                folder = doc.relativeFolder,
                albumArtist = tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST).orEmpty(),
                trackNo = tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
                    ?.substringBefore('/')?.toIntOrNull() ?: 0,
            )
        } catch (_: RuntimeException) {
            null
        } catch (_: IOException) {
            null
        } finally {
            runCatching { tags.release() }
        }
    }

    private fun readTagsFromFile(file: File, directory: File): LocalTrack? {
        val tags = MediaMetadataRetriever()
        return try {
            tags.setDataSource(file.path)
            if (tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != "yes") return null
            LocalTrack(
                id = stableId(file.path),
                uri = Uri.fromFile(file),
                fileBytes = file.length(),
                title = tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty().ifBlank { file.nameWithoutExtension },
                artist = tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty(),
                album = tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty(),
                durationMs = tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                artUri = Uri.EMPTY,
                folder = file.parentFile?.relativeTo(directory)?.invariantSeparatorsPath.orEmpty(),
                albumArtist = tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST).orEmpty(),
                trackNo = tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
                    ?.substringBefore('/')?.toIntOrNull() ?: 0,
            )
        } catch (_: RuntimeException) {
            null
        } catch (_: IOException) {
            null
        } finally {
            runCatching { tags.release() }
        }
    }

    fun match(song: SongsModel): LocalTrack? {
        val key = OfflineSongKey.of(song)
        if (key.isBlank()) return null
        val current = index ?: return null
        current.byCatalogKey[key]?.let { return it.copy(catalogKey = key) }
        val track = findMatch(song.title, song.singer, song.durationMs.toLong(), song.album) ?: return null
        return track.copy(catalogKey = key)
    }

    private fun findMatch(title: String, artist: String, durationMs: Long, album: String = ""): LocalTrack? {
        val current = index ?: return null
        val normTitle = normalized(title)
        val normArtist = normalized(artist)
        if (normTitle.isBlank()) return null
        val candidates = current.byTitle[normTitle] ?: return null
        val filtered = candidates.filter { candidate ->
            val durationOk = durationMs <= 0 || candidate.durationMs <= 0 ||
                kotlin.math.abs(candidate.durationMs - durationMs) <= 3_000
            val artistOk = normArtist.isBlank() || normalized(candidate.artist) == normArtist ||
                normalized(candidate.artist).contains(normArtist) || normArtist.contains(normalized(candidate.artist))
            durationOk && artistOk
        }
        return filtered.singleOrNull()
            ?: filtered.filter { album.isNotBlank() && normalized(it.album) == normalized(album) }.singleOrNull()
            ?: filtered.firstOrNull()
    }

    /** Looks up a folder track's metadata by its playback URI (SAF or `file://`). */
    private fun metaForUri(uri: Uri): TrackMeta? = index?.metaByUri?.get(uri.toString())

    /** Looks up a folder track's metadata by title/artist/duration. */
    private fun metaForTrack(title: String, artist: String, durationMs: Long): TrackMeta? {
        val t = findMatch(title, artist, durationMs) ?: return null
        return index?.metaByUri?.get(t.uri.toString())
    }

    /** True when the track at [uri] belongs to the connected folder and has a sibling `.lrc`. */
    fun hasSidecarLrc(uri: Uri): Boolean = metaForUri(uri)?.lrcUri != null

    /** Reads a sibling `<basename>.lrc` file for the audio track matching the given metadata. */
    fun readSidecarLrcForMeta(context: Context, title: String, artist: String, durationMs: Long): String? {
        val meta = metaForTrack(title, artist, durationMs) ?: return null
        return readSidecarLrc(context, meta)
    }

    /** Reads a sibling `<basename>.lrc` file for the given audio track URI. */
    fun readSidecarLrc(context: Context, uri: Uri): String? {
        val meta = metaForUri(uri) ?: return null
        return readSidecarLrc(context, meta)
    }

    private fun readSidecarLrc(context: Context, meta: TrackMeta): String? {
        val lrcUri = meta.lrcUri ?: run {
            val tree = meta.treeUri
            val parent = meta.parentDocId
            if (tree != null && parent != null) {
                SafDownloadDir.findSiblingLrc(context, tree, parent, meta.displayName)
            } else {
                meta.file?.let { f -> File(f.parentFile, "${f.nameWithoutExtension}.lrc").takeIf { it.isFile }?.let(Uri::fromFile) }
            }
        } ?: return null
        return if (lrcUri.scheme == "file") {
            runCatching { File(lrcUri.path.orEmpty()).takeIf { it.isFile }?.readText(Charsets.UTF_8) }.getOrNull()
        } else {
            SafDownloadDir.readText(context, lrcUri)
        }?.takeIf { it.isNotBlank() }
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
        val meta = metaForTrack(title, artist, durationMs) ?: return false
        return saveSidecarLrc(context, meta, lrcText, overwrite)
    }

    /**
     * Saves [lrcText] as `<basename>.lrc` next to [uri] in the connected folder.
     */
    fun saveSidecarLrc(
        context: Context,
        uri: Uri,
        lrcText: String,
        overwrite: Boolean = false,
    ): Boolean {
        if (lrcText.isBlank()) return false
        val meta = metaForUri(uri) ?: return false
        return saveSidecarLrc(context, meta, lrcText, overwrite)
    }

    private fun saveSidecarLrc(context: Context, meta: TrackMeta, lrcText: String, overwrite: Boolean): Boolean {
        if (!overwrite && meta.lrcUri != null) return false
        val tree = meta.treeUri
        val parent = meta.parentDocId
        val savedUri: Uri? = if (tree != null && parent != null) {
            if (!SafDownloadDir.hasWriteAccess(context, tree)) return false
            if (!overwrite && SafDownloadDir.findSiblingLrc(context, tree, parent, meta.displayName) != null) return false
            SafDownloadDir.writeSiblingLrc(context, tree, parent, meta.displayName, lrcText)
        } else {
            val file = meta.file ?: return false
            val parentDir = file.parentFile ?: return false
            if (!parentDir.canWrite()) return false
            val sidecar = File(parentDir, "${file.nameWithoutExtension}.lrc")
            if (!overwrite && sidecar.isFile) return false
            runCatching {
                writeTextSafely(sidecar, lrcText, sync = false)
                Uri.fromFile(sidecar)
            }.getOrNull()
        }
        if (savedUri != null) {
            val current = index
            if (current != null) {
                val updated = current.metaByUri.toMutableMap()
                updated[meta.uri.toString()] = meta.copy(lrcUri = savedUri)
                index = current.copy(metaByUri = updated)
            }
            return true
        }
        return false
    }
}
