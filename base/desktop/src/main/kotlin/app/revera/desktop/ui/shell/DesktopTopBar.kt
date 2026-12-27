/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.snowLedge
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val AccountMenuShape = RoundedCornerShape(6.dp)

@Composable
fun DesktopTopBar(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenAccountSwitcher: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val canGoBack by navigator.canGoBack.collectAsState()
    val canGoForward by navigator.canGoForward.collectAsState()
    val activePanel by navigator.rightPanel.collectAsState()
    val currentRoute by navigator.currentRoute.collectAsState()
    val settings by services.settings.settings.collectAsState()
    val whatsNew by services.library.whatsNew.collectAsState()
    val authState by services.auth.state.collectAsState()
    val accountMode by services.auth.accountMode.collectAsState()

    val draftQuery by navigator.searchQuery.collectAsState()
    var searchFocused by remember { mutableStateOf(false) }

    val submitSearch: () -> Unit = {
        navigator.navigate(DesktopRoute.Search())
    }

    val onQueryChange: (String) -> Unit = { next -> navigator.updateSearchQuery(next) }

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
        TopBarBrandButton(onClick = { navigator.navigate(DesktopRoute.Home) })
        Spacer(Modifier.width(4.dp))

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
                onClear = { navigator.updateSearchQuery("") },
                classicPill = true,
                onBrowseClick = { navigator.navigate(DesktopRoute.Search("")) },
                modifier = Modifier
                    .widthIn(min = 240.dp, max = 460.dp)
                    .weight(1f, fill = false)
                    .snowLedge(id = "search_bar", maxHeight = 16.dp, overhang = 2.5.dp, seedScale = 0.62f),
            )
        }

        val scope = rememberCoroutineScope()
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
        if (settings.debugModeEnabled) {
            TopBarActionButton(
                tooltip = "Debug Inspector",
                icon = Icons.Rounded.BugReport,
                active = activePanel == DesktopRightPanel.DEBUG,
                onClick = { navigator.toggleRightPanel(DesktopRightPanel.DEBUG) },
            )
        }
        TopBarActionButton(
            tooltip = "Snowfall",
            icon = Icons.Rounded.AcUnit,
            active = settings.snowfallEnabled,
            onClick = {
                scope.launch {
                    services.settings.update { it.copy(snowfallEnabled = !it.snowfallEnabled) }
                }
            },
        )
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
        val connected = authState as? DesktopAuthState.Connected
        val profileUri = remember(connected) { connected?.resolvedUserUri() }
        var accountMenuOpen by remember { mutableStateOf(false) }
        val menuItemColors = MenuDefaults.itemColors(
            textColor = palette.textPrimary,
            leadingIconColor = palette.textSecondary,
        )
        Box {
            TopBarAccountAvatarButton(
                tooltip = "${summary.title} · ${summary.subtitle}",
                avatarBitmap = avatarBitmap,
                initial = summary.initial,
                statusColor = summary.statusColor,
                onClick = {
                    if (connected != null) {
                        accountMenuOpen = true
                    } else {
                        onOpenAccountSwitcher()
                    }
                },
            )
            DropdownMenu(
                expanded = accountMenuOpen,
                onDismissRequest = { accountMenuOpen = false },
                containerColor = palette.surfaceRaised,
                shape = AccountMenuShape,
                border = BorderStroke(1.dp, palette.border),
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                    Text(
                        text = summary.title,
                        color = palette.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = summary.subtitle,
                        color = palette.textSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 4.dp))
                if (profileUri != null) {
                    DropdownMenuItem(
                        text = { Text(strings.t("topbar.menu_profile"), fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Rounded.Person, null, modifier = Modifier.size(17.dp)) },
                        colors = menuItemColors,
                        onClick = {
                            accountMenuOpen = false
                            navigator.navigate(DesktopRoute.ContextDetail(profileUri, MediaKind.USER, summary.title))
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(strings.t("nav.recap"), fontSize = 13.sp) },
                    leadingIcon = { Icon(DesktopReveraIcons.Recap, null, modifier = Modifier.size(17.dp)) },
                    colors = menuItemColors,
                    onClick = {
                        accountMenuOpen = false
                        navigator.navigate(DesktopRoute.Recap)
                    },
                )
                DropdownMenuItem(
                    text = { Text(strings.t("topbar.settings"), fontSize = 13.sp) },
                    leadingIcon = { Icon(DesktopReveraIcons.Settings, null, modifier = Modifier.size(17.dp)) },
                    colors = menuItemColors,
                    onClick = {
                        accountMenuOpen = false
                        navigator.navigate(DesktopRoute.Settings)
                    },
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 4.dp))
                DropdownMenuItem(
                    text = { Text(strings.t("nav.account_switch"), fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Rounded.SwapHoriz, null, modifier = Modifier.size(17.dp)) },
                    colors = menuItemColors,
                    onClick = {
                        accountMenuOpen = false
                        onOpenAccountSwitcher()
                    },
                )
                if (connected != null && connected.mode != DesktopAccountMode.NONE) {
                    DropdownMenuItem(
                        text = { Text(strings.t("topbar.menu_sign_out"), fontSize = 13.sp, color = palette.destructive) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Logout, null, tint = palette.destructive, modifier = Modifier.size(17.dp)) },
                        colors = menuItemColors,
                        onClick = {
                            accountMenuOpen = false
                            scope.launch {
                                try {
                                    services.auth.signOut()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    services.logger.warn("DesktopTopBar", "Sign out failed: ${e.message}", e)
                                }
                                onOpenAccountSwitcher()
                            }
                        },
                    )
                }
            }
        }
    }
}
