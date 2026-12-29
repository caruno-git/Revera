/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopMediaCommand
import java.awt.AWTException
import java.awt.BasicStroke
import java.awt.Color
import java.awt.EventQueue
import java.awt.GraphicsEnvironment
import java.awt.HeadlessException
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.RenderingHints
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class DesktopTrayManager(
    private val logger: DesktopLogger? = null,
    private val headless: Boolean = GraphicsEnvironment.isHeadless(),
) : Closeable {

    private val lock = Any()
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val lastShowTriggerMs = AtomicLong(0L)
    @Volatile
    private var lastAppliedTooltip: String = DEFAULT_TOOLTIP
    private var trayIcon: TrayIcon? = null

    val supported: Boolean
        get() = !headless && !closed.get() && isSystemTraySupported()

    fun start(
        onShowWindow: () -> Unit,
        onQuit: () -> Unit,
        onMediaCommand: (DesktopMediaCommand) -> Unit,
    ) {
        if (closed.get() || !started.compareAndSet(false, true)) return
        if (!supported) {
            logger?.info(TAG, "System tray is not supported in this environment")
            return
        }

        try {
            val systemTray = SystemTray.getSystemTray()
            val traySize = systemTray.trayIconSize
            val iconDimension = maxOf(traySize.width, traySize.height, 24).coerceIn(16, 64)
            val popup = buildPopupMenu(
                onShowWindow = onShowWindow,
                onQuit = onQuit,
                onMediaCommand = onMediaCommand,
            )
            val icon = TrayIcon(createTrayIconImage(iconDimension), DEFAULT_TOOLTIP, popup).apply {
                isImageAutoSize = true
                addActionListener {
                    triggerShowDebounced(onShowWindow)
                }
                addMouseListener(
                    object : MouseAdapter() {
                        override fun mouseClicked(event: MouseEvent) {
                            if (event.clickCount >= 2 && event.button == MouseEvent.BUTTON1) {
                                triggerShowDebounced(onShowWindow)
                            }
                        }
                    },
                )
            }
            systemTray.add(icon)
            synchronized(lock) {
                if (closed.get()) {
                    systemTray.remove(icon)
                } else {
                    trayIcon = icon
                }
            }
        } catch (e: AWTException) {
            logger?.warn(TAG, "Failed to install system tray icon", e)
        } catch (e: UnsupportedOperationException) {
            logger?.info(TAG, "System tray is unavailable: ${e.message}")
        } catch (e: HeadlessException) {
            logger?.info(TAG, "System tray skipped in headless mode")
        } catch (e: SecurityException) {
            logger?.warn(TAG, "Security manager prevented system tray registration", e)
        }
    }

    fun updatePlayingState(title: String, artist: String, isPlaying: Boolean) {
        val icon = synchronized(lock) { trayIcon } ?: return
        val tooltip = formatTooltip(title = title, artist = artist, isPlaying = isPlaying)
        if (tooltip == lastAppliedTooltip) return
        lastAppliedTooltip = tooltip
        EventQueue.invokeLater {
            try {
                icon.toolTip = tooltip
            } catch (e: Exception) {
                logger?.debug(TAG, "Failed to update tray tooltip: ${e.message}")
            }
        }
    }

    fun showNotification(title: String, message: String) {
        if (title.isBlank() && message.isBlank()) return
        val icon = synchronized(lock) { trayIcon } ?: return
        EventQueue.invokeLater {
            try {
                icon.displayMessage(title, message, TrayIcon.MessageType.INFO)
            } catch (e: Exception) {
                logger?.debug(TAG, "Failed to show tray notification: ${e.message}")
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        lastAppliedTooltip = DEFAULT_TOOLTIP
        val icon = synchronized(lock) {
            val current = trayIcon
            trayIcon = null
            current
        } ?: return

        try {
            if (!headless && isSystemTraySupported()) {
                SystemTray.getSystemTray().remove(icon)
            }
        } catch (e: Exception) {
            logger?.debug(TAG, "Failed to remove system tray icon cleanly: ${e.message}")
        }
    }

    private fun buildPopupMenu(
        onShowWindow: () -> Unit,
        onQuit: () -> Unit,
        onMediaCommand: (DesktopMediaCommand) -> Unit,
    ): PopupMenu {
        val popup = PopupMenu(DEFAULT_TOOLTIP)

        val showItem = MenuItem("Show Revera")
        showItem.addActionListener { onShowWindow() }
        popup.add(showItem)

        val playPauseItem = MenuItem("Play / Pause")
        playPauseItem.addActionListener { onMediaCommand(DesktopMediaCommand.TOGGLE_PLAY_PAUSE) }
        popup.add(playPauseItem)

        val nextItem = MenuItem("Next Track")
        nextItem.addActionListener { onMediaCommand(DesktopMediaCommand.NEXT) }
        popup.add(nextItem)

        val prevItem = MenuItem("Previous Track")
        prevItem.addActionListener { onMediaCommand(DesktopMediaCommand.PREVIOUS) }
        popup.add(prevItem)

        popup.addSeparator()

        val quitItem = MenuItem("Quit")
        quitItem.addActionListener { onQuit() }
        popup.add(quitItem)

        return popup
    }

    // TrayIcon may deliver both MouseListener(clickCount=2) and ActionListener on the same double-click.
    private fun triggerShowDebounced(onShowWindow: () -> Unit) {
        val now = System.currentTimeMillis()
        val previous = lastShowTriggerMs.get()
        if (now - previous < DOUBLE_CLICK_DEBOUNCE_MS) return
        if (lastShowTriggerMs.compareAndSet(previous, now)) {
            onShowWindow()
        }
    }

    private fun isSystemTraySupported(): Boolean = try {
        SystemTray.isSupported()
    } catch (_: HeadlessException) {
        false
    } catch (_: UnsupportedOperationException) {
        false
    } catch (_: SecurityException) {
        false
    }

    companion object {
        const val DEFAULT_TOOLTIP = "Revera"
        const val MAX_TOOLTIP_LENGTH = 120
        private const val DOUBLE_CLICK_DEBOUNCE_MS = 250L
        private const val TAG = "DesktopTray"

        private val BG_COLOR = Color(0x12, 0x12, 0x16)
        private val RIM_COLOR = Color(0x2B, 0x2B, 0x33)
        private val ACCENT_COLOR = Color(0x1D, 0xB9, 0x54)

        fun formatTooltip(title: String, artist: String, isPlaying: Boolean): String {
            val cleanTitle = title.trim()
            if (cleanTitle.isEmpty()) return DEFAULT_TOOLTIP
            val cleanArtist = artist.trim()
            val prefix = if (isPlaying) "Playing: " else "Paused: "
            val body = if (cleanArtist.isNotEmpty()) "$cleanTitle - $cleanArtist" else cleanTitle
            val full = prefix + body
            return if (full.length <= MAX_TOOLTIP_LENGTH) {
                full
            } else {
                full.take(MAX_TOOLTIP_LENGTH - 3) + "..."
            }
        }

        fun createTrayIconImage(size: Int = 32): BufferedImage {
            val dim = size.coerceIn(16, 128)
            val image = BufferedImage(dim, dim, BufferedImage.TYPE_INT_ARGB)
            val g = image.createGraphics()
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
                g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)

                val inset = dim * 0.06
                val circleDiameter = dim - inset * 2.0
                val circle = Ellipse2D.Double(inset, inset, circleDiameter, circleDiameter)
                g.color = BG_COLOR
                g.fill(circle)

                g.color = RIM_COLOR
                g.stroke = BasicStroke((dim * 0.05f).coerceAtLeast(1f))
                g.draw(circle)

                // Draw two subtle left waveform bars and a crisp right-pointing play chevron in Revera green.
                g.color = ACCENT_COLOR
                val barWidth = dim * 0.09
                val barRadius = barWidth * 0.8
                val leftBarX = dim * 0.24
                val midBarX = dim * 0.38
                g.fill(
                    RoundRectangle2D.Double(
                        leftBarX,
                        dim * 0.36,
                        barWidth,
                        dim * 0.28,
                        barRadius,
                        barRadius,
                    ),
                )
                g.fill(
                    RoundRectangle2D.Double(
                        midBarX,
                        dim * 0.26,
                        barWidth,
                        dim * 0.48,
                        barRadius,
                        barRadius,
                    ),
                )

                val chevron = Path2D.Double().apply {
                    moveTo(dim * 0.54, dim * 0.28)
                    lineTo(dim * 0.80, dim * 0.50)
                    lineTo(dim * 0.54, dim * 0.72)
                    closePath()
                }
                g.fill(chevron)
            } finally {
                g.dispose()
            }
            return image
        }
    }
}
