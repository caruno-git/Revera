/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun DesktopTopBar(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenAccountSwitcher: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val strings = LocalReveraStrings.current
    val canGoBack by navigator.canGoBack.collectAsState()
    val canGoForward by navigator.canGoForward.collectAsState()
    val activePanel by navigator.rightPanel.collectAsState()
    val currentRoute by navigator.currentRoute.collectAsState()
    val settings by services.settings.settings.collectAsState()
    val searchState by services.library.searchState.collectAsState()
    val whatsNew by services.library.whatsNew.collectAsState()
    val authState by services.auth.state.collectAsState()
    val accountMode by services.auth.accountMode.collectAsState()

    var draftQuery by remember { mutableStateOf("") }
    var searchFocused by remember { mutableStateOf(false) }

    LaunchedEffect(currentRoute, searchState.query) {
        if (searchFocused) return@LaunchedEffect
        draftQuery = if (currentRoute is DesktopRoute.Search) searchState.query else ""
    }

    LaunchedEffect(draftQuery) {
        val trimmed = draftQuery.trim()
        if (trimmed.isEmpty() || !searchFocused) return@LaunchedEffect
        delay(240L)
        try {
            services.library.search(trimmed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.warn("DesktopTopBar", "Quick search failed: ${e.message}", e)
        }
    }

    val submitSearch: () -> Unit = {
        val trimmed = draftQuery.trim()
        navigator.navigate(DesktopRoute.Search(initialQuery = trimmed))
        if (trimmed.isNotEmpty()) {
            scope.launch {
                try {
                    services.library.search(trimmed)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    services.logger.warn("DesktopTopBar", "Search submit failed: ${e.message}", e)
                }
            }
        }
    }

    val onQueryChange: (String) -> Unit = { next ->
        draftQuery = next
        if (next.isNotBlank() && currentRoute !is DesktopRoute.Search) {
            navigator.navigate(DesktopRoute.Search(initialQuery = next))
        }
    }

    val barHeight = if (palette.isImmersive) 48.dp else 56.dp
    val horizontalPad = if (palette.isImmersive) 12.dp else 14.dp

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(barHeight)
            .background(Color.Transparent)
            .padding(horizontal = horizontalPad),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!palette.isImmersive) {
            TopBarBrandButton(onClick = { navigator.navigate(DesktopRoute.Home) })
            Spacer(Modifier.width(4.dp))
        }

        TopBarHistoryButton(
            icon = DesktopReveraIcons.Back,
            label = strings.t("topbar.back"),
            enabled = canGoBack,
            onClick = { navigator.back() },
        )
        TopBarHistoryButton(
            icon = DesktopReveraIcons.Forward,
            label = strings.t("topbar.forward"),
            enabled = canGoForward,
            onClick = { navigator.forward() },
        )

        if (!palette.isImmersive) {
            Row(
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                TopBarHomePillButton(
                    tooltip = strings.t("topbar.home"),
                    active = currentRoute is DesktopRoute.Home,
                    onClick = { navigator.navigate(DesktopRoute.Home) },
                )
                Spacer(Modifier.width(8.dp))
                TopBarSearchInput(
                    query = draftQuery,
                    focused = searchFocused,
                    onFocusedChange = { searchFocused = it },
                    onQueryChange = onQueryChange,
                    onSubmit = submitSearch,
                    onClear = { draftQuery = "" },
                    classicPill = true,
                    onBrowseClick = { navigator.navigate(DesktopRoute.Search("")) },
                    modifier = Modifier.widthIn(min = 240.dp, max = 460.dp).weight(1f, fill = false),
                )
            }
        } else {
            Box(
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                TopBarSearchInput(
                    query = draftQuery,
                    focused = searchFocused,
                    onFocusedChange = { searchFocused = it },
                    onQueryChange = onQueryChange,
                    onSubmit = submitSearch,
                    onClear = { draftQuery = "" },
                    classicPill = false,
                    onBrowseClick = null,
                    modifier = Modifier.fillMaxWidth().widthIn(min = 180.dp, max = 440.dp),
                )
            }
        }

        if (settings.showTopBarUpdates) {
            val whatsNewTooltip = if (whatsNew.unseenCount > 0) {
                strings.tf("topbar.whats_new_unread", whatsNew.unseenCount)
            } else {
                strings.t("topbar.whats_new")
            }
            TopBarActionButton(
                tooltip = whatsNewTooltip,
                icon = DesktopReveraIcons.WhatsNew,
                active = currentRoute is DesktopRoute.WhatsNew,
                showUnreadDot = whatsNew.unseenCount > 0,
                onClick = { navigator.navigate(DesktopRoute.WhatsNew) },
            )
        }
        if (settings.showTopBarFriends) {
            TopBarActionButton(
                tooltip = strings.t("topbar.friends"),
                icon = DesktopReveraIcons.Friends,
                active = activePanel == DesktopRightPanel.FRIENDS,
                onClick = { navigator.toggleRightPanel(DesktopRightPanel.FRIENDS) },
            )
        }
        if (!palette.isImmersive) {
            TopBarActionButton(
                tooltip = strings.t("topbar.settings"),
                icon = DesktopReveraIcons.Settings,
                active = currentRoute is DesktopRoute.Settings,
                onClick = { navigator.navigate(DesktopRoute.Settings) },
            )
            val summary = remember(authState, accountMode, settings.onboardingCompleted, palette, strings) {
                resolveAccountSummary(authState, accountMode, settings.onboardingCompleted, palette, strings)
            }
            val avatarBitmap = rememberDesktopArtwork(coverUrl = summary.avatarUrl, services = services)
            TopBarAccountAvatarButton(
                tooltip = "${summary.title} · ${summary.subtitle}",
                avatarBitmap = avatarBitmap,
                initial = summary.initial,
                statusColor = summary.statusColor,
                onClick = onOpenAccountSwitcher,
            )
        }
    }
}
