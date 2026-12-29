package com.music.spotui.data.local

import android.content.Context
import android.database.SQLException
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.SafDownloadDir
import com.music.spotui.data.preferences.DownloadFolderPref
import com.music.spotui.data.preferences.isPublicDownloads
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal sealed interface MediaLibrarySource {
    data class Saf(val treeUri: Uri) : MediaLibrarySource
    data class PublicDir(val directory: File) : MediaLibrarySource
}

internal data class MediaLibraryTrackMeta(
    val uri: Uri,
    val displayName: String,
    val treeUri: Uri? = null,
    val parentDocId: String? = null,
    val lrcUri: Uri? = null,
    val file: File? = null,
)

internal data class MediaLibraryScanResult(
    val entries: Map<String, LocalTrack>,
    val metas: Map<String, MediaLibraryTrackMeta>,
)

internal object MediaLibraryScanner {
    private const val LEGACY_PREFS = "media_library"
    private const val LEGACY_KEY = "folder"

    private data class CachedEntry(
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val track: LocalTrack,
    )

    private val tagCache = ConcurrentHashMap<String, CachedEntry>()

    private val audioExtensions = setOf(
        "aac", "aiff", "aif", "alac", "amr", "ape", "flac", "m4a",
        "m4b", "mp3", "oga", "ogg", "opus", "wav", "wma", "wv", "mp4", "mka", "webm", "3gp",
    )

    fun legacyFolder(context: Context): File? =
        context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
            .getString(LEGACY_KEY, null)?.takeIf { it.isNotBlank() }?.let(::File)

    fun activeSource(context: Context): MediaLibrarySource? {
        val rawTree = DownloadFolderPref.treeUri?.takeIf { it.isNotBlank() }
        if (rawTree != null) {
            val uri = Uri.parse(rawTree)
            // Prefer direct filesystem + MediaStore scan when the SAF tree maps to a readable path (50x faster than SAF IPC).
            val direct = SafDownloadDir.treeToFile(uri)
            if (direct != null && direct.isDirectory && direct.canRead()) {
                return MediaLibrarySource.PublicDir(direct)
            }
            if (SafDownloadDir.hasReadAccess(context, uri)) return MediaLibrarySource.Saf(uri)
        }
        legacyFolder(context)?.takeIf { it.isDirectory && OfflineStore.canWritePublic(context) }?.let {
            return MediaLibrarySource.PublicDir(it)
        }
        if (isPublicDownloads(context) && OfflineStore.canWritePublic(context)) {
            val dir = OfflineStore.publicSongDir
            if (dir.isDirectory) return MediaLibrarySource.PublicDir(dir)
        }
        return null
    }

    suspend fun scan(context: Context, source: MediaLibrarySource): MediaLibraryScanResult {
        val entries = LinkedHashMap<String, LocalTrack>()
        val metas = LinkedHashMap<String, MediaLibraryTrackMeta>()
        when (source) {
            is MediaLibrarySource.Saf -> scanSaf(context, source.treeUri, entries, metas)
            is MediaLibrarySource.PublicDir -> scanPublicDir(context, source.directory, entries, metas)
        }
        return MediaLibraryScanResult(entries, metas)
    }

    private suspend fun scanSaf(
        context: Context,
        treeUri: Uri,
        entries: MutableMap<String, LocalTrack>,
        metas: MutableMap<String, MediaLibraryTrackMeta>,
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
                metas[uriKey] = MediaLibraryTrackMeta(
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
        metas: MutableMap<String, MediaLibraryTrackMeta>,
    ) {
        val indexed = try {
            LocalMusic.readMediaStore(context, directory.path + "/").toMap()
        } catch (_: SecurityException) {
            emptyMap()
        } catch (_: IllegalArgumentException) {
            emptyMap()
        } catch (_: SQLException) {
            emptyMap()
        }
        if (directory.list() == null) {
            for ((path, track) in indexed) {
                if (path.isBlank()) continue
                registerFileEntry(File(path), track, entries, metas)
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
                registerFileEntry(file, track, entries, metas)
            }
        }
    }

    private fun registerFileEntry(
        file: File,
        track: LocalTrack,
        entries: MutableMap<String, LocalTrack>,
        metas: MutableMap<String, MediaLibraryTrackMeta>,
    ) {
        val uriKey = track.uri.toString()
        val lrcFile = File(file.parentFile, "${file.nameWithoutExtension}.lrc").takeIf { it.isFile }
        entries[uriKey] = track
        metas[uriKey] = MediaLibraryTrackMeta(
            uri = track.uri,
            displayName = file.name,
            lrcUri = lrcFile?.let(Uri::fromFile),
            file = file,
        )
    }

    private fun stableId(key: String): Long =
        Long.MIN_VALUE / 2 + (UUID.nameUUIDFromBytes(key.toByteArray()).mostSignificantBits and 0x3fffffffffffffffL)

    private fun readTagsFromUri(context: Context, doc: SafDownloadDir.AudioDocument): LocalTrack? {
        val fallbackTitle = doc.displayName.substringBeforeLast('.', doc.displayName)
        return readTrackTags(
            idKey = doc.uri.toString(),
            uri = doc.uri,
            fileBytes = doc.sizeBytes,
            fallbackTitle = fallbackTitle,
            folder = doc.relativeFolder,
        ) { setDataSource(context, doc.uri) }
    }

    private fun readTagsFromFile(file: File, directory: File): LocalTrack? =
        readTrackTags(
            idKey = file.path,
            uri = Uri.fromFile(file),
            fileBytes = file.length(),
            fallbackTitle = file.nameWithoutExtension,
            folder = file.parentFile?.relativeTo(directory)?.invariantSeparatorsPath.orEmpty(),
        ) { setDataSource(file.path) }

    private fun readTrackTags(
        idKey: String,
        uri: Uri,
        fileBytes: Long,
        fallbackTitle: String,
        folder: String,
        bindSource: MediaMetadataRetriever.() -> Unit,
    ): LocalTrack? {
        val tags = MediaMetadataRetriever()
        return try {
            tags.bindSource()
            if (tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != "yes") return null
            LocalTrack(
                id = stableId(idKey),
                uri = uri,
                fileBytes = fileBytes,
                title = tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty().ifBlank { fallbackTitle },
                artist = tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty(),
                album = tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty(),
                durationMs = tags.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                artUri = Uri.EMPTY,
                folder = folder,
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
}
