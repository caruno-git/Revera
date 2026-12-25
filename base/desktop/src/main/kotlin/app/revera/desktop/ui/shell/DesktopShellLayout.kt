/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopThemeMode
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopWallpaperLayer
import app.revera.desktop.ui.look.LocalDesktopBackdrop
import app.revera.desktop.ui.look.LocalDesktopOverlayInsets
import app.revera.desktop.ui.look.ReveraPageTransition
import app.revera.desktop.ui.look.desktopBackdropSource
import app.revera.desktop.ui.look.rememberDesktopLayerBackdrop
import app.revera.desktop.ui.look.reveraLiquidGlass
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.awt.Cursor
import kotlin.math.abs
import kotlin.math.roundToInt

private val FloatingTopBarShape = RoundedCornerShape(999.dp)
private val FloatingPlayerShape = RoundedCornerShape(26.dp)
private val ClassicPlayerBarHeight = 84.dp
private val FloatingPlayerBarHeight = 76.dp
private val ToastShape = RoundedCornerShape(12.dp)
private val ImmersiveOverlayInsets = PaddingValues(top = 68.dp, bottom = 104.dp)
private val ZeroOverlayInsets = PaddingValues(0.dp)
private val HorizontalResizeCursor = PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR))
private const val STATUS_BANNER_TIMEOUT_MS = 4_000L
private const val SCALE_PERSIST_DEBOUNCE_MS = 250L
private const val UI_SCALE_MIN = 0.75f
private const val UI_SCALE_MAX = 1.50f
private const val UI_SCALE_STEP = 0.05f
private const val SIDEBAR_MIN_DP = 180f
private const val SIDEBAR_MAX_DP = 380f
private const val SIDEBAR_DEFAULT_DP = 248f
private const val RIGHT_PANEL_MIN_DP = 260f
private const val RIGHT_PANEL_MAX_DP = 520f
private const val RIGHT_PANEL_DEFAULT_DP = 356f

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
    val currentTrack by remember(services.playback) {
        services.playback.playback.map { it.currentTrack }.distinctUntilChanged()
    }.collectAsState(initial = services.playback.playback.value.currentTrack)
    val currentRoute by navigator.currentRoute.collectAsState()
    val rightPanel by navigator.rightPanel.collectAsState()
    val immersiveFullscreen by navigator.immersiveFullscreen.collectAsState()
    val statusBanner by navigator.statusBanner.collectAsState()

    var liveScale by remember { mutableFloatStateOf(settings.uiScale.coerceIn(UI_SCALE_MIN, UI_SCALE_MAX)) }
    var liveSidebarWidthDp by remember { mutableFloatStateOf(settings.sidebarWidthDp.coerceIn(180, 380).toFloat()) }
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
    LaunchedEffect(settings.sidebarWidthDp) { liveSidebarWidthDp = settings.sidebarWidthDp.coerceIn(180, 380).toFloat() }
    LaunchedEffect(settings.rightPanelWidthDp) { liveRightPanelWidthDp = settings.rightPanelWidthDp.coerceIn(260, 520).toFloat() }

    val currentArtwork = rememberDesktopArtwork(currentTrack?.coverUrl, currentTrack?.localPath, services)
    val adaptiveAccent = remember(settings.themeMode, currentTrack?.uri, currentArtwork) {
        if (settings.themeMode == DesktopThemeMode.IMMERSIVE) DesktopArtworkLoader.extractAccentColor(currentTrack?.uri, currentArtwork) else null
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
            if (showWelcome) {
                DesktopWelcomeScreen(services, onDismissWelcome, settings.onboardingCompleted, onDismissWelcome, Modifier.fillMaxSize())
                return@CompositionLocalProvider
            }

            // Preserve last active panel and toast text so exit transitions keep rendering smoothly.
            var lastVisiblePanel by remember { mutableStateOf(DesktopRightPanel.QUEUE) }
            if (rightPanel != DesktopRightPanel.NONE) lastVisiblePanel = rightPanel
            var lastBannerMessage by remember { mutableStateOf("") }
            val currentBanner = statusBanner
            if (currentBanner != null) lastBannerMessage = currentBanner

            val pageBackdrop = rememberDesktopLayerBackdrop()
            val overlayInsets = if (palette.isImmersive) ImmersiveOverlayInsets else ZeroOverlayInsets

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(palette.outerFrame)
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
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

                Column(modifier = Modifier.fillMaxSize()) {
                    Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        Box(
                            modifier = Modifier.fillMaxHeight()
                                .background(if (palette.hasWallpaper) palette.sidebar.copy(alpha = 0.84f) else palette.sidebar),
                        ) {
                            DesktopSidebar(services, navigator, onOpenWelcome, expandedWidthDp = liveSidebarWidthDp.dp)
                        }

                        DesktopResizeHandle(
                            enabled = !settings.sidebarCollapsed,
                            onDragDeltaDp = { d -> liveSidebarWidthDp = (liveSidebarWidthDp + d).coerceIn(SIDEBAR_MIN_DP, SIDEBAR_MAX_DP) },
                            onDragEnd = {
                                val width = liveSidebarWidthDp.roundToInt()
                                persistShellSetting(scope, services, "sidebarWidth") {
                                    if (it.sidebarWidthDp == width) it else it.copy(sidebarWidthDp = width)
                                }
                            },
                            onReset = {
                                liveSidebarWidthDp = SIDEBAR_DEFAULT_DP
                                persistShellSetting(scope, services, "sidebarWidthReset") { it.copy(sidebarWidthDp = SIDEBAR_DEFAULT_DP.toInt()) }
                            },
                        )

                        if (palette.isImmersive) {
                            // Full-bleed scrolling page canvas recorded once; strictly 2 floating chrome capsules refract it.
                            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                CompositionLocalProvider(LocalDesktopOverlayInsets provides overlayInsets) {
                                    Box(Modifier.fillMaxSize().desktopBackdropSource(pageBackdrop, palette.page)) {
                                        ReveraPageTransition(currentRoute, Modifier.fillMaxSize(), palette.liteGpuMode) { _ -> centerContent() }
                                    }
                                }
                                CompositionLocalProvider(LocalDesktopBackdrop provides pageBackdrop) {
                                    Box(
                                        modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()
                                            .padding(start = 16.dp, end = 16.dp, top = 12.dp)
                                            .reveraLiquidGlass(FloatingTopBarShape, palette.glassFill, elevated = true, refraction = true, rim = true, liteGpuMode = palette.liteGpuMode),
                                    ) { DesktopTopBar(services, navigator, onOpenWelcome) }
                                    Box(
                                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                                            .padding(start = 16.dp, end = 16.dp, bottom = 14.dp).height(FloatingPlayerBarHeight)
                                            .reveraLiquidGlass(FloatingPlayerShape, palette.glassFill, elevated = true, refraction = true, rim = true, liteGpuMode = palette.liteGpuMode),
                                    ) { playerBarContent() }
                                }
                            }
                        } else {
                            Column(Modifier.weight(1f).fillMaxHeight().background(palette.pageFill)) {
                                DesktopTopBar(services, navigator, onOpenWelcome)
                                CompositionLocalProvider(LocalDesktopOverlayInsets provides ZeroOverlayInsets) {
                                    ReveraPageTransition(currentRoute, Modifier.weight(1f).fillMaxWidth(), palette.liteGpuMode) { _ -> centerContent() }
                                }
                            }
                        }

                        RightPanelContainer(
                            visible = rightPanel != DesktopRightPanel.NONE,
                            panel = lastVisiblePanel,
                            panelWidthDp = liveRightPanelWidthDp.dp,
                            palette = palette,
                            onDragDeltaDp = { d -> liveRightPanelWidthDp = (liveRightPanelWidthDp - d).coerceIn(RIGHT_PANEL_MIN_DP, RIGHT_PANEL_MAX_DP) },
                            onDragEnd = {
                                val width = liveRightPanelWidthDp.roundToInt()
                                persistShellSetting(scope, services, "rightPanelWidth") {
                                    if (it.rightPanelWidthDp == width) it else it.copy(rightPanelWidthDp = width)
                                }
                            },
                            onResetWidth = {
                                liveRightPanelWidthDp = RIGHT_PANEL_DEFAULT_DP
                                persistShellSetting(scope, services, "rightPanelWidthReset") { it.copy(rightPanelWidthDp = RIGHT_PANEL_DEFAULT_DP.toInt()) }
                            },
                            content = rightPanelContent,
                        )
                    }

                    if (!palette.isImmersive) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(ClassicPlayerBarHeight)
                                .background(if (palette.hasWallpaper) palette.playerBar.copy(alpha = 0.90f) else palette.playerBar),
                        ) {
                            playerBarContent()
                        }
                    }
                }

                DesktopGlobalDialogs(services = services, navigator = navigator)

                val toastBottomOffset = if (palette.isImmersive) FloatingPlayerBarHeight + 28.dp else ClassicPlayerBarHeight + 16.dp
                AnimatedVisibility(
                    visible = statusBanner != null && lastBannerMessage.isNotBlank(),
                    enter = if (palette.liteGpuMode) fadeIn(tween(0)) else slideInVertically(tween(220)) { it } + fadeIn(tween(180)),
                    exit = if (palette.liteGpuMode) fadeOut(tween(0)) else slideOutVertically(tween(180)) { it } + fadeOut(tween(140)),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = toastBottomOffset),
                ) {
                    StatusToastBanner(message = lastBannerMessage, onDismiss = { navigator.clearStatus() })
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
            }
        }
    }
}

private fun persistShellSetting(
    scope: CoroutineScope,
    services: DesktopAppServices,
    label: String,
    transform: (DesktopSettings) -> DesktopSettings,
) {
    scope.launch {
        try {
            services.settings.update(transform)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.warn("DesktopShell", "Failed to save $label: ${e.message}", e)
        }
    }
}

@Composable
private fun DesktopResizeHandle(
    enabled: Boolean,
    onDragDeltaDp: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onReset: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    if (!enabled) {
        Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(palette.separator))
        return
    }

    val density = LocalDensity.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var dragging by remember { mutableStateOf(false) }
    val latestOnDragDeltaDp by rememberUpdatedState(onDragDeltaDp)
    val latestOnDragEnd by rememberUpdatedState(onDragEnd)
    val latestOnReset by rememberUpdatedState(onReset)
    val latestDensity by rememberUpdatedState(density.density)
    val lineColor = when {
        dragging -> palette.accent.copy(alpha = 0.85f)
        hovered -> palette.accent.copy(alpha = 0.55f)
        else -> palette.separator
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .width(6.dp)
            .fillMaxHeight()
            .hoverable(interaction)
            .pointerHoverIcon(HorizontalResizeCursor)
            .pointerInput(Unit) {
                var lastTapMs = 0L
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var moved = false
                    var accumPx = 0f
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                if (moved) change.consume()
                                break
                            }
                            val dx = change.positionChange().x
                            accumPx += dx
                            if (!moved && abs(accumPx) >= 2f) {
                                moved = true
                                dragging = true
                            }
                            if (moved && dx != 0f) {
                                change.consume()
                                latestOnDragDeltaDp(dx / latestDensity)
                            }
                        }
                    } finally {
                        if (dragging) dragging = false
                    }
                    if (moved) {
                        lastTapMs = 0L
                        latestOnDragEnd()
                    } else {
                        val now = System.currentTimeMillis()
                        if (now - lastTapMs <= viewConfiguration.doubleTapTimeoutMillis) {
                            lastTapMs = 0L
                            latestOnReset()
                        } else {
                            lastTapMs = now
                        }
                    }
                }
            },
    ) {
        Box(Modifier.width(if (hovered || dragging) 2.dp else 1.dp).fillMaxHeight().background(lineColor))
    }
}

@Composable
private fun RightPanelContainer(
    visible: Boolean,
    panel: DesktopRightPanel,
    panelWidthDp: Dp,
    palette: DesktopUiPalette,
    onDragDeltaDp: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onResetWidth: () -> Unit,
    content: @Composable (DesktopRightPanel) -> Unit,
) {
    if (palette.liteGpuMode) {
        if (visible) RightPanelRail(panel, panelWidthDp, palette, onDragDeltaDp, onDragEnd, onResetWidth, content)
        return
    }
    AnimatedVisibility(
        visible = visible,
        enter = expandHorizontally(tween(200), expandFrom = Alignment.End) + fadeIn(tween(160)),
        exit = shrinkHorizontally(tween(170), shrinkTowards = Alignment.End) + fadeOut(tween(130)),
    ) {
        RightPanelRail(panel, panelWidthDp, palette, onDragDeltaDp, onDragEnd, onResetWidth, content)
    }
}

@Composable
private fun RightPanelRail(
    panel: DesktopRightPanel,
    panelWidthDp: Dp,
    palette: DesktopUiPalette,
    onDragDeltaDp: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onResetWidth: () -> Unit,
    content: @Composable (DesktopRightPanel) -> Unit,
) {
    Row(modifier = Modifier.fillMaxHeight()) {
        DesktopResizeHandle(enabled = true, onDragDeltaDp = onDragDeltaDp, onDragEnd = onDragEnd, onReset = onResetWidth)
        Box(
            modifier = Modifier
                .width(panelWidthDp)
                .fillMaxHeight()
                .background(if (palette.hasWallpaper) palette.playerBar.copy(alpha = 0.88f) else palette.playerBar),
        ) {
            content(panel)
        }
    }
}

@Composable
private fun StatusToastBanner(message: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    Row(
        modifier = modifier
            .widthIn(min = 200.dp, max = 420.dp)
            .clip(ToastShape)
            .background(palette.surfaceRaised)
            .border(1.dp, palette.border, ToastShape)
            .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(palette.accent))
        Text(
            text = message,
            color = palette.textPrimary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        ShellCloseIconButton(label = strings.t("panel.close"), onClick = onDismiss)
    }
}

@Composable
private fun ShellCloseIconButton(label: String, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(if (hovered) Color.White.copy(alpha = 0.12f) else Color.Transparent)
            .then(if (focused) Modifier.border(1.5.dp, palette.accent, CircleShape) else Modifier)
            .hoverable(interactionSource)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = label }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
    ) {
        Icon(Icons.Rounded.Close, null, tint = if (hovered) palette.textPrimary else palette.textSecondary, modifier = Modifier.size(15.dp))
    }
}
