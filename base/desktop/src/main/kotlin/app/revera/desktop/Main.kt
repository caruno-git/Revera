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
import app.revera.desktop.os.DesktopPlatformPaths
import app.revera.desktop.os.DesktopSingleInstanceLock
import app.revera.desktop.os.MIN_DESKTOP_WINDOW_HEIGHT
import app.revera.desktop.os.MIN_DESKTOP_WINDOW_WIDTH
import app.revera.desktop.os.sanitizeWindowBounds
import app.revera.desktop.runtime.DesktopAppRuntime
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.look.DesktopSnowfallSimulation
import app.revera.desktop.ui.look.DesktopWindowShakeFeed
import app.revera.desktop.ui.look.LocalDesktopSnowfallSimulation
import app.revera.desktop.ui.look.LocalDesktopWindowFocused
import app.revera.desktop.ui.look.LocalDesktopWindowShakeFeed
import app.revera.desktop.ui.look.LocalDesktopWindowVisible
import app.revera.desktop.ui.shell.handleDesktopKeyEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Color as AwtColor
import java.awt.Dimension
import java.awt.Window as AwtWindow
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import java.io.Closeable
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities

private const val TRAY_UNMOUNT_GC_DELAY_MS = 150L
private const val SKIKO_CAP_VERIFY_DELAY_MS = 500L

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    System.setProperty("apple.awt.application.appearance", "NSAppearanceNameDarkAqua")
    DesktopSkikoMemory.configureProcessDefaults()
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
                runCatching { DesktopArtworkLoader.shutdown() }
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
    val appIcon = loadAppWindowIcon()
    val activeWindowRef = AtomicReference<AwtWindow?>(null)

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
        var wasActivelyVisible by remember { mutableStateOf(true) }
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
                    DesktopSkikoMemory.applyWindowResourceCaps(awtWindow)
                    awtWindow.toFront()
                    awtWindow.requestFocus()
                }
            }
        }

        fun shutdownAndExit() {
            runCatching { DesktopArtworkLoader.shutdown() }
            runtime.close()
            runCatching { instanceLock.close() }
            runCatching { (services.logger as? Closeable)?.close() }
            exitApplication()
        }

        LaunchedEffect(runtime) {
            instanceLock.setOnRaise { raiseMainWindow() }
            runtime.start(
                onShowWindow = { raiseMainWindow() },
                onQuit = { SwingUtilities.invokeLater { shutdownAndExit() } },
            )
        }

        val activelyVisible = windowVisible && !windowState.isMinimized
        LaunchedEffect(runtime, activelyVisible) {
            runtime.setWindowVisible(activelyVisible)
        }

        LaunchedEffect(activelyVisible) {
            if (activelyVisible) {
                if (!wasActivelyVisible) {
                    DesktopSkikoMemory.applyWindowResourceCaps(activeWindowRef.get())
                }
                wasActivelyVisible = true
            } else if (wasActivelyVisible) {
                wasActivelyVisible = false
                delay(TRAY_UNMOUNT_GC_DELAY_MS)
                DesktopSkikoMemory.trimForBackground(activeWindowRef.get())
                withContext(Dispatchers.IO) {
                    DesktopArtworkLoader.trimForBackground()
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
                        isTextInputFocused = navigator.isTextInputFocused || isTextFieldCurrentlyFocused(),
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
                    DesktopSkikoMemory.applyWindowResourceCaps(window)
                    delay(SKIKO_CAP_VERIFY_DELAY_MS)
                    DesktopSkikoMemory.applyWindowResourceCaps(window)
                }

                var windowFocused by remember(window) { mutableStateOf(window.isFocused) }
                DisposableEffect(window) {
                    windowFocused = window.isFocused
                    val focusListener = object : WindowFocusListener {
                        override fun windowGainedFocus(e: WindowEvent) { windowFocused = true }
                        override fun windowLostFocus(e: WindowEvent) { windowFocused = false }
                    }
                    window.addWindowFocusListener(focusListener)
                    onDispose { window.removeWindowFocusListener(focusListener) }
                }

                DesktopWindowMotionEffect(window, windowState, activelyVisible, windowShakeFeed)
                DesktopDarkTitleBarEffect(window, windowVisible, settings.themeMode, settings.accentArgb, services)

                if (windowVisible) {
                    CompositionLocalProvider(
                        LocalDesktopWindowVisible provides activelyVisible,
                        LocalDesktopWindowFocused provides (activelyVisible && windowFocused),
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
