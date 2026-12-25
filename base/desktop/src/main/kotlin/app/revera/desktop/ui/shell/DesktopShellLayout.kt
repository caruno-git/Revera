/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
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
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.delay

private val PanelShape = RoundedCornerShape(10.dp)
private val ImmersivePlayerBarShape = RoundedCornerShape(14.dp)
private val RightPanelWidth = 360.dp
private val PlayerBarHeight = 88.dp
private val ToastShape = RoundedCornerShape(12.dp)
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

        // Preserve last active panel so animated collapse keeps rendering content while exiting.
        var lastVisiblePanel by remember { mutableStateOf(DesktopRightPanel.QUEUE) }
        if (rightPanel != DesktopRightPanel.NONE) {
            lastVisiblePanel = rightPanel
        }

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
                    trackKey = currentTrack?.uri,
                    liteGpuMode = palette.liteGpuMode,
                    continuous = false,
                    blurRadius = 72.dp,
                    scrimAlpha = 0.72f,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 8.dp, top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .clip(PanelShape)
                            .background(sidebarCardFill(palette))
                            .then(panelRimModifier(palette)),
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
                            .clip(PanelShape)
                            .background(centerCardFill(palette))
                            .then(panelRimModifier(palette)),
                    ) {
                        DesktopTopBar(
                            services = services,
                            navigator = navigator,
                            onOpenAccountSwitcher = onOpenWelcome,
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        ) {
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

            val bannerText = statusBanner
            if (bannerText != null) {
                StatusToastBanner(
                    message = bannerText,
                    onDismiss = { navigator.clearStatus() },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 20.dp, bottom = PlayerBarHeight + 16.dp),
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
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(160)),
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

private fun sidebarCardFill(palette: DesktopUiPalette): Color = when {
    palette.isImmersive -> palette.sidebar.copy(alpha = 0.84f)
    palette.hasWallpaper -> palette.sidebar.copy(alpha = 0.78f)
    else -> palette.sidebar
}

private fun centerCardFill(palette: DesktopUiPalette): Color = when {
    palette.hasWallpaper -> palette.pageFill
    palette.isImmersive -> palette.page.copy(alpha = 0.74f)
    else -> palette.page
}

private fun rightDrawerFill(palette: DesktopUiPalette): Color = when {
    palette.isImmersive -> palette.glassFill
    palette.hasWallpaper -> palette.sidebar.copy(alpha = 0.82f)
    else -> palette.sidebar
}

private fun panelRimModifier(palette: DesktopUiPalette): Modifier = when {
    palette.isImmersive -> Modifier.border(1.dp, palette.glassEdge, PanelShape)
    palette.isAmoled -> Modifier.border(1.dp, Color.White.copy(alpha = 0.06f), PanelShape)
    else -> Modifier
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
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .height(PlayerBarHeight)
                .clip(ImmersivePlayerBarShape)
                .background(palette.glassFill)
                .border(1.dp, palette.glassEdge, ImmersivePlayerBarShape),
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
        enter = expandHorizontally(animationSpec = tween(180), expandFrom = Alignment.End) + fadeIn(tween(150)),
        exit = shrinkHorizontally(animationSpec = tween(160), shrinkTowards = Alignment.End) + fadeOut(tween(120)),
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
            .clip(PanelShape)
            .background(rightDrawerFill(palette))
            .then(panelRimModifier(palette)),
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
    Row(
        modifier = modifier
            .widthIn(min = 200.dp, max = 420.dp)
            .clip(ToastShape)
            .background(if (palette.isImmersive) palette.glassFill else palette.surfaceRaised)
            .border(1.dp, palette.glassEdge, ToastShape)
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
    val focused by interactionSource.collectIsFocusedAsState()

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
            .semantics { contentDescription = label }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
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
