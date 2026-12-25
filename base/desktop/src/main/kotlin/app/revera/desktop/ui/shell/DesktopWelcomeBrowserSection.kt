/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor

internal fun readDesktopClipboardText(): String = try {
    val clipboard = Toolkit.getDefaultToolkit().systemClipboard
    if (clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor)) {
        (clipboard.getData(DataFlavor.stringFlavor) as? String).orEmpty()
    } else {
        ""
    }
} catch (_: Exception) {
    ""
}

@Composable
internal fun WelcomeBrowserSignInSection(
    expanded: Boolean,
    cookieInput: String,
    helperUrl: String?,
    errorMessage: String?,
    connecting: Boolean,
    onToggleExpand: () -> Unit,
    onCookieInputChange: (String) -> Unit,
    onOpenSpotifyInBrowser: () -> Unit,
    onOpenLocalHelper: () -> Unit,
    onPasteAndConnect: () -> Unit,
    onConnectSession: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val headerInteraction = remember { MutableInteractionSource() }
    val headerHovered by headerInteraction.collectIsHoveredAsState()
    val headerFocused by headerInteraction.collectIsFocusedAsState()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(WelcomeCardShape)
            .background(palette.surface)
            .border(
                width = 1.dp,
                color = if (expanded) palette.accent.copy(alpha = 0.72f) else palette.border,
                shape = WelcomeCardShape,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (headerHovered) palette.surfaceRaised else Color.Transparent)
                .then(
                    if (headerFocused) Modifier.border(1.5.dp, palette.accent, WelcomeCardShape)
                    else Modifier,
                )
                .semantics { contentDescription = strings.t("welcome.browser_btn") }
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(
                    interactionSource = headerInteraction,
                    indication = null,
                    role = Role.Button,
                    onClick = onToggleExpand,
                )
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = DesktopReveraIcons.Browser,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = strings.t("welcome.browser_btn"),
                    color = palette.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = strings.t("welcome.browser_sub"),
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(20.dp),
            )
        }

        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp, top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = strings.t("welcome.browser_step1"),
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
                Text(
                    text = strings.t("welcome.browser_step2"),
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    WelcomeBrowserActionPill(
                        label = strings.t("welcome.browser_open"),
                        icon = DesktopReveraIcons.External,
                        primary = false,
                        enabled = true,
                        onClick = onOpenSpotifyInBrowser,
                    )
                    WelcomeBrowserActionPill(
                        label = strings.t("welcome.browser_open_helper"),
                        icon = DesktopReveraIcons.Browser,
                        primary = false,
                        enabled = true,
                        onClick = onOpenLocalHelper,
                    )
                }
                if (!helperUrl.isNullOrBlank()) {
                    Text(
                        text = strings.t("welcome.browser_helper_active"),
                        color = palette.accent,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(WelcomeButtonShape)
                        .background(palette.surfaceRaised)
                        .border(1.dp, palette.border, WelcomeButtonShape)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    if (cookieInput.isEmpty()) {
                        Text(
                            text = strings.t("welcome.browser_paste_hint"),
                            color = palette.textMuted,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = cookieInput,
                        onValueChange = onCookieInputChange,
                        singleLine = true,
                        enabled = !connecting,
                        textStyle = TextStyle(
                            fontFamily = LocalTextStyle.current.fontFamily,
                            color = palette.textPrimary,
                            fontSize = 12.sp,
                        ),
                        cursorBrush = SolidColor(palette.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage,
                        color = palette.destructive,
                        fontSize = 12.sp,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    WelcomeBrowserActionPill(
                        label = strings.t("welcome.browser_paste_connect"),
                        icon = Icons.Rounded.ContentPaste,
                        primary = cookieInput.isBlank(),
                        enabled = !connecting,
                        onClick = onPasteAndConnect,
                    )
                    if (cookieInput.isNotBlank()) {
                        WelcomeBrowserActionPill(
                            label = strings.t("welcome.browser_connect"),
                            icon = DesktopReveraIcons.Play,
                            primary = true,
                            enabled = !connecting,
                            onClick = onConnectSession,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomeBrowserActionPill(
    label: String,
    icon: ImageVector,
    primary: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg = when {
        primary -> if (hovered && enabled) palette.accent.copy(alpha = 0.88f) else palette.accent
        hovered && enabled -> palette.surfaceHover
        else -> palette.surfaceRaised
    }.let { if (enabled) it else it.copy(alpha = 0.50f) }
    val fg = if (primary) palette.onAccent else palette.textPrimary

    Row(
        modifier = Modifier
            .clip(WelcomeButtonShape)
            .background(bg)
            .border(1.dp, if (primary) Color.Transparent else palette.border, WelcomeButtonShape)
            .hoverable(interaction)
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .reveraPressable(pressedScale = 0.96f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
        Text(text = label, color = fg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun WelcomeRotatingHeadline(
    liteGpuMode: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val features = remember(strings) {
        listOf(
            strings.t("welcome.rotate_lyrics"),
            strings.t("welcome.rotate_sources"),
            strings.t("welcome.rotate_mix"),
            strings.t("welcome.rotate_offline"),
        )
    }
    var index by remember { mutableIntStateOf(0) }
    LaunchedEffect(liteGpuMode) {
        if (liteGpuMode) return@LaunchedEffect
        delay(1_500L)
        while (isActive) {
            delay(2_800L)
            index = (index + 1) % features.size
        }
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = strings.t("welcome.lead"),
            color = palette.textPrimary,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.4).sp,
        )
        AnimatedContent(
            targetState = index,
            transitionSpec = {
                if (liteGpuMode) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    (slideInVertically(tween(260, easing = FastOutSlowInEasing)) { it / 2 } + fadeIn(tween(220))) togetherWith
                        (slideOutVertically(tween(220, easing = FastOutSlowInEasing)) { -it / 2 } + fadeOut(tween(180)))
                }
            },
            label = "welcomeFeatureRotate",
        ) { current ->
            Text(
                text = features[current],
                color = palette.textSecondary,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                maxLines = 1,
            )
        }
    }
}
