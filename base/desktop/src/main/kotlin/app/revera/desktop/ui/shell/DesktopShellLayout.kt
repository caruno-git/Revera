/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.pointerInput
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
import app.revera.desktop.ui.look.DesktopSnowLedgeRegistry
import app.revera.desktop.ui.look.DesktopSnowfallOverlay
import app.revera.desktop.ui.look.DesktopSnowfallProvider
import app.revera.desktop.ui.look.DesktopSnowfallSimulation
import app.revera.desktop.ui.look.DesktopWallpaperLayer
import app.revera.desktop.ui.look.LocalDesktopBackdrop
import app.revera.desktop.ui.look.LocalDesktopOverlayInsets
import app.revera.desktop.ui.look.LocalDesktopSnowfallSimulation
import app.revera.desktop.ui.look.ReveraPageTransition
import app.revera.desktop.ui.look.desktopBackdropSource
import app.revera.desktop.ui.look.rememberDesktopLayerBackdrop
import app.revera.desktop.ui.look.reveraLiquidGlass
import app.revera.desktop.ui.look.snowLedge
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

private const val STARTUP_SPLASH_MAX_MS = 20_000L
private const val STARTUP_FEED_WAIT_MS = 3_500L
private val FloatingTopBarShape = RoundedCornerShape(4.dp)
private val FloatingPlayerShape = RoundedCornerShape(6.dp)
private val ClassicPlayerBarHeight = 82.dp
private val FloatingPlayerBarHeight = 76.dp
private val ZeroOverlayInsets = PaddingValues(0.dp)
private const val STATUS_BANNER_TIMEOUT_MS = 4_000L
private const val SCALE_PERSIST_DEBOUNCE_MS = 250L
private const val UI_SCALE_MIN = 0.75f
private const val UI_SCALE_MAX = 1.50f
private const val UI_SCALE_STEP = 0.05f
private const val SIDEBAR_MIN_DP = 210f
private const val SIDEBAR_MAX_DP = 400f
private const val SIDEBAR_DEFAULT_DP = 280f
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

    var liveScale by remember { mutableFloatStateOf(settings.uiScale.coerceIn(UI_SCALE_MIN, UI_SCALE_MAX)) }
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
                        (fadeIn(tween(560, easing = FastOutSlowInEasing)) + scaleIn(tween(560, easing = FastOutSlowInEasing), initialScale = 0.985f)) togetherWith
                            (fadeOut(tween(420)) + scaleOut(tween(420), targetScale = 1.015f))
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
                val snowEnabledState by rememberUpdatedState(settings.snowfallEnabled)
                val snowDensityState by rememberUpdatedState(scaledDensity.density)
                val rightPanelOpen = rightPanel != DesktopRightPanel.NONE
                val sidebarVisualWidth by animateDpAsState(
                    targetValue = if (settings.sidebarCollapsed) SidebarCollapsedWidth else liveSidebarWidthDp.dp,
                    animationSpec = tween(durationMillis = if (palette.liteGpuMode) 0 else 180),
                    label = "shellSidebarWidth",
                )

                val onDragSidebar: (Float) -> Unit = { d ->
                    liveSidebarWidthDp = (liveSidebarWidthDp + d).coerceIn(SIDEBAR_MIN_DP, SIDEBAR_MAX_DP)
                }
                val onEndSidebarDrag: () -> Unit = {
                    val width = liveSidebarWidthDp.roundToInt()
                    persistShellSetting(scope, services, "sidebarWidth") {
                        if (it.sidebarWidthDp == width) it else it.copy(sidebarWidthDp = width)
                    }
                }
                val onResetSidebar: () -> Unit = {
                    liveSidebarWidthDp = SIDEBAR_DEFAULT_DP
                    persistShellSetting(scope, services, "sidebarWidthReset") { it.copy(sidebarWidthDp = SIDEBAR_DEFAULT_DP.toInt()) }
                }
                val onDragRightPanel: (Float) -> Unit = { d ->
                    liveRightPanelWidthDp = (liveRightPanelWidthDp - d).coerceIn(RIGHT_PANEL_MIN_DP, RIGHT_PANEL_MAX_DP)
                }
                val onEndRightPanelDrag: () -> Unit = {
                    val width = liveRightPanelWidthDp.roundToInt()
                    persistShellSetting(scope, services, "rightPanelWidth") {
                        if (it.rightPanelWidthDp == width) it else it.copy(rightPanelWidthDp = width)
                    }
                }
                val onResetRightPanel: () -> Unit = {
                    liveRightPanelWidthDp = RIGHT_PANEL_DEFAULT_DP
                    persistShellSetting(scope, services, "rightPanelWidthReset") { it.copy(rightPanelWidthDp = RIGHT_PANEL_DEFAULT_DP.toInt()) }
                }

                DesktopSnowfallProvider(snowRegistry) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(palette.outerFrame)
                            .onGloballyPositioned { snowRegistry.updateRootCoordinates(it) }
                            .pointerInput(Unit) {
                                var prevX = Float.NaN
                                var prevY = Float.NaN
                                var prevNanos = 0L
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        if (event.type == PointerEventType.Move && snowEnabledState) {
                                            val pos = event.changes.firstOrNull()?.position
                                            val nowNanos = System.nanoTime()
                                            if (pos != null) {
                                                if (!prevX.isNaN() && prevNanos > 0L) {
                                                    val dtSec = ((nowNanos - prevNanos).coerceIn(4_000_000L, 120_000_000L)) / 1_000_000_000f
                                                    val vx = (pos.x - prevX) / dtSec
                                                    val vy = (pos.y - prevY) / dtSec
                                                    snowSimulation.sweepPointer(
                                                        x = pos.x,
                                                        y = pos.y,
                                                        vx = vx,
                                                        vy = vy,
                                                        radius = 34f * snowDensityState,
                                                    )
                                                }
                                                prevX = pos.x
                                                prevY = pos.y
                                                prevNanos = nowNanos
                                            }
                                        }
                                        if (event.type == PointerEventType.Scroll &&
                                            (event.keyboardModifiers.isCtrlPressed || event.keyboardModifiers.isMetaPressed)
                                        ) {
                                            var deltaY = 0f
                                            for (change in event.changes) {
                                                deltaY += change.scrollDelta.y
                                                change.consume()
                                            }
                                            if (deltaY != 0f) {
                                                val step = if (deltaY < 0f) UI_SCALE_STEP else -UI_SCALE_STEP
                                                liveScale = (((liveScale + step) * 20f).roundToInt() / 20f)
                                                    .coerceIn(UI_SCALE_MIN, UI_SCALE_MAX)
                                            }
                                        }
                                    }
                                }
                            },
                    ) {
                    if (palette.hasWallpaper) {
                        DesktopWallpaperLayer(
                            wallpaperPath = settings.wallpaperPath, dimPercent = settings.wallpaperDimPercent,
                            blurDp = settings.wallpaperBlurDp, scrimColor = palette.outerFrame,
                            liteGpuMode = palette.liteGpuMode, modifier = Modifier.fillMaxSize(),
                        )
                    }

                    if (palette.isImmersive) {
                        // Authentic Immersive Liquid Glass: full-bleed page canvas refracted by all floating chrome.
                        val immersiveInsets = PaddingValues(
                            start = sidebarVisualWidth + 20.dp,
                            top = 68.dp,
                            end = if (rightPanelOpen) liveRightPanelWidthDp.dp + 24.dp else 0.dp,
                            bottom = FloatingPlayerBarHeight + 24.dp,
                        )
                        Box(modifier = Modifier.fillMaxSize()) {
                            CompositionLocalProvider(LocalDesktopOverlayInsets provides immersiveInsets) {
                                Box(Modifier.fillMaxSize().desktopBackdropSource(pageBackdrop, palette.page)) {
                                    if (!palette.hasWallpaper) ImmersiveAmbientGlow(accent = palette.accent, modifier = Modifier.fillMaxSize())
                                    ReveraPageTransition(currentRoute, Modifier.fillMaxSize(), palette.liteGpuMode) { _ -> centerContent() }
                                }
                            }
                            CompositionLocalProvider(LocalDesktopBackdrop provides pageBackdrop) {
                                Row(
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .fillMaxHeight()
                                        .padding(start = 12.dp, top = 12.dp, bottom = FloatingPlayerBarHeight + 22.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxHeight()
                                            .snowLedge(id = "sidebar_card", maxHeight = 16.dp, overhang = 2.dp, seedScale = 0.50f)
                                            .reveraLiquidGlass(
                                                shape = FloatingPanelShape,
                                                elevated = true,
                                                refraction = true,
                                                rim = true,
                                                liteGpuMode = palette.liteGpuMode,
                                            ),
                                    ) {
                                        DesktopSidebar(services, navigator, expandedWidthDp = liveSidebarWidthDp.dp)
                                    }
                                    DesktopResizeHandle(
                                        enabled = !settings.sidebarCollapsed,
                                        gutterWidth = 8.dp,
                                        subtle = true,
                                        onDragDeltaDp = onDragSidebar,
                                        onDragEnd = onEndSidebarDrag,
                                        onReset = onResetSidebar,
                                    )
                                }

                                val topBarEnd = if (rightPanelOpen) liveRightPanelWidthDp.dp + 24.dp else 12.dp
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .fillMaxWidth()
                                        .padding(start = sidebarVisualWidth + 24.dp, end = topBarEnd, top = 12.dp)
                                        .reveraLiquidGlass(
                                            shape = FloatingTopBarShape,
                                            elevated = true,
                                            refraction = true,
                                            rim = true,
                                            liteGpuMode = palette.liteGpuMode,
                                        ),
                                ) { DesktopTopBar(services, navigator, onOpenWelcome) }

                                val rightPanelSnowModifier = if (rightPanelOpen) {
                                    Modifier.snowLedge(id = "right_panel_card", maxHeight = 16.dp, overhang = 2.dp, seedScale = 0.50f)
                                } else {
                                    Modifier
                                }
                                ImmersiveRightPanelOverlay(
                                    visible = rightPanelOpen,
                                    panel = lastVisiblePanel,
                                    panelWidthDp = liveRightPanelWidthDp.dp,
                                    palette = palette,
                                    onDragDeltaDp = onDragRightPanel,
                                    onDragEnd = onEndRightPanelDrag,
                                    onResetWidth = onResetRightPanel,
                                    content = rightPanelContent,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .fillMaxHeight()
                                        .padding(end = 12.dp, top = 12.dp, bottom = FloatingPlayerBarHeight + 22.dp)
                                        .then(rightPanelSnowModifier),
                                )

                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                                        .height(FloatingPlayerBarHeight)
                                        .snowLedge(id = "player_bar", maxHeight = 62.dp, overhang = 5.dp, seedScale = 0.78f)
                                        .reveraLiquidGlass(
                                            shape = FloatingPlayerShape,
                                            elevated = true,
                                            refraction = true,
                                            rim = true,
                                            liteGpuMode = palette.liteGpuMode,
                                        ),
                                ) { playerBarContent() }

                                DesktopGlobalDialogs(services = services, navigator = navigator)

                                AnimatedVisibility(
                                    visible = statusBanner != null && lastBannerMessage.isNotBlank(),
                                    enter = if (palette.liteGpuMode) fadeIn(tween(0)) else slideInVertically(tween(220)) { it } + fadeIn(tween(180)),
                                    exit = if (palette.liteGpuMode) fadeOut(tween(0)) else slideOutVertically(tween(180)) { it } + fadeOut(tween(140)),
                                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = FloatingPlayerBarHeight + 26.dp),
                                ) {
                                    StatusToastBanner(message = lastBannerMessage, onDismiss = { navigator.clearStatus() })
                                }
                            }
                        }
                    } else {
                        // Classic Spotify Desktop layout: pure #000000 shell with separated #121212 rounded panel cards.
                        val cardBorder = if (palette.isAmoled) palette.border else Color.White.copy(alpha = 0.04f)
                        val cardBg = if (palette.hasWallpaper) palette.sidebar.copy(alpha = 0.84f) else palette.sidebar
                        Column(modifier = Modifier.fillMaxSize()) {
                            DesktopTopBar(services, navigator, onOpenWelcome)

                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .snowLedge(id = "sidebar_card", maxHeight = 16.dp, overhang = 2.dp, seedScale = 0.50f)
                                        .clip(ClassicCardShape)
                                        .background(cardBg)
                                        .border(1.dp, cardBorder, ClassicCardShape),
                                ) {
                                    DesktopSidebar(services, navigator, expandedWidthDp = liveSidebarWidthDp.dp)
                                }

                                DesktopResizeHandle(
                                    enabled = !settings.sidebarCollapsed,
                                    gutterWidth = 8.dp,
                                    subtle = true,
                                    onDragDeltaDp = onDragSidebar,
                                    onDragEnd = onEndSidebarDrag,
                                    onReset = onResetSidebar,
                                )

                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .snowLedge(id = "center_card", maxHeight = 18.dp, overhang = 2.dp, seedScale = 0.52f)
                                        .clip(ClassicCardShape)
                                        .background(palette.pageFill)
                                        .border(1.dp, cardBorder, ClassicCardShape),
                                ) {
                                    CompositionLocalProvider(LocalDesktopOverlayInsets provides ZeroOverlayInsets) {
                                        ReveraPageTransition(currentRoute, Modifier.fillMaxSize(), palette.liteGpuMode) { _ -> centerContent() }
                                    }
                                }

                                ClassicRightPanelContainer(
                                    visible = rightPanelOpen,
                                    panel = lastVisiblePanel,
                                    panelWidthDp = liveRightPanelWidthDp.dp,
                                    cardBg = cardBg,
                                    cardBorder = cardBorder,
                                    palette = palette,
                                    onDragDeltaDp = onDragRightPanel,
                                    onDragEnd = onEndRightPanelDrag,
                                    onResetWidth = onResetRightPanel,
                                    content = rightPanelContent,
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(ClassicPlayerBarHeight)
                                    .snowLedge(id = "player_bar", maxHeight = 62.dp, overhang = 5.dp, seedScale = 0.78f)
                                    .background(if (palette.hasWallpaper) palette.playerBar.copy(alpha = 0.90f) else palette.playerBar),
                            ) {
                                playerBarContent()
                            }
                        }

                        DesktopGlobalDialogs(services = services, navigator = navigator)

                        AnimatedVisibility(
                            visible = statusBanner != null && lastBannerMessage.isNotBlank(),
                            enter = if (palette.liteGpuMode) fadeIn(tween(0)) else slideInVertically(tween(220)) { it } + fadeIn(tween(180)),
                            exit = if (palette.liteGpuMode) fadeOut(tween(0)) else slideOutVertically(tween(180)) { it } + fadeOut(tween(140)),
                            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = ClassicPlayerBarHeight + 14.dp),
                        ) {
                            StatusToastBanner(message = lastBannerMessage, onDismiss = { navigator.clearStatus() })
                        }
                    }

                    if (palette.liteGpuMode) {
                        if (immersiveFullscreen) {
                            Box(Modifier.fillMaxSize().background(Color.Black)) { immersiveOverlayContent() }
                        }
                    } else {
                        AnimatedVisibility(
                            visible = immersiveFullscreen,
                            enter = fadeIn(tween(200)),
                            exit = fadeOut(tween(170)),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            Box(Modifier.fillMaxSize().background(Color.Black)) { immersiveOverlayContent() }
                        }
                    }

                    DesktopSnowfallOverlay(
                        enabled = settings.snowfallEnabled,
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
