/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

object NativeDesktopDecoder {
    private const val LIB_BASE_NAME = "orpheon_audio"

    private val loadResult: Pair<Boolean, String?> = tryLoadLibrary()

    val isAvailable: Boolean
        get() = loadResult.first

    val loadedFrom: String?
        get() = loadResult.second

    private external fun openFileNative(path: String): Long

    private external fun openBytesNative(data: ByteArray, hintExt: String?): Long

    private external fun probeInfoNative(handle: Long): LongArray?

    private external fun probeCodecNative(handle: Long): String?

    private external fun readInterleavedFloatNative(
        handle: Long,
        outSamples: FloatArray,
        maxFrames: Int,
    ): Int

    private external fun seekMsNative(handle: Long, positionMs: Long): Boolean

    private external fun closeNative(handle: Long)

    fun openFile(file: File): PcmAudioDecoder? {
        if (!isAvailable || !file.isFile) return null
        val handle = openFileNative(file.absolutePath)
        if (handle <= 0L) return null
        val container = file.extension.lowercase(Locale.ROOT).ifBlank { "audio" }
        return buildDecoder(handle, container)
    }

    fun openBytes(
        bytes: ByteArray,
        hintExt: String? = null,
        containerHint: String = "",
    ): PcmAudioDecoder? {
        if (!isAvailable || bytes.isEmpty()) return null
        val normalizedHint = hintExt?.trim()?.trimStart('.')?.lowercase(Locale.ROOT)?.ifBlank { null }
        val handle = openBytesNative(bytes, normalizedHint)
        if (handle <= 0L) return null
        val container = containerHint.ifBlank { normalizedHint ?: "stream" }
        return buildDecoder(handle, container)
    }

    internal fun wrapHandle(
        handle: Long,
        container: String,
        backendLabel: String = "Rust Symphonia",
    ): PcmAudioDecoder? {
        if (!isAvailable || handle <= 0L) return null
        return buildDecoder(handle, container, backendLabel)
    }

    private fun buildDecoder(
        handle: Long,
        container: String,
        backendLabel: String = "Rust Symphonia",
    ): PcmAudioDecoder? {
        val rawInfo = probeInfoNative(handle)
        if (rawInfo == null || rawInfo.size < 5) {
            closeNative(handle)
            return null
        }
        val sampleRate = rawInfo[0].toInt()
        val channels = rawInfo[1].toInt()
        val bitDepth = rawInfo[2].toInt().coerceAtLeast(16)
        val durationMs = rawInfo[3].coerceAtLeast(0L)
        val bitrateKbps = rawInfo[4].toInt().coerceAtLeast(0)
        if (sampleRate <= 0 || channels <= 0) {
            closeNative(handle)
            return null
        }
        val codec = probeCodecNative(handle)?.ifBlank { "audio" } ?: "audio"
        val info = AudioStreamInfo(
            sampleRateHz = sampleRate,
            channels = channels,
            bitDepth = bitDepth,
            durationMs = durationMs,
            bitrateKbps = bitrateKbps,
            codec = codec,
            container = container,
            decoderBackend = backendLabel,
        )
        return NativePcmAudioDecoder(handle, info)
    }

    internal fun readFramesInternal(handle: Long, out: FloatArray, maxFrames: Int): Int =
        readInterleavedFloatNative(handle, out, maxFrames)

    internal fun seekMsInternal(handle: Long, positionMs: Long): Boolean =
        seekMsNative(handle, positionMs)

    internal fun closeInternal(handle: Long) {
        closeNative(handle)
    }

    private fun tryLoadLibrary(): Pair<Boolean, String?> {
        val fileName = mappedLibraryFileName()
        val platformDir = platformResourceDir()
        val candidates = buildCandidatePaths(fileName, platformDir)
        for (candidate in candidates) {
            if (candidate.isFile) {
                val loaded = tryLoadPath(candidate.absolutePath)
                if (loaded) {
                    return true to candidate.absolutePath
                }
            }
        }
        val loadedByName = try {
            System.loadLibrary(LIB_BASE_NAME)
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
        return if (loadedByName) true to LIB_BASE_NAME else false to null
    }

    private fun tryLoadPath(path: String): Boolean = try {
        System.load(path)
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun buildCandidatePaths(fileName: String, platformDir: String): List<File> {
        val result = ArrayList<File>(10)
        val explicit = System.getProperty("orpheon.native.path")?.trim().orEmpty()
        if (explicit.isNotEmpty()) {
            val file = File(explicit)
            if (file.isDirectory) {
                result += File(file, fileName)
                result += File(File(file, platformDir), fileName)
            } else {
                result += file
            }
        }
        val composeRes = System.getProperty("compose.application.resources.dir")?.trim().orEmpty()
        if (composeRes.isNotEmpty()) {
            val resDir = File(composeRes)
            result += File(resDir, fileName)
            result += File(File(resDir, platformDir), fileName)
        }
        val cwd = File(System.getProperty("user.dir", "."))
        result += File(cwd, "desktop/resources/$platformDir/$fileName")
        result += File(cwd, "base/desktop/resources/$platformDir/$fileName")
        result += File(cwd, "../desktop/resources/$platformDir/$fileName")
        result += File(cwd, "resources/$platformDir/$fileName")
        result += File(cwd, "audio-transport-rust/target/release/$fileName")
        result += File(cwd, "../audio-transport-rust/target/release/$fileName")
        val cargoTargetDir = System.getenv("CARGO_TARGET_DIR")?.trim().orEmpty()
        if (cargoTargetDir.isNotEmpty()) {
            result += File(cargoTargetDir, "release/$fileName")
        }
        return result
    }

    private fun mappedLibraryFileName(): String {
        val os = System.getProperty("os.name", "").lowercase(Locale.ROOT)
        return when {
            os.contains("mac") || os.contains("darwin") -> "lib$LIB_BASE_NAME.dylib"
            os.contains("win") -> "$LIB_BASE_NAME.dll"
            else -> "lib$LIB_BASE_NAME.so"
        }
    }

    private fun platformResourceDir(): String {
        val os = System.getProperty("os.name", "").lowercase(Locale.ROOT)
        val arch = System.getProperty("os.arch", "").lowercase(Locale.ROOT)
        val archSuffix = if (arch.contains("aarch64") || arch.contains("arm")) "arm64" else "x64"
        return when {
            os.contains("mac") || os.contains("darwin") -> "macos-$archSuffix"
            os.contains("win") -> "windows-$archSuffix"
            else -> "linux-$archSuffix"
        }
    }

    private class NativePcmAudioDecoder(
        private val handle: Long,
        override val info: AudioStreamInfo,
    ) : PcmAudioDecoder {
        private val closed = AtomicBoolean(false)
        private val lock = Any()

        override fun readFrames(outInterleavedFloat: FloatArray, maxFrames: Int): Int {
            if (closed.get() || maxFrames <= 0) return 0
            synchronized(lock) {
                if (closed.get()) return 0
                val frames = readFramesInternal(handle, outInterleavedFloat, maxFrames)
                return if (frames > 0) frames else 0
            }
        }

        override fun seekMs(positionMs: Long): Boolean {
            if (closed.get()) return false
            synchronized(lock) {
                if (closed.get()) return false
                val targetMs = if (info.durationMs > 0L && positionMs >= info.durationMs) {
                    (info.durationMs - 1L).coerceAtLeast(0L)
                } else {
                    positionMs.coerceAtLeast(0L)
                }
                return seekMsInternal(handle, targetMs)
            }
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                synchronized(lock) {
                    closeInternal(handle)
                }
            }
        }
    }
}
