/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.LocalWindowExceptionHandlerFactory
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowExceptionHandler
import androidx.compose.ui.window.WindowExceptionHandlerFactory
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.revera.desktop.audio.NativeDesktopDecoder
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopThemeMode
import app.revera.desktop.contracts.DesktopWindowBounds
import app.revera.desktop.os.DesktopPlatformPaths
import app.revera.desktop.os.DesktopSingleInstanceLock
import app.revera.desktop.os.MIN_DESKTOP_WINDOW_HEIGHT
import app.revera.desktop.os.MIN_DESKTOP_WINDOW_WIDTH
import app.revera.desktop.os.NativeDesktopWindow
import app.revera.desktop.os.sanitizeWindowBounds
import app.revera.desktop.runtime.DesktopAppRuntime
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.look.LocalDesktopWindowVisible
import app.revera.desktop.ui.shell.handleDesktopKeyEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BasicStroke
import java.awt.Color as AwtColor
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.Closeable
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import javax.swing.text.JTextComponent

@OptIn(FlowPreview::class, ExperimentalComposeUiApi::class)
fun main() {
    System.setProperty("apple.awt.application.appearance", "NSAppearanceNameDarkAqua")
    val platform = DesktopPlatformPaths.detectPlatform()
    val paths = DesktopPlatformPaths.resolveForPlatform(platform).also { it.ensureDirectories() }
    val instanceLock = DesktopSingleInstanceLock.acquireOrNotifyExisting(paths.dataDir) ?: return
    val runtime = DesktopAppRuntime.create(pathsOverride = paths)
    val services = runtime.services
    Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
        services.logger.error("Uncaught", "Unhandled exception on thread ${thread.name}: ${throwable.message}", throwable)
    }
    Runtime.getRuntime().addShutdownHook(
        Thread(
            {
                runCatching { runtime.close() }
                runCatching { instanceLock.close() }
                runCatching { (services.logger as? Closeable)?.close() }
            },
            "revera-shutdown-hook",
        ),
    )
    val initialSettings = services.settings.current()
    val screen = readPrimaryScreenSize()
    val restoredBounds = sanitizeWindowBounds(
        bounds = initialSettings.windowBounds,
        screenWidth = screen.first,
        screenHeight = screen.second,
    )
    val appIcon = loadBundledAppIcon() ?: rememberProgrammaticAppIcon()
    val activeWindowRef = AtomicReference<java.awt.Window?>(null)

    application {
        val navigator = remember { DesktopNavigator() }
        val settings by services.settings.settings.collectAsState()
        val windowTitleFlow = remember(services.playback) {
            services.playback.playback
                .map { state -> formatWindowTitle(state.currentTrack) }
                .distinctUntilChanged()
        }
        val windowTitle by windowTitleFlow.collectAsState(
            initial = formatWindowTitle(services.playback.playback.value.currentTrack),
        )
        val appIconPainter = remember(appIcon) { BitmapPainter(appIcon.toComposeImageBitmap()) }
        val scope = rememberCoroutineScope()

        var windowVisible by remember { mutableStateOf(true) }
        var wasWindowVisible by remember { mutableStateOf(true) }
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

        fun raiseMainWindow() {
            SwingUtilities.invokeLater {
                windowVisible = true
                windowState.isMinimized = false
                activeWindowRef.get()?.let { awtWindow ->
                    awtWindow.toFront()
                    awtWindow.requestFocus()
                }
            }
        }

        fun shutdownAndExit() {
            runtime.close()
            runCatching { instanceLock.close() }
            runCatching { (services.logger as? Closeable)?.close() }
            exitApplication()
        }

        LaunchedEffect(runtime) {
            instanceLock.setOnRaise { raiseMainWindow() }
            runtime.start(
                onShowWindow = { raiseMainWindow() },
                onQuit = {
                    SwingUtilities.invokeLater {
                        shutdownAndExit()
                    }
                },
            )
        }

        val activelyVisible = windowVisible && !windowState.isMinimized
        LaunchedEffect(runtime, activelyVisible) {
            runtime.setWindowVisible(activelyVisible)
        }

        LaunchedEffect(windowVisible) {
            if (windowVisible) {
                wasWindowVisible = true
            } else if (wasWindowVisible) {
                wasWindowVisible = false
                delay(TRAY_UNMOUNT_GC_DELAY_MS)
                withContext(Dispatchers.IO) {
                    System.gc()
                }
            }
        }

        LaunchedEffect(windowState, windowVisible, windowState.isMinimized) {
            if (!windowVisible || windowState.isMinimized) return@LaunchedEffect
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

        val windowExceptionFactory = remember(services, navigator) {
            WindowExceptionHandlerFactory { _ ->
                WindowExceptionHandler { throwable ->
                    services.logger.error("WindowException", "Recoverable UI error: ${throwable.message}", throwable)
                    val summary = throwable.message?.takeIf { it.isNotBlank() } ?: throwable.javaClass.simpleName
                    navigator.showStatus(summary)
                }
            }
        }

        CompositionLocalProvider(LocalWindowExceptionHandlerFactory provides windowExceptionFactory) {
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
                icon = appIconPainter,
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
                    activeWindowRef.set(window)
                    window.minimumSize = Dimension(MIN_DESKTOP_WINDOW_WIDTH, MIN_DESKTOP_WINDOW_HEIGHT)
                    window.background = AwtColor(0, 0, 0)
                }

                LaunchedEffect(window, windowVisible, settings.themeMode, settings.accentArgb) {
                    if (!windowVisible) return@LaunchedEffect
                    window.background = AwtColor(0, 0, 0)
                    val (captionRgb, borderRgb) = titleBarColorsFor(settings.themeMode, settings.accentArgb)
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
                        "Dark titlebar applied=$applied nativeLoaded=${NativeDesktopDecoder.isAvailable} mode=${settings.themeMode}",
                    )
                }

                if (windowVisible) {
                    CompositionLocalProvider(LocalDesktopWindowVisible provides activelyVisible) {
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
        }
    }
}

private const val TRAY_UNMOUNT_GC_DELAY_MS = 150L

private fun formatWindowTitle(track: DesktopAudioTrack?): String =
    if (track != null) {
        if (track.artist.isNotBlank()) "${track.title} - ${track.artist} | Revera" else "${track.title} | Revera"
    } else {
        "Revera"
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

private fun titleBarColorsFor(
    themeMode: DesktopThemeMode,
    accentArgb: Long,
): Pair<Int, Int> {
    return when (themeMode) {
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
}

private fun loadBundledAppIcon(): BufferedImage? = runCatching {
    DesktopPlatformPaths::class.java.classLoader
        .getResourceAsStream("icons/revera_app_128.png")
        ?.use { ImageIO.read(it) }
}.getOrNull()

private fun rememberProgrammaticAppIcon(): BufferedImage {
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
