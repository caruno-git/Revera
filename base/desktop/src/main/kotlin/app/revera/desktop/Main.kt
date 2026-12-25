/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.revera.desktop.contracts.DesktopWindowBounds
import app.revera.desktop.os.MIN_DESKTOP_WINDOW_HEIGHT
import app.revera.desktop.os.MIN_DESKTOP_WINDOW_WIDTH
import app.revera.desktop.os.sanitizeWindowBounds
import app.revera.desktop.runtime.DesktopAppRuntime
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.shell.handleDesktopKeyEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.awt.BasicStroke
import java.awt.Color as AwtColor
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.image.BufferedImage
import javax.swing.SwingUtilities
import javax.swing.text.JTextComponent

@OptIn(FlowPreview::class)
fun main() {
    val runtime = DesktopAppRuntime.create()
    val services = runtime.services
    val initialSettings = services.settings.current()
    val screen = readPrimaryScreenSize()
    val restoredBounds = sanitizeWindowBounds(
        bounds = initialSettings.windowBounds,
        screenWidth = screen.first,
        screenHeight = screen.second,
    )
    val appIcon = rememberProgrammaticAppIcon()

    application {
        val navigator = remember { DesktopNavigator() }
        val settings by services.settings.settings.collectAsState()
        val playback by services.playback.playback.collectAsState()
        val scope = rememberCoroutineScope()

        var windowVisible by remember { mutableStateOf(true) }
        var showWelcome by remember { mutableStateOf(!initialSettings.onboardingCompleted) }

        val restoredX = restoredBounds.x
        val restoredY = restoredBounds.y
        val windowState = rememberWindowState(
            placement = if (restoredBounds.maximized) WindowPlacement.Maximized else WindowPlacement.Floating,
            position = if (restoredX != null && restoredY != null) {
                WindowPosition.Absolute(restoredX.dp, restoredY.dp)
            } else {
                WindowPosition.Aligned(Alignment.Center)
            },
            size = DpSize(restoredBounds.width.dp, restoredBounds.height.dp),
        )

        fun shutdownAndExit() {
            runtime.close()
            exitApplication()
        }

        LaunchedEffect(runtime) {
            runtime.start(
                onShowWindow = {
                    SwingUtilities.invokeLater {
                        windowVisible = true
                        windowState.isMinimized = false
                    }
                },
                onQuit = {
                    SwingUtilities.invokeLater {
                        shutdownAndExit()
                    }
                },
            )
        }

        LaunchedEffect(windowState) {
            snapshotFlow {
                val pos = windowState.position
                val absX = if (pos is WindowPosition.Absolute) pos.x.value.toInt() else null
                val absY = if (pos is WindowPosition.Absolute) pos.y.value.toInt() else null
                DesktopWindowBounds(
                    x = absX,
                    y = absY,
                    width = windowState.size.width.value.toInt().coerceAtLeast(MIN_DESKTOP_WINDOW_WIDTH),
                    height = windowState.size.height.value.toInt().coerceAtLeast(MIN_DESKTOP_WINDOW_HEIGHT),
                    maximized = windowState.placement == WindowPlacement.Maximized,
                )
            }
                .distinctUntilChanged()
                .debounce(400L)
                .collect { bounds ->
                    try {
                        services.settings.update { current ->
                            if (current.windowBounds == bounds) current else current.copy(windowBounds = bounds)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        services.logger.warn("WindowBounds", "Failed to save window geometry: ${e.message}")
                    }
                }
        }

        LaunchedEffect(windowState.isMinimized, settings.minimizeToTray) {
            if (windowState.isMinimized && settings.minimizeToTray && services.os.traySupported) {
                windowVisible = false
            }
        }

        val track = playback.currentTrack
        val windowTitle = if (track != null) {
            if (track.artist.isNotBlank()) "${track.title} - ${track.artist} | Revera" else "${track.title} | Revera"
        } else {
            "Revera"
        }

        Window(
            onCloseRequest = {
                if (settings.closeToTray && services.os.traySupported) {
                    windowVisible = false
                } else {
                    shutdownAndExit()
                }
            },
            visible = windowVisible,
            state = windowState,
            title = windowTitle,
            icon = BitmapPainter(appIcon.toComposeImageBitmap()),
            onPreviewKeyEvent = { keyEvent ->
                handleDesktopKeyEvent(
                    event = keyEvent,
                    isTextInputFocused = isTextFieldCurrentlyFocused(),
                    navigator = navigator,
                    services = services,
                    scope = scope,
                )
            },
        ) {
            LaunchedEffect(window) {
                window.minimumSize = Dimension(MIN_DESKTOP_WINDOW_WIDTH, MIN_DESKTOP_WINDOW_HEIGHT)
            }

            ReveraDesktopRoot(
                services = services,
                navigator = navigator,
                showWelcome = showWelcome,
                onDismissWelcome = {
                    showWelcome = false
                    scope.launch {
                        services.settings.update { it.copy(onboardingCompleted = true) }
                        services.library.refreshHome(force = false)
                        services.library.refreshLibrary(force = false)
                    }
                },
                onOpenWelcome = { showWelcome = true },
            )
        }
    }
}

private fun isTextFieldCurrentlyFocused(): Boolean {
    val owner = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner ?: return false
    return owner is JTextComponent
}

private fun readPrimaryScreenSize(): Pair<Int, Int> {
    if (GraphicsEnvironment.isHeadless()) return 1920 to 1080
    return runCatching {
        val dim = Toolkit.getDefaultToolkit().screenSize
        dim.width to dim.height
    }.getOrDefault(1920 to 1080)
}

private fun rememberProgrammaticAppIcon(): BufferedImage {
    val size = 64
    val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    try {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = AwtColor(18, 18, 22)
        g.fillRoundRect(2, 2, size - 4, size - 4, 16, 16)
        g.color = AwtColor(29, 185, 84)
        g.stroke = BasicStroke(4.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val bars = listOf(
            Triple(18, 26, 38),
            Triple(27, 17, 47),
            Triple(36, 22, 42),
            Triple(45, 29, 35),
        )
        for ((x, y1, y2) in bars) {
            g.drawLine(x, y1, x, y2)
        }
    } finally {
        g.dispose()
    }
    return image
}
