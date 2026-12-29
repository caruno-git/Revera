/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalDesktopTextInputFocus
import app.revera.desktop.ui.pages.DesktopPageContent
import app.revera.desktop.ui.player.DesktopImmersivePlayer
import app.revera.desktop.ui.player.DesktopPlayerBar
import app.revera.desktop.ui.player.DesktopRightPanelContent
import app.revera.desktop.ui.shell.DesktopAppShell

/** Complete Compose root for Revera Desktop, shared by [main] and headless UI verification tests. */
@Composable
fun ReveraDesktopRoot(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    showWelcome: Boolean,
    onDismissWelcome: () -> Unit,
    onOpenWelcome: () -> Unit,
) {
    val currentRoute by navigator.currentRoute.collectAsState()

    CompositionLocalProvider(LocalDesktopTextInputFocus provides navigator::setTextInputFocused) {
        DesktopAppShell(
            services = services,
            navigator = navigator,
            showWelcome = showWelcome,
            onDismissWelcome = onDismissWelcome,
            onOpenWelcome = onOpenWelcome,
            centerContent = {
                DesktopPageContent(currentRoute, services, navigator, onOpenWelcome, Modifier.fillMaxSize())
            },
            rightPanelContent = { panel ->
                DesktopRightPanelContent(panel, services, navigator, Modifier.fillMaxSize())
            },
            playerBarContent = {
                DesktopPlayerBar(services = services, navigator = navigator)
            },
            immersiveOverlayContent = {
                DesktopImmersivePlayer(services, navigator, Modifier.fillMaxSize())
            },
        )
    }
}
