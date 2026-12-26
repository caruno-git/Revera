/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.canvas

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

data class EncodedCanvasFrame(
    val bytes: ByteArray,
    val delayMs: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EncodedCanvasFrame) return false
        return delayMs == other.delayMs && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * bytes.contentHashCode() + delayMs
}

data class DecodedCanvasFrames(
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val frames: List<EncodedCanvasFrame>,
)

class DesktopCanvasSequenceIndex(
    val file: File,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val dataStartOffset: Long,
    val delaysMs: IntArray,
    val offsets: IntArray,
    val lengths: IntArray,
) {
    val frameCount: Int
        get() = delaysMs.size

    fun frameDelayMs(index: Int): Int {
        if (delaysMs.isEmpty()) return DEFAULT_FRAME_DELAY_MS
        val safe = ((index % delaysMs.size) + delaysMs.size) % delaysMs.size
        return delaysMs[safe].coerceIn(MIN_FRAME_DELAY_MS, MAX_FRAME_DELAY_MS)
    }

    companion object {
        const val MIN_FRAME_DELAY_MS = 20
        const val MAX_FRAME_DELAY_MS = 500
        const val DEFAULT_FRAME_DELAY_MS = 50
    }
}

/**
 * Streaming single-frame reader over an on-disk `.rcvs` Canvas frame pack.
 *
 * Keeps only a few kilobytes of index metadata in JVM heap; frame bytes are read on demand from
 * the OS page cache so looping playback stays well inside Desktop's `-Xmx256m` memory budget.
 */
class DesktopCanvasSequenceReader(
    val index: DesktopCanvasSequenceIndex,
) : Closeable {
    private val lock = Any()
    private val raf: RandomAccessFile = RandomAccessFile(index.file, "r")
    private var closed = false

    fun readFrameBytes(frameIndex: Int): ByteArray? {
        if (index.frameCount <= 0) return null
        val safe = ((frameIndex % index.frameCount) + index.frameCount) % index.frameCount
        val length = index.lengths[safe]
        if (length <= 0 || length > MAX_SINGLE_FRAME_BYTES) return null
        val position = index.dataStartOffset + index.offsets[safe].toLong()
        return synchronized(lock) {
            if (closed) return@synchronized null
            try {
                raf.seek(position)
                val out = ByteArray(length)
                raf.readFully(out)
                out
            } catch (_: IOException) {
                null
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            try {
                raf.close()
            } catch (_: IOException) {
                // Best-effort file close.
            }
        }
    }

    companion object {
        private const val MAX_SINGLE_FRAME_BYTES = 2 * 1024 * 1024
    }
}

/**
 * Compact binary serializer for Revera Canvas Video Sequences (`.rcvs` v1).
 *
 * Layout:
 * - Magic `"RCVS"` (4 bytes)
 * - Version `1` (2 bytes)
 * - Width (2 bytes), Height (2 bytes), FrameCount (2 bytes)
 * - DurationMs (4 bytes)
 * - Frame index table: `frameCount` entries of `(delayMs: Short, offset: Int, length: Int)`
 * - Contiguous encoded JPEG/WebP frame payload bytes
 */
object DesktopCanvasSequenceCodec {
    private val MAGIC = byteArrayOf('R'.code.toByte(), 'C'.code.toByte(), 'V'.code.toByte(), 'S'.code.toByte())
    private const val VERSION: Short = 1
    private const val HEADER_BYTES = 16
    private const val ENTRY_BYTES = 10
    private const val MAX_DIMENSION = 2048
    private const val MAX_FRAMES = 300
    private const val MAX_SINGLE_FRAME_BYTES = 2 * 1024 * 1024
    const val FILE_EXTENSION = ".rcvs"
    const val DEFAULT_MAX_CACHE_BYTES = 64L * 1024L * 1024L

    fun writeAtomically(targetFile: File, decoded: DecodedCanvasFrames): DesktopCanvasSequenceIndex? {
        val validFrames = decoded.frames.filter { it.bytes.isNotEmpty() && it.bytes.size <= MAX_SINGLE_FRAME_BYTES }
            .take(MAX_FRAMES)
        if (validFrames.isEmpty()) return null
        val width = decoded.width.coerceIn(1, MAX_DIMENSION)
        val height = decoded.height.coerceIn(1, MAX_DIMENSION)
        val delays = IntArray(validFrames.size) { i ->
            validFrames[i].delayMs.coerceIn(
                DesktopCanvasSequenceIndex.MIN_FRAME_DELAY_MS,
                DesktopCanvasSequenceIndex.MAX_FRAME_DELAY_MS,
            )
        }
        val offsets = IntArray(validFrames.size)
        val lengths = IntArray(validFrames.size)
        var runningOffset = 0
        for (i in validFrames.indices) {
            offsets[i] = runningOffset
            lengths[i] = validFrames[i].bytes.size
            runningOffset += validFrames[i].bytes.size
        }
        val computedDuration = delays.sum().toLong().coerceAtLeast(1L)
        val durationMs = decoded.durationMs.takeIf { it > 0L } ?: computedDuration

        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = File(parent ?: File("."), "${targetFile.name}.${Thread.currentThread().id}.tmp")
        try {
            DataOutputStream(BufferedOutputStream(FileOutputStream(tmpFile), 32 * 1024)).use { out ->
                out.write(MAGIC)
                out.writeShort(VERSION.toInt())
                out.writeShort(width)
                out.writeShort(height)
                out.writeShort(validFrames.size)
                out.writeInt(durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                for (i in validFrames.indices) {
                    out.writeShort(delays[i])
                    out.writeInt(offsets[i])
                    out.writeInt(lengths[i])
                }
                for (frame in validFrames) {
                    out.write(frame.bytes)
                }
                out.flush()
            }
            moveAtomically(tmpFile, targetFile)
            val dataStart = HEADER_BYTES.toLong() + validFrames.size.toLong() * ENTRY_BYTES.toLong()
            return DesktopCanvasSequenceIndex(
                file = targetFile,
                width = width,
                height = height,
                durationMs = durationMs,
                dataStartOffset = dataStart,
                delaysMs = delays,
                offsets = offsets,
                lengths = lengths,
            )
        } catch (_: IOException) {
            runCatching { tmpFile.delete() }
            return null
        } finally {
            if (tmpFile.exists()) runCatching { tmpFile.delete() }
        }
    }

    fun readIndex(file: File): DesktopCanvasSequenceIndex? {
        if (!file.isFile) return null
        val fileLen = file.length()
        if (fileLen < HEADER_BYTES.toLong()) return null
        return try {
            DataInputStream(FileInputStream(file)).use { input ->
                val magic = ByteArray(4)
                input.readFully(magic)
                if (!magic.contentEquals(MAGIC)) return null
                val version = input.readShort()
                if (version != VERSION) return null
                val width = input.readUnsignedShort()
                val height = input.readUnsignedShort()
                val frameCount = input.readUnsignedShort()
                val durationMs = input.readInt().toLong()
                if (width !in 1..MAX_DIMENSION || height !in 1..MAX_DIMENSION) return null
                if (frameCount !in 1..MAX_FRAMES) return null
                val dataStart = HEADER_BYTES.toLong() + frameCount.toLong() * ENTRY_BYTES.toLong()
                if (dataStart >= fileLen) return null

                val delays = IntArray(frameCount)
                val offsets = IntArray(frameCount)
                val lengths = IntArray(frameCount)
                val payloadSize = fileLen - dataStart
                for (i in 0 until frameCount) {
                    val delay = input.readUnsignedShort()
                    val offset = input.readInt()
                    val length = input.readInt()
                    if (offset < 0 || length <= 0 || length > MAX_SINGLE_FRAME_BYTES) return null
                    if (offset.toLong() + length.toLong() > payloadSize) return null
                    delays[i] = delay.coerceIn(
                        DesktopCanvasSequenceIndex.MIN_FRAME_DELAY_MS,
                        DesktopCanvasSequenceIndex.MAX_FRAME_DELAY_MS,
                    )
                    offsets[i] = offset
                    lengths[i] = length
                }
                DesktopCanvasSequenceIndex(
                    file = file,
                    width = width,
                    height = height,
                    durationMs = durationMs.coerceAtLeast(1L),
                    dataStartOffset = dataStart,
                    delaysMs = delays,
                    offsets = offsets,
                    lengths = lengths,
                )
            }
        } catch (_: IOException) {
            null
        }
    }

    fun pruneCacheDir(cacheDir: File, maxBytes: Long = DEFAULT_MAX_CACHE_BYTES) {
        if (!cacheDir.isDirectory) return
        data class Entry(val file: File, val length: Long, val lastModified: Long)
        val rawFiles = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(FILE_EXTENSION) } ?: return
        val entries = rawFiles.map { f -> Entry(f, f.length().coerceAtLeast(0L), f.lastModified()) }
        val budget = maxBytes.coerceAtLeast(0L)
        var total = entries.sumOf { it.length }
        if (total <= budget) return
        for (entry in entries.sortedWith(compareBy<Entry> { it.lastModified }.thenBy { it.file.name })) {
            if (total <= budget) break
            if (runCatching { entry.file.delete() }.getOrDefault(false) || !entry.file.exists()) {
                total -= entry.length
            }
        }
    }

    private fun moveAtomically(tmpFile: File, targetFile: File) {
        try {
            Files.move(
                tmpFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: Exception) {
            Files.move(tmpFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
