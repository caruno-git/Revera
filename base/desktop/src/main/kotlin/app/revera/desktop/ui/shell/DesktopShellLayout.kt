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
import app.revera.desktop.ui.look.DesktopWallpaperLayer
import app.revera.desktop.ui.look.LocalDesktopBackdrop
import app.revera.desktop.ui.look.LocalDesktopOverlayInsets
import app.revera.desktop.ui.look.ReveraPageTransition
import app.revera.desktop.ui.look.desktopBackdropSource
import app.revera.desktop.ui.look.rememberDesktopLayerBackdrop
import app.revera.desktop.ui.look.reveraLiquidGlass
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.delay

private val FloatingTopBarShape = RoundedCornerShape(999.dp)
private val FloatingPlayerShape = RoundedCornerShape(26.dp)
private val RightPanelWidth = 356.dp
private val ClassicPlayerBarHeight = 84.dp
private val FloatingPlayerBarHeight = 76.dp
private val ToastShape = RoundedCornerShape(12.dp)
private val ImmersiveOverlayInsets = PaddingValues(top = 68.dp, bottom = 104.dp)
private val ZeroOverlayInsets = PaddingValues(0.dp)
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

        val pageBackdrop = rememberDesktopLayerBackdrop()
        val overlayInsets = if (palette.isImmersive) ImmersiveOverlayInsets else ZeroOverlayInsets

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
            }

            Column(modifier = Modifier.fillMaxSize()) {
                Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .background(if (palette.hasWallpaper) palette.sidebar.copy(alpha = 0.84f) else palette.sidebar),
                    ) {
                        DesktopSidebar(
                            services = services,
                            navigator = navigator,
                            onOpenAccountSwitcher = onOpenWelcome,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(palette.separator),
                    )

                    if (palette.isImmersive) {
                        // Full-bleed scrolling page canvas recorded once; strictly 2 floating chrome capsules refract it.
                        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            CompositionLocalProvider(LocalDesktopOverlayInsets provides overlayInsets) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .desktopBackdropSource(
                                            backdrop = pageBackdrop,
                                            clearColor = palette.page,
                                        ),
                                ) {
                                    ReveraPageTransition(
                                        targetState = currentRoute,
                                        modifier = Modifier.fillMaxSize(),
                                        liteGpuMode = palette.liteGpuMode,
                                    ) { _ ->
                                        centerContent()
                                    }
                                }
                            }

                            CompositionLocalProvider(LocalDesktopBackdrop provides pageBackdrop) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .fillMaxWidth()
                                        .padding(start = 16.dp, end = 16.dp, top = 12.dp)
                                        .reveraLiquidGlass(
                                            shape = FloatingTopBarShape,
                                            tint = palette.glassFill,
                                            elevated = true,
                                            refraction = true,
                                            rim = true,
                                            liteGpuMode = palette.liteGpuMode,
                                        ),
                                ) {
                                    DesktopTopBar(
                                        services = services,
                                        navigator = navigator,
                                        onOpenAccountSwitcher = onOpenWelcome,
                                    )
                                }

                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .padding(start = 16.dp, end = 16.dp, bottom = 14.dp)
                                        .height(FloatingPlayerBarHeight)
                                        .reveraLiquidGlass(
                                            shape = FloatingPlayerShape,
                                            tint = palette.glassFill,
                                            elevated = true,
                                            refraction = true,
                                            rim = true,
                                            liteGpuMode = palette.liteGpuMode,
                                        ),
                                ) {
                                    playerBarContent()
                                }
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .background(palette.pageFill),
                        ) {
                            DesktopTopBar(
                                services = services,
                                navigator = navigator,
                                onOpenAccountSwitcher = onOpenWelcome,
                            )
                            CompositionLocalProvider(LocalDesktopOverlayInsets provides ZeroOverlayInsets) {
                                ReveraPageTransition(
                                    targetState = currentRoute,
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                    liteGpuMode = palette.liteGpuMode,
                                ) { _ ->
                                    centerContent()
                                }
                            }
                        }
                    }

                    RightPanelContainer(
                        visible = rightPanel != DesktopRightPanel.NONE,
                        panel = lastVisiblePanel,
                        palette = palette,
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

            DesktopGlobalDialogs(
                services = services,
                navigator = navigator,
            )

            val toastBottomOffset = if (palette.isImmersive) FloatingPlayerBarHeight + 28.dp else ClassicPlayerBarHeight + 16.dp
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
                    .padding(end = 20.dp, bottom = toastBottomOffset),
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
private fun RightPanelContainer(
    visible: Boolean,
    panel: DesktopRightPanel,
    palette: DesktopUiPalette,
    content: @Composable (DesktopRightPanel) -> Unit,
) {
    if (palette.liteGpuMode) {
        if (visible) {
            RightPanelRail(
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
        RightPanelRail(
            panel = panel,
            palette = palette,
            content = content,
        )
    }
}

@Composable
private fun RightPanelRail(
    panel: DesktopRightPanel,
    palette: DesktopUiPalette,
    content: @Composable (DesktopRightPanel) -> Unit,
) {
    Row(modifier = Modifier.fillMaxHeight()) {
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(palette.separator),
        )
        Box(
            modifier = Modifier
                .width(RightPanelWidth)
                .fillMaxHeight()
                .background(if (palette.hasWallpaper) palette.playerBar.copy(alpha = 0.88f) else palette.playerBar),
        ) {
            content(panel)
        }
    }
}

@Composable
private fun StatusToastBanner(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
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
        Box(
            modifier = Modifier
                .size(6.dp)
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
