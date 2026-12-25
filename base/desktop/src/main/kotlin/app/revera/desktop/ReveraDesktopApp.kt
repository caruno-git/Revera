/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.pages.DesktopPageContent
import app.revera.desktop.ui.player.DesktopImmersivePlayer
import app.revera.desktop.ui.player.DesktopPlayerBar
import app.revera.desktop.ui.player.DesktopRightPanelContent
import app.revera.desktop.ui.shell.DesktopAppShell

/**
 * Complete Compose root for Revera Desktop, shared by [main] and headless UI verification tests.
 */
@Composable
fun ReveraDesktopRoot(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    showWelcome: Boolean,
    onDismissWelcome: () -> Unit,
    onOpenWelcome: () -> Unit,
) {
    val currentRoute by navigator.currentRoute.collectAsState()

    DesktopAppShell(
        services = services,
        navigator = navigator,
        showWelcome = showWelcome,
        onDismissWelcome = onDismissWelcome,
        onOpenWelcome = onOpenWelcome,
        centerContent = {
            DesktopPageContent(
                route = currentRoute,
                services = services,
                navigator = navigator,
                onOpenWelcome = onOpenWelcome,
                modifier = Modifier.fillMaxSize(),
            )
        },
        rightPanelContent = { panel ->
            DesktopRightPanelContent(
                panel = panel,
                services = services,
                navigator = navigator,
                modifier = Modifier.fillMaxSize(),
            )
        },
        playerBarContent = {
            DesktopPlayerBar(
                services = services,
                navigator = navigator,
            )
        },
        immersiveOverlayContent = {
            DesktopImmersivePlayer(
                services = services,
                navigator = navigator,
                modifier = Modifier.fillMaxSize(),
            )
        },
    )
}
