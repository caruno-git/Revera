package com.music.spotui.data.local

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun mediaFolder(path: String?, storageRoot: String?): String {
    if (storageRoot == null) return path.orEmpty()
    val folder = path.orEmpty().removePrefix("$storageRoot/").substringBeforeLast('/', "")
    return if (folder.isEmpty()) "" else "$folder/"
}

/** An audio file on this device (MediaStore), played by [com.music.spotui.di.LocalPlayer]. */
data class LocalTrack(
    val id: Long,
    val uri: Uri,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val artUri: Uri,
    /** The file's folder on the phone, e.g. "Music/Album/" (MediaStore relative path). */
    val folder: String = "",
    /**
     * A Live Radio station (radio/ module) wrapped as a one-item "queue", not a file on this
     * phone: [id] is below both MediaStore's ids and the downloads' (see RadioPlayer.stableId)
     * and [uri] is the stream's address. This is how Radio shows in the mini player,
     * the full player, the notification and the lock screen exactly as a Local Files song does,
     * with no separate player or session of its own.
     */
    val isRadio: Boolean = false,
    /** MediaStore's track number (disc × 1000 + track), 0 unknown (streams and downloads have none). */
    val trackNo: Int = 0,
    /** A podcast episode or an audiobook (spoken word): AutoMix leaves it whole unless asked. */
    val speech: Boolean = false,
    /** The stream's MIME type when its address does not tell it (an HLS radio station), null otherwise. */
    val mimeType: String? = null,
    val albumArtist: String = "",
    val albumId: Long = 0,
    val year: Int? = null,
    val catalogKey: String = "",
    val fileBytes: Long = 0,
)

/** The device's music files, read through MediaStore (no file access beyond audio). */
object LocalMusic {
    /** Audio read permission for this Android version. */
    val permission: String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

    fun hasPermission(context: Context) =
        MediaLibrary.hasAccess(context) || hasMediaPermission(context)

    internal fun hasMediaPermission(context: Context) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    @Volatile private var cache: List<Pair<String, LocalTrack>>? = null

    /** The tracks shown in Local Files: all of them but those of the folders left out ([LocalFolders]). */
    suspend fun tracks(context: Context, refresh: Boolean = false): List<LocalTrack> {
        if (MediaLibrary.hasAccess(context)) {
            return MediaLibrary.tracks(context, refresh)
        }
        val all = allTracks(context, refresh)
        val out = LocalFolders.excluded(context, all.map { it.folder }.toSet())
        return if (out.isEmpty()) all else all.filter { it.folder !in out }
    }

    /** Every folder holding music, with its number of tracks, by name. */
    suspend fun folders(context: Context): List<Pair<String, Int>> =
        (if (MediaLibrary.hasAccess(context)) MediaLibrary.tracks(context)
         else allTracks(context)).groupingBy { it.folder }.eachCount().toList().sortedBy { it.first.lowercase() }

    private suspend fun allTracks(context: Context, refresh: Boolean = false): List<LocalTrack> =
        readMediaStore(context, refresh = refresh).map { it.second }

    internal suspend fun readMediaStore(context: Context, directory: String? = null, refresh: Boolean = false):
        List<Pair<String, LocalTrack>> = withContext(Dispatchers.IO) {
        if (directory == null && !hasMediaPermission(context)) return@withContext emptyList()
        cache?.takeIf { directory == null && !refresh }?.let { return@withContext it }
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val modern = Build.VERSION.SDK_INT >= 29
        val pathColumn = if (modern) MediaStore.Audio.Media.RELATIVE_PATH else MediaStore.Audio.Media.DATA
        val storageRoot = if (modern) null else android.os.Environment.getExternalStorageDirectory().path
        val prefix = if (modern) "" else "%/"
        val projection = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.ALBUM_ID,
            pathColumn, MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.IS_PODCAST, MediaStore.Audio.Media.YEAR,
        ) + (if (modern) arrayOf(MediaStore.Audio.Media.IS_AUDIOBOOK) else emptyArray()) +
            (if (Build.VERSION.SDK_INT >= 30) arrayOf(MediaStore.Audio.Media.ALBUM_ARTIST) else emptyArray()) +
            (if (directory != null) arrayOf(MediaStore.Audio.Media.SIZE) +
                (if (modern) arrayOf(MediaStore.Audio.Media.DATA) else emptyArray()) else emptyArray())
        val out = ArrayList<Pair<String, LocalTrack>>()
        // Android's index decides what is "music": a phone full of recorded or downloaded audio can
        // come back empty while another player lists those very files (reported: 29 tracks with a
        // third-party player, none here). Anything long enough to be a song is therefore listed too,
        // minus the system folders whose sounds are not music.
        val notSystem = listOf("Ringtones", "Notifications", "Alarms", "Android")
            .joinToString(" AND ") { "$pathColumn NOT LIKE '$prefix$it/%'" }
        val selection = "(${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= 30000)" +
            " OR (${MediaStore.Audio.Media.DURATION} >= 20000" +
            " AND $pathColumn IS NOT NULL AND $notSystem)"
        val albumArtBaseUri = Uri.parse("content://media/external/audio/albumart")
        context.contentResolver.query(
            collection, projection,
            if (directory == null) selection else "substr(${MediaStore.Audio.Media.DATA}, 1, ?) = ?",
            directory?.let { arrayOf(it.length.toString(), it) }, "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC",
        )?.use { c ->
            out.ensureCapacity(c.count.coerceAtLeast(0))
            val iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val iTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val iArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val iAlbum = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val iAlbumArtist = if (Build.VERSION.SDK_INT >= 30) c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ARTIST) else -1
            val iDur = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val iAlbumId = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val iPath = c.getColumnIndexOrThrow(pathColumn)
            val iTrack = c.getColumnIndex(MediaStore.Audio.Media.TRACK)
            val iPodcast = c.getColumnIndex(MediaStore.Audio.Media.IS_PODCAST)
            val iBook = if (modern) c.getColumnIndex(MediaStore.Audio.Media.IS_AUDIOBOOK) else -1
            val iYear = c.getColumnIndex(MediaStore.Audio.Media.YEAR)
            val iData = if (directory != null) c.getColumnIndex(MediaStore.Audio.Media.DATA) else -1
            val iSize = if (directory != null) c.getColumnIndex(MediaStore.Audio.Media.SIZE) else -1
            while (c.moveToNext()) {
                val id = c.getLong(iId)
                val albumId = c.getLong(iAlbumId)
                val artist = c.getString(iArtist)?.takeIf { it != MediaStore.UNKNOWN_STRING }.orEmpty()
                val filePath = if (iData >= 0) c.getString(iData).orEmpty() else ""
                val track = LocalTrack(
                    id = id,
                    uri = ContentUris.withAppendedId(collection, id),
                    title = c.getString(iTitle).orEmpty(),
                    artist = artist,
                    album = c.getString(iAlbum).orEmpty(),
                    albumId = albumId,
                    albumArtist = if (iAlbumArtist >= 0) c.getString(iAlbumArtist).orEmpty() else "",
                    year = if (iYear >= 0) c.getInt(iYear).takeIf { it > 0 } else null,
                    durationMs = c.getLong(iDur),
                    artUri = ContentUris.withAppendedId(albumArtBaseUri, albumId),
                    folder = mediaFolder(c.getString(iPath), storageRoot),
                    trackNo = if (iTrack >= 0 && !c.isNull(iTrack)) c.getInt(iTrack).coerceAtLeast(0) else 0,
                    speech = (iPodcast >= 0 && c.getInt(iPodcast) != 0) || (iBook >= 0 && c.getInt(iBook) != 0),
                    fileBytes = if (iSize >= 0 && !c.isNull(iSize)) c.getLong(iSize) else 0L,
                )
                out += filePath to track
            }
        }
        if (directory == null) cache = out
        out
    }
}


/**
 * Folders left out of Local Files (WhatsApp voice notes and audio, recordings…), chosen in
 * Local Files. Messaging and recording folders start left out; the user decides afterwards.
 */
object LocalFolders {
    private const val PREFS = "local_folders"
    private const val KEY_OUT = "excluded"
    private const val KEY_SEEN = "seen"
    private const val KEY_RULES = "rules"
    /**
     * Messaging, recorder and system-sound folders, matched on a whole folder name: matched
     * anywhere in the path, "call", "voice" or "signal" also hid music folders ("Calling You",
     * "Voices", "Signal Fire" — tester report after beta.9).
     */
    private val defaultOut = Regex("""(?i)whatsapp.*|telegram.*|signal|messenger|recordings?|enregistrements|voice ?(notes|recorder|memos|recordings?)?|notifications|ringtones|alarms|call ?(recordings?|recorder)?|callrecord(ing|ings)?""")
    /** The earlier rule, kept only to take back what it hid on its own. */
    private val oldDefaultOut = Regex("""(?i)whatsapp|telegram|signal|messenger|recordings?|enregistrements|voice|notifications|ringtones|alarms|call""")

    private fun autoOut(folder: String) = folder.split('/').any { defaultOut.matches(it.trim()) }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The folders left out; new messaging / recording folders are added the first time they are seen. */
    fun excluded(context: Context, known: Set<String>): Set<String> {
        val p = prefs(context)
        val out = p.getStringSet(KEY_OUT, emptySet()).orEmpty().toMutableSet()
        // Once: the folders the old rule hid on its own and the new one would not are shown again.
        if (p.getInt(KEY_RULES, 1) < 2) {
            out.removeAll { oldDefaultOut.containsMatchIn(it) && !autoOut(it) }
            p.edit().putStringSet(KEY_OUT, out).putInt(KEY_RULES, 2).apply()
        }
        val seen = p.getStringSet(KEY_SEEN, emptySet()).orEmpty()
        val fresh = known - seen
        if (fresh.isNotEmpty()) {
            out += fresh.filter { autoOut(it) }
            p.edit().putStringSet(KEY_OUT, out).putStringSet(KEY_SEEN, seen + fresh).apply()
        }
        return out
    }

    fun isExcluded(context: Context, folder: String) = folder in prefs(context).getStringSet(KEY_OUT, emptySet()).orEmpty()

    fun set(context: Context, folder: String, shown: Boolean) {
        val p = prefs(context)
        val out = p.getStringSet(KEY_OUT, emptySet()).orEmpty().toMutableSet()
        if (shown) out -= folder else out += folder
        p.edit().putStringSet(KEY_OUT, out).apply()
    }
}
