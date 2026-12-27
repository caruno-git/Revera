/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import app.revera.desktop.audio.NativeDesktopDecoder
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopThemeMode
import app.revera.desktop.os.DesktopPlatformPaths
import app.revera.desktop.os.NativeDesktopWindow
import kotlinx.coroutines.delay
import java.awt.BasicStroke
import java.awt.Color as AwtColor
import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.Window
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import javax.swing.text.JTextComponent

@Composable
internal fun DesktopDarkTitleBarEffect(
    window: Window,
    windowVisible: Boolean,
    themeMode: DesktopThemeMode,
    accentArgb: Long,
    services: DesktopAppServices,
) {
    LaunchedEffect(window, windowVisible, themeMode, accentArgb) {
        if (!windowVisible) return@LaunchedEffect
        window.background = AwtColor(0, 0, 0)
        val (captionRgb, borderRgb) = titleBarColorsFor(themeMode, accentArgb)
        var applied = false
        val retryDelaysMs = longArrayOf(0L, 80L, 180L, 350L, 700L)
        for (waitMs in retryDelaysMs) {
            if (waitMs > 0L) delay(waitMs)
            if (!window.isDisplayable) continue
            val ok = NativeDesktopWindow.applyDarkTitleBar(
                captionRgb = captionRgb,
                borderRgb = borderRgb,
                textRgb = 0xFFFFFF,
                darkMode = true,
            )
            if (ok && window.isShowing) {
                applied = true
                break
            }
        }
        services.logger.info(
            "WindowChrome",
            "Dark titlebar applied=$applied nativeLoaded=${NativeDesktopDecoder.isAvailable} mode=$themeMode",
        )
    }
}

internal fun formatWindowTitle(track: DesktopAudioTrack?): String =
    if (track != null) {
        if (track.artist.isNotBlank()) "${track.title} - ${track.artist} | Revera" else "${track.title} | Revera"
    } else {
        "Revera"
    }

internal fun isTextFieldCurrentlyFocused(): Boolean {
    val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner ?: return false
    return owner is JTextComponent
}

internal fun readPrimaryScreenSize(): Pair<Int, Int> {
    if (GraphicsEnvironment.isHeadless()) return 1920 to 1080
    return runCatching {
        val dim = Toolkit.getDefaultToolkit().screenSize
        dim.width to dim.height
    }.getOrDefault(1920 to 1080)
}

internal fun titleBarColorsFor(
    themeMode: DesktopThemeMode,
    accentArgb: Long,
): Pair<Int, Int> = when (themeMode) {
    DesktopThemeMode.DARK -> 0x0E0E13 to 0x262632
    DesktopThemeMode.AMOLED -> 0x000000 to 0x18181E
    DesktopThemeMode.IMMERSIVE -> {
        val accentR = ((accentArgb ushr 16) and 0xFFL).toInt()
        val accentG = ((accentArgb ushr 8) and 0xFFL).toInt()
        val accentB = (accentArgb and 0xFFL).toInt()
        val borderR = (0x1D * 88 + accentR * 12) / 100
        val borderG = (0x1B * 88 + accentG * 12) / 100
        val borderB = (0x24 * 88 + accentB * 12) / 100
        val borderRgb = (borderR shl 16) or (borderG shl 8) or borderB
        0x09070B to borderRgb
    }
}

internal fun loadAppWindowIcon(): BufferedImage = loadBundledAppIcon() ?: createProgrammaticAppIcon()

private fun loadBundledAppIcon(): BufferedImage? = runCatching {
    DesktopPlatformPaths::class.java.classLoader
        .getResourceAsStream("icons/revera_app_128.png")
        ?.use { ImageIO.read(it) }
}.getOrNull()

private fun createProgrammaticAppIcon(): BufferedImage {
    val size = 128
    val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    try {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)

        g.color = AwtColor(0x10, 0x10, 0x14)
        g.fillRoundRect(4, 4, size - 8, size - 8, 30, 30)
        g.color = AwtColor(0x23, 0x24, 0x2C)
        g.stroke = BasicStroke(2.0f)
        g.drawRoundRect(5, 5, size - 10, size - 10, 28, 28)

        val glyph = Path2D.Float().apply {
            moveTo(49f, 100f)
            lineTo(49f, 51f)
            curveTo(49f, 34f, 62f, 28f, 74f, 29f)
            curveTo(88f, 30f, 96f, 40f, 95f, 53f)
            curveTo(94f, 67f, 80f, 77f, 58f, 79f)
            curveTo(41f, 80f, 28f, 75f, 28f, 67f)
            curveTo(28f, 59f, 39f, 54f, 53f, 55f)
            curveTo(72f, 57f, 91f, 70f, 99f, 100f)
        }
        g.color = AwtColor(0x1E, 0xD7, 0x60)
        g.stroke = BasicStroke(9.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(glyph)
    } finally {
        g.dispose()
    }
    return image
}
