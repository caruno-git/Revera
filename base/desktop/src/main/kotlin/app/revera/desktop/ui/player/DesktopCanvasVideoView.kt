/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import app.revera.desktop.canvas.DesktopCanvasSequenceCodec
import app.revera.desktop.canvas.DesktopCanvasSequenceIndex
import app.revera.desktop.canvas.DesktopCanvasSequenceReader
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopTrackCanvas
import app.revera.desktop.ui.look.LocalDesktopWindowVisible
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage

private const val CANVAS_PREFETCH_DELAY_MS = 1_200L
private const val MIN_SLEEP_MS = 8L

@Composable
fun rememberTrackCanvas(
    trackUri: String?,
    nextTrackUri: String?,
    services: DesktopAppServices,
    enabled: Boolean,
): DesktopTrackCanvas? {
    val windowVisible = LocalDesktopWindowVisible.current
    var canvas by remember(trackUri, enabled) {
        mutableStateOf(
            if (enabled && !trackUri.isNullOrBlank()) services.canvas.peekReady(trackUri) else null,
        )
    }

    LaunchedEffect(trackUri, enabled) {
        if (!enabled || trackUri.isNullOrBlank()) {
            canvas = null
            return@LaunchedEffect
        }
        services.canvas.peekReady(trackUri)?.let { cached ->
            canvas = cached
            return@LaunchedEffect
        }
        try {
            canvas = services.canvas.resolveCanvas(trackUri)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            canvas = null
        }
    }

    LaunchedEffect(nextTrackUri, enabled, windowVisible) {
        if (!enabled || !windowVisible || nextTrackUri.isNullOrBlank()) return@LaunchedEffect
        if (!nextTrackUri.startsWith("spotify:track:")) return@LaunchedEffect
        delay(CANVAS_PREFETCH_DELAY_MS)
        try {
            services.canvas.warmTrackCanvas(nextTrackUri)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Prefetch is best-effort.
        }
    }

    return canvas
}

/**
 * Streams and loops a cached `.rcvs` Canvas frame pack one Skia bitmap at a time so looping video
 * stays inside Desktop's `-Xmx256m` memory budget and pauses with zero CPU when hidden or paused.
 */
@Composable
fun DesktopCanvasVideoSurface(
    canvas: DesktopTrackCanvas,
    isPlaying: Boolean,
    contentDescription: String,
    modifier: Modifier = Modifier,
    onFirstFrameReady: () -> Unit = {},
) {
    val windowVisible = LocalDesktopWindowVisible.current
    val readerHolder = remember(canvas.sequenceFile.absolutePath) { CanvasReaderHolder() }
    var activeBitmap by remember(canvas.sequenceFile.absolutePath) { mutableStateOf<ImageBitmap?>(null) }

    DisposableEffect(canvas.sequenceFile.absolutePath) {
        onDispose {
            readerHolder.close()
        }
    }

    LaunchedEffect(canvas.sequenceFile.absolutePath) {
        val firstBytes = withContext(Dispatchers.IO) {
            readerHolder.openAndReadFirstFrame(canvas.sequenceFile)
        } ?: return@LaunchedEffect
        val firstBitmap = withContext(Dispatchers.Default) { decodeCanvasFrame(firstBytes) }
        if (firstBitmap != null) {
            activeBitmap = firstBitmap
            onFirstFrameReady()
        }
    }

    LaunchedEffect(canvas.sequenceFile.absolutePath, isPlaying, windowVisible, activeBitmap != null) {
        if (!isPlaying || !windowVisible || activeBitmap == null) return@LaunchedEffect
        val index = readerHolder.index ?: return@LaunchedEffect
        val reader = readerHolder.reader ?: return@LaunchedEffect
        if (index.frameCount <= 1) return@LaunchedEffect

        var frameIdx = readerHolder.currentFrameIndex
        while (isActive) {
            val delayMs = index.frameDelayMs(frameIdx).toLong()
            val nextIdx = (frameIdx + 1) % index.frameCount
            val startNs = System.nanoTime()
            val nextBitmap = withContext(Dispatchers.Default) {
                val bytes = reader.readFrameBytes(nextIdx) ?: return@withContext null
                decodeCanvasFrame(bytes)
            }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            val sleepMs = (delayMs - elapsedMs).coerceAtLeast(MIN_SLEEP_MS)
            delay(sleepMs)
            if (nextBitmap != null) {
                activeBitmap = nextBitmap
                frameIdx = nextIdx
                readerHolder.currentFrameIndex = frameIdx
            }
        }
    }

    val frame = activeBitmap
    if (frame != null) {
        Image(
            bitmap = frame,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            filterQuality = FilterQuality.Medium,
            modifier = modifier.fillMaxSize(),
        )
    }
}

internal fun decodeCanvasFrame(bytes: ByteArray): ImageBitmap? = runCatching {
    val decoded = SkiaImage.makeFromEncoded(bytes)
    try {
        decoded.toComposeImageBitmap()
    } finally {
        decoded.close()
    }
}.getOrNull()

private class CanvasReaderHolder {
    private val lock = Any()
    @Volatile var index: DesktopCanvasSequenceIndex? = null
    @Volatile var reader: DesktopCanvasSequenceReader? = null
    @Volatile var currentFrameIndex: Int = 0
    @Volatile private var disposed: Boolean = false

    fun openAndReadFirstFrame(file: java.io.File): ByteArray? {
        if (disposed) return null
        val parsed = DesktopCanvasSequenceCodec.readIndex(file) ?: return null
        val opened = runCatching { DesktopCanvasSequenceReader(parsed) }.getOrNull() ?: return null
        val attached = synchronized(lock) {
            if (disposed) {
                false
            } else {
                val prev = reader
                index = parsed
                reader = opened
                currentFrameIndex = 0
                prev?.close()
                true
            }
        }
        if (!attached) {
            opened.close()
            return null
        }
        val bytes = opened.readFrameBytes(0)
        if (bytes == null) {
            close()
        }
        return bytes
    }

    fun close() {
        val prev = synchronized(lock) {
            disposed = true
            val old = reader
            reader = null
            index = null
            currentFrameIndex = 0
            old
        }
        prev?.close()
    }
}
