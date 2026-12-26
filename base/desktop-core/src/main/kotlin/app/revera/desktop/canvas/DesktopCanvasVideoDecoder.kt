/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.canvas

import app.revera.desktop.contracts.DesktopLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

interface CanvasMp4Decoder {
    suspend fun decodeToFrames(
        mp4Bytes: ByteArray,
        maxDimensionPx: Int = DEFAULT_MAX_DIMENSION_PX,
        targetFps: Int = DEFAULT_TARGET_FPS,
    ): DecodedCanvasFrames?

    companion object {
        const val DEFAULT_MAX_DIMENSION_PX = 480
        const val DEFAULT_TARGET_FPS = 20
    }
}

/**
 * Decodes Spotify Canvas MP4 clips via `ffmpeg` (`PATH` or standard Windows/Linux install paths)
 * without requiring any browser or WebCodecs host.
 *
 * Uses `image2pipe` + MJPEG output so all frames stream through stdout without creating dozens
 * of temporary image files on disk.
 */
class FfmpegCanvasDecoder(
    private val logger: DesktopLogger,
    private val executableName: String = "ffmpeg",
) : CanvasMp4Decoder {
    private val resolvedExecutable = AtomicReference<String?>(null)
    @Volatile private var probed = false

    fun isAvailable(): Boolean = resolveExecutable() != null

    private fun resolveExecutable(): String? {
        if (probed) return resolvedExecutable.get()
        val candidates = buildCandidateExecutables(executableName)
        val found = candidates.firstOrNull { candidate ->
            try {
                val proc = ProcessBuilder(candidate, "-version")
                    .redirectErrorStream(true)
                    .start()
                proc.inputStream.use { it.readBytes() }
                proc.waitFor(3, TimeUnit.SECONDS) && proc.exitValue() == 0
            } catch (_: Exception) {
                false
            }
        }
        resolvedExecutable.set(found)
        probed = true
        return found
    }

    override suspend fun decodeToFrames(
        mp4Bytes: ByteArray,
        maxDimensionPx: Int,
        targetFps: Int,
    ): DecodedCanvasFrames? {
        val executable = resolveExecutable() ?: return null
        if (mp4Bytes.isEmpty()) return null
        return withContext(Dispatchers.IO) {
            val tempInput = File.createTempFile("revera-canvas-", ".mp4")
            try {
                tempInput.writeBytes(mp4Bytes)
                val maxDim = maxDimensionPx.coerceIn(96, 720)
                val fps = targetFps.coerceIn(8, 30)
                val scaleFilter = "fps=$fps,scale='if(gt(iw,ih),min($maxDim,iw),-2)':'if(gt(iw,ih),-2,min($maxDim,ih))'"
                val process = ProcessBuilder(
                    executable,
                    "-hide_banner",
                    "-loglevel",
                    "error",
                    "-t",
                    MAX_DURATION_SEC_ARG,
                    "-i",
                    tempInput.absolutePath,
                    "-an",
                    "-vf",
                    scaleFilter,
                    "-f",
                    "image2pipe",
                    "-vcodec",
                    "mjpeg",
                    "-q:v",
                    "6",
                    "-",
                ).start()
                val rawOut = try {
                    val buf = ByteArrayOutputStream(256 * 1024)
                    val chunk = ByteArray(16 * 1024)
                    var total = 0
                    process.inputStream.use { stream ->
                        while (true) {
                            val read = stream.read(chunk)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_PIPE_BYTES) {
                                process.destroyForcibly()
                                return@withContext null
                            }
                            buf.write(chunk, 0, read)
                        }
                    }
                    val finished = process.waitFor(PROCESS_TIMEOUT_SEC, TimeUnit.SECONDS)
                    if (!finished) {
                        process.destroyForcibly()
                        return@withContext null
                    }
                    if (process.exitValue() != 0) return@withContext null
                    buf.toByteArray()
                } finally {
                    if (process.isAlive) process.destroyForcibly()
                }
                val jpegFrames = splitMjpegFrames(rawOut, MAX_FRAMES)
                if (jpegFrames.isEmpty()) return@withContext null
                val (w, h) = parseJpegDimensions(jpegFrames.first()) ?: (270 to 480)
                val delayMs = (1000 / fps).coerceIn(
                    DesktopCanvasSequenceIndex.MIN_FRAME_DELAY_MS,
                    DesktopCanvasSequenceIndex.MAX_FRAME_DELAY_MS,
                )
                DecodedCanvasFrames(
                    width = w,
                    height = h,
                    durationMs = jpegFrames.size.toLong() * delayMs.toLong(),
                    frames = jpegFrames.map { EncodedCanvasFrame(bytes = it, delayMs = delayMs) },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                logger.debug(TAG, "ffmpeg Canvas decode failed: ${e.message}")
                null
            } finally {
                runCatching { tempInput.delete() }
            }
        }
    }

    companion object {
        private const val TAG = "FfmpegCanvasDecoder"
        private const val MAX_DURATION_SEC_ARG = "10"
        private const val PROCESS_TIMEOUT_SEC = 12L
        private const val MAX_PIPE_BYTES = 16 * 1024 * 1024
        private const val MAX_FRAMES = 180

        internal fun buildCandidateExecutables(primary: String): List<String> {
            val out = LinkedHashSet<String>()
            out.add(primary)
            if (primary != "ffmpeg") return out.toList()
            val os = System.getProperty("os.name", "").lowercase(Locale.ROOT)
            if (os.contains("win")) {
                val localAppData = System.getenv("LOCALAPPDATA").orEmpty()
                val userHome = System.getProperty("user.home", "")
                listOf(
                    "$localAppData\\Microsoft\\WinGet\\Links\\ffmpeg.exe",
                    "$userHome\\scoop\\shims\\ffmpeg.exe",
                    "C:\\ProgramData\\chocolatey\\bin\\ffmpeg.exe",
                    "C:\\ffmpeg\\bin\\ffmpeg.exe",
                ).filter { File(it).isFile }.forEach(out::add)
            } else {
                listOf("/usr/bin/ffmpeg", "/usr/local/bin/ffmpeg", "/opt/homebrew/bin/ffmpeg")
                    .filter { File(it).isFile }
                    .forEach(out::add)
            }
            return out.toList()
        }

        internal fun splitMjpegFrames(streamBytes: ByteArray, maxFrames: Int): List<ByteArray> {
            val out = ArrayList<ByteArray>(64)
            var idx = 0
            val len = streamBytes.size
            while (idx + 3 < len && out.size < maxFrames) {
                var start = -1
                while (idx + 1 < len) {
                    if ((streamBytes[idx].toInt() and 0xFF) == 0xFF &&
                        (streamBytes[idx + 1].toInt() and 0xFF) == 0xD8
                    ) {
                        start = idx
                        idx += 2
                        break
                    }
                    idx++
                }
                if (start < 0) break
                var end = -1
                while (idx + 1 < len) {
                    if ((streamBytes[idx].toInt() and 0xFF) == 0xFF &&
                        (streamBytes[idx + 1].toInt() and 0xFF) == 0xD9
                    ) {
                        end = idx + 2
                        idx = end
                        break
                    }
                    idx++
                }
                if (end <= start) break
                out.add(streamBytes.copyOfRange(start, end))
            }
            return out
        }

        internal fun parseJpegDimensions(jpeg: ByteArray): Pair<Int, Int>? {
            if (jpeg.size < 12) return null
            if ((jpeg[0].toInt() and 0xFF) != 0xFF || (jpeg[1].toInt() and 0xFF) != 0xD8) return null
            var pos = 2
            while (pos + 9 < jpeg.size) {
                if ((jpeg[pos].toInt() and 0xFF) != 0xFF) {
                    pos++
                    continue
                }
                while (pos < jpeg.size && (jpeg[pos].toInt() and 0xFF) == 0xFF) pos++
                if (pos >= jpeg.size) break
                val marker = jpeg[pos].toInt() and 0xFF
                pos++
                if (marker == 0xD9 || marker == 0xDA) break
                if (marker == 0x01 || marker in 0xD0..0xD8) continue
                if (pos + 2 > jpeg.size) break
                val segLen = ((jpeg[pos].toInt() and 0xFF) shl 8) or (jpeg[pos + 1].toInt() and 0xFF)
                if (segLen < 2 || pos + segLen > jpeg.size) break
                val isSof = marker in 0xC0..0xC3 || marker in 0xC5..0xC7 || marker in 0xC9..0xCB || marker in 0xCD..0xCF
                if (isSof && segLen >= 7) {
                    val h = ((jpeg[pos + 3].toInt() and 0xFF) shl 8) or (jpeg[pos + 4].toInt() and 0xFF)
                    val w = ((jpeg[pos + 5].toInt() and 0xFF) shl 8) or (jpeg[pos + 6].toInt() and 0xFF)
                    if (w > 0 && h > 0) return w to h
                }
                pos += segLen
            }
            return null
        }
    }
}

class CompositeCanvasMp4Decoder(
    private val decoders: List<CanvasMp4Decoder>,
) : CanvasMp4Decoder {
    override suspend fun decodeToFrames(
        mp4Bytes: ByteArray,
        maxDimensionPx: Int,
        targetFps: Int,
    ): DecodedCanvasFrames? {
        for (decoder in decoders) {
            val result = decoder.decodeToFrames(mp4Bytes, maxDimensionPx, targetFps)
            if (result != null && result.frames.isNotEmpty()) return result
        }
        return null
    }
}
