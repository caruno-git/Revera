/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.LocalReveraPalette

private val DrawerGlassBaseDark = Color(0xB8111116)
private val DrawerSurfaceSeedDark = Color(0xFF14141B)
private val DrawerHoverOverlay = Color(0xA623232E)

internal fun resolveImmersiveDrawerTint(coverSeed: Color?): Color {
    val seed = coverSeed ?: Color(0xFF1A1A24)
    return lerp(DrawerGlassBaseDark, seed.copy(alpha = 0.78f), 0.10f)
}

@Composable
internal fun ProvideImmersiveGlassDrawerPalette(
    coverSeed: Color? = null,
    content: @Composable () -> Unit,
) {
    val base = LocalReveraPalette.current
    val glassPalette = remember(base, coverSeed) {
        // Keep dark RGB channels so inner panels calling surfaceRaised.copy(alpha = ...) stay smoked charcoal.
        val darkSeed = if (coverSeed != null) {
            lerp(DrawerSurfaceSeedDark, coverSeed.copy(alpha = 1f), 0.08f)
        } else {
            DrawerSurfaceSeedDark
        }
        base.copy(
            page = Color.Transparent,
            pageFill = Color.Transparent,
            sidebar = Color.Transparent,
            surface = darkSeed.copy(alpha = 0.24f),
            surfaceRaised = darkSeed.copy(alpha = 0.62f),
            surfaceHover = DrawerHoverOverlay,
            border = Color.White.copy(alpha = 0.08f),
            separator = Color.White.copy(alpha = 0.07f),
            glassFill = DrawerGlassBaseDark,
            glassEdge = Color.White.copy(alpha = 0.12f),
            textPrimary = Color.White,
            textSecondary = Color(0xFFD8DCE6),
            textMuted = Color(0xFFB4BAC8),
            isImmersive = true,
        )
    }
    CompositionLocalProvider(LocalReveraPalette provides glassPalette, content = content)
}

@Composable
fun DesktopRightPanelContent(
    panel: DesktopRightPanel,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val panelBody: @Composable () -> Unit = {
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

    if (palette.isImmersive) {
        ProvideImmersiveGlassDrawerPalette(content = panelBody)
    } else {
        panelBody()
    }
}
