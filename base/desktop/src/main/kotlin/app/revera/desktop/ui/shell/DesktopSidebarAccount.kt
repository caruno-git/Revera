/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork

private val FooterHairlineColor = Color.White.copy(alpha = 0.07f)
private val AvatarBorderColor = Color.White.copy(alpha = 0.10f)

internal data class AccountSummaryUi(
    val title: String,
    val subtitle: String,
    val avatarUrl: String?,
    val initial: String?,
    val statusColor: Color,
)

@Composable
internal fun SidebarAccountFooter(
    authState: DesktopAuthState,
    accountMode: DesktopAccountMode,
    onboardingCompleted: Boolean,
    settingsSelected: Boolean,
    collapsed: Boolean,
    services: DesktopAppServices,
    onAccountClick: () -> Unit,
    onSettingsClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val summary = remember(authState, accountMode, onboardingCompleted, palette, strings) {
        resolveAccountSummary(authState, accountMode, onboardingCompleted, palette, strings)
    }
    val accountA11y = "${summary.title}, ${summary.subtitle}, ${strings.t("nav.account_switch")}"
    val avatarBitmap = rememberDesktopArtwork(coverUrl = summary.avatarUrl, services = services)

    if (collapsed) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(FooterHairlineColor),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SidebarSettingsGearButton(selected = settingsSelected, onClick = onSettingsClick)
                val interaction = remember { MutableInteractionSource() }
                val hovered by interaction.collectIsHoveredAsState()
                var focused by remember { mutableStateOf(false) }
                val showFocus = isKeyboardFocusVisible(focused)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(SidebarItemShape)
                        .background(if (hovered) palette.surfaceHover else Color.Transparent)
                        .then(if (showFocus) Modifier.border(2.dp, palette.accent, SidebarItemShape) else Modifier)
                        .hoverable(interaction)
                        .onFocusChanged { focused = it.isFocused }
                        .semantics { contentDescription = accountA11y }
                        .pointerHoverIcon(PointerIcon.Hand)
                        .reveraPressable(pressedScale = 0.94f, liteGpuMode = palette.liteGpuMode, onClick = onAccountClick),
                ) { AccountAvatarBadge(avatarBitmap, summary.initial, summary.statusColor, sizeDp = 28) }
            }
        }
        return
    }

    val profileInteraction = remember { MutableInteractionSource() }
    val profileHovered by profileInteraction.collectIsHoveredAsState()
    var profileFocused by remember { mutableStateOf(false) }
    val showProfileFocus = isKeyboardFocusVisible(profileFocused)
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(FooterHairlineColor),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .clip(SidebarItemShape)
                    .background(if (profileHovered) palette.surfaceHover else Color.Transparent)
                    .then(if (showProfileFocus) Modifier.border(2.dp, palette.accent, SidebarItemShape) else Modifier)
                    .hoverable(profileInteraction)
                    .onFocusChanged { profileFocused = it.isFocused }
                    .semantics { contentDescription = accountA11y }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode, onClick = onAccountClick)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AccountAvatarBadge(avatarBitmap, summary.initial, summary.statusColor, sizeDp = 28)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = summary.title,
                        color = palette.textPrimary,
                        fontSize = 12.sp,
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
            }
            SidebarSettingsGearButton(selected = settingsSelected, onClick = onSettingsClick)
        }
    }
}

@Composable
private fun SidebarSettingsGearButton(selected: Boolean, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val settingsLabel = LocalReveraStrings.current.t("nav.settings")
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)
    val animDuration = if (palette.liteGpuMode) 0 else 140
    val bg by animateColorAsState(
        targetValue = when {
            selected && hovered -> palette.surfaceHover
            selected -> palette.surfaceRaised
            hovered -> palette.surfaceHover.copy(alpha = 0.72f)
            else -> Color.Transparent
        },
        animationSpec = tween(animDuration, easing = ReveraEaseOut),
        label = "settingsGearBg",
    )
    val tint by animateColorAsState(
        targetValue = if (selected) palette.accent else if (hovered) palette.textPrimary else palette.textSecondary,
        animationSpec = tween(animDuration, easing = ReveraEaseOut),
        label = "settingsGearTint",
    )
    val borderMod = if (showFocus) {
        Modifier.border(2.dp, palette.accent, SidebarIconButtonShape)
    } else {
        Modifier
    }
    TopBarTooltip(text = settingsLabel) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(SidebarIconButtonShape)
                .background(bg)
                .then(borderMod)
                .hoverable(interaction)
                .onFocusChanged { focused = it.isFocused }
                .semantics {
                    contentDescription = settingsLabel
                    this.selected = selected
                }
                .pointerHoverIcon(PointerIcon.Hand)
                .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
        ) {
            Icon(DesktopReveraIcons.Settings, null, tint = tint, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
internal fun AccountAvatarBadge(bitmap: ImageBitmap?, initial: String?, accentColor: Color, sizeDp: Int) {
    val palette = LocalReveraPalette.current
    val useNeutralFallback = accentColor == palette.accent || accentColor == palette.surfaceHover || accentColor == palette.surfaceRaised
    val bgColor = if (bitmap != null || useNeutralFallback) palette.surfaceRaised else accentColor
    val contentColor = if (useNeutralFallback) palette.textPrimary else readableInkOn(accentColor)
    val borderModifier = if (bitmap == null && useNeutralFallback) Modifier.border(1.dp, AvatarBorderColor, CircleShape) else Modifier
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(sizeDp.dp).clip(CircleShape).background(bgColor).then(borderModifier),
    ) {
        when {
            bitmap != null -> Image(bitmap, null, contentScale = ContentScale.Crop, filterQuality = FilterQuality.Medium, modifier = Modifier.fillMaxSize())
            !initial.isNullOrBlank() -> Text(initial, color = contentColor, fontSize = (sizeDp * 0.44f).sp, fontWeight = FontWeight.Bold)
            else -> Icon(DesktopReveraIcons.Artists, null, tint = contentColor, modifier = Modifier.size((sizeDp * 0.56f).dp))
        }
    }
}

internal fun resolveAccountSummary(
    authState: DesktopAuthState,
    accountMode: DesktopAccountMode,
    onboardingCompleted: Boolean,
    palette: DesktopUiPalette,
    strings: ReveraStrings,
): AccountSummaryUi = when (authState) {
    is DesktopAuthState.Connected -> {
        val provider = providerLabel(authState.mode, strings)
        val title = authState.accountName.ifBlank { provider }
        AccountSummaryUi(title, provider, authState.avatarUrl, title.trim().firstOrNull()?.uppercaseChar()?.toString(), palette.surfaceRaised)
    }
    is DesktopAuthState.LaunchingBrowser -> AccountSummaryUi(strings.t("nav.account_signing_in"), authState.browserName.ifBlank { providerLabel(authState.mode, strings) }, null, null, palette.warning)
    is DesktopAuthState.AwaitingLogin -> AccountSummaryUi(strings.t("nav.account_awaiting"), providerLabel(authState.mode, strings), null, null, palette.warning)
    is DesktopAuthState.AwaitingPassQr -> AccountSummaryUi(strings.t("nav.account_qr_title"), strings.t("nav.account_qr_sub"), null, "Q", palette.warning)
    is DesktopAuthState.AwaitingSpotifyTvPair -> AccountSummaryUi("Spotify TV", authState.userCode, null, "T", palette.warning)
    is DesktopAuthState.AwaitingSpotifyDesktopAuth -> AccountSummaryUi("Spotify Desktop", strings.t("nav.account_signing_in"), null, "S", palette.warning)
    is DesktopAuthState.Error -> AccountSummaryUi(strings.t("nav.account_issue"), strings.t("nav.account_switch"), null, "!", palette.destructive)
    DesktopAuthState.SignedOut -> if (accountMode == DesktopAccountMode.NONE && onboardingCompleted) {
        AccountSummaryUi(strings.t("nav.account_local"), strings.t("nav.account_switch"), null, "L", palette.surfaceRaised)
    } else {
        AccountSummaryUi(strings.t("nav.account_signin"), strings.t("nav.account_signin_sub"), null, null, palette.surfaceRaised)
    }
}

internal fun providerLabel(mode: DesktopAccountMode, strings: ReveraStrings? = null): String = when (mode) {
    DesktopAccountMode.SPOTIFY -> "Spotify"
    DesktopAccountMode.YTMUSIC -> "YouTube Music"
    DesktopAccountMode.NONE -> strings?.t("nav.account_local") ?: "Local & Extensions"
}

@Composable
internal fun SidebarNavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    collapsed: Boolean,
    primary: Boolean,
    onClick: () -> Unit,
    showUnreadDot: Boolean = false,
    accessibilityLabel: String = label,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    val bgColor by animateColorAsState(
        targetValue = when {
            selected && hovered -> palette.surfaceHover
            selected -> palette.surfaceRaised
            hovered -> if (palette.isImmersive) Color.White.copy(alpha = 0.08f) else palette.surfaceHover.copy(alpha = 0.72f)
            else -> Color.Transparent
        },
        animationSpec = tween(if (palette.liteGpuMode) 0 else 140, easing = ReveraEaseOut),
        label = "sidebarNavBg",
    )
    val iconTint = when {
        selected -> palette.accent
        hovered -> palette.textPrimary
        primary -> palette.textPrimary.copy(alpha = 0.86f)
        else -> palette.textSecondary
    }
    val textColor = when {
        selected || hovered -> palette.textPrimary
        primary -> palette.textPrimary.copy(alpha = 0.90f)
        else -> palette.textSecondary
    }
    val rowHeight = if (primary) 40.dp else 36.dp
    val borderMod = if (showFocus) {
        Modifier.border(2.dp, palette.accent, SidebarItemShape)
    } else {
        Modifier
    }

    val rowContent: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(rowHeight)
                .clip(SidebarItemShape)
                .background(bgColor)
                .then(borderMod)
                .hoverable(interactionSource)
                .onFocusChanged { focused = it.isFocused }
                .semantics {
                    contentDescription = accessibilityLabel
                    this.selected = selected
                }
                .pointerHoverIcon(PointerIcon.Hand)
                .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
        ) {
            if (collapsed) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = iconTint, modifier = Modifier.size(if (primary) 20.dp else 18.dp))
                    if (showUnreadDot) {
                        Box(
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 7.dp, end = 12.dp)
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(palette.accent),
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(icon, null, tint = iconTint, modifier = Modifier.size(if (primary) 19.dp else 17.dp))
                    Text(
                        text = label,
                        color = textColor,
                        fontSize = if (primary) 14.sp else 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (showUnreadDot) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(palette.accent))
                    }
                }
            }
        }
    }

    if (collapsed) {
        TopBarTooltip(text = label, content = rowContent)
    } else {
        rowContent()
    }
}
