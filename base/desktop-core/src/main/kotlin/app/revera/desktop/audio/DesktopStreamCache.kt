/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

/**
 * Bounded LRU disk cache for downloaded/remuxed stream files inside [cacheDir].
 * Tracks approximate total cached bytes in memory after initialization so commits well below
 * [maxBytes] skip full directory scans, while cleaning stale `.tmp` files on startup and eviction.
 */
class DesktopStreamCache(
    private val cacheDir: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val staleTempMaxAgeMs: Long = DEFAULT_STALE_TEMP_MAX_AGE_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private var trackedBytes: Long = 0L
    private var lastTempCleanupMs: Long = 0L

    init {
        synchronized(lock) {
            if (!cacheDir.exists()) {
                cacheDir.mkdirs()
            }
            val now = clockMs()
            cleanupStaleTempFilesLocked(now)
            trackedBytes = scanTotalBytesLocked()
            if (trackedBytes > maxBytes) {
                evictLocked(now)
            }
        }
    }

    fun get(key: String, extHint: String? = null): File? = synchronized(lock) {
        val file = entryFile(key, extHint)
        if (file.isFile && file.length() > 0L) {
            file.setLastModified(clockMs())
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
        val previousSize = if (target.isFile) target.length() else 0L
        if (target.exists()) {
            target.delete()
        }
        if (!tempFile.renameTo(target)) {
            tempFile.copyTo(target, overwrite = true)
            tempFile.delete()
        }
        val now = clockMs()
        target.setLastModified(now)
        val newSize = target.length()
        trackedBytes = (trackedBytes - previousSize + newSize).coerceAtLeast(0L)
        if (trackedBytes > maxBytes || newSize > maxBytes) {
            evictLocked(now)
        } else if (now - lastTempCleanupMs >= staleTempMaxAgeMs) {
            cleanupStaleTempFilesLocked(now)
        }
        target
    }

    fun remove(key: String, extHint: String? = null): Boolean = synchronized(lock) {
        val file = entryFile(key, extHint)
        if (!file.exists()) return@synchronized false
        val previousSize = if (file.isFile) file.length() else 0L
        val deleted = file.delete()
        if (deleted) {
            trackedBytes = (trackedBytes - previousSize).coerceAtLeast(0L)
        }
        deleted
    }

    fun clear() = synchronized(lock) {
        cacheDir.listFiles()?.forEach { file ->
            if (file.isFile) {
                file.delete()
            }
        }
        trackedBytes = 0L
    }

    fun totalSizeBytes(): Long = synchronized(lock) {
        val total = scanTotalBytesLocked()
        trackedBytes = total
        total
    }

    fun evictIfNeeded() = synchronized(lock) {
        evictLocked(clockMs())
    }

    private fun cleanupStaleTempFilesLocked(nowMs: Long) {
        lastTempCleanupMs = nowMs
        val cutoff = nowMs - staleTempMaxAgeMs
        cacheDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.endsWith(".tmp") && file.lastModified() <= cutoff) {
                file.delete()
            }
        }
    }

    private fun evictLocked(nowMs: Long) {
        cleanupStaleTempFilesLocked(nowMs)
        val files = cacheFilesLocked().sortedWith(
            compareBy<File> { it.lastModified() }.thenBy { it.name },
        )
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total <= maxBytes) break
            val size = file.length()
            if (file.delete()) {
                total -= size
            }
        }
        trackedBytes = total.coerceAtLeast(0L)
    }

    private fun scanTotalBytesLocked(): Long =
        cacheFilesLocked().sumOf { it.length() }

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
        const val DEFAULT_MAX_BYTES: Long = 256L * 1024L * 1024L
        const val DEFAULT_STALE_TEMP_MAX_AGE_MS: Long = 15L * 60L * 1000L
        private const val HEX_CHARS = "0123456789abcdef"
    }
}
