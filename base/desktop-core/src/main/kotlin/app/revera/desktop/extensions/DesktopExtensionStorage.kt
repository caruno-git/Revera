/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.myspoti.extensions.Storage
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.Closeable
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Atomic file write helpers shared by extension storage, registry, lyrics cache, and downloads.
 */
object DesktopAtomicFiles {
    fun writeBytes(file: File, bytes: ByteArray) {
        val parent = file.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmp = File(parent ?: File("."), "${file.name}.${UUID.randomUUID()}.tmp")
        try {
            tmp.writeBytes(bytes)
            moveReplacing(tmp, file)
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    fun writeText(file: File, text: String) {
        writeBytes(file, text.toByteArray(Charsets.UTF_8))
    }

    private fun moveReplacing(source: File, target: File) {
        val srcPath = source.toPath()
        val dstPath = target.toPath()
        try {
            Files.move(srcPath, dstPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(srcPath, dstPath, StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

/**
 * Persistent disk-backed key-value JSON store implementing [Storage] for an individual extension
 * (`extensions/<id>/storage.json` and `extensions/<id>/settings.json`).
 */
class DesktopExtensionStorage(
    private val file: File,
) : Storage, Closeable {
    private val lock = Any()
    private val values: MutableMap<String, String> by lazy { loadFromDisk() }

    override fun get(key: String): String? = synchronized(lock) { values[key] }

    override fun set(key: String, json: String) {
        synchronized(lock) {
            values[key] = json
            persistLocked()
        }
    }

    override fun remove(key: String) {
        synchronized(lock) {
            if (values.remove(key) != null) {
                persistLocked()
            }
        }
    }

    override fun size(): Int = synchronized(lock) {
        values.entries.sumOf { it.key.length + it.value.length }
    }

    fun all(): Map<String, String> = synchronized(lock) {
        LinkedHashMap(values)
    }

    fun clear() {
        synchronized(lock) {
            values.clear()
            if (file.exists()) {
                file.delete()
            }
        }
    }

    fun flush() {
        synchronized(lock) {
            if (values.isNotEmpty() || file.exists()) {
                persistLocked()
            }
        }
    }

    override fun close() {
        flush()
    }

    private fun loadFromDisk(): MutableMap<String, String> {
        if (!file.isFile) return LinkedHashMap()
        return runCatching {
            JSON.decodeFromString(MAP_SERIALIZER, file.readText(Charsets.UTF_8)).toMutableMap()
        }.getOrElse { LinkedHashMap() }
    }

    private fun persistLocked() {
        val encoded = JSON.encodeToString(MAP_SERIALIZER, values)
        DesktopAtomicFiles.writeText(file, encoded)
    }

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        private val MAP_SERIALIZER = MapSerializer(String.serializer(), String.serializer())
    }
}
