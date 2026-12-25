/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.Charset
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

object AtomicFileStore {
    fun writeTextAtomically(
        target: File,
        content: String,
        charset: Charset = Charsets.UTF_8,
    ) {
        writeBytesAtomically(target, content.toByteArray(charset))
    }

    fun writeBytesAtomically(target: File, bytes: ByteArray) {
        val absoluteTarget = target.absoluteFile
        val parentDir = absoluteTarget.parentFile
            ?: throw IOException("Target path has no parent directory: ${absoluteTarget.path}")
        if (!parentDir.isDirectory && !parentDir.mkdirs() && !parentDir.isDirectory) {
            throw IOException("Failed to create parent directory: ${parentDir.path}")
        }

        val tempPath = Files.createTempFile(parentDir.toPath(), "${absoluteTarget.name}.", ".tmp")
        var moved = false
        try {
            FileChannel.open(
                tempPath,
                StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING,
            ).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) {
                    channel.write(buffer)
                }
                channel.force(true)
            }
            moveAtomically(tempPath, absoluteTarget.toPath())
            moved = true
        } catch (e: Exception) {
            cleanupTempFile(tempPath, e)
            throw e
        } finally {
            if (!moved) {
                cleanupTempFile(tempPath, null)
            }
        }
    }

    fun readTextOrNull(
        target: File,
        charset: Charset = Charsets.UTF_8,
    ): String? {
        val bytes = readBytesOrNull(target) ?: return null
        return String(bytes, charset)
    }

    fun readBytesOrNull(target: File): ByteArray? {
        if (!target.isFile) return null
        return try {
            Files.readAllBytes(target.toPath())
        } catch (_: NoSuchFileException) {
            null
        }
    }

    private fun moveAtomically(source: Path, destination: Path) {
        try {
            Files.move(
                source,
                destination,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source,
                destination,
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private fun cleanupTempFile(tempPath: Path, primaryError: Exception?) {
        try {
            Files.deleteIfExists(tempPath)
        } catch (cleanupError: Exception) {
            primaryError?.addSuppressed(cleanupError)
        }
    }
}
