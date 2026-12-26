/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel

@Composable
fun DesktopRightPanelContent(
    panel: DesktopRightPanel,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    when (panel) {
        DesktopRightPanel.NOW_PLAYING -> DesktopNowPlayingPanel(
            services = services,
            navigator = navigator,
            modifier = modifier,
        )

        DesktopRightPanel.QUEUE -> DesktopQueuePanel(
            services = services,
            navigator = navigator,
            modifier = modifier,
        )

        DesktopRightPanel.LYRICS -> DesktopLyricsPanel(
            services = services,
            navigator = navigator,
            modifier = modifier,
        )

        DesktopRightPanel.DSP -> DesktopDspPanel(
            services = services,
            navigator = navigator,
            modifier = modifier,
        )

        DesktopRightPanel.STATS -> DesktopStatsPanel(
            services = services,
            navigator = navigator,
            modifier = modifier,
        )

        DesktopRightPanel.DEVICES -> DesktopDevicesPanel(
            services = services,
            navigator = navigator,
            modifier = modifier,
        )

        DesktopRightPanel.FRIENDS -> DesktopFriendsPanel(
            services = services,
            navigator = navigator,
            modifier = modifier,
        )

        DesktopRightPanel.DEBUG -> DesktopDebugPanel(
            services = services,
            navigator = navigator,
            modifier = modifier,
        )

        DesktopRightPanel.NONE -> Unit
    }
}
