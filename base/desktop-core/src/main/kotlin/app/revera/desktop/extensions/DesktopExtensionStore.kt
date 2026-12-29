/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.myspoti.extensions.ExtensionPackage
import app.revera.desktop.contracts.DesktopExtensionLogEntry
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages persisted extension registry, package files on disk, per-extension storage/settings
 * files, and ring-buffered logs for [DesktopExtensionHostImpl].
 */
internal class DesktopExtensionStore(
    private val paths: DesktopPaths,
    private val logger: DesktopLogger?,
) {
    private val registryLock = Any()
    private val packages = ConcurrentHashMap<String, ExtensionPackage>()
    private val storages = ConcurrentHashMap<String, DesktopExtensionStorage>()
    private val settingsFiles = ConcurrentHashMap<String, DesktopExtensionStorage>()
    private val logRings = ConcurrentHashMap<String, DesktopExtensionLogRing>()
    private val errorsById = ConcurrentHashMap<String, String>()

    @Volatile
    var registry: DesktopExtensionRegistry = DesktopExtensionRegistry()
        private set

    private val _extensions = MutableStateFlow<List<DesktopExtensionRecord>>(emptyList())
    val extensions: StateFlow<List<DesktopExtensionRecord>> = _extensions.asStateFlow()

    private val _logs = MutableStateFlow<List<DesktopExtensionLogEntry>>(emptyList())
    val logs: StateFlow<List<DesktopExtensionLogEntry>> = _logs.asStateFlow()

    fun packageCache(): MutableMap<String, ExtensionPackage> = packages

    fun readRegistryFromDisk(): DesktopExtensionRegistry =
        DesktopExtensionRegistry.read(File(paths.extensionsDir, REGISTRY_FILE))

    fun replaceRegistry(next: DesktopExtensionRegistry) {
        synchronized(registryLock) {
            registry = next
            DesktopExtensionRegistry.write(File(paths.extensionsDir, REGISTRY_FILE), next)
        }
        publishRecords()
    }

    fun updateRegistry(transform: (DesktopExtensionRegistry) -> DesktopExtensionRegistry) {
        synchronized(registryLock) {
            val next = transform(registry)
            registry = next
            runCatching { DesktopExtensionRegistry.write(File(paths.extensionsDir, REGISTRY_FILE), next) }
                .onFailure { logger?.warn(LOG_TAG, "Failed to persist extension registry", it) }
        }
    }

    fun savePackage(extensionId: String, zipBytes: ByteArray, pkg: ExtensionPackage, backupExisting: Boolean) {
        val extDir = File(paths.extensionsDir, extensionId).apply { mkdirs() }
        val currentFile = File(extDir, PACKAGE_FILE)
        if (backupExisting && currentFile.isFile) {
            DesktopAtomicFiles.writeBytes(File(extDir, PREVIOUS_FILE), currentFile.readBytes())
        }
        DesktopAtomicFiles.writeBytes(currentFile, zipBytes)
        packages[extensionId] = pkg
    }

    fun loadPackage(extensionId: String): ExtensionPackage? {
        packages[extensionId]?.let { return it }
        val file = File(File(paths.extensionsDir, extensionId), PACKAGE_FILE)
        if (!file.isFile) return null
        val pkg = runCatching { ExtensionPackage.read(file.readBytes()) }.getOrNull() ?: return null
        return packages.putIfAbsent(extensionId, pkg) ?: pkg
    }

    fun deleteExtensionFiles(extensionId: String) {
        packages.remove(extensionId)
        storages.remove(extensionId)
        settingsFiles.remove(extensionId)
        logRings.remove(extensionId)
        errorsById.remove(extensionId)
        File(paths.extensionsDir, extensionId).deleteRecursively()
        publishLogs()
    }

    fun setError(extensionId: String, message: String) {
        errorsById[extensionId] = message
    }

    fun clearError(extensionId: String) {
        errorsById.remove(extensionId)
    }

    fun recordFor(extensionId: String): DesktopExtensionRecord? =
        registry.find(extensionId)?.let { it.toRecord(errorsById[it.id], logRings[it.id]?.count() ?: 0) }

    fun publishRecords() {
        _extensions.value = registry.extensions.map { it.toRecord(errorsById[it.id], logRings[it.id]?.count() ?: 0) }
    }

    fun recordLog(extensionId: String, message: String) {
        logOf(extensionId).add(message)
        logger?.debug(LOG_TAG, "[$extensionId] $message")
        publishLogs()
        publishRecords()
    }

    fun logsFor(extensionId: String): List<DesktopExtensionLogEntry> =
        logRings[extensionId]?.snapshot().orEmpty()

    fun clearLogs(extensionId: String?) {
        if (extensionId == null) logRings.values.forEach { it.clear() }
        else logRings[extensionId]?.clear()
        publishLogs()
        publishRecords()
    }

    fun storageOf(extensionId: String): DesktopExtensionStorage =
        storages.computeIfAbsent(extensionId) {
            DesktopExtensionStorage(File(File(paths.extensionsDir, extensionId), STORAGE_FILE))
        }

    fun settingsOf(extensionId: String): DesktopExtensionStorage =
        settingsFiles.computeIfAbsent(extensionId) {
            DesktopExtensionStorage(File(File(paths.extensionsDir, extensionId), SETTINGS_FILE))
        }

    fun closeAll() {
        storages.values.forEach { runCatching { it.close() } }
        settingsFiles.values.forEach { runCatching { it.close() } }
    }

    private fun logOf(extensionId: String): DesktopExtensionLogRing =
        logRings.computeIfAbsent(extensionId) {
            DesktopExtensionLogRing(extensionId, File(File(paths.extensionsDir, extensionId), LOG_FILE))
        }

    private fun publishLogs() {
        _logs.value = logRings.values.flatMap { it.snapshot() }.sortedBy { it.timestampMs }.takeLast(MAX_GLOBAL_LOGS)
    }

    companion object {
        private const val LOG_TAG = "DesktopExtensions"
        private const val REGISTRY_FILE = "registry.json"
        private const val PACKAGE_FILE = "package.zip"
        private const val PREVIOUS_FILE = "previous.zip"
        private const val STORAGE_FILE = "storage.json"
        private const val SETTINGS_FILE = "settings.json"
        private const val LOG_FILE = "log.txt"
        private const val MAX_GLOBAL_LOGS = 500
    }
}
