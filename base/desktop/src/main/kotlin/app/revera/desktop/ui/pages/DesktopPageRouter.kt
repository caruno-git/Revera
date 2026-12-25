/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute

@Composable
fun DesktopPageContent(
    route: DesktopRoute,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenWelcome: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
            modifier = modifier,
        )

        is DesktopRoute.Library -> DesktopLibraryPage(
            route = route,
            services = services,
            navigator = navigator,
            onOpenWelcome = onOpenWelcome,
            modifier = modifier,
        )

        DesktopRoute.WhatsNew -> DesktopWhatsNewPage(
            services = services,
            navigator = navigator,
            onOpenWelcome = onOpenWelcome,
            modifier = modifier,
        )

        DesktopRoute.LiveRadio -> DesktopLiveRadioPage(
            services = services,
            navigator = navigator,
            modifier = modifier,
        )

        DesktopRoute.Recents -> DesktopRecentsPage(
            services = services,
            navigator = navigator,
            modifier = modifier,
        )

        DesktopRoute.Recap -> DesktopRecapPage(
            services = services,
            navigator = navigator,
            modifier = modifier,
        )

        DesktopRoute.LocalFiles -> DesktopLocalFilesPage(
            services = services,
            navigator = navigator,
            modifier = modifier,
        )

        DesktopRoute.Downloads -> DesktopDownloadsPage(
            services = services,
            navigator = navigator,
            modifier = modifier,
        )

        DesktopRoute.Extensions -> DesktopExtensionsPage(
            services = services,
            navigator = navigator,
            modifier = modifier,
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
            modifier = modifier,
        )

        is DesktopRoute.ContextDetail -> DesktopContextDetailPage(
            route = route,
            services = services,
            navigator = navigator,
            modifier = modifier,
        )
    }
}
