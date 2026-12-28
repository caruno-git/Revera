/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.revera.desktop.contracts.DesktopAccessKeyState
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopThemeMode
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopSnowLedgeRegistry
import app.revera.desktop.ui.look.DesktopSnowfallOverlay
import app.revera.desktop.ui.look.DesktopSnowfallProvider
import app.revera.desktop.ui.look.DesktopSnowfallSimulation
import app.revera.desktop.ui.look.DesktopWallpaperLayer
import app.revera.desktop.ui.look.LocalDesktopSnowfallSimulation
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraStandardEasing
import app.revera.desktop.ui.look.rememberDesktopLayerBackdrop
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

private const val STARTUP_SPLASH_MAX_MS = 20_000L
private const val STARTUP_FEED_WAIT_MS = 3_500L
private const val STATUS_BANNER_TIMEOUT_MS = 4_200L
private const val SCALE_PERSIST_DEBOUNCE_MS = 250L
private const val UI_SCALE_MIN = 0.75f
private const val UI_SCALE_MAX = 1.50f
private const val UI_SCALE_STEP = 0.05f
private const val SIDEBAR_MIN_DP = 210f
private const val SIDEBAR_MAX_DP = 400f
private const val SIDEBAR_DEFAULT_DP = 248f
private const val RIGHT_PANEL_MIN_DP = 260f
private const val RIGHT_PANEL_MAX_DP = 520f
private const val RIGHT_PANEL_DEFAULT_DP = 356f

private enum class ShellScreenStage {
    KEY_GATE,
    WELCOME,
    STARTUP_CONNECTING,
    MAIN_SHELL,
}

@Composable
fun DesktopAppShell(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    showWelcome: Boolean,
    onDismissWelcome: () -> Unit,
    onOpenWelcome: () -> Unit,
    centerContent: @Composable () -> Unit,
    rightPanelContent: @Composable (DesktopRightPanel) -> Unit,
    playerBarContent: @Composable () -> Unit,
    immersiveOverlayContent: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val baseDensity = LocalDensity.current
    val settings by services.settings.settings.collectAsState()
    val accessKeyState by services.accessKey.state.collectAsState()
    val authState by services.auth.state.collectAsState()
    val accountMode by services.auth.accountMode.collectAsState()
    val homeFeed by services.library.homeFeed.collectAsState()
    val currentTrack by remember(services.playback) {
        services.playback.playback.map { it.currentTrack }.distinctUntilChanged()
    }.collectAsState(initial = services.playback.playback.value.currentTrack)
    val playbackError by remember(services.playback) {
        services.playback.playback.map { it.error }.distinctUntilChanged()
    }.collectAsState(initial = null)
    val strings = LocalReveraStrings.current
    val currentRoute by navigator.currentRoute.collectAsState()
    val rightPanel by navigator.rightPanel.collectAsState()
    val immersiveFullscreen by navigator.immersiveFullscreen.collectAsState()
    val statusBanner by navigator.statusBanner.collectAsState()

    var startupSettled by remember {
        mutableStateOf(
            settings.accountMode == DesktopAccountMode.NONE ||
                authState is DesktopAuthState.Connected ||
                homeFeed.shelves.isNotEmpty(),
        )
    }
    var autoOpenedLoginForSession by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        delay(STARTUP_SPLASH_MAX_MS)
        startupSettled = true
    }

    LaunchedEffect(authState, accountMode, homeFeed.shelves.size) {
        when {
            accountMode == DesktopAccountMode.NONE -> startupSettled = true
            authState is DesktopAuthState.Connected -> {
                autoOpenedLoginForSession = false
                if (!startupSettled) {
                    // Hold the splash briefly so Home fades in already filled instead of empty.
                    withTimeoutOrNull(STARTUP_FEED_WAIT_MS) {
                        services.library.homeFeed.first { it.shelves.isNotEmpty() }
                    }
                    startupSettled = true
                }
            }
            authState is DesktopAuthState.AwaitingLogin || authState is DesktopAuthState.Error -> {
                startupSettled = true
                if (!showWelcome && !autoOpenedLoginForSession) {
                    autoOpenedLoginForSession = true
                    onOpenWelcome()
                }
            }
            homeFeed.shelves.isNotEmpty() -> startupSettled = true
        }
    }

    val liveScaleState = remember { mutableFloatStateOf(settings.uiScale.coerceIn(UI_SCALE_MIN, UI_SCALE_MAX)) }
    var liveScale by liveScaleState
    var liveSidebarWidthDp by remember { mutableFloatStateOf(settings.sidebarWidthDp.coerceIn(210, 400).toFloat()) }
    var liveRightPanelWidthDp by remember { mutableFloatStateOf(settings.rightPanelWidthDp.coerceIn(260, 520).toFloat()) }

    LaunchedEffect(settings.uiScale) {
        val clamped = settings.uiScale.coerceIn(UI_SCALE_MIN, UI_SCALE_MAX)
        if (abs(liveScale - clamped) > 0.001f) liveScale = clamped
    }
    LaunchedEffect(liveScale) {
        if (abs(liveScale - settings.uiScale) <= 0.001f) return@LaunchedEffect
        delay(SCALE_PERSIST_DEBOUNCE_MS)
        val targetScale = liveScale
        try {
            services.settings.update { cur ->
                if (abs(cur.uiScale - targetScale) <= 0.001f) cur else cur.copy(uiScale = targetScale)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.warn("DesktopShell", "Failed to save UI scale: ${e.message}", e)
        }
    }
    LaunchedEffect(settings.sidebarWidthDp) { liveSidebarWidthDp = settings.sidebarWidthDp.coerceIn(210, 400).toFloat() }
    LaunchedEffect(settings.rightPanelWidthDp) { liveRightPanelWidthDp = settings.rightPanelWidthDp.coerceIn(260, 520).toFloat() }

    val currentArtwork = rememberDesktopArtwork(currentTrack?.coverUrl, currentTrack?.localPath, services)
    val adaptiveAccent = remember(settings.themeMode, currentTrack?.uri, currentArtwork) {
        if (settings.themeMode == DesktopThemeMode.IMMERSIVE) {
            DesktopArtworkLoader.extractAccentColor(currentTrack?.uri, currentArtwork)
        } else {
            null
        }
    }
    LaunchedEffect(playbackError) {
        val raw = playbackError?.trim().orEmpty()
        if (raw.isNotEmpty()) {
            navigator.showStatus(formatUserFriendlyPlaybackError(raw, strings.isRussian))
        }
    }
    LaunchedEffect(statusBanner) {
        if (statusBanner != null) {
            delay(STATUS_BANNER_TIMEOUT_MS)
            navigator.clearStatus()
        }
    }

    ReveraDesktopTheme(settings = settings, adaptiveAccent = adaptiveAccent) {
        val scaledDensity = remember(baseDensity, liveScale) { Density(baseDensity.density * liveScale, baseDensity.fontScale) }
        CompositionLocalProvider(LocalDensity provides scaledDensity) {
            val palette = LocalReveraPalette.current
            val keyRequired = services.accessKey.config.required
            val keyChecking = keyRequired && accessKeyState is DesktopAccessKeyState.Checking
            val keyLocked = keyRequired && accessKeyState !is DesktopAccessKeyState.Active && !keyChecking
            val showStartupLoading = !keyLocked && !showWelcome && !startupSettled && accountMode != DesktopAccountMode.NONE
            val screenStage = when {
                keyChecking -> ShellScreenStage.STARTUP_CONNECTING
                keyLocked -> ShellScreenStage.KEY_GATE
                showWelcome -> ShellScreenStage.WELCOME
                showStartupLoading -> ShellScreenStage.STARTUP_CONNECTING
                else -> ShellScreenStage.MAIN_SHELL
            }
            AnimatedContent(
                targetState = screenStage,
                transitionSpec = {
                    if (palette.liteGpuMode) {
                        EnterTransition.None togetherWith ExitTransition.None
                    } else {
                        fadeIn(tween(220, easing = ReveraEaseOut)) togetherWith
                            fadeOut(tween(160, easing = ReveraStandardEasing))
                    }
                },
                label = "welcomeToShellFade",
            ) { stage ->
                if (stage == ShellScreenStage.KEY_GATE) {
                    DesktopKeyGateScreen(services = services, modifier = Modifier.fillMaxSize())
                    return@AnimatedContent
                }
                if (stage == ShellScreenStage.WELCOME) {
                    DesktopWelcomeScreen(services, onDismissWelcome, settings.onboardingCompleted, onDismissWelcome, Modifier.fillMaxSize())
                    return@AnimatedContent
                }
                if (stage == ShellScreenStage.STARTUP_CONNECTING) {
                    DesktopStartupLoadingScreen(modifier = Modifier.fillMaxSize())
                    return@AnimatedContent
                }

                var lastVisiblePanel by remember { mutableStateOf(DesktopRightPanel.QUEUE) }
                if (rightPanel != DesktopRightPanel.NONE) lastVisiblePanel = rightPanel
                var lastBannerMessage by remember { mutableStateOf("") }
                val currentBanner = statusBanner
                if (currentBanner != null) lastBannerMessage = currentBanner

                val pageBackdrop = rememberDesktopLayerBackdrop()
                val snowRegistry = remember { DesktopSnowLedgeRegistry() }
                val snowSimulation = LocalDesktopSnowfallSimulation.current ?: remember { DesktopSnowfallSimulation() }
                val snowEnabledState = rememberUpdatedState(settings.snowfallEnabled)
                val snowDensityState = rememberUpdatedState(scaledDensity.density)
                val rightPanelOpen = rightPanel != DesktopRightPanel.NONE
                val statusBannerVisible = statusBanner != null && lastBannerMessage.isNotBlank()
                var isDraggingSidebar by remember { mutableStateOf(false) }
                val sidebarVisualWidth by animateDpAsState(
                    targetValue = if (settings.sidebarCollapsed) SidebarCollapsedWidth else liveSidebarWidthDp.dp,
                    animationSpec = if (palette.liteGpuMode || isDraggingSidebar) {
                        snap()
                    } else {
                        tween(durationMillis = 180, easing = ReveraEaseOut)
                    },
                    label = "shellSidebarWidth",
                )

                val resizeCallbacks = ShellResizeCallbacks(
                    onDragSidebar = { d ->
                        isDraggingSidebar = true
                        liveSidebarWidthDp = (liveSidebarWidthDp + d).coerceIn(SIDEBAR_MIN_DP, SIDEBAR_MAX_DP)
                    },
                    onEndSidebarDrag = {
                        isDraggingSidebar = false
                        val width = liveSidebarWidthDp.roundToInt()
                        persistShellSetting(scope, services, "sidebarWidth") {
                            if (it.sidebarWidthDp == width) it else it.copy(sidebarWidthDp = width)
                        }
                    },
                    onResetSidebar = {
                        liveSidebarWidthDp = SIDEBAR_DEFAULT_DP
                        persistShellSetting(scope, services, "sidebarWidthReset") {
                            it.copy(sidebarWidthDp = SIDEBAR_DEFAULT_DP.toInt())
                        }
                    },
                    onDragRightPanel = { d ->
                        liveRightPanelWidthDp = (liveRightPanelWidthDp - d).coerceIn(RIGHT_PANEL_MIN_DP, RIGHT_PANEL_MAX_DP)
                    },
                    onEndRightPanelDrag = {
                        val width = liveRightPanelWidthDp.roundToInt()
                        persistShellSetting(scope, services, "rightPanelWidth") {
                            if (it.rightPanelWidthDp == width) it else it.copy(rightPanelWidthDp = width)
                        }
                    },
                    onResetRightPanel = {
                        liveRightPanelWidthDp = RIGHT_PANEL_DEFAULT_DP
                        persistShellSetting(scope, services, "rightPanelWidthReset") {
                            it.copy(rightPanelWidthDp = RIGHT_PANEL_DEFAULT_DP.toInt())
                        }
                    },
                )

                DesktopSnowfallProvider(snowRegistry) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(palette.outerFrame)
                            .onGloballyPositioned { snowRegistry.updateRootCoordinates(it) }
                            .desktopShellPointerInput(
                                snowEnabled = snowEnabledState,
                                snowDensity = snowDensityState,
                                snowSimulation = snowSimulation,
                                liveScale = liveScaleState,
                                scaleStep = UI_SCALE_STEP,
                                scaleMin = UI_SCALE_MIN,
                                scaleMax = UI_SCALE_MAX,
                            ),
                    ) {
                        if (palette.hasWallpaper) {
                            DesktopWallpaperLayer(
                                wallpaperPath = settings.wallpaperPath, dimPercent = settings.wallpaperDimPercent,
                                blurDp = settings.wallpaperBlurDp, scrimColor = palette.outerFrame,
                                liteGpuMode = palette.liteGpuMode, modifier = Modifier.fillMaxSize(),
                            )
                        }

                        if (palette.isImmersive) {
                            DesktopImmersiveShellBody(
                                services = services,
                                navigator = navigator,
                                settings = settings,
                                palette = palette,
                                currentRoute = currentRoute,
                                sidebarVisualWidth = sidebarVisualWidth,
                                liveSidebarWidthDp = liveSidebarWidthDp.dp,
                                liveRightPanelWidthDp = liveRightPanelWidthDp.dp,
                                rightPanelOpen = rightPanelOpen,
                                lastVisiblePanel = lastVisiblePanel,
                                pageBackdrop = pageBackdrop,
                                resize = resizeCallbacks,
                                onOpenWelcome = onOpenWelcome,
                                centerContent = centerContent,
                                rightPanelContent = rightPanelContent,
                                playerBarContent = playerBarContent,
                                showGlobalDialogs = !immersiveFullscreen,
                                instantSidebarResize = isDraggingSidebar,
                            )
                        } else {
                            DesktopClassicShellBody(
                                services = services,
                                navigator = navigator,
                                settings = settings,
                                palette = palette,
                                currentRoute = currentRoute,
                                liveSidebarWidthDp = liveSidebarWidthDp.dp,
                                liveRightPanelWidthDp = liveRightPanelWidthDp.dp,
                                rightPanelOpen = rightPanelOpen,
                                lastVisiblePanel = lastVisiblePanel,
                                resize = resizeCallbacks,
                                onOpenWelcome = onOpenWelcome,
                                centerContent = centerContent,
                                rightPanelContent = rightPanelContent,
                                playerBarContent = playerBarContent,
                                showGlobalDialogs = !immersiveFullscreen,
                                instantSidebarResize = isDraggingSidebar,
                            )
                        }

                        if (palette.liteGpuMode) {
                            if (immersiveFullscreen) {
                                Box(Modifier.fillMaxSize().background(Color.Black)) { immersiveOverlayContent() }
                            }
                        } else {
                            AnimatedVisibility(
                                visible = immersiveFullscreen,
                                enter = fadeIn(tween(200, easing = ReveraEaseOut)),
                                exit = fadeOut(tween(170, easing = ReveraStandardEasing)),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                Box(Modifier.fillMaxSize().background(Color.Black)) { immersiveOverlayContent() }
                            }
                        }

                        if (immersiveFullscreen) {
                            DesktopGlobalDialogs(services = services, navigator = navigator)
                        }

                        ShellStatusToastOverlay(
                            visible = statusBannerVisible,
                            message = lastBannerMessage,
                            liteGpuMode = palette.liteGpuMode,
                            bottomPadding = when {
                                immersiveFullscreen -> 28.dp
                                palette.isImmersive -> 106.dp
                                else -> 98.dp
                            },
                            onDismiss = { navigator.clearStatus() },
                        )

                        DesktopSnowfallOverlay(
                            enabled = settings.snowfallEnabled && !immersiveFullscreen,
                            registry = snowRegistry,
                            simulation = snowSimulation,
                            liteGpuMode = palette.liteGpuMode,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}
