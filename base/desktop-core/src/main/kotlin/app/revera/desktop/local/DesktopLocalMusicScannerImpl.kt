/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.local

import app.revera.desktop.contracts.DesktopLocalAlbum
import app.revera.desktop.contracts.DesktopLocalArtist
import app.revera.desktop.contracts.DesktopLocalLibrarySnapshot
import app.revera.desktop.contracts.DesktopLocalMusicScanner
import app.revera.desktop.contracts.DesktopLocalTrack
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.extensions.DesktopAtomicFiles
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale

/**
 * Recursive local music scanner with folder exclusion, incremental metadata caching
 * (`local-library.json`), album/artist/folder indexing, and embedded + folder cover-art loading.
 */
class DesktopLocalMusicScannerImpl(
    private val paths: DesktopPaths,
    private val logger: DesktopLogger? = null,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
) : DesktopLocalMusicScanner {

    @Serializable
    private data class CachedLocalLibrary(
        val lastScanMs: Long = 0L,
        val tracks: List<DesktopLocalTrack> = emptyList(),
    )

    private val _snapshot = MutableStateFlow(DesktopLocalLibrarySnapshot())
    override val snapshot: StateFlow<DesktopLocalLibrarySnapshot> = _snapshot.asStateFlow()

    init {
        loadCachedLibrary()
    }

    override suspend fun scan(
        directories: List<String>,
        excludedFolders: Set<String>,
    ): DesktopLocalLibrarySnapshot = withContext(dispatcher) {
        _snapshot.value = _snapshot.value.copy(scanning = true)

        val normalizedExcluded = excludedFolders
            .mapNotNull { normalizeFolderPath(it) }
            .toSet()
        val previousByPath = _snapshot.value.tracks.associateBy { normalizeFileKey(it.path) }

        val visitedDirs = HashSet<String>()
        val discoveredFiles = ArrayList<File>()
        for (dirPath in directories) {
            val trimmed = dirPath.trim()
            if (trimmed.isEmpty()) continue
            val rootDir = File(trimmed)
            if (rootDir.isDirectory) {
                collectAudioFiles(rootDir, normalizedExcluded, visitedDirs, discoveredFiles)
            }
        }

        val tracks = discoveredFiles.map { file ->
            val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
            val cached = previousByPath[normalizeFileKey(canonical)]
            val lrcPath = DesktopAudioTagReader.findSidecarLrc(file)?.absolutePath
            if (cached != null &&
                cached.sizeBytes == file.length() &&
                cached.lastModifiedMs == file.lastModified() &&
                cached.lrcPath == lrcPath
            ) {
                cached
            } else {
                DesktopAudioTagReader.readTrack(file)
            }
        }.sortedWith(TRACK_COMPARATOR)

        val scanTimeMs = clock()
        val built = buildSnapshot(tracks, scanning = false, lastScanMs = scanTimeMs)
        _snapshot.value = built
        persistLibrary(tracks, scanTimeMs)
        built
    }

    override fun readCoverArt(trackPath: String): ByteArray? {
        if (trackPath.isBlank()) return null
        val file = File(trackPath)
        if (!file.isFile) return null
        DesktopAudioTagReader.readCoverArt(file)?.takeIf { it.isNotEmpty() }?.let { return it }
        return readFolderCoverArt(file.parentFile)
    }

    private fun collectAudioFiles(
        dir: File,
        excludedFolders: Set<String>,
        visitedDirs: MutableSet<String>,
        out: MutableList<File>,
    ) {
        val dirKey = normalizeFolderPath(dir.path) ?: return
        if (isExcluded(dirKey, excludedFolders)) return
        if (!visitedDirs.add(dirKey)) return

        val children = dir.listFiles() ?: return
        for (child in children) {
            when {
                child.isDirectory -> collectAudioFiles(child, excludedFolders, visitedDirs, out)
                DesktopAudioTagReader.isSupportedAudioFile(child) -> out.add(child)
            }
        }
    }

    private fun isExcluded(dirKey: String, excludedFolders: Set<String>): Boolean {
        for (excluded in excludedFolders) {
            if (dirKey == excluded || dirKey.startsWith("$excluded/")) return true
        }
        return false
    }

    private fun buildSnapshot(
        tracks: List<DesktopLocalTrack>,
        scanning: Boolean,
        lastScanMs: Long,
    ): DesktopLocalLibrarySnapshot {
        val albumGroups = LinkedHashMap<Pair<String, String>, MutableList<DesktopLocalTrack>>()
        for (track in tracks) {
            val albumName = track.album.ifBlank { "Unknown Album" }
            val albumArtist = track.albumArtist.ifBlank { track.artist }.ifBlank { "Unknown Artist" }
            val key = albumName.lowercase(Locale.ROOT) to albumArtist.lowercase(Locale.ROOT)
            albumGroups.getOrPut(key) { ArrayList() }.add(track)
        }

        val albums = albumGroups.values.map { group ->
            val sorted = group.sortedWith(ALBUM_TRACK_COMPARATOR)
            val lead = sorted.first()
            val albumName = lead.album.ifBlank { "Unknown Album" }
            val albumArtist = lead.albumArtist.ifBlank { lead.artist }.ifBlank { "Unknown Artist" }
            val year = sorted.firstNotNullOfOrNull { it.year }
            val albumId = "${albumArtist.lowercase(Locale.ROOT)}::${albumName.lowercase(Locale.ROOT)}"
            DesktopLocalAlbum(
                id = albumId,
                name = albumName,
                artist = albumArtist,
                year = year,
                tracks = sorted,
                coverTrackPath = lead.path,
            )
        }.sortedWith(compareBy<DesktopLocalAlbum>({ it.name.lowercase(Locale.ROOT) }, { it.artist.lowercase(Locale.ROOT) }))

        val artistGroups = LinkedHashMap<String, MutableList<DesktopLocalAlbum>>()
        for (album in albums) {
            artistGroups.getOrPut(album.artist.lowercase(Locale.ROOT)) { ArrayList() }.add(album)
        }
        val artists = artistGroups.values.map { artistAlbums ->
            val displayName = artistAlbums.first().artist
            val totalTracks = artistAlbums.sumOf { it.tracks.size }
            DesktopLocalArtist(
                name = displayName,
                albums = artistAlbums.sortedWith(compareBy<DesktopLocalAlbum>({ it.year ?: Int.MAX_VALUE }, { it.name.lowercase(Locale.ROOT) })),
                trackCount = totalTracks,
            )
        }.sortedBy { it.name.lowercase(Locale.ROOT) }

        val folders = tracks
            .groupingBy { it.folder }
            .eachCount()
            .entries
            .map { it.key to it.value }
            .sortedBy { it.first.lowercase(Locale.ROOT) }

        return DesktopLocalLibrarySnapshot(
            tracks = tracks,
            albums = albums,
            artists = artists,
            folders = folders,
            scanning = scanning,
            lastScanMs = lastScanMs,
        )
    }

    private fun readFolderCoverArt(folder: File?): ByteArray? {
        if (folder == null || !folder.isDirectory) return null
        for (candidate in FOLDER_COVER_NAMES) {
            val f = File(folder, candidate)
            if (f.isFile && f.length() in 1L..MAX_FOLDER_COVER_BYTES) {
                return runCatching { f.readBytes() }.getOrNull()
            }
        }
        return null
    }

    private fun loadCachedLibrary() {
        val file = File(paths.dataDir, CACHE_FILE)
        if (!file.isFile) return
        val cached = runCatching {
            JSON.decodeFromString(CachedLocalLibrary.serializer(), file.readText(Charsets.UTF_8))
        }.getOrNull() ?: return
        val existing = cached.tracks.filter { File(it.path).isFile }.sortedWith(TRACK_COMPARATOR)
        _snapshot.value = buildSnapshot(existing, scanning = false, lastScanMs = cached.lastScanMs)
    }

    private fun persistLibrary(tracks: List<DesktopLocalTrack>, lastScanMs: Long) {
        runCatching {
            paths.ensureDirectories()
            val payload = JSON.encodeToString(
                CachedLocalLibrary.serializer(),
                CachedLocalLibrary(lastScanMs = lastScanMs, tracks = tracks),
            )
            DesktopAtomicFiles.writeText(File(paths.dataDir, CACHE_FILE), payload)
        }.onFailure { err ->
            logger?.warn(LOG_TAG, "Failed to persist local music cache", err)
        }
    }

    private fun normalizeFolderPath(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val canonical = runCatching { File(trimmed).canonicalPath }.getOrElse { File(trimmed).absolutePath }
        val slashed = canonical.replace('\\', '/').trimEnd('/')
        return if (IS_WINDOWS) slashed.lowercase(Locale.ROOT) else slashed
    }

    private fun normalizeFileKey(path: String): String {
        val slashed = path.replace('\\', '/')
        return if (IS_WINDOWS) slashed.lowercase(Locale.ROOT) else slashed
    }

    companion object {
        private const val LOG_TAG = "DesktopLocalMusic"
        private const val CACHE_FILE = "local-library.json"
        private const val MAX_FOLDER_COVER_BYTES = 4L * 1024L * 1024L
        private val IS_WINDOWS = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT).contains("win")
        private val FOLDER_COVER_NAMES = listOf("cover.jpg", "cover.png", "folder.jpg", "folder.png", "front.jpg", "front.png")
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        private val TRACK_COMPARATOR: Comparator<DesktopLocalTrack> = compareBy(
            { it.artist.lowercase(Locale.ROOT) },
            { it.album.lowercase(Locale.ROOT) },
            { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE },
            { it.title.lowercase(Locale.ROOT) },
        )

        private val ALBUM_TRACK_COMPARATOR: Comparator<DesktopLocalTrack> = compareBy(
            { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE },
            { it.title.lowercase(Locale.ROOT) },
        )
    }
}
