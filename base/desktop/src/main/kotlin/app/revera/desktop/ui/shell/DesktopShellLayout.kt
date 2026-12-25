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
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopThemeMode
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopMeshGradient
import app.revera.desktop.ui.look.DesktopWallpaperLayer
import app.revera.desktop.ui.look.ReveraPageTransition
import app.revera.desktop.ui.look.reveraLiquidGlass
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.delay

private val ClassicPanelShape = RoundedCornerShape(10.dp)
private val ImmersivePanelShape = RoundedCornerShape(18.dp)
private val ImmersivePlayerBarShape = RoundedCornerShape(22.dp)
private val RightPanelWidth = 360.dp
private val PlayerBarHeight = 88.dp
private val ToastShape = RoundedCornerShape(14.dp)
private const val STATUS_BANNER_TIMEOUT_MS = 4_000L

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
    val settings by services.settings.settings.collectAsState()
    val playback by services.playback.playback.collectAsState()
    val currentRoute by navigator.currentRoute.collectAsState()
    val rightPanel by navigator.rightPanel.collectAsState()
    val immersiveFullscreen by navigator.immersiveFullscreen.collectAsState()
    val statusBanner by navigator.statusBanner.collectAsState()

    val currentTrack = playback.currentTrack
    val currentArtwork = rememberDesktopArtwork(
        coverUrl = currentTrack?.coverUrl,
        localPath = currentTrack?.localPath,
        services = services,
    )
    val adaptiveAccent = remember(settings.themeMode, currentTrack?.uri, currentArtwork) {
        if (settings.themeMode == DesktopThemeMode.IMMERSIVE) {
            DesktopArtworkLoader.extractAccentColor(currentTrack?.uri, currentArtwork)
        } else {
            null
        }
    }
    val ambientMeshColors = remember(settings.themeMode, currentTrack?.uri, currentArtwork) {
        if (settings.themeMode == DesktopThemeMode.IMMERSIVE) {
            DesktopArtworkLoader.extractMeshColors(currentTrack?.uri, currentArtwork)
        } else {
            emptyList()
        }
    }

    LaunchedEffect(statusBanner) {
        if (statusBanner != null) {
            delay(STATUS_BANNER_TIMEOUT_MS)
            navigator.clearStatus()
        }
    }

    ReveraDesktopTheme(
        settings = settings,
        adaptiveAccent = adaptiveAccent,
    ) {
        val palette = LocalReveraPalette.current
        if (showWelcome) {
            DesktopWelcomeScreen(
                services = services,
                onComplete = onDismissWelcome,
                canDismiss = settings.onboardingCompleted,
                onDismiss = onDismissWelcome,
                modifier = Modifier.fillMaxSize(),
            )
            return@ReveraDesktopTheme
        }

        // Preserve last active panel and toast text so exit transitions keep rendering smoothly.
        var lastVisiblePanel by remember { mutableStateOf(DesktopRightPanel.QUEUE) }
        if (rightPanel != DesktopRightPanel.NONE) {
            lastVisiblePanel = rightPanel
        }
        var lastBannerMessage by remember { mutableStateOf("") }
        val currentBanner = statusBanner
        if (currentBanner != null) {
            lastBannerMessage = currentBanner
        }

        val panelGap = if (palette.isImmersive) 10.dp else 8.dp

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.outerFrame),
        ) {
            if (palette.hasWallpaper) {
                DesktopWallpaperLayer(
                    wallpaperPath = settings.wallpaperPath,
                    dimPercent = settings.wallpaperDimPercent,
                    blurDp = settings.wallpaperBlurDp,
                    scrimColor = palette.outerFrame,
                    liteGpuMode = palette.liteGpuMode,
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (palette.isImmersive) {
                DesktopMeshGradient(
                    colors = ambientMeshColors,
                    trackKey = currentTrack?.id,
                    liteGpuMode = palette.liteGpuMode,
                    continuous = !palette.liteGpuMode,
                    blurRadius = 80.dp,
                    scrimAlpha = 0.34f,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(start = panelGap, end = panelGap, top = panelGap),
                    horizontalArrangement = Arrangement.spacedBy(panelGap),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .then(shellPanelSurface(palette = palette, fill = sidebarCardFill(palette), elevated = false)),
                    ) {
                        DesktopSidebar(
                            services = services,
                            navigator = navigator,
                            onOpenAccountSwitcher = onOpenWelcome,
                        )
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .then(shellPanelSurface(palette = palette, fill = centerCardFill(palette), elevated = false)),
                    ) {
                        DesktopTopBar(
                            services = services,
                            navigator = navigator,
                            onOpenAccountSwitcher = onOpenWelcome,
                        )
                        ReveraPageTransition(
                            targetState = currentRoute,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            liteGpuMode = palette.liteGpuMode,
                        ) { _ ->
                            centerContent()
                        }
                    }

                    RightPanelContainer(
                        visible = rightPanel != DesktopRightPanel.NONE,
                        panel = lastVisiblePanel,
                        palette = palette,
                        content = rightPanelContent,
                    )
                }

                PlayerBarShellHost(
                    palette = palette,
                    content = playerBarContent,
                )
            }

            DesktopGlobalDialogs(
                services = services,
                navigator = navigator,
            )

            AnimatedVisibility(
                visible = statusBanner != null && lastBannerMessage.isNotBlank(),
                enter = if (palette.liteGpuMode) {
                    fadeIn(tween(0))
                } else {
                    slideInVertically(tween(220)) { it } + fadeIn(tween(180))
                },
                exit = if (palette.liteGpuMode) {
                    fadeOut(tween(0))
                } else {
                    slideOutVertically(tween(180)) { it } + fadeOut(tween(140))
                },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 20.dp, bottom = PlayerBarHeight + 20.dp),
            ) {
                StatusToastBanner(
                    message = lastBannerMessage,
                    onDismiss = { navigator.clearStatus() },
                )
            }

            if (palette.liteGpuMode) {
                if (immersiveFullscreen) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black),
                    ) {
                        immersiveOverlayContent()
                    }
                }
            } else {
                AnimatedVisibility(
                    visible = immersiveFullscreen,
                    enter = fadeIn(tween(200)),
                    exit = fadeOut(tween(170)),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black),
                    ) {
                        immersiveOverlayContent()
                    }
                }
            }
        }
    }
}

@Composable
private fun shellPanelSurface(
    palette: DesktopUiPalette,
    fill: Color,
    elevated: Boolean,
): Modifier = if (palette.isImmersive) {
    Modifier.reveraLiquidGlass(
        shape = ImmersivePanelShape,
        tint = fill,
        elevated = elevated,
        liteGpuMode = palette.liteGpuMode,
    )
} else {
    Modifier
        .clip(ClassicPanelShape)
        .background(fill)
}

private fun sidebarCardFill(palette: DesktopUiPalette): Color = when {
    palette.isImmersive -> palette.glassFill
    palette.hasWallpaper -> palette.sidebar.copy(alpha = 0.78f)
    else -> palette.sidebar
}

private fun centerCardFill(palette: DesktopUiPalette): Color = when {
    palette.isImmersive -> if (palette.hasWallpaper) {
        palette.page.copy(alpha = 0.44f)
    } else {
        palette.glassFill.copy(alpha = 0.46f)
    }

    palette.hasWallpaper -> palette.pageFill
    else -> palette.page
}

private fun rightDrawerFill(palette: DesktopUiPalette): Color = when {
    palette.isImmersive -> palette.glassFill
    palette.hasWallpaper -> palette.sidebar.copy(alpha = 0.82f)
    else -> palette.sidebar
}

@Composable
private fun PlayerBarShellHost(
    palette: DesktopUiPalette,
    content: @Composable () -> Unit,
) {
    if (palette.isImmersive) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 10.dp)
                .height(PlayerBarHeight)
                .reveraLiquidGlass(
                    shape = ImmersivePlayerBarShape,
                    tint = palette.glassFill,
                    elevated = true,
                    liteGpuMode = palette.liteGpuMode,
                ),
        ) {
            content()
        }
    } else {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(PlayerBarHeight)
                .background(if (palette.hasWallpaper) palette.playerBar.copy(alpha = 0.88f) else palette.playerBar),
        ) {
            content()
        }
    }
}

@Composable
private fun RightPanelContainer(
    visible: Boolean,
    panel: DesktopRightPanel,
    palette: DesktopUiPalette,
    content: @Composable (DesktopRightPanel) -> Unit,
) {
    if (palette.liteGpuMode) {
        if (visible) {
            RightPanelCard(
                panel = panel,
                palette = palette,
                content = content,
            )
        }
        return
    }

    AnimatedVisibility(
        visible = visible,
        enter = expandHorizontally(animationSpec = tween(200), expandFrom = Alignment.End) + fadeIn(tween(160)),
        exit = shrinkHorizontally(animationSpec = tween(170), shrinkTowards = Alignment.End) + fadeOut(tween(130)),
    ) {
        RightPanelCard(
            panel = panel,
            palette = palette,
            content = content,
        )
    }
}

@Composable
private fun RightPanelCard(
    panel: DesktopRightPanel,
    palette: DesktopUiPalette,
    content: @Composable (DesktopRightPanel) -> Unit,
) {
    Box(
        modifier = Modifier
            .width(RightPanelWidth)
            .fillMaxHeight()
            .then(shellPanelSurface(palette = palette, fill = rightDrawerFill(palette), elevated = true)),
    ) {
        content(panel)
    }
}

@Composable
private fun StatusToastBanner(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val surfaceModifier = if (palette.isImmersive) {
        Modifier.reveraLiquidGlass(
            shape = ToastShape,
            tint = palette.glassFill.copy(alpha = 0.88f),
            elevated = true,
            liteGpuMode = palette.liteGpuMode,
        )
    } else {
        Modifier
            .clip(ToastShape)
            .background(palette.surfaceRaised)
            .border(1.dp, palette.glassEdge, ToastShape)
    }
    Row(
        modifier = modifier
            .widthIn(min = 200.dp, max = 420.dp)
            .then(surfaceModifier)
            .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(palette.accent),
        )
        Text(
            text = message,
            color = palette.textPrimary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        ShellCloseIconButton(
            label = "Dismiss notification",
            onClick = onDismiss,
        )
    }
}

@Composable
private fun ShellCloseIconButton(
    label: String,
    onClick: () -> Unit,
) {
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
            .then(
                if (focused) Modifier.border(1.5.dp, palette.accent, CircleShape)
                else Modifier,
            )
            .hoverable(interactionSource)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = label }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(
                pressedScale = 0.92f,
                liteGpuMode = palette.liteGpuMode,
                onClick = onClick,
            ),
    ) {
        Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = null,
            tint = if (hovered) palette.textPrimary else palette.textSecondary,
            modifier = Modifier.size(15.dp),
        )
    }
}
