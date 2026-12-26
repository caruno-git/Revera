/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.myspoti.spotify.bridge.LogMask
import app.revera.desktop.contracts.DesktopLogEntry
import app.revera.desktop.contracts.DesktopLogLevel
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopPlatform
import app.revera.desktop.contracts.DesktopSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class DesktopAppLog(
    private val paths: DesktopPaths,
    private val platform: DesktopPlatform = DesktopPlatformPaths.detectPlatform(),
    private val settingsProvider: () -> DesktopSettings? = { null },
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
    private val maxBackupFiles: Int = DEFAULT_MAX_BACKUP_FILES,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val minFileLevel: DesktopLogLevel = DesktopLogLevel.INFO,
    private val flushIntervalMs: Long = DEFAULT_FLUSH_INTERVAL_MS,
    private val flushBufferBytes: Int = DEFAULT_FLUSH_BUFFER_BYTES,
) : DesktopLogger, Closeable {

    private val ringLock = Any()
    private val pendingLock = Any()
    private val writeLock = Any()
    private val closed = AtomicBoolean(false)
    private val ringBuffer = ArrayDeque<DesktopLogEntry>(maxEntries.coerceAtLeast(1))
    private val entriesState = MutableStateFlow<List<DesktopLogEntry>>(emptyList())
    private val pendingLines = ArrayDeque<ByteArray>()
    private var pendingBytes = 0
    private var delayedFlushScheduled = false
    private var immediateFlushScheduled = false
    private val fileWriteErrorCount = AtomicInteger(0)

    private val writerExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "revera-log-writer").apply { isDaemon = true }
    }

    override val entries: StateFlow<List<DesktopLogEntry>> = entriesState.asStateFlow()

    val logFile: File
        get() = File(paths.logsDir, LOG_FILE_NAME)

    override fun log(
        level: DesktopLogLevel,
        tag: String,
        message: String,
        throwable: Throwable?,
    ) {
        val timestampMs = clockMs()
        val safeTag = tag.trim().ifEmpty { "Revera" }
        val combinedMessage = buildString {
            append(redactSecrets(message))
            if (throwable != null) {
                append('\n')
                append(redactSecrets(formatThrowable(throwable)))
            }
        }
        val entry = DesktopLogEntry(
            timestampMs = timestampMs,
            level = level,
            tag = safeTag,
            message = combinedMessage,
        )

        synchronized(ringLock) {
            val capacity = maxEntries.coerceAtLeast(1)
            while (ringBuffer.size >= capacity) {
                ringBuffer.removeFirst()
            }
            ringBuffer.addLast(entry)
            entriesState.value = ringBuffer.toList()
        }

        if (closed.get() || level.ordinal < minFileLevel.ordinal) {
            return
        }

        val lineBytes = (formatEntryLine(entry) + "\n").toByteArray(Charsets.UTF_8)
        if (level == DesktopLogLevel.ERROR || flushIntervalMs <= 0L) {
            synchronized(pendingLock) {
                pendingLines.addLast(lineBytes)
                pendingBytes += lineBytes.size
            }
            flush()
            return
        }

        var triggerImmediate = false
        var triggerDelayed = false
        val threshold = flushBufferBytes.coerceAtLeast(256)
        synchronized(pendingLock) {
            if (closed.get()) return
            pendingLines.addLast(lineBytes)
            pendingBytes += lineBytes.size
            if (pendingBytes >= threshold) {
                if (!immediateFlushScheduled) {
                    immediateFlushScheduled = true
                    triggerImmediate = true
                }
            } else if (!delayedFlushScheduled && !immediateFlushScheduled) {
                delayedFlushScheduled = true
                triggerDelayed = true
            }
        }

        if (triggerImmediate) {
            scheduleTask(delayMs = 0L) { drainToDisk() }
        } else if (triggerDelayed) {
            scheduleTask(delayMs = flushIntervalMs) {
                synchronized(pendingLock) {
                    delayedFlushScheduled = false
                }
                drainToDisk()
            }
        }
    }

    fun flush() {
        drainToDisk()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        flush()
        writerExecutor.shutdown()
        try {
            writerExecutor.awaitTermination(2, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        flush()
    }

    override suspend fun exportDiagnostics(destination: File): File {
        withContext(ioDispatcher) {
            flush()
        }
        val snapshotEntries: List<DesktopLogEntry> = synchronized(ringLock) {
            ringBuffer.toList()
        }
        val writeErrors = fileWriteErrorCount.get()
        val settingsSnapshot = try {
            settingsProvider()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val report = buildDiagnosticsReport(
            exportedAtMs = clockMs(),
            platform = platform,
            paths = paths,
            settings = settingsSnapshot,
            entries = snapshotEntries,
            writeErrors = writeErrors,
        )
        withContext(ioDispatcher) {
            AtomicFileStore.writeTextAtomically(destination, report)
        }
        return destination
    }

    private fun scheduleTask(delayMs: Long, action: () -> Unit) {
        try {
            if (delayMs <= 0L) {
                writerExecutor.execute(action)
            } else {
                writerExecutor.schedule(action, delayMs, TimeUnit.MILLISECONDS)
            }
        } catch (_: RejectedExecutionException) {
            drainToDisk()
        }
    }

    private fun drainToDisk() {
        synchronized(writeLock) {
            while (true) {
                val batch: List<ByteArray>
                synchronized(pendingLock) {
                    if (pendingLines.isEmpty()) {
                        immediateFlushScheduled = false
                        return
                    }
                    batch = ArrayList(pendingLines)
                    pendingLines.clear()
                    pendingBytes = 0
                    immediateFlushScheduled = false
                }
                writeBatchLocked(batch)
            }
        }
    }

    private fun writeBatchLocked(batch: List<ByteArray>) {
        try {
            val dir = paths.logsDir
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
                return
            }
            val target = logFile
            val limit = maxFileBytes.coerceAtLeast(MIN_ROTATE_BYTES)
            var currentLen = if (target.isFile) target.length() else 0L
            val initialCap = batch.sumOf { it.size }.coerceIn(128, 65_536)
            val chunk = ByteArrayOutputStream(initialCap)

            for (lineBytes in batch) {
                val projected = currentLen + chunk.size() + lineBytes.size
                if (projected > limit && (currentLen > 0L || chunk.size() > 0)) {
                    if (chunk.size() > 0) {
                        appendBytes(target, chunk.toByteArray())
                        chunk.reset()
                    }
                    rotateLogFiles(dir)
                    currentLen = 0L
                }
                chunk.write(lineBytes)
            }
            if (chunk.size() > 0) {
                appendBytes(target, chunk.toByteArray())
            }
        } catch (_: IOException) {
            fileWriteErrorCount.incrementAndGet()
        }
    }

    private fun appendBytes(target: File, bytes: ByteArray) {
        Files.write(
            target.toPath(),
            bytes,
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
            StandardOpenOption.APPEND,
        )
    }

    private fun rotateLogFiles(logsDir: File) {
        val backups = maxBackupFiles.coerceAtLeast(1)
        val oldest = File(logsDir, "$LOG_FILE_NAME.$backups")
        Files.deleteIfExists(oldest.toPath())

        for (index in backups - 1 downTo 1) {
            val source = File(logsDir, "$LOG_FILE_NAME.$index")
            if (source.isFile) {
                val target = File(logsDir, "$LOG_FILE_NAME.${index + 1}")
                Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }

        val current = File(logsDir, LOG_FILE_NAME)
        if (current.isFile) {
            val firstBackup = File(logsDir, "$LOG_FILE_NAME.1")
            Files.move(current.toPath(), firstBackup.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun buildDiagnosticsReport(
        exportedAtMs: Long,
        platform: DesktopPlatform,
        paths: DesktopPaths,
        settings: DesktopSettings?,
        entries: List<DesktopLogEntry>,
        writeErrors: Int,
    ): String {
        val runtime = Runtime.getRuntime()
        val maxMb = runtime.maxMemory() / BYTES_PER_MIB
        val usedMb = (runtime.totalMemory() - runtime.freeMemory()) / BYTES_PER_MIB
        return buildString {
            appendLine("=== Revera Desktop Diagnostics ===")
            appendLine("ExportedAt: ${formatTimestamp(exportedAtMs)}")
            appendLine()
            appendLine("[System]")
            appendLine("Platform: ${platform.displayName}")
            appendLine("OS: ${System.getProperty("os.name").orEmpty()} ${System.getProperty("os.version").orEmpty()}".trim())
            appendLine("Arch: ${System.getProperty("os.arch").orEmpty()}")
            appendLine("JavaVersion: ${System.getProperty("java.version").orEmpty()}")
            appendLine("JavaVendor: ${System.getProperty("java.vendor").orEmpty()}")
            appendLine("JvmName: ${System.getProperty("java.vm.name").orEmpty()}")
            appendLine("Processors: ${runtime.availableProcessors()}")
            appendLine("HeapUsedMiB: $usedMb / $maxMb")
            appendLine("LogFileWriteErrors: $writeErrors")
            appendLine()
            appendLine("[Paths]")
            appendPathSummary(this, "configDir", paths.configDir)
            appendPathSummary(this, "dataDir", paths.dataDir)
            appendPathSummary(this, "cacheDir", paths.cacheDir)
            appendPathSummary(this, "logsDir", paths.logsDir)
            appendPathSummary(this, "extensionsDir", paths.extensionsDir)
            appendPathSummary(this, "downloadsDir", paths.downloadsDir)
            appendPathSummary(this, "browserProfileDir", paths.browserProfileDir)
            appendPathSummary(this, "lyricsCacheDir", paths.lyricsCacheDir)
            appendPathSummary(this, "streamCacheDir", paths.streamCacheDir)
            appendLine()
            appendLine("[SettingsSummary]")
            if (settings == null) {
                appendLine("Unavailable")
            } else {
                appendLine("accountMode: ${settings.accountMode}")
                appendLine("themeMode: ${settings.themeMode}")
                appendLine("liteGpuMode: ${settings.liteGpuMode}")
                appendLine("closeToTray: ${settings.closeToTray}")
                appendLine("minimizeToTray: ${settings.minimizeToTray}")
                appendLine("enableMediaKeys: ${settings.enableMediaKeys}")
                appendLine("enableOsMediaControls: ${settings.enableOsMediaControls}")
                appendLine("audioQuality: ${settings.audioQuality}")
                appendLine("downloadQuality: ${settings.downloadQuality}")
                appendLine("localMusicDirectoryCount: ${settings.localMusicDirectories.size}")
                appendLine("lyricsOrder: ${settings.lyricsOrder.joinToString(",")}")
                appendLine("lyricsTranslateProvider: ${settings.lyricsTranslateProvider}")
                appendLine("wordSyncedLyrics: ${settings.wordSyncedLyrics}")
                appendLine("listenSyncEnabled: ${settings.listenSyncEnabled}")
                appendLine("dataSaverEnabled: ${settings.dataSaverEnabled}")
                appendLine("prefetchDepth: ${settings.prefetchDepth}")
                appendLine("dspEqEnabled: ${settings.dsp.eqEnabled} (${settings.dsp.eqPresetName})")
                appendLine("dspAutoEqEnabled: ${settings.dsp.autoEqEnabled}")
                appendLine("dspSpatialEnabled: ${settings.dsp.spatialEnabled}")
                appendLine("dspReverbEnabled: ${settings.dsp.reverbEnabled} (${settings.dsp.reverbPresetName})")
                appendLine("dspNormalizeVolume: ${settings.dsp.normalizeVolume}")
                appendLine("dspBitPerfectBypass: ${settings.dsp.bitPerfectBypass}")
            }
            appendLine()
            appendLine("[RecentLogs count=${entries.size}]")
            for (entry in entries) {
                appendLine(redactSecrets(formatEntryLine(entry)))
            }
        }
    }

    private fun appendPathSummary(builder: StringBuilder, label: String, dir: File) {
        val status = if (dir.isDirectory) "exists" else "missing"
        builder.appendLine("$label: ${redactSecrets(dir.path)} ($status)")
    }

    companion object {
        const val LOG_FILE_NAME = "revera.log"
        const val DEFAULT_MAX_ENTRIES = 2_000
        const val DEFAULT_MAX_FILE_BYTES = 4L * 1024L * 1024L
        const val DEFAULT_MAX_BACKUP_FILES = 3
        const val DEFAULT_FLUSH_INTERVAL_MS = 500L
        const val DEFAULT_FLUSH_BUFFER_BYTES = 8_192
        private const val MIN_ROTATE_BYTES = 256L
        private const val BYTES_PER_MIB = 1024L * 1024L
        private const val HIDDEN = "(hidden)"

        private val jsonExtraSecret = Regex(
            """(?i)("(?:[\w-]*(?:sapisid|apisid|login_info|client_secret|api_?key|sp_t)[\w-]*|__Secure-(?:1|3)P(?:API)?SID)"\s*:\s*)("(?:[^"\\]|\\.)*"|[^,}\]\s]+)""",
        )
        private val sapisidHashScheme = Regex(
            """(?i)\b(SAPISIDHASH|SAPISID1PHASH|SAPISID3PHASH)\s+[A-Za-z0-9._~+/=:-]+""",
        )
        private val secretAssignment = Regex(
            """(?i)(^|[\s;,&?('"])(__Secure-(?:1|3)P(?:API)?SID|SAPISID|APISID|HSID|SSID|LOGIN_INFO|sp_dc|sp_key|sp_t|access_token|refresh_token|id_token|client_secret|api_?key|x-api-key|session_token|auth_token)(\s*[:=]\s*)("[^"]*"|[^\s;,&"'\]}]+)""",
        )
        private val querySecretParam = Regex(
            """(?i)([?&](?:key|sig|signature|token|secret|auth|sapisid|sp_dc|sp_key|code)=)[^&\s"'#]+""",
        )

        fun redactSecrets(text: String): String {
            var out = LogMask.redact(text)
            if ('"' in out) {
                out = jsonExtraSecret.replace(out) { match ->
                    "${match.groupValues[1]}\"$HIDDEN\""
                }
            }
            out = sapisidHashScheme.replace(out) { match ->
                "${match.groupValues[1]} $HIDDEN"
            }
            if ('=' in out || ':' in out) {
                out = secretAssignment.replace(out) { match ->
                    "${match.groupValues[1]}${match.groupValues[2]}${match.groupValues[3]}$HIDDEN"
                }
            }
            if ('=' in out && ('?' in out || '&' in out)) {
                out = querySecretParam.replace(out) { match ->
                    "${match.groupValues[1]}$HIDDEN"
                }
            }
            return out
        }

        fun formatTimestamp(timestampMs: Long): String =
            DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(timestampMs))

        fun formatEntryLine(entry: DesktopLogEntry): String {
            val levelPadded = entry.level.name.padEnd(5)
            return "${formatTimestamp(entry.timestampMs)} [$levelPadded] [${entry.tag}] ${entry.message}"
        }

        private fun formatThrowable(throwable: Throwable): String = buildString {
            appendLine("${throwable.javaClass.name}: ${throwable.message.orEmpty()}")
            val frames = throwable.stackTrace
            val limit = frames.size.coerceAtMost(24)
            for (index in 0 until limit) {
                appendLine("    at ${frames[index]}")
            }
            if (frames.size > limit) {
                appendLine("    ... ${frames.size - limit} more")
            }
        }.trimEnd()
    }
}
