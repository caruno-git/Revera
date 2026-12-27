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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import app.revera.desktop.ui.look.ReveraPageTransition
import app.revera.desktop.ui.look.desktopBackdropSource
import app.revera.desktop.ui.look.reveraLiquidGlass
import app.revera.desktop.ui.look.snowLedge
import kotlin.math.roundToInt

private val FloatingTopBarShape = RoundedCornerShape(4.dp)
private val FloatingPlayerShape = RoundedCornerShape(6.dp)
private val ClassicPlayerBarHeight = 82.dp
private val FloatingPlayerBarHeight = 76.dp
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
    statusBannerVisible: Boolean,
    lastBannerMessage: String,
    pageBackdrop: DesktopLayerBackdrop,
    resize: ShellResizeCallbacks,
    onOpenWelcome: () -> Unit,
    centerContent: @Composable () -> Unit,
    rightPanelContent: @Composable (DesktopRightPanel) -> Unit,
    playerBarContent: @Composable () -> Unit,
) {
    // Authentic Immersive Liquid Glass: full-bleed page canvas refracted by all floating chrome.
    val immersiveInsets = PaddingValues(
        start = sidebarVisualWidth + 20.dp,
        top = 68.dp,
        end = if (rightPanelOpen) liveRightPanelWidthDp + 24.dp else 0.dp,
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
                    DesktopSidebar(services, navigator, expandedWidthDp = liveSidebarWidthDp)
                }
                DesktopResizeHandle(
                    enabled = !settings.sidebarCollapsed,
                    gutterWidth = 8.dp,
                    subtle = true,
                    onDragDeltaDp = resize.onDragSidebar,
                    onDragEnd = resize.onEndSidebarDrag,
                    onReset = resize.onResetSidebar,
                )
            }

            val topBarEnd = if (rightPanelOpen) liveRightPanelWidthDp + 24.dp else 12.dp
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
                panelWidthDp = liveRightPanelWidthDp,
                palette = palette,
                onDragDeltaDp = resize.onDragRightPanel,
                onDragEnd = resize.onEndRightPanelDrag,
                onResetWidth = resize.onResetRightPanel,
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

            ShellStatusToastOverlay(
                visible = statusBannerVisible,
                message = lastBannerMessage,
                liteGpuMode = palette.liteGpuMode,
                bottomPadding = FloatingPlayerBarHeight + 26.dp,
                onDismiss = { navigator.clearStatus() },
            )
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
    statusBannerVisible: Boolean,
    lastBannerMessage: String,
    resize: ShellResizeCallbacks,
    onOpenWelcome: () -> Unit,
    centerContent: @Composable () -> Unit,
    rightPanelContent: @Composable (DesktopRightPanel) -> Unit,
    playerBarContent: @Composable () -> Unit,
) {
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
                DesktopSidebar(services, navigator, expandedWidthDp = liveSidebarWidthDp)
            }

            DesktopResizeHandle(
                enabled = !settings.sidebarCollapsed,
                gutterWidth = 8.dp,
                subtle = true,
                onDragDeltaDp = resize.onDragSidebar,
                onDragEnd = resize.onEndSidebarDrag,
                onReset = resize.onResetSidebar,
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
                panelWidthDp = liveRightPanelWidthDp,
                cardBg = cardBg,
                cardBorder = cardBorder,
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
                .snowLedge(id = "player_bar", maxHeight = 62.dp, overhang = 5.dp, seedScale = 0.78f)
                .background(if (palette.hasWallpaper) palette.playerBar.copy(alpha = 0.90f) else palette.playerBar),
        ) {
            playerBarContent()
        }
    }

    DesktopGlobalDialogs(services = services, navigator = navigator)

    ShellStatusToastOverlay(
        visible = statusBannerVisible,
        message = lastBannerMessage,
        liteGpuMode = palette.liteGpuMode,
        bottomPadding = ClassicPlayerBarHeight + 14.dp,
        onDismiss = { navigator.clearStatus() },
    )
}

@Composable
private fun BoxScope.ShellStatusToastOverlay(
    visible: Boolean,
    message: String,
    liteGpuMode: Boolean,
    bottomPadding: Dp,
    onDismiss: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = if (liteGpuMode) fadeIn(tween(0)) else slideInVertically(tween(220)) { it } + fadeIn(tween(180)),
        exit = if (liteGpuMode) fadeOut(tween(0)) else slideOutVertically(tween(180)) { it } + fadeOut(tween(140)),
        modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = bottomPadding),
    ) {
        StatusToastBanner(message = message, onDismiss = onDismiss)
    }
}
