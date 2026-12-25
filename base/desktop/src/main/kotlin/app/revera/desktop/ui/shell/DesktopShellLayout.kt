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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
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
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.delay

private val RightPanelWidth = 360.dp
private val PlayerBarHeight = 88.dp
private val ToastShape = RoundedCornerShape(10.dp)
private val CloseButtonShape = RoundedCornerShape(6.dp)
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

        // Remember the last active panel so animated collapse renders valid content while exiting.
        var lastVisiblePanel by remember { mutableStateOf(DesktopRightPanel.QUEUE) }
        if (rightPanel != DesktopRightPanel.NONE) {
            lastVisiblePanel = rightPanel
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.page),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    DesktopSidebar(
                        services = services,
                        navigator = navigator,
                        onOpenAccountSwitcher = onOpenWelcome,
                    )
                    VerticalDivider(thickness = 1.dp, color = palette.border)

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    ) {
                        DesktopTopBar(
                            services = services,
                            navigator = navigator,
                            onOpenAccountSwitcher = onOpenWelcome,
                        )
                        HorizontalDivider(thickness = 1.dp, color = palette.border)

                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .background(palette.page),
                            ) {
                                centerContent()
                            }

                            RightPanelContainer(
                                visible = rightPanel != DesktopRightPanel.NONE,
                                panel = lastVisiblePanel,
                                liteGpuMode = palette.liteGpuMode,
                                content = rightPanelContent,
                            )
                        }
                    }
                }

                HorizontalDivider(thickness = 1.dp, color = palette.border)

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(PlayerBarHeight)
                        .background(palette.playerBar),
                ) {
                    playerBarContent()
                }
            }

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

@Composable
private fun RightPanelContainer(
    visible: Boolean,
    panel: DesktopRightPanel,
    liteGpuMode: Boolean,
    content: @Composable (DesktopRightPanel) -> Unit,
) {
    if (liteGpuMode) {
        if (visible) {
            RightPanelFrame(
                panel = panel,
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
        RightPanelFrame(
            panel = panel,
            content = content,
        )
    }
}

@Composable
private fun RightPanelFrame(
    panel: DesktopRightPanel,
    content: @Composable (DesktopRightPanel) -> Unit,
) {
    val palette = LocalReveraPalette.current
    Row(modifier = Modifier.fillMaxHeight()) {
        VerticalDivider(thickness = 1.dp, color = palette.border)
        Box(
            modifier = Modifier
                .width(RightPanelWidth)
                .fillMaxHeight()
                .background(palette.sidebar),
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
            .clip(CloseButtonShape)
            .background(if (hovered) palette.surfaceHover else Color.Transparent)
            .then(
                if (focused) Modifier.border(1.5.dp, palette.accent, CloseButtonShape)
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
            modifier = Modifier.size(16.dp),
        )
    }
}
