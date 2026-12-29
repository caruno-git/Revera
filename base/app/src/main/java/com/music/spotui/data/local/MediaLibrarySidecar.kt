package com.music.spotui.data.local

import android.content.Context
import android.net.Uri
import com.music.spotui.data.offline.SafDownloadDir
import com.music.spotui.data.writeTextSafely
import java.io.File

internal object MediaLibrarySidecar {
    fun read(context: Context, meta: MediaLibraryTrackMeta): String? {
        val lrcUri = meta.lrcUri ?: resolveSiblingLrcUri(context, meta) ?: return null
        return if (lrcUri.scheme == "file") {
            runCatching { File(lrcUri.path.orEmpty()).takeIf { it.isFile }?.readText(Charsets.UTF_8) }.getOrNull()
        } else {
            SafDownloadDir.readText(context, lrcUri)
        }?.takeIf { it.isNotBlank() }
    }

    fun save(
        context: Context,
        meta: MediaLibraryTrackMeta,
        lrcText: String,
        overwrite: Boolean,
    ): Uri? {
        if (!overwrite && meta.lrcUri != null) return null
        val tree = meta.treeUri
        val parent = meta.parentDocId
        return if (tree != null && parent != null) {
            if (!SafDownloadDir.hasWriteAccess(context, tree)) return null
            if (!overwrite && SafDownloadDir.findSiblingLrc(context, tree, parent, meta.displayName) != null) {
                return null
            }
            SafDownloadDir.writeSiblingLrc(context, tree, parent, meta.displayName, lrcText)
        } else {
            val file = meta.file ?: return null
            val parentDir = file.parentFile ?: return null
            if (!parentDir.canWrite()) return null
            val sidecar = File(parentDir, "${file.nameWithoutExtension}.lrc")
            if (!overwrite && sidecar.isFile) return null
            runCatching {
                writeTextSafely(sidecar, lrcText, sync = false)
                Uri.fromFile(sidecar)
            }.getOrNull()
        }
    }

    private fun resolveSiblingLrcUri(context: Context, meta: MediaLibraryTrackMeta): Uri? {
        val tree = meta.treeUri
        val parent = meta.parentDocId
        return if (tree != null && parent != null) {
            SafDownloadDir.findSiblingLrc(context, tree, parent, meta.displayName)
        } else {
            meta.file?.let { f ->
                File(f.parentFile, "${f.nameWithoutExtension}.lrc").takeIf { it.isFile }?.let(Uri::fromFile)
            }
        }
    }
}
