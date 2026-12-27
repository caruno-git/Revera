/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import app.revera.desktop.os.DesktopPlatformPaths
import app.revera.desktop.os.DesktopSingleInstanceLock
import app.revera.desktop.os.MIN_DESKTOP_WINDOW_HEIGHT
import app.revera.desktop.os.MIN_DESKTOP_WINDOW_WIDTH
import app.revera.desktop.os.NativeDesktopWindow
import app.revera.desktop.os.sanitizeWindowBounds
import app.revera.desktop.runtime.DesktopAppRuntime
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.look.DesktopSnowfallSimulation
import app.revera.desktop.ui.look.DesktopWindowShakeFeed
import app.revera.desktop.ui.look.LocalDesktopSnowfallSimulation
import app.revera.desktop.ui.look.LocalDesktopWindowShakeFeed
import app.revera.desktop.ui.look.LocalDesktopWindowVisible
import app.revera.desktop.ui.shell.handleDesktopKeyEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.Closeable
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.text.JTextComponent
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalComposeUiApi::class)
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
        val windowShakeFeed = remember { DesktopWindowShakeFeed() }
        val snowSimulation = remember { DesktopSnowfallSimulation() }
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
                    window.minimumSize = Dimension(
                        minOf(720, MIN_DESKTOP_WINDOW_WIDTH),
                        minOf(460, MIN_DESKTOP_WINDOW_HEIGHT),
                    )
                    window.background = AwtColor(0, 0, 0)
                }

                DisposableEffect(window, activelyVisible) {
                    if (!activelyVisible) {
                        onDispose {}
                    } else {
                        val dragSamples = ArrayDeque<WindowDragSample>()
                        val recentProgrammatic = ArrayDeque<Triple<Int, Int, Long>>()
                        var flingState: WindowBounceState? = null
                        var lastTickNanos = System.nanoTime()
                        val ignoreUntilNanos = System.nanoTime() + 450_000_000L
                        var lastMotionX = window.x
                        var lastMotionY = window.y
                        var lastMotionNanos = 0L
                        var lastMotionVx = 0f
                        var lastMotionVy = 0f

                        fun recordWindowMotion(x: Int, y: Int, now: Long) {
                            if (lastMotionNanos == 0L) {
                                lastMotionX = x
                                lastMotionY = y
                                lastMotionNanos = now
                                return
                            }
                            val dtSec = ((now - lastMotionNanos).coerceIn(4_000_000L, 120_000_000L)) / 1_000_000_000f
                            val vx = ((x - lastMotionX) / dtSec).coerceIn(-4000f, 4000f)
                            val vy = ((y - lastMotionY) / dtSec).coerceIn(-4000f, 4000f)
                            val dvx = vx - lastMotionVx
                            val dvy = vy - lastMotionVy
                            windowShakeFeed.push(dvx, dvy, vx, vy)
                            lastMotionX = x
                            lastMotionY = y
                            lastMotionNanos = now
                            lastMotionVx = vx
                            lastMotionVy = vy
                        }

                        val moveListener = object : ComponentAdapter() {
                            override fun componentMoved(e: ComponentEvent) {
                                val now = System.nanoTime()
                                if (now < ignoreUntilNanos) return
                                if (windowState.placement != WindowPlacement.Floating) {
                                    dragSamples.clear()
                                    flingState = null
                                    lastMotionNanos = 0L
                                    lastMotionVx = 0f
                                    lastMotionVy = 0f
                                    return
                                }
                                val x = window.x
                                val y = window.y
                                val cutoff = now - 180_000_000L
                                while (recentProgrammatic.isNotEmpty() && recentProgrammatic.first().third < cutoff) {
                                    recentProgrammatic.removeFirst()
                                }
                                val isOwnEcho = recentProgrammatic.any { abs(it.first - x) <= 5 && abs(it.second - y) <= 5 }
                                if (isOwnEcho) return

                                flingState = null
                                recordWindowMotion(x, y, now)
                                dragSamples.addLast(WindowDragSample(x, y, window.width, window.height, now))
                                while (dragSamples.size > 24) {
                                    dragSamples.removeFirst()
                                }
                            }

                            override fun componentResized(e: ComponentEvent) {
                                dragSamples.clear()
                                flingState = null
                                lastMotionNanos = 0L
                                lastMotionVx = 0f
                                lastMotionVy = 0f
                            }
                        }

                        window.addComponentListener(moveListener)
                        val timer = Timer(16) {
                            if (!window.isShowing || !window.isDisplayable) return@Timer
                            if (windowState.placement != WindowPlacement.Floating) {
                                dragSamples.clear()
                                flingState = null
                                lastMotionVx = 0f
                                lastMotionVy = 0f
                                return@Timer
                            }
                            val now = System.nanoTime()
                            val active = flingState
                            if (active == null) {
                                if (lastMotionNanos > 0L && now - lastMotionNanos >= 36_000_000L &&
                                    (abs(lastMotionVx) > 40f || abs(lastMotionVy) > 40f)
                                ) {
                                    windowShakeFeed.push(-lastMotionVx, -lastMotionVy, 0f, 0f)
                                    lastMotionVx = 0f
                                    lastMotionVy = 0f
                                    lastMotionX = window.x
                                    lastMotionY = window.y
                                    lastMotionNanos = now
                                }
                                if (dragSamples.isNotEmpty() &&
                                    now - dragSamples.last().timeNanos >= DesktopWindowBouncePhysics.RELEASE_SILENCE_NANOS
                                ) {
                                    val candidate = DesktopWindowBouncePhysics.evaluateThrow(
                                        samples = dragSamples.toList(),
                                        bounds = readUsableBounceBounds(window),
                                    )
                                    dragSamples.clear()
                                    if (candidate != null) {
                                        flingState = candidate
                                        lastTickNanos = now
                                    }
                                }
                                return@Timer
                            }

                            val dtSec = (now - lastTickNanos) / 1_000_000_000.0
                            lastTickNanos = now
                            val bounds = readUsableBounceBounds(window)
                            val next = DesktopWindowBouncePhysics.step(active, bounds, dtSec)
                            val dvx = (next.vx - active.vx).toFloat()
                            val dvy = (next.vy - active.vy).toFloat()
                            windowShakeFeed.push(dvx, dvy, next.vx.toFloat(), next.vy.toFloat())
                            val nx = next.x.roundToInt()
                            val ny = next.y.roundToInt()
                            lastMotionX = nx
                            lastMotionY = ny
                            lastMotionNanos = now
                            lastMotionVx = next.vx.toFloat()
                            lastMotionVy = next.vy.toFloat()
                            recentProgrammatic.addLast(Triple(nx, ny, now))
                            while (recentProgrammatic.size > 16) {
                                recentProgrammatic.removeFirst()
                            }
                            window.setLocation(nx, ny)
                            flingState = if (next.settled) null else next
                        }
                        timer.isRepeats = true
                        timer.start()
                        onDispose {
                            timer.stop()
                            window.removeComponentListener(moveListener)
                        }
                    }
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
                    CompositionLocalProvider(
                        LocalDesktopWindowVisible provides activelyVisible,
                        LocalDesktopWindowShakeFeed provides windowShakeFeed,
                        LocalDesktopSnowfallSimulation provides snowSimulation,
                    ) {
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

private fun readUsableBounceBounds(window: java.awt.Window): WindowBounceBounds {
    val gc = window.graphicsConfiguration
    val screenRect = gc?.bounds ?: java.awt.Rectangle(0, 0, 1920, 1080)
    val insets = if (gc != null) {
        runCatching { Toolkit.getDefaultToolkit().getScreenInsets(gc) }.getOrNull()
    } else {
        null
    }
    val minX = (screenRect.x + (insets?.left ?: 0)).toDouble()
    val minY = (screenRect.y + (insets?.top ?: 0)).toDouble()
    val usableW = (screenRect.width - (insets?.left ?: 0) - (insets?.right ?: 0)).coerceAtLeast(1)
    val usableH = (screenRect.height - (insets?.top ?: 0) - (insets?.bottom ?: 0)).coerceAtLeast(1)
    val maxX = (minX + usableW - window.width.coerceAtLeast(1)).coerceAtLeast(minX)
    val maxY = (minY + usableH - window.height.coerceAtLeast(1)).coerceAtLeast(minY)
    return WindowBounceBounds(minX = minX, minY = minY, maxX = maxX, maxY = maxY)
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
