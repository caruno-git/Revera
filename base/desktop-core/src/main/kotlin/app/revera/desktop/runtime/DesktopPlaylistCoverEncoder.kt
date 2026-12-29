/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageOutputStream

/**
 * Encodes user-selected images to Spotify's playlist cover format:
 * center-cropped square, 640x640, opaque RGB JPEG under 256 KiB.
 */
object DesktopPlaylistCoverEncoder {
    const val TARGET_SIZE_PX = 640
    const val MAX_JPEG_BYTES = 256 * 1024
    private const val INITIAL_QUALITY = 0.90f
    private const val QUALITY_STEP = 0.10f
    private const val MIN_QUALITY = 0.30f
    private val TRANSPARENCY_FILL = Color(0x12, 0x12, 0x12)

    fun encodeFile(file: File): ByteArray? {
        if (!file.isFile || file.length() <= 0L) return null
        val decoded = runCatching { ImageIO.read(file) }.getOrNull() ?: return null
        return encodeBufferedImage(decoded)
    }

    fun encodeBufferedImage(source: BufferedImage): ByteArray {
        val srcW = source.width
        val srcH = source.height
        require(srcW > 0 && srcH > 0) { "Cover image has empty dimensions" }
        val side = minOf(srcW, srcH)
        val cropX = (srcW - side) / 2
        val cropY = (srcH - side) / 2

        val squared = BufferedImage(TARGET_SIZE_PX, TARGET_SIZE_PX, BufferedImage.TYPE_INT_RGB)
        val g = squared.createGraphics()
        try {
            g.color = TRANSPARENCY_FILL
            g.fillRect(0, 0, TARGET_SIZE_PX, TARGET_SIZE_PX)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.drawImage(
                source,
                0,
                0,
                TARGET_SIZE_PX,
                TARGET_SIZE_PX,
                cropX,
                cropY,
                cropX + side,
                cropY + side,
                null,
            )
        } finally {
            g.dispose()
        }

        var quality = INITIAL_QUALITY
        var best = compressJpeg(squared, quality)
        while (best.size > MAX_JPEG_BYTES && quality > MIN_QUALITY) {
            quality = (quality - QUALITY_STEP).coerceAtLeast(MIN_QUALITY)
            best = compressJpeg(squared, quality)
        }
        return best
    }

    private fun compressJpeg(image: BufferedImage, quality: Float): ByteArray {
        val writers = ImageIO.getImageWritersByFormatName("jpeg")
        check(writers.hasNext()) { "No JPEG ImageWriter available in JVM" }
        val writer = writers.next()
        val out = ByteArrayOutputStream()
        try {
            MemoryCacheImageOutputStream(out).use { ios ->
                writer.output = ios
                val param = writer.defaultWriteParam
                if (param.canWriteCompressed()) {
                    param.compressionMode = ImageWriteParam.MODE_EXPLICIT
                    param.compressionQuality = quality.coerceIn(0.1f, 1.0f)
                }
                writer.write(null, IIOImage(image, null, null), param)
                ios.flush()
            }
        } finally {
            writer.dispose()
        }
        return out.toByteArray()
    }
}
