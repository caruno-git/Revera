/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.look.LocalDesktopOverlayInsets

@Composable
fun DesktopPageContent(
    route: DesktopRoute,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenWelcome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val overlayInsets = LocalDesktopOverlayInsets.current
    val clearedModifier = modifier.padding(overlayInsets)
    when (route) {
        DesktopRoute.Home -> DesktopHomePage(
            services = services,
            navigator = navigator,
            onOpenWelcome = onOpenWelcome,
            modifier = modifier,
        )

        is DesktopRoute.Search -> DesktopSearchPage(
            route = route,
            services = services,
            navigator = navigator,
            modifier = clearedModifier,
        )

        is DesktopRoute.Library -> DesktopLibraryPage(
            route = route,
            services = services,
            navigator = navigator,
            onOpenWelcome = onOpenWelcome,
            modifier = clearedModifier,
        )

        DesktopRoute.WhatsNew -> DesktopWhatsNewPage(
            services = services,
            navigator = navigator,
            onOpenWelcome = onOpenWelcome,
            modifier = clearedModifier,
        )

        DesktopRoute.LiveRadio -> DesktopLiveRadioPage(
            services = services,
            navigator = navigator,
            modifier = clearedModifier,
        )

        DesktopRoute.Recents -> DesktopRecentsPage(
            services = services,
            navigator = navigator,
            modifier = clearedModifier,
        )

        DesktopRoute.Recap -> DesktopRecapPage(
            services = services,
            navigator = navigator,
            modifier = clearedModifier,
        )

        DesktopRoute.LocalFiles -> DesktopLocalFilesPage(
            services = services,
            navigator = navigator,
            modifier = clearedModifier,
        )

        DesktopRoute.Downloads -> DesktopDownloadsPage(
            services = services,
            navigator = navigator,
            modifier = clearedModifier,
        )

        DesktopRoute.Extensions -> DesktopExtensionsPage(
            services = services,
            navigator = navigator,
            modifier = clearedModifier,
        )

        DesktopRoute.Settings -> DesktopSettingsPage(
            services = services,
            navigator = navigator,
            onOpenWelcome = onOpenWelcome,
            modifier = modifier,
        )

        is DesktopRoute.Category -> DesktopCategoryPage(
            route = route,
            services = services,
            navigator = navigator,
            modifier = clearedModifier,
        )

        is DesktopRoute.ContextDetail -> DesktopContextDetailPage(
            route = route,
            services = services,
            navigator = navigator,
            modifier = modifier,
        )

        is DesktopRoute.ArtistDiscography -> DesktopArtistDiscographyPage(
            route = route,
            services = services,
            navigator = navigator,
            modifier = modifier,
        )
    }
}
