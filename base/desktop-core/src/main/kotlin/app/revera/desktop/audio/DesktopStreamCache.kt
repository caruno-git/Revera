/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

/**
 * Bounded LRU disk cache for downloaded/remuxed stream files inside [cacheDir].
 */
class DesktopStreamCache(
    private val cacheDir: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
    private val lock = Any()

    init {
        if (!cacheDir.exists()) {
            cacheDir.mkdirs()
        }
    }

    fun get(key: String, extHint: String? = null): File? = synchronized(lock) {
        val file = entryFile(key, extHint)
        if (file.isFile && file.length() > 0L) {
            file.setLastModified(System.currentTimeMillis())
            file
        } else {
            null
        }
    }

    fun putBytes(key: String, bytes: ByteArray, extHint: String? = null): File {
        val temp = allocateTemp(key, extHint)
        try {
            temp.writeBytes(bytes)
            return commitTemp(key, temp, extHint)
        } catch (e: IOException) {
            temp.delete()
            throw e
        }
    }

    fun allocateTemp(key: String, extHint: String? = null): File = synchronized(lock) {
        if (!cacheDir.exists()) {
            cacheDir.mkdirs()
        }
        val hash = sha256Hex(key)
        val ext = sanitizeExt(extHint)
        File(cacheDir, "$hash.${System.nanoTime()}.$ext.tmp")
    }

    fun commitTemp(key: String, tempFile: File, extHint: String? = null): File = synchronized(lock) {
        val target = entryFile(key, extHint)
        if (target.exists()) {
            target.delete()
        }
        if (!tempFile.renameTo(target)) {
            tempFile.copyTo(target, overwrite = true)
            tempFile.delete()
        }
        target.setLastModified(System.currentTimeMillis())
        evictLocked()
        target
    }

    fun remove(key: String, extHint: String? = null): Boolean = synchronized(lock) {
        val file = entryFile(key, extHint)
        if (file.exists()) file.delete() else false
    }

    fun clear() = synchronized(lock) {
        cacheDir.listFiles()?.forEach { file ->
            if (file.isFile) {
                file.delete()
            }
        }
    }

    fun totalSizeBytes(): Long = synchronized(lock) {
        cacheFilesLocked().sumOf { it.length() }
    }

    fun evictIfNeeded() = synchronized(lock) {
        evictLocked()
    }

    private fun evictLocked() {
        val files = cacheFilesLocked().sortedBy { it.lastModified() }
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total <= maxBytes) break
            val size = file.length()
            if (file.delete()) {
                total -= size
            }
        }
    }

    private fun cacheFilesLocked(): List<File> =
        cacheDir.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") }.orEmpty()

    private fun entryFile(key: String, extHint: String?): File {
        val hash = sha256Hex(key)
        val ext = sanitizeExt(extHint)
        return File(cacheDir, "$hash.$ext")
    }

    private fun sanitizeExt(extHint: String?): String {
        val cleaned = extHint
            ?.trim()
            ?.trimStart('.')
            ?.lowercase(Locale.ROOT)
            ?.filter { it.isLetterOrDigit() }
            ?.take(8)
            .orEmpty()
        return cleaned.ifEmpty { "bin" }
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val out = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            out.append(HEX_CHARS[v ushr 4])
            out.append(HEX_CHARS[v and 0x0F])
        }
        return out.toString()
    }

    companion object {
        const val DEFAULT_MAX_BYTES: Long = 512L * 1024L * 1024L
        private const val HEX_CHARS = "0123456789abcdef"
    }
}
