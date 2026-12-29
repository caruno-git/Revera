/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.myspoti.extensions.Action
import app.myspoti.extensions.RawGrant
import app.revera.desktop.contracts.DesktopExtensionLogEntry
import app.revera.desktop.contracts.DesktopExtensionRecord
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
data class DesktopInstalledExtension(
    val id: String,
    val name: String,
    val version: String,
    val versionCode: Int,
    val author: String,
    val description: String = "",
    val sha256: String,
    val granted: Set<String> = emptySet(),
    val enabled: Boolean = true,
    val builtin: Boolean = false,
    val actions: List<String> = emptyList(),
    val hasSettings: Boolean = false,
    val disabledReason: String? = null,
    val installedAtMs: Long = 0L,
    val source: String = "file",
    val rawGrants: List<RawGrant> = emptyList(),
) {
    fun toRecord(lastError: String?, logsCount: Int): DesktopExtensionRecord = DesktopExtensionRecord(
        id = id,
        name = name,
        version = version,
        versionCode = versionCode,
        author = author,
        description = description,
        enabled = enabled,
        builtin = builtin,
        sha256 = sha256,
        actions = actions,
        hasSettings = hasSettings,
        lastError = lastError ?: disabledReason,
        installedAtMs = installedAtMs,
        logsCount = logsCount,
    )
}

@Serializable
data class DesktopExtensionRegistry(
    val extensions: List<DesktopInstalledExtension> = emptyList(),
    val priority: Map<String, List<String>> = emptyMap(),
    val active: Map<String, String> = emptyMap(),
) {
    fun find(id: String): DesktopInstalledExtension? = extensions.firstOrNull { it.id == id }

    fun put(entry: DesktopInstalledExtension): DesktopExtensionRegistry {
        val idx = extensions.indexOfFirst { it.id == entry.id }
        val next = if (idx < 0) {
            extensions + entry
        } else {
            extensions.toMutableList().also { it[idx] = entry }
        }
        return copy(extensions = next)
    }

    fun remove(id: String): DesktopExtensionRegistry = copy(
        extensions = extensions.filterNot { it.id == id },
        priority = priority.mapValues { (_, ids) -> ids.filterNot { it == id } }.filterValues { it.isNotEmpty() },
        active = active.filterValues { it != id },
    )

    fun migrated(): DesktopExtensionRegistry =
        copy(extensions = extensions.map { it.copy(granted = Action.migrateGranted(it.granted)) })

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

        fun read(file: File): DesktopExtensionRegistry {
            if (!file.isFile) return DesktopExtensionRegistry()
            return runCatching {
                JSON.decodeFromString(serializer(), file.readText(Charsets.UTF_8)).migrated()
            }.getOrDefault(DesktopExtensionRegistry())
        }

        fun write(file: File, registry: DesktopExtensionRegistry) {
            DesktopAtomicFiles.writeText(file, JSON.encodeToString(serializer(), registry))
        }
    }
}

/**
 * Ring-buffered per-extension log retaining recent entries in memory and compacting `log.txt` on disk.
 */
class DesktopExtensionLogRing(
    private val extensionId: String,
    private val file: File,
    private val maxEntries: Int = 300,
    private val maxDiskBytes: Long = 64L * 1024L,
) {
    private val lock = Any()
    private val entries: ArrayDeque<DesktopExtensionLogEntry> = ArrayDeque()

    fun add(message: String, timestampMs: Long = System.currentTimeMillis()): DesktopExtensionLogEntry {
        val entry = DesktopExtensionLogEntry(
            timestampMs = timestampMs,
            extensionId = extensionId,
            message = message,
        )
        synchronized(lock) {
            entries.addLast(entry)
            while (entries.size > maxEntries) {
                entries.removeFirst()
            }
            val formatted = "${formatTimestamp(timestampMs)} $message"
            runCatching {
                val parent = file.parentFile
                if (parent != null && !parent.exists()) {
                    parent.mkdirs()
                }
                if (file.length() > maxDiskBytes) {
                    val text = entries.joinToString("\n", postfix = "\n") { e ->
                        "${formatTimestamp(e.timestampMs)} ${e.message}"
                    }
                    DesktopAtomicFiles.writeText(file, text)
                } else {
                    file.appendText("$formatted\n", Charsets.UTF_8)
                }
            }
        }
        return entry
    }

    fun snapshot(): List<DesktopExtensionLogEntry> = synchronized(lock) { entries.toList() }

    fun count(): Int = synchronized(lock) { entries.size }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            if (file.exists()) {
                file.delete()
            }
        }
    }

    private fun formatTimestamp(ms: Long): String {
        val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT)
        return fmt.format(Date(ms))
    }
}

/** Counts consecutive extension script faults; disables the extension at [limit]. */
class DesktopFailureCounter(private val limit: Int = 3) {
    private val counts = HashMap<String, Int>()

    @Synchronized
    fun recordFailure(extensionId: String): Boolean {
        val next = (counts[extensionId] ?: 0) + 1
        counts[extensionId] = next
        return next >= limit
    }

    @Synchronized
    fun recordSuccess(extensionId: String) {
        counts.remove(extensionId)
    }

    @Synchronized
    fun reset(extensionId: String) {
        counts.remove(extensionId)
    }
}
