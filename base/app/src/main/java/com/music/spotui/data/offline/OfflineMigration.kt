package com.music.spotui.data.offline

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.local.MediaLibrary
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Safely migrates existing private encrypted downloads and old public downloads into the
 * user's currently selected SAF folder (or `Download/Revera`), deleting each source file
 * only after the destination write and index update succeed.
 */
object OfflineMigration {
    private const val TAG = "OfflineMigration"

    var running by mutableStateOf(false)
        private set
    var doneCount by mutableIntStateOf(0)
        private set
    var totalCount by mutableIntStateOf(0)
        private set
    var lastMovedCount by mutableIntStateOf(0)
        private set
    var lastFailedCount by mutableIntStateOf(0)
        private set

    fun candidates(context: Context): List<OfflineTrack> {
        val safTree = OfflineStore.activeSafTreeUri
        val targetTreeStr = safTree?.toString()
        val targetDir = safTree?.let(SafDownloadDir::treeToFile)
            ?: if (OfflineStore.isPublicAudio) OfflineStore.publicSongDir else null
        if (safTree == null && targetDir == null) return emptyList()
        return OfflineStore.tracks.values.filter { t ->
            if (t.isEpisode) return@filter false
            if (targetTreeStr != null) {
                if (t.treeUri == targetTreeStr) return@filter false
                if (targetDir != null && t.public && !t.isSaf && OfflineStore.audioFile(t).parentFile == targetDir) return@filter false
                true
            } else {
                !t.isSaf && (!t.public || OfflineStore.audioFile(t).parentFile != targetDir)
            }
        }
    }

    fun pendingCount(context: Context): Int = candidates(context).size

    fun pendingBytes(context: Context): Long = candidates(context).sumOf { it.bytes }

    suspend fun migrateAll(context: Context): Pair<Int, Int> = withContext(Dispatchers.IO) {
        if (running) return@withContext (0 to 0)
        val app = context.applicationContext
        val safTree = OfflineStore.activeSafTreeUri
        val directDir = safTree?.let(SafDownloadDir::treeToFile)
            ?.takeIf { it.isDirectory && it.canWrite() }
            ?: if (safTree == null && OfflineStore.isPublicAudio) OfflineStore.publicSongDir.apply { mkdirs() } else null
        if (safTree == null && directDir == null) return@withContext (0 to 0)

        val list = candidates(app)
        if (list.isEmpty()) return@withContext (0 to 0)

        running = true
        doneCount = 0
        totalCount = list.size
        var moved = 0
        var failed = 0
        try {
            for (t in list) {
                currentCoroutineContext().ensureActive()
                val ok = runCatching { migrateOne(app, t, safTree, directDir) }
                    .onFailure { Log.w(TAG, "migrate failed for ${t.trackId}: ${it.message}") }
                    .getOrDefault(false)
                if (ok) moved++ else failed++
                doneCount++
            }
            lastMovedCount = moved
            lastFailedCount = failed
            MediaLibrary.refresh(app, immediate = true)
            moved to failed
        } finally {
            running = false
        }
    }

    private fun migrateOne(context: Context, t: OfflineTrack, safTree: Uri?, directDir: File?): Boolean {
        val src = if (t.isSaf) return false else OfflineStore.audioFile(t)
        if (!src.isFile) return false
        val ext = t.file.substringAfterLast('.', "flac").lowercase(Locale.ROOT)
        val name = OfflineDownloader.publicFileName(t.title, t.artist, t.trackId, ext)
        val tmp = File(OfflineStore.tmpDir, "migrate-${t.trackId}.$ext")
        try {
            if (!t.public) {
                OfflineCrypto.decrypt(context, src, tmp)
            } else {
                src.copyTo(tmp, overwrite = true)
            }
            val expectedBytes = tmp.length()
            if (expectedBytes <= 0L) return false

            val lrcText = runCatching {
                OfflineStore.lyricsFile(t.trackId)?.takeIf { it.isFile }?.readText()
                    ?.let { LyricsApi.decodeKept(JSONObject(it)) }
                    ?.let(LyricsEmbedder::lrcText)
            }.getOrNull()?.takeIf { it.isNotBlank() }

            val updated: OfflineTrack
            if (directDir != null) {
                val dst = File(directDir, name)
                if (dst.canonicalFile == src.canonicalFile) {
                    updated = t.copy(public = true, publicDirectory = directDir.absolutePath, file = name, bytes = expectedBytes)
                } else {
                    runCatching { tmp.copyTo(dst, overwrite = true) }.onFailure { dst.delete() }.getOrThrow()
                    if (dst.length() != expectedBytes) { dst.delete(); return false }
                    if (lrcText != null) {
                        val sidecar = File(directDir, "${dst.nameWithoutExtension}.lrc")
                        if (!sidecar.isFile) runCatching { com.music.spotui.data.writeTextSafely(sidecar, lrcText, sync = false) }
                    }
                    MediaScannerConnection.scanFile(context, arrayOf(dst.path), arrayOf(OfflineDownloader.mimeForExt(ext)), null)
                    updated = t.copy(public = true, publicDirectory = directDir.absolutePath, file = name, bytes = expectedBytes, contentUri = null, treeUri = null)
                }
            } else if (safTree != null) {
                val docUri = SafDownloadDir.writeFile(context, safTree, name, OfflineDownloader.mimeForExt(ext), tmp)
                if (lrcText != null) {
                    runCatching { SafDownloadDir.writeText(context, safTree, SafDownloadDir.lrcSidecarName(name), "text/plain", lrcText) }
                }
                updated = t.copy(
                    public = true,
                    file = name,
                    bytes = expectedBytes,
                    contentUri = docUri.toString(),
                    treeUri = safTree.toString(),
                    publicDirectory = null,
                )
            } else {
                return false
            }

            OfflineStore.replace(updated)
            if (directDir == null || File(directDir, name).canonicalFile != src.canonicalFile) {
                src.delete()
            }
            return true
        } finally {
            tmp.delete()
        }
    }
}
