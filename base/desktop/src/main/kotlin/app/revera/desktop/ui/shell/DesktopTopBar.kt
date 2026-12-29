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
import androidx.compose.material.icons.rounded.Check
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
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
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
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val AccountMenuShape = RoundedCornerShape(12.dp)
private val AccountMenuBorderColor = Color.White.copy(alpha = 0.10f)
private val AccountMenuDividerColor = Color.White.copy(alpha = 0.07f)

@Composable
fun DesktopTopBar(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenAccountSwitcher: () -> Unit,
    modifier: Modifier = Modifier,
    onToggleSnowfall: (() -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val canGoBack by navigator.canGoBack.collectAsState()
    val canGoForward by navigator.canGoForward.collectAsState()
    val activePanel by navigator.rightPanel.collectAsState()
    val currentRoute by navigator.currentRoute.collectAsState()
    val searchFocusSignal by navigator.searchFocusSignal.collectAsState()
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
    val toggleSnowfall: () -> Unit = {
        if (onToggleSnowfall != null) {
            onToggleSnowfall()
        } else {
            scope.launch {
                try {
                    services.settings.update { it.copy(snowfallEnabled = !it.snowfallEnabled) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    services.logger.warn("DesktopTopBar", "Failed to toggle snowfall: ${e.message}", e)
                }
            }
        }
    }

    val barHeight = if (palette.isImmersive) 52.dp else 56.dp
    val horizontalPad = if (palette.isImmersive) 12.dp else 14.dp
    val snowfallLabel = if (strings.isRussian) "\u0421\u043D\u0435\u0433\u043E\u043F\u0430\u0434" else "Snowfall"
    val debugLabel = if (strings.isRussian) "\u041E\u0442\u043B\u0430\u0434\u0447\u0438\u043A" else "Debug Inspector"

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
            Spacer(Modifier.width(2.dp))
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

        Row(
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            TopBarSearchInput(
                query = draftQuery,
                focused = searchFocused,
                focusSignal = searchFocusSignal,
                onFocusedChange = { searchFocused = it },
                onQueryChange = onQueryChange,
                onSubmit = submitSearch,
                onClear = { navigator.updateSearchQuery("") },
                classicPill = !palette.isImmersive,
                onBrowseClick = { navigator.navigate(DesktopRoute.Search("")) },
                modifier = Modifier
                    .weight(1f, fill = false)
                    .widthIn(min = 180.dp, max = 440.dp),
            )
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
        if (settings.debugModeEnabled) {
            TopBarActionButton(
                tooltip = debugLabel,
                icon = Icons.Rounded.BugReport,
                active = activePanel == DesktopRightPanel.DEBUG,
                onClick = { navigator.toggleRightPanel(DesktopRightPanel.DEBUG) },
            )
        }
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
                tooltip = "${summary.title} \u00B7 ${summary.subtitle}",
                avatarBitmap = avatarBitmap,
                initial = summary.initial,
                statusColor = summary.statusColor,
                onClick = { accountMenuOpen = true },
            )
            DropdownMenu(
                expanded = accountMenuOpen,
                onDismissRequest = { accountMenuOpen = false },
                containerColor = palette.surfaceRaised,
                shape = AccountMenuShape,
                border = BorderStroke(1.dp, AccountMenuBorderColor),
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
                HorizontalDivider(color = AccountMenuDividerColor, thickness = 0.5.dp, modifier = Modifier.padding(vertical = 4.dp))
                if (profileUri != null) {
                    DropdownMenuItem(
                        text = { Text(strings.t("topbar.menu_profile"), fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Rounded.Person, null, modifier = Modifier.size(17.dp)) },
                        colors = menuItemColors,
                        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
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
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                    onClick = {
                        accountMenuOpen = false
                        navigator.navigate(DesktopRoute.Recap)
                    },
                )
                DropdownMenuItem(
                    text = { Text(snowfallLabel, fontSize = 13.sp) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.AcUnit,
                            contentDescription = null,
                            tint = if (settings.snowfallEnabled) palette.accent else palette.textSecondary,
                            modifier = Modifier.size(17.dp),
                        )
                    },
                    trailingIcon = if (settings.snowfallEnabled) {
                        {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = palette.accent,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    } else {
                        null
                    },
                    colors = menuItemColors,
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                    onClick = {
                        accountMenuOpen = false
                        toggleSnowfall()
                    },
                )
                DropdownMenuItem(
                    text = { Text(strings.t("topbar.settings"), fontSize = 13.sp) },
                    leadingIcon = { Icon(DesktopReveraIcons.Settings, null, modifier = Modifier.size(17.dp)) },
                    colors = menuItemColors,
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                    onClick = {
                        accountMenuOpen = false
                        navigator.navigate(DesktopRoute.Settings)
                    },
                )
                HorizontalDivider(color = AccountMenuDividerColor, thickness = 0.5.dp, modifier = Modifier.padding(vertical = 4.dp))
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (connected != null) strings.t("nav.account_switch") else strings.t("nav.account_signin"),
                            fontSize = 13.sp,
                        )
                    },
                    leadingIcon = { Icon(Icons.Rounded.SwapHoriz, null, modifier = Modifier.size(17.dp)) },
                    colors = menuItemColors,
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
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
                        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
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
