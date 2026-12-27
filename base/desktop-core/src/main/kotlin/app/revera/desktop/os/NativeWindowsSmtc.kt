/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.audio.NativeDesktopDecoder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

internal interface WindowsSmtcNativeBackend {
    fun isAvailable(): Boolean
    fun start(): Boolean
    fun updateMetadata(payloadJson: String): Boolean
    fun pollEvent(timeoutMs: Long): String?
    fun close()
}

object NativeWindowsSmtc : WindowsSmtcNativeBackend {
    internal const val CLOSED_SENTINEL = "__CLOSED__"

    private val isWindows: Boolean =
        System.getProperty("os.name", "").lowercase(Locale.ROOT).contains("win")

    private val linkFailed = AtomicBoolean(false)

    private external fun startNative(): Boolean

    private external fun updateMetadataNative(payloadJson: String): Boolean

    private external fun pollEventNative(timeoutMs: Long): String?

    private external fun closeNative()

    override fun isAvailable(): Boolean =
        isWindows && !linkFailed.get() && NativeDesktopDecoder.isAvailable

    override fun start(): Boolean {
        if (!isAvailable()) {
            return false
        }
        return try {
            startNative()
        } catch (_: UnsatisfiedLinkError) {
            linkFailed.set(true)
            false
        }
    }

    override fun updateMetadata(payloadJson: String): Boolean {
        if (!isAvailable()) {
            return false
        }
        return try {
            updateMetadataNative(payloadJson)
        } catch (_: UnsatisfiedLinkError) {
            linkFailed.set(true)
            false
        }
    }

    override fun pollEvent(timeoutMs: Long): String? {
        if (!isAvailable()) {
            return CLOSED_SENTINEL
        }
        return try {
            pollEventNative(timeoutMs.coerceAtLeast(0L))
        } catch (_: UnsatisfiedLinkError) {
            linkFailed.set(true)
            CLOSED_SENTINEL
        }
    }

    override fun close() {
        if (!isWindows || linkFailed.get() || !NativeDesktopDecoder.isAvailable) {
            return
        }
        try {
            closeNative()
        } catch (_: UnsatisfiedLinkError) {
            linkFailed.set(true)
        }
    }
}
