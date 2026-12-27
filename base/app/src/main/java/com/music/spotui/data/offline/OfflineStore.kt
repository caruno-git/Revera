package com.music.spotui.data.offline
import app.myspoti.host.android.AppLog

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.preferences.DownloadFolderPref
import com.music.spotui.data.preferences.getCustomDownloadTreeUri
import com.music.spotui.data.preferences.isPublicDownloads
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A song kept for offline listening, in the app's private storage. */
data class OfflineTrack(
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: String,
    val durationMs: Long,
    val coverUrl: String,
    /** Audio file name in [OfflineStore]'s audio folder. */
    val file: String,
    /** Cover file name in the covers folder, empty when it could not be fetched. */
    val cover: String,
    /** Where the audio came from (the download-source extension's provider, or "podcast"). */
    val source: String,
    /** The extension found the file by the song's ISRC (older downloads: checked against a preview). */
    val verified: Boolean,
    val bytes: Long,
    val addedAt: Long,
    /**
     * Music or podcast episode. Entries written before this field existed are music, so an
     * older index stays valid (and its files are not swept as strays).
     */
    val kind: String = KIND_MUSIC,
    /**
     * The id of the download-source extension that supplied the file. Null when unknown: a
     * podcast episode, or a download made before this field existed.
     */
    val providerId: String? = null,
    /**
     * The download-source extension's own quality setting when the file was fetched
     * ("Quality: FLAC", manifest `role: quality`), for Stats for nerds; null without one.
     */
    val extensionQuality: String? = null,
    /**
     * The audio file lives in the phone's Download folder (Download/Orpheon), not the private store:
     * downloaded while "visible files" was on. Older entries are private (false).
     */
    val public: Boolean = false,
    /** Requested level when an explicitly permitted fallback was saved. */
    val qualityFallback: String? = null,
    /** SAF `content://` document URI when stored in a user-selected folder or SD card; null for file-based storage. */
    val contentUri: String? = null,
    /** SAF tree URI of the user-selected folder holding [contentUri], used for access checks and `.lrc` cleanup. */
    val treeUri: String? = null,
    /** Legacy direct directory path for visible files written outside `Download/Revera`. */
    val publicDirectory: String? = null,
) {
    val isEpisode: Boolean get() = kind == KIND_PODCAST
    val isSaf: Boolean get() = !contentUri.isNullOrBlank()

    fun toJson(): JSONObject = JSONObject()
        .put("id", trackId).put("title", title).put("artist", artist).put("album", album)
        .put("albumId", albumId).put("duration", durationMs).put("coverUrl", coverUrl)
        .put("file", file).put("cover", cover).put("source", source).put("verified", verified)
        .put("bytes", bytes).put("added", addedAt).put("kind", kind)
        .put("public", public)
        .apply { qualityFallback?.let { put("qualityFallback", it) } }
        .apply { providerId?.let { put("providerId", it) } }
        .apply { extensionQuality?.let { put("extQuality", it) } }
        .apply { contentUri?.let { put("contentUri", it) } }
        .apply { treeUri?.let { put("treeUri", it) } }
        .apply { publicDirectory?.let { put("publicDirectory", it) } }

    companion object {
        const val KIND_MUSIC = "MUSIC"
        const val KIND_PODCAST = "PODCAST"

        fun fromJson(o: JSONObject) = OfflineTrack(
            trackId = o.getString("id"), title = o.optString("title"), artist = o.optString("artist"),
            album = o.optString("album"), albumId = o.optString("albumId"), durationMs = o.optLong("duration"),
            coverUrl = o.optString("coverUrl"), file = o.getString("file"), cover = o.optString("cover"),
            source = o.optString("source"), verified = o.optBoolean("verified"), bytes = o.optLong("bytes"),
            addedAt = o.optLong("added"),
            // Absent in an index written before podcasts: those entries are all music.
            kind = o.optString("kind").ifBlank { KIND_MUSIC },
            // Absent in an index written before it was kept: unknown.
            providerId = o.optString("providerId").ifBlank { null },
            extensionQuality = o.optString("extQuality").ifBlank { null },
            // Absent in an index written before visible files: those entries are all private.
            public = o.optBoolean("public"),
            qualityFallback = o.optString("qualityFallback").ifBlank { null },
            // Absent in an index written before custom SAF folders: file-based storage.
            contentUri = o.optString("contentUri").ifBlank { null },
            treeUri = o.optString("treeUri").ifBlank { null },
            publicDirectory = o.optString("publicDirectory").ifBlank { null },
        )
    }
}

/** One download-source extension attempted for a track download (id + display name). */
data class TriedDownloadSource(val id: String, val name: String)

/** Where a download stands, for the badges and buttons. */
sealed interface OfflineStatus {
    data object Queued : OfflineStatus
    /** [progress] 0..1, or -1 while the source is looked up / checked. */
    data class Downloading(val progress: Float) : OfflineStatus
    data object Done : OfflineStatus
    /** No recording that matches the Spotify track was found. */
    data class Unavailable(
        val reason: String? = null,
        val triedSources: List<TriedDownloadSource> = emptyList(),
    ) : OfflineStatus
    /** Network, provider, quality, or storage error: can be tried again. */
    data class Failed(
        val reason: String? = null,
        val triedSources: List<TriedDownloadSource> = emptyList(),
    ) : OfflineStatus
}

/**
 * Downloaded songs. Files live in the app's private storage (filesDir/offline), encrypted, so
 * only Myspoti plays them — unless "visible files" is on (see [isPublicAudio]): new songs are
 * then saved in plain in the phone's Download folder (Download/Orpheon), where the file manager and
 * other players see them. Each entry records where its own file is ([OfflineTrack.public]).
 */
object OfflineStore {
    private lateinit var root: File
    private val lock = Any()

    /** Where an [OfflineTrack]'s audio bytes live: a SAF document URI or a local filesystem path. */
    sealed interface AudioLocation {
        data class Saf(val contentUri: String, val treeUri: String?) : AudioLocation
        data class LocalFile(val file: File) : AudioLocation
    }

    /** "Visible files" asked for in Settings (the effective state also needs All files access). */
    @Volatile private var publicPref = false
    /** Custom SAF folder URI selected in Settings; null uses the default private or Download/Revera store. */
    @Volatile private var customTreeUriPref: String? = null

    /** Re-reads the "visible files" and custom SAF folder settings (Settings, and [init]). */
    fun refreshPublicMode(context: Context) {
        appContext = context.applicationContext
        publicPref = isPublicDownloads(context)
        customTreeUriPref = getCustomDownloadTreeUri(context)
        DownloadFolderPref.refresh(context)
    }

    @Volatile private var appContext: Context? = null

    /** True when a custom SAF folder is configured and currently has persisted write access. */
    fun hasCustomTreeAccess(context: Context): Boolean {
        val raw = getCustomDownloadTreeUri(context) ?: return false
        return SafDownloadDir.hasWriteAccess(context, Uri.parse(raw))
    }

    /** Active writable SAF tree URI for new downloads, or null when using default storage. */
    val activeSafTreeUri: Uri?
        get() {
            val ctx = appContext ?: return null
            val raw = customTreeUriPref ?: return null
            val uri = Uri.parse(raw)
            return uri.takeIf { SafDownloadDir.hasWriteAccess(ctx, it) }
        }

    /** True when any indexed download still lives under [treeUri]. */
    fun usesTreeUri(treeUri: String): Boolean = tracks.values.any { it.treeUri == treeUri }

    fun canWritePublic(context: Context): Boolean = when {
        android.os.Build.VERSION.SDK_INT >= 30 -> Environment.isExternalStorageManager()
        android.os.Build.VERSION.SDK_INT <= 28 ->
            context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        else -> false
    }

    /** New songs go to the Download folder in plain files (else private, encrypted). */
    val isPublicAudio: Boolean get() = publicPref && appContext?.let(::canWritePublic) == true

    internal val publicSongDir: File
        @Suppress("DEPRECATION")
        get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Revera")

    private val legacyOrpheonDownloadDir: File
        @Suppress("DEPRECATION")
        get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Orpheon")

    private val legacyPublicSongDir: File
        @Suppress("DEPRECATION")
        get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "Orpheon")

    val songAudioDir: File get() = if (isPublicAudio) publicSongDir else audioDir

    internal fun resolveAudioFile(
        t: OfflineTrack,
        privateDir: File,
        publicDir: File,
        legacyOrpheonDir: File,
        legacyMusicDir: File,
    ): File {
        if (!t.public) return File(privateDir, t.file)
        t.publicDirectory?.takeIf { it.isNotBlank() }?.let { dir ->
            File(dir, t.file).takeIf { it.isFile }?.let { return it }
        }
        return File(publicDir, t.file).takeIf { it.isFile }
            ?: File(legacyOrpheonDir, t.file).takeIf { it.isFile }
            ?: File(legacyMusicDir, t.file)
    }

    internal fun resolveLocation(
        t: OfflineTrack,
        privateDir: File,
        publicDir: File,
        legacyOrpheonDir: File,
        legacyMusicDir: File,
    ): AudioLocation {
        val safUri = t.contentUri?.takeIf { it.isNotBlank() }
        if (safUri != null) return AudioLocation.Saf(safUri, t.treeUri)
        return AudioLocation.LocalFile(resolveAudioFile(t, privateDir, publicDir, legacyOrpheonDir, legacyMusicDir))
    }

    fun audioFile(t: OfflineTrack): File {
        if (!t.public) return File(audioDir, t.file)
        return resolveAudioFile(t, audioDir, publicSongDir, legacyOrpheonDownloadDir, legacyPublicSongDir)
    }

    /** Playback and deletion URI for [t]: SAF `content://` URI when stored via SAF, else `file://`. */
    fun audioUri(t: OfflineTrack): Uri =
        t.contentUri?.takeIf { it.isNotBlank() }?.let(Uri::parse) ?: Uri.fromFile(audioFile(t))

    private fun audioExists(t: OfflineTrack): Boolean {
        val safUri = t.contentUri?.takeIf { it.isNotBlank() }
        if (safUri != null) {
            val ctx = appContext ?: return true
            val tree = t.treeUri?.takeIf { it.isNotBlank() }?.let(Uri::parse)
            // If an SD card is unmounted or tree permission was temporarily lost, preserve the index entry.
            if (tree != null && !SafDownloadDir.hasReadAccess(ctx, tree)) return true
            return SafDownloadDir.exists(ctx, Uri.parse(safUri))
        }
        return (t.public && !isPublicAudio) || audioFile(t).isFile
    }

    /** Downloaded songs by Spotify track id; every screen reads this. */
    val tracks: SnapshotStateMap<String, OfflineTrack> = mutableStateMapOf()
    private val localIdToTrackId = java.util.concurrent.ConcurrentHashMap<Long, String>()
    @Volatile private var indexKnownComplete = false
    /** Songs in the download queue, or whose last attempt did not succeed. */
    val status: SnapshotStateMap<String, OfflineStatus> = mutableStateMapOf()
    /** The download sources a [OfflineStatus.Failed] song waits for (not answering, inactive, still starting), by track id. */
    val notAnswering: SnapshotStateMap<String, String> = mutableStateMapOf()
    val qualityFailures: SnapshotStateMap<String, String> = mutableStateMapOf()

    fun init(context: Context) {
        if (::root.isInitialized) return
        refreshPublicMode(context)
        // Only the private store's files: a file in the Download folder must never be encrypted.
        val plain = load(File(context.filesDir, "offline")).filter { it.parentFile == audioDir }
        // Songs downloaded before encryption existed: encrypted once, in the background. One file at a
        // time under [folderLock], and not after the folder was moved (another account's in its place,
        // where a file of the same name would be read as this one's): what is left goes at the next launch.
        // Skipped while visible files are on: new songs go to Download/ in plain, and the old private
        // files are encrypted again at the next launch with the setting off.
        val start = moves
        if (!isPublicAudio && plain.isNotEmpty()) Thread {
            for (f in plain) {
                val done = synchronized(folderLock) {
                    if (moves != start) return@synchronized false
                    runCatching { OfflineCrypto.encryptInPlace(context.applicationContext, f) }
                        .onFailure { android.util.Log.w("Offline", "could not encrypt ${f.name}: ${it.message}") }
                    true
                }
                if (!done) break
            }
        }.apply { name = "offline-encrypt"; priority = Thread.MIN_PRIORITY }.start()
    }

    /** Held while a downloaded file is encrypted in place, and while the downloads folder is moved. */
    private val folderLock = Any()
    /** How many times the downloads folder was moved (see [moving]). */
    @Volatile private var moves = 0

    /** Runs [block], which moves the downloads folder (OfflineAccounts), never during a file's encryption. */
    internal fun <T> moving(block: () -> T): T = synchronized(folderLock) { moves++; block() }

    /** Reads the downloads folder again (main thread): another account's downloads were put in its place. */
    fun reopen(context: Context) {
        refreshPublicMode(context)
        status.clear()
        load(File(context.filesDir, "offline"))
    }

    /** Reads the downloads in [dir] into [tracks]; returns the audio files of the songs found. */
    internal fun load(dir: File): List<File> {
        root = dir
        tracks.clear()
        localIdToTrackId.clear()
        indexKnownComplete = false
        audioDir.mkdirs(); coverDir.mkdirs()
        // The index lists only finished files; anything else in the folders is a leftover.
        // An index that cannot be read fully is never trusted to delete anything: the last
        // good copy is used instead, and if that fails too the files are all kept. Only the
        // index itself, read in full, sweeps leftovers: the last good copy is older and lacks
        // the songs added since, so with it (or with no index) the files it does not list are
        // moved to the recovered folder, which nothing deletes, rather than swept by a later load.
        val read = readIndex(indexFile) ?: run {
            if (indexFile.exists()) {
                runCatching { indexFile.copyTo(File(root, "index.corrupt-${System.currentTimeMillis()}.json"), overwrite = true) }
                runCatching { android.util.Log.w("Offline", "download index unreadable; using the backup, no file deleted") }
            }
            readIndex(backupFile)
        }
        val list = read?.tracks.orEmpty()
        // A public or unmounted SAF file cannot be checked without access: keep the entry rather
        // than dropping it from the index (it comes back when access or the SD card returns).
        // Never sweep user-selected SAF directories, which may contain the user's own files.
        val kept = list.filter(::audioExists)
        kept.forEach {
            tracks[it.trackId] = it
            localIdToTrackId[localIdOf(it.trackId)] = it.trackId
        }
        val names = kept.filter { !it.public && !it.isSaf }.map { it.file }.toSet()
        val covers = kept.map { it.cover }.toSet()
        if (read != null && read.complete && read.file == indexFile) {
            indexKnownComplete = true
            if (kept.size != list.size) writeIndex()
            audioDir.listFiles()?.forEach { if (it.name !in names) it.delete() }
            coverDir.listFiles()?.forEach { if (it.name !in covers) it.delete() }
            val lyrics = kept.map { lyricsName(it.trackId) }.toSet()
            lyricsDir.listFiles()?.forEach { if (it.name !in lyrics) it.delete() }
        } else {
            val aside = keepAside(audioDir, names, File(recoveredDir, "audio")) +
                keepAside(coverDir, covers, File(recoveredDir, "covers"))
            if (aside > 0) runCatching { AppLog.d("offline: download index not read in full; $aside files the index does not list kept in ${recoveredDir.name}/") }
            if (read != null && read.complete) writeIndex()
        }
        return kept.filter { !it.isSaf }.map { audioFile(it) }
    }

    /**
     * Moves the files of [from] not in [listed] to [to], under another name when one is in the way;
     * returns how many. A file that cannot be moved stays where it is.
     */
    private fun keepAside(from: File, listed: Set<String>, to: File): Int =
        from.listFiles()?.filter { it.name !in listed }?.count { f ->
            to.mkdirs()
            val target = File(to, f.name).takeUnless { it.exists() } ?: File(to, "${System.currentTimeMillis()}-${f.name}")
            f.renameTo(target)
        } ?: 0

    val audioDir: File get() = File(root, "audio")
    val coverDir: File get() = File(root, "covers")
    /** The lyrics kept with the downloaded songs (see LyricsApi.keepForOffline), one file each. */
    private val lyricsDir: File get() = File(root, "lyrics")
    private fun lyricsName(trackId: String) = "$trackId.json"

    /** Where [trackId]'s lyrics are kept with its download; null for no id, one unfit for a file name, or before [init]. */
    fun lyricsFile(trackId: String): File? =
        if (!::root.isInitialized || !trackId.matches(SAFE_ID)) null else File(lyricsDir, lyricsName(trackId))

    private val SAFE_ID = Regex("[A-Za-z0-9_-]{1,64}")
    private val indexFile: File get() = File(root, "index.json")
    /** The index before the last write, the fallback when [indexFile] is damaged. */
    private val backupFile: File get() = File(root, "index.json.bak")
    /** Files an index read only in part (or its older copy) did not list: kept, never swept. */
    internal val recoveredDir: File get() = File(root, "recovered")
    internal val pendingFile: File get() = File(root, "pending.json")
    /** The podcast queue: kept apart so a restart resumes episodes without touching music. */
    internal val podcastPendingFile: File get() = File(root, "podcasts-pending.json")
    val tmpDir: File get() = File(root, "tmp").apply { mkdirs() }

    fun isDownloaded(trackId: String) = trackId.isNotBlank() && tracks.containsKey(trackId)

    /** What the UI shows for a track: downloaded, in the queue, failed… or nothing. */
    fun statusOf(trackId: String): OfflineStatus? =
        if (isDownloaded(trackId)) OfflineStatus.Done else status[trackId]

    fun add(t: OfflineTrack) {
        synchronized(lock) {
            tracks[t.trackId] = t
            localIdToTrackId[localIdOf(t.trackId)] = t.trackId
            status.remove(t.trackId)
            writeIndex()
        }
    }

    /** Replaces an existing indexed entry in place (used after migrating storage location). */
    fun replace(t: OfflineTrack) {
        synchronized(lock) {
            tracks[t.trackId] = t
            localIdToTrackId[localIdOf(t.trackId)] = t.trackId
            writeIndex()
        }
    }

    private fun deleteTrackAudio(t: OfflineTrack) {
        val safUri = t.contentUri?.takeIf { it.isNotBlank() }
        if (safUri != null) {
            val ctx = appContext ?: return
            SafDownloadDir.deleteDocument(ctx, Uri.parse(safUri), t.treeUri?.takeIf { it.isNotBlank() }?.let(Uri::parse), t.file)
            return
        }
        if (t.public) {
            val file = audioFile(t)
            file.delete()
            File(file.parentFile, "${file.nameWithoutExtension}.lrc").takeIf { it.isFile }?.delete()
            return
        }
        audioFile(t).delete()
    }

    fun remove(trackId: String) {
        synchronized(lock) {
            val t = tracks.remove(trackId) ?: return
            localIdToTrackId.remove(localIdOf(trackId))
            deleteTrackAudio(t)
            if (t.cover.isNotBlank()) File(coverDir, t.cover).delete()
            lyricsFile(trackId)?.delete()
            writeIndex()
            deleted(listOf(t))
        }
    }

    fun removeAll() {
        synchronized(lock) {
            val all = tracks.values.toList()
            tracks.clear()
            localIdToTrackId.clear()
            status.clear()
            audioDir.listFiles()?.forEach { it.delete() }
            // Shared folders can hold user-owned audio and .lrc sidecars: delete only indexed files.
            all.filter { it.public || it.isSaf }.forEach(::deleteTrackAudio)
            coverDir.listFiles()?.forEach { it.delete() }
            lyricsDir.listFiles()?.forEach { it.delete() }
            writeIndex()
            deleted(all)
        }
    }

    /**
     * Downloads [gone] were deleted: the local player's queue stops pointing at their files (see
     * LocalPlayer.downloadsDeleted), on the main thread. Their file, and the song each one is.
     */
    private fun deleted(gone: List<OfflineTrack>) {
        if (gone.isEmpty()) return
        val songs = gone.associate { audioUri(it).toString() to toSong(it) }
        android.os.Handler(android.os.Looper.getMainLooper()).post { com.music.spotui.di.LocalPlayer.downloadsDeleted(songs) }
        if (gone.any { it.public || it.isSaf }) appContext?.let(com.music.spotui.data.local.MediaLibrary::refresh)
    }

    fun totalBytes(): Long = tracks.values.sumOf { it.bytes }

    fun importedTracks(): List<LocalTrack> {
        val managedUris = tracks.values.asSequence().filter { it.public || it.isSaf }.map { audioUri(it).toString() }.toSet()
        val managedNames = tracks.values.asSequence().filter { it.public && !it.isSaf }.map { it.file }.toSet()
        return com.music.spotui.data.local.MediaLibrary.imported(managedUris, managedNames)
    }

    fun libraryBytes(): Long = totalBytes() + importedTracks().sumOf { it.fileBytes }

    fun playbackStatus(song: SongsModel): OfflineStatus? =
        if (com.music.spotui.data.local.MediaLibrary.match(song) != null) OfflineStatus.Done
        else statusOf(OfflineSongKey.of(song))

    /** Reads a sibling `<basename>.lrc` sidecar for an indexed download (SAF or public file). */
    fun readSidecarLrc(trackId: String): String? {
        val t = tracks[trackId] ?: return null
        val ctx = appContext ?: return null
        val safUri = t.contentUri?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        if (safUri != null) {
            return com.music.spotui.data.local.MediaLibrary.readSidecarLrc(ctx, safUri)
                ?: t.treeUri?.takeIf { it.isNotBlank() }?.let(Uri::parse)?.let { tree ->
                    val rootDoc = runCatching { android.provider.DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return@let null
                    SafDownloadDir.findSiblingLrc(ctx, tree, rootDoc, t.file)?.let { SafDownloadDir.readText(ctx, it) }
                }?.takeIf { it.isNotBlank() }
        }
        if (t.public) {
            val file = audioFile(t)
            val sidecar = File(file.parentFile, "${file.nameWithoutExtension}.lrc")
            if (sidecar.isFile) return runCatching { sidecar.readText(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() }
        }
        return null
    }

    /** Saves `<basename>.lrc` sidecar next to a SAF or public download if missing (or when [overwrite]). */
    fun saveSidecarLrc(trackId: String, lrcText: String, overwrite: Boolean = false): Boolean {
        if (lrcText.isBlank()) return false
        val t = tracks[trackId] ?: return false
        val ctx = appContext ?: return false
        val safUri = t.contentUri?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        if (safUri != null) {
            if (com.music.spotui.data.local.MediaLibrary.saveSidecarLrc(ctx, safUri, lrcText, overwrite)) return true
            val tree = t.treeUri?.takeIf { it.isNotBlank() }?.let(Uri::parse) ?: return false
            if (!SafDownloadDir.hasWriteAccess(ctx, tree)) return false
            val rootDoc = runCatching { android.provider.DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return false
            if (!overwrite && SafDownloadDir.findSiblingLrc(ctx, tree, rootDoc, t.file) != null) return false
            return SafDownloadDir.writeSiblingLrc(ctx, tree, rootDoc, t.file, lrcText) != null
        }
        if (t.public) {
            val file = audioFile(t)
            val parent = file.parentFile ?: return false
            if (!parent.canWrite()) return false
            val sidecar = File(parent, "${file.nameWithoutExtension}.lrc")
            if (!overwrite && sidecar.isFile) return false
            return runCatching {
                com.music.spotui.data.writeTextSafely(sidecar, lrcText, sync = false)
                true
            }.getOrDefault(false)
        }
        return false
    }

    /** A working internet connection (else downloaded songs play from the phone). */
    fun isOnline(context: Context): Boolean = com.music.spotui.data.NetworkStatus.isOnline(context)

    /** Downloaded songs, newest first. */
    fun list(): List<OfflineTrack> = tracks.values.sortedByDescending { it.addedAt }

    fun coverFile(t: OfflineTrack): File? = t.cover.takeIf { it.isNotBlank() }?.let { File(coverDir, it) }?.takeIf { it.isFile }

    /** For the local player (player, mini player, notification…). */
    fun toLocalTrack(t: OfflineTrack) = LocalTrack(
        id = localIdOf(t.trackId),
        uri = audioUri(t),
        title = t.title,
        artist = t.artist,
        album = t.album,
        durationMs = t.durationMs,
        artUri = coverFile(t)?.let { Uri.fromFile(it) } ?: Uri.parse(app.myspoti.host.android.Covers.large(t.coverUrl)),
        speech = t.isEpisode,
    )

    fun toSong(t: OfflineTrack) = SongsModel(
        id = "track:${t.trackId}".hashCode() and 0x7fffffff,
        title = t.title, album = t.album, singer = t.artist,
        coverUri = coverFile(t)?.let { Uri.fromFile(it).toString() } ?: t.coverUrl,
        // An episode is keyed "episode:<id>" and must keep that url (playback, download state);
        // it has no Spotify track id, and giving it one would send it down the track paths.
        url = if (t.isEpisode) t.trackId else OfflineSongKey.ytmUri(t.trackId)?.let { "catalog:$it" } ?: "spotify:track:${t.trackId}",
        spotifyTrackId = if (t.isEpisode || OfflineSongKey.ytmUri(t.trackId) != null) "" else t.trackId,
        durationMs = t.durationMs.toInt(), albumId = t.albumId,
    )

    /** Negative, so it never collides with a MediaStore id (Local Files). */
    fun localIdOf(trackId: String): Long = -1L - (trackId.hashCode().toLong() and 0x7fffffffL)

    /** The downloaded track a local id plays, or null for files outside the downloads. */
    fun byLocalId(id: Long): OfflineTrack? =
        localIdToTrackId[id]?.let { tracks[it] } ?: tracks.values.firstOrNull { localIdOf(it.trackId) == id }

    /** An index read from [file]; [complete] is false when some entries could not be read. */
    internal class IndexRead(val file: File, val tracks: List<OfflineTrack>, val complete: Boolean)

    /** [file] read, an empty index when it does not exist, null when it cannot be parsed. */
    internal fun readIndex(file: File): IndexRead? {
        if (!file.exists()) return if (file == indexFile && !backupFile.exists()) IndexRead(file, emptyList(), true) else null
        return runCatching {
            val a = JSONArray(file.readText())
            val all = (0 until a.length()).map { runCatching { OfflineTrack.fromJson(a.getJSONObject(it)) }.getOrNull() }
            IndexRead(file, all.filterNotNull(), all.none { it == null })
        }.getOrNull()
    }

    private fun writeIndex() {
        val a = JSONArray()
        tracks.values.forEach { a.put(it.toJson()) }
        if (indexFile.exists() && (indexKnownComplete || readIndex(indexFile)?.complete == true)) {
            runCatching { indexFile.copyTo(backupFile, overwrite = true) }
        }
        // A failed write keeps the last good index (and its backup) rather than a half-moved one.
        runCatching {
            com.music.spotui.data.writeTextSafely(indexFile, a.toString())
            indexKnownComplete = true
        }.onFailure { AppLog.d("offline: index not saved: ${it.message}") }
    }
}
