/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.audio.NativeDesktopDecoder
import java.util.Locale

object NativeDesktopWindow {
    private val isWindows: Boolean =
        System.getProperty("os.name", "").lowercase(Locale.ROOT).contains("win")

    private external fun applyWindowChromeNative(
        captionBgr: Int,
        borderBgr: Int,
        textBgr: Int,
        darkMode: Boolean,
    ): Boolean

    private external fun setProcessWindowsVisibleNative(
        pid: Long,
        visible: Boolean,
    ): Boolean

    private external fun bindChildProcessToParentNative(
        pid: Long,
    ): Boolean

    val supportsNativeWindowHiding: Boolean
        get() = isWindows && NativeDesktopDecoder.isAvailable

    fun rgbToBgr(rgb: Int): Int {
        val r = (rgb ushr 16) and 0xFF
        val g = (rgb ushr 8) and 0xFF
        val b = rgb and 0xFF
        return (b shl 16) or (g shl 8) or r
    }

    fun applyDarkTitleBar(
        captionRgb: Int = 0x000000,
        borderRgb: Int = 0x1F1F26,
        textRgb: Int = 0xFFFFFF,
        darkMode: Boolean = true,
    ): Boolean {
        if (!isWindows || !NativeDesktopDecoder.isAvailable) {
            return false
        }
        return try {
            applyWindowChromeNative(
                captionBgr = rgbToBgr(captionRgb),
                borderBgr = rgbToBgr(borderRgb),
                textBgr = rgbToBgr(textRgb),
                darkMode = darkMode,
            )
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    fun setProcessWindowsVisible(pid: Long, visible: Boolean): Boolean {
        if (pid <= 0L || !isWindows || !NativeDesktopDecoder.isAvailable) {
            return false
        }
        return try {
            setProcessWindowsVisibleNative(pid = pid, visible = visible)
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    fun bindChildProcessToParent(pid: Long): Boolean {
        if (pid <= 0L || !isWindows || !NativeDesktopDecoder.isAvailable) {
            return false
        }
        return try {
            bindChildProcessToParentNative(pid = pid)
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }
}
