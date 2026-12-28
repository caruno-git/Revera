/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.look.DesktopLayerBackdrop
import app.revera.desktop.ui.look.DesktopSnowfallSimulation
import app.revera.desktop.ui.look.LocalDesktopBackdrop
import app.revera.desktop.ui.look.LocalDesktopOverlayInsets
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraPageTransition
import app.revera.desktop.ui.look.ReveraStandardEasing
import app.revera.desktop.ui.look.desktopBackdropSource
import app.revera.desktop.ui.look.reveraLiquidGlass
import app.revera.desktop.ui.look.snowLedge
import kotlin.math.roundToInt

private val ImmersiveChromeShape = RoundedCornerShape(14.dp)
private val FloatingPlayerShape = RoundedCornerShape(16.dp)
private val ImmersiveChromeSurface = Color(0xDC0C0C10)
private val ImmersiveChromeBorder = Color.White.copy(alpha = 0.08f)
private val ClassicPlayerBarHeight = 84.dp
private val FloatingPlayerBarHeight = 78.dp
private val ImmersiveTopBarHeight = 52.dp
private val ImmersiveOuterMargin = 12.dp
private val ImmersiveGap = 12.dp
private val ZeroOverlayInsets = PaddingValues(0.dp)

internal data class ShellResizeCallbacks(
    val onDragSidebar: (Float) -> Unit,
    val onEndSidebarDrag: () -> Unit,
    val onResetSidebar: () -> Unit,
    val onDragRightPanel: (Float) -> Unit,
    val onEndRightPanelDrag: () -> Unit,
    val onResetRightPanel: () -> Unit,
)

internal fun Modifier.desktopShellPointerInput(
    snowEnabled: State<Boolean>,
    snowDensity: State<Float>,
    snowSimulation: DesktopSnowfallSimulation,
    liveScale: MutableFloatState,
    scaleStep: Float,
    scaleMin: Float,
    scaleMax: Float,
): Modifier = pointerInput(Unit) {
    var prevX = Float.NaN
    var prevY = Float.NaN
    var prevNanos = 0L
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type == PointerEventType.Move && snowEnabled.value) {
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
                            radius = 34f * snowDensity.value,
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
                    val step = if (deltaY < 0f) scaleStep else -scaleStep
                    liveScale.floatValue = (((liveScale.floatValue + step) * 20f).roundToInt() / 20f)
                        .coerceIn(scaleMin, scaleMax)
                }
            }
        }
    }
}

@Composable
internal fun DesktopImmersiveShellBody(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    settings: DesktopSettings,
    palette: DesktopUiPalette,
    currentRoute: DesktopRoute,
    sidebarVisualWidth: Dp,
    liveSidebarWidthDp: Dp,
    liveRightPanelWidthDp: Dp,
    rightPanelOpen: Boolean,
    lastVisiblePanel: DesktopRightPanel,
    pageBackdrop: DesktopLayerBackdrop,
    resize: ShellResizeCallbacks,
    onOpenWelcome: () -> Unit,
    centerContent: @Composable () -> Unit,
    rightPanelContent: @Composable (DesktopRightPanel) -> Unit,
    playerBarContent: @Composable () -> Unit,
    showGlobalDialogs: Boolean = true,
    instantSidebarResize: Boolean = false,
) {
    // Full-bleed canvas behind semi-matte sidebar/topbar and two focal glass layers (dock + right panel).
    val ambientTint by navigator.ambientTint.collectAsState()
    val dockClearance = FloatingPlayerBarHeight + ImmersiveOuterMargin + ImmersiveGap
    val topBarStart = sidebarVisualWidth + ImmersiveOuterMargin + ImmersiveGap
    val topBarEnd = if (rightPanelOpen) liveRightPanelWidthDp + ImmersiveOuterMargin + ImmersiveGap else ImmersiveOuterMargin
    val immersiveInsets = PaddingValues(
        start = topBarStart,
        top = ImmersiveOuterMargin + ImmersiveTopBarHeight + ImmersiveGap,
        end = if (rightPanelOpen) liveRightPanelWidthDp + ImmersiveOuterMargin + ImmersiveGap else 0.dp,
        bottom = dockClearance,
    )
    val backdropSourceMod = if (palette.liteGpuMode) {
        Modifier.fillMaxSize().background(palette.page)
    } else {
        Modifier.fillMaxSize().desktopBackdropSource(pageBackdrop, palette.page)
    }
    Box(modifier = Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalDesktopOverlayInsets provides immersiveInsets) {
            Box(backdropSourceMod) {
                if (!palette.hasWallpaper) {
                    ImmersiveAmbientGlow(
                        accent = palette.accent,
                        modifier = Modifier.fillMaxSize(),
                        hoverTint = ambientTint,
                    )
                }
                ReveraPageTransition(currentRoute, Modifier.fillMaxSize(), palette.liteGpuMode) { _ -> centerContent() }
            }
        }
        CompositionLocalProvider(LocalDesktopBackdrop provides if (palette.liteGpuMode) null else pageBackdrop) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxHeight()
                    .padding(start = ImmersiveOuterMargin, top = ImmersiveOuterMargin, bottom = dockClearance),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .snowLedge(id = "sidebar_card", maxHeight = 10.dp, overhang = 2.dp, seedScale = 0.35f)
                        .clip(ImmersiveChromeShape)
                        .background(ImmersiveChromeSurface, ImmersiveChromeShape)
                        .border(0.5.dp, ImmersiveChromeBorder, ImmersiveChromeShape),
                ) {
                    DesktopSidebar(
                        services = services,
                        navigator = navigator,
                        expandedWidthDp = liveSidebarWidthDp,
                        instantResize = instantSidebarResize,
                    )
                }
                DesktopResizeHandle(
                    enabled = !settings.sidebarCollapsed,
                    gutterWidth = ImmersiveGap,
                    subtle = true,
                    onDragDeltaDp = resize.onDragSidebar,
                    onDragEnd = resize.onEndSidebarDrag,
                    onReset = resize.onResetSidebar,
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .padding(start = topBarStart, end = topBarEnd, top = ImmersiveOuterMargin)
                    .clip(ImmersiveChromeShape)
                    .background(ImmersiveChromeSurface, ImmersiveChromeShape)
                    .border(0.5.dp, ImmersiveChromeBorder, ImmersiveChromeShape),
            ) { DesktopTopBar(services, navigator, onOpenWelcome) }

            val rightPanelSnowModifier = if (rightPanelOpen) {
                Modifier.snowLedge(id = "right_panel_card", maxHeight = 10.dp, overhang = 2.dp, seedScale = 0.35f)
            } else {
                Modifier
            }
            ImmersiveRightPanelOverlay(
                visible = rightPanelOpen,
                panel = lastVisiblePanel,
                panelWidthDp = liveRightPanelWidthDp,
                palette = palette,
                onDragDeltaDp = resize.onDragRightPanel,
                onDragEnd = resize.onEndRightPanelDrag,
                onResetWidth = resize.onResetRightPanel,
                content = rightPanelContent,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .fillMaxHeight()
                    .padding(end = ImmersiveOuterMargin, top = ImmersiveOuterMargin, bottom = dockClearance)
                    .then(rightPanelSnowModifier),
            )

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(FloatingPlayerBarHeight + ImmersiveOuterMargin + 16.dp)
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.55f to palette.page.copy(alpha = 0.55f),
                            0.84f to palette.page.copy(alpha = 0.94f),
                            1.0f to palette.page,
                        ),
                    ),
            )

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(start = ImmersiveOuterMargin, end = ImmersiveOuterMargin, bottom = ImmersiveOuterMargin)
                    .height(FloatingPlayerBarHeight)
                    .reveraLiquidGlass(
                        shape = FloatingPlayerShape,
                        elevated = true,
                        refraction = true,
                        rim = true,
                        liteGpuMode = palette.liteGpuMode,
                    ),
            ) { playerBarContent() }

            if (showGlobalDialogs) {
                DesktopGlobalDialogs(services = services, navigator = navigator)
            }
        }
    }
}

@Composable
internal fun BoxScope.DesktopClassicShellBody(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    settings: DesktopSettings,
    palette: DesktopUiPalette,
    currentRoute: DesktopRoute,
    liveSidebarWidthDp: Dp,
    liveRightPanelWidthDp: Dp,
    rightPanelOpen: Boolean,
    lastVisiblePanel: DesktopRightPanel,
    resize: ShellResizeCallbacks,
    onOpenWelcome: () -> Unit,
    centerContent: @Composable () -> Unit,
    rightPanelContent: @Composable (DesktopRightPanel) -> Unit,
    playerBarContent: @Composable () -> Unit,
    showGlobalDialogs: Boolean = true,
    instantSidebarResize: Boolean = false,
) {
    // Seamless edge-to-edge tonal architecture (pure #000000 canvas + crisp #1F1F27 hairlines in AMOLED).
    val hairlineColor = if (palette.isAmoled) palette.border else palette.separator
    val railBg = if (palette.hasWallpaper) palette.sidebar.copy(alpha = 0.86f) else palette.sidebar
    val playerBarBg = if (palette.hasWallpaper) palette.playerBar.copy(alpha = 0.92f) else palette.playerBar
    Column(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(railBg),
        ) {
            DesktopTopBar(services, navigator, onOpenWelcome)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(hairlineColor),
        )

        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .snowLedge(id = "sidebar_card", maxHeight = 10.dp, overhang = 2.dp, seedScale = 0.35f)
                    .background(railBg),
            ) {
                DesktopSidebar(
                    services = services,
                    navigator = navigator,
                    expandedWidthDp = liveSidebarWidthDp,
                    instantResize = instantSidebarResize,
                )
                DesktopResizeHandle(
                    enabled = !settings.sidebarCollapsed,
                    gutterWidth = 6.dp,
                    subtle = false,
                    restingLineColor = hairlineColor,
                    lineAlignment = Alignment.CenterEnd,
                    onDragDeltaDp = resize.onDragSidebar,
                    onDragEnd = resize.onEndSidebarDrag,
                    onReset = resize.onResetSidebar,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .snowLedge(id = "center_card", maxHeight = 10.dp, overhang = 2.dp, seedScale = 0.35f)
                    .background(palette.pageFill),
            ) {
                CompositionLocalProvider(LocalDesktopOverlayInsets provides ZeroOverlayInsets) {
                    ReveraPageTransition(currentRoute, Modifier.fillMaxSize(), palette.liteGpuMode) { _ -> centerContent() }
                }
            }

            ClassicRightPanelContainer(
                visible = rightPanelOpen,
                panel = lastVisiblePanel,
                panelWidthDp = liveRightPanelWidthDp,
                cardBg = railBg,
                hairlineColor = hairlineColor,
                palette = palette,
                onDragDeltaDp = resize.onDragRightPanel,
                onDragEnd = resize.onEndRightPanelDrag,
                onResetWidth = resize.onResetRightPanel,
                content = rightPanelContent,
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(ClassicPlayerBarHeight)
                .background(playerBarBg),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(hairlineColor),
            )
            playerBarContent()
        }
    }

    if (showGlobalDialogs) {
        DesktopGlobalDialogs(services = services, navigator = navigator)
    }
}

@Composable
internal fun BoxScope.ShellStatusToastOverlay(
    visible: Boolean,
    message: String,
    liteGpuMode: Boolean,
    bottomPadding: Dp,
    onDismiss: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = if (liteGpuMode) {
            fadeIn(tween(0))
        } else {
            slideInVertically(tween(200, easing = ReveraEaseOut)) { it / 2 } + fadeIn(tween(170, easing = ReveraEaseOut))
        },
        exit = if (liteGpuMode) {
            fadeOut(tween(0))
        } else {
            slideOutVertically(tween(160, easing = ReveraStandardEasing)) { it / 2 } + fadeOut(tween(130, easing = ReveraStandardEasing))
        },
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(horizontal = 24.dp, vertical = 0.dp)
            .padding(bottom = bottomPadding),
    ) {
        StatusToastBanner(message = message, onDismiss = onDismiss)
    }
}
