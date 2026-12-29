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
import java.io.IOException
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.EnumSet
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Recursive O(N) local music scanner with folder exclusion, single-pass `.lrc` sidecar indexing,
 * incremental metadata caching (`local-library.json`), album/artist/folder grouping, and cover-art loading.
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

    private data class DiscoveredAudioFile(
        val file: File,
        val parentKey: String,
        val baseName: String,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
    )

    private val metadataIndex = ConcurrentHashMap<String, DesktopLocalTrack>()
    private val persistLock = Any()
    @Volatile
    private var lastPersistedTracks: List<DesktopLocalTrack>? = null

    internal val lastScanTagReads = AtomicInteger(0)
    internal val cachePersistCount = AtomicInteger(0)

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

        val visitedDirs = HashSet<String>()
        val discoveredFiles = ArrayList<DiscoveredAudioFile>()
        val exactLrcByKey = HashMap<String, String>()
        val foldedLrcByKey = HashMap<String, String>()

        for (dirPath in directories) {
            val trimmed = dirPath.trim()
            if (trimmed.isEmpty()) continue
            val rootDir = File(trimmed)
            if (rootDir.isDirectory) {
                walkDirectorySinglePass(
                    rootDir = rootDir,
                    excludedFolders = normalizedExcluded,
                    visitedDirs = visitedDirs,
                    audioOut = discoveredFiles,
                    exactLrcOut = exactLrcByKey,
                    foldedLrcOut = foldedLrcByKey,
                )
            }
        }

        var tagReads = 0
        val nextIndex = HashMap<String, DesktopLocalTrack>(discoveredFiles.size)
        val tracks = discoveredFiles.map { discovered ->
            val canonical = runCatching { discovered.file.canonicalPath }.getOrElse { discovered.file.absolutePath }
            val fileKey = normalizeFileKey(canonical)
            val lrcPath = exactLrcByKey["${discovered.parentKey}/${discovered.baseName}"]
                ?: foldedLrcByKey["${discovered.parentKey}/${discovered.baseName.lowercase(Locale.ROOT)}"]
            val cached = metadataIndex[fileKey]
            val resolved = if (cached != null &&
                cached.sizeBytes == discovered.sizeBytes &&
                cached.lastModifiedMs == discovered.lastModifiedMs
            ) {
                if (cached.lrcPath == lrcPath) cached else cached.copy(lrcPath = lrcPath)
            } else {
                tagReads += 1
                DesktopAudioTagReader.readTrack(
                    file = discovered.file,
                    canonicalPath = canonical,
                    sizeBytes = discovered.sizeBytes,
                    lastModifiedMs = discovered.lastModifiedMs,
                    sidecarLrcPath = lrcPath,
                    sidecarResolved = true,
                )
            }
            nextIndex[fileKey] = resolved
            resolved
        }.sortedWith(TRACK_COMPARATOR)

        lastScanTagReads.set(tagReads)
        metadataIndex.putAll(nextIndex)

        val scanTimeMs = clock()
        val built = buildSnapshot(tracks, scanning = false, lastScanMs = scanTimeMs)
        _snapshot.value = built
        persistLibraryIfChanged(tracks, scanTimeMs)
        built
    }

    override fun readCoverArt(trackPath: String): ByteArray? {
        if (trackPath.isBlank()) return null
        val file = File(trackPath)
        DesktopAudioTagReader.readCoverArt(file)?.takeIf { it.isNotEmpty() }?.let { return it }
        return readFolderCoverArt(file.parentFile)
    }

    private fun walkDirectorySinglePass(
        rootDir: File,
        excludedFolders: Set<String>,
        visitedDirs: MutableSet<String>,
        audioOut: MutableList<DiscoveredAudioFile>,
        exactLrcOut: MutableMap<String, String>,
        foldedLrcOut: MutableMap<String, String>,
    ) {
        val visitor = object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                val dirKey = normalizeFolderPath(dir.toString()) ?: return FileVisitResult.SKIP_SUBTREE
                if (isExcluded(dirKey, excludedFolders)) return FileVisitResult.SKIP_SUBTREE
                if (!visitedDirs.add(dirKey)) return FileVisitResult.SKIP_SUBTREE
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (!attrs.isRegularFile) return FileVisitResult.CONTINUE
                val fileName = file.fileName?.toString() ?: return FileVisitResult.CONTINUE
                val dotIdx = fileName.lastIndexOf('.')
                if (dotIdx <= 0 || dotIdx >= fileName.lastIndex) return FileVisitResult.CONTINUE

                val baseName = fileName.substring(0, dotIdx)
                val rawExt = fileName.substring(dotIdx + 1)
                val ext = rawExt.lowercase(Locale.ROOT)
                val parentKey = normalizeFileKey(file.parent?.toString().orEmpty())

                if (ext == LRC_EXT) {
                    val absPath = file.toFile().absolutePath
                    if (rawExt == LRC_EXT) {
                        exactLrcOut["$parentKey/$baseName"] = absPath
                    }
                    foldedLrcOut.putIfAbsent("$parentKey/${baseName.lowercase(Locale.ROOT)}", absPath)
                } else if (ext in DesktopAudioTagReader.SUPPORTED_EXTENSIONS) {
                    audioOut.add(
                        DiscoveredAudioFile(
                            file = file.toFile(),
                            parentKey = parentKey,
                            baseName = baseName,
                            sizeBytes = attrs.size(),
                            lastModifiedMs = attrs.lastModifiedTime().toMillis(),
                        ),
                    )
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException?): FileVisitResult =
                FileVisitResult.CONTINUE
        }

        runCatching {
            Files.walkFileTree(
                rootDir.toPath(),
                EnumSet.of(FileVisitOption.FOLLOW_LINKS),
                MAX_SCAN_DEPTH,
                visitor,
            )
        }.onFailure { err ->
            logger?.debug(LOG_TAG, "Directory walk failed for ${rootDir.path}: ${err.message}")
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
            val attrs = runCatching {
                Files.readAttributes(f.toPath(), BasicFileAttributes::class.java)
            }.getOrNull() ?: continue
            if (attrs.isRegularFile && attrs.size() in 1L..MAX_FOLDER_COVER_BYTES) {
                return runCatching { Files.readAllBytes(f.toPath()) }.getOrNull()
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
        val sorted = cached.tracks.sortedWith(TRACK_COMPARATOR)
        for (track in sorted) {
            metadataIndex[normalizeFileKey(track.path)] = track
        }
        lastPersistedTracks = sorted
        _snapshot.value = buildSnapshot(sorted, scanning = false, lastScanMs = cached.lastScanMs)
    }

    private fun persistLibraryIfChanged(tracks: List<DesktopLocalTrack>, lastScanMs: Long) {
        val cacheFile = File(paths.dataDir, CACHE_FILE)
        synchronized(persistLock) {
            if (tracks == lastPersistedTracks && cacheFile.isFile) {
                return
            }
            runCatching {
                paths.ensureDirectories()
                val payload = JSON.encodeToString(
                    CachedLocalLibrary.serializer(),
                    CachedLocalLibrary(lastScanMs = lastScanMs, tracks = tracks),
                )
                DesktopAtomicFiles.writeText(cacheFile, payload)
                lastPersistedTracks = tracks
                cachePersistCount.incrementAndGet()
            }.onFailure { err ->
                logger?.warn(LOG_TAG, "Failed to persist local music cache", err)
            }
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
        val slashed = path.replace('\\', '/').trimEnd('/')
        return if (IS_WINDOWS) slashed.lowercase(Locale.ROOT) else slashed
    }

    companion object {
        private const val LOG_TAG = "DesktopLocalMusic"
        private const val CACHE_FILE = "local-library.json"
        private const val LRC_EXT = "lrc"
        private const val MAX_SCAN_DEPTH = 32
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
