/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.ui.DesktopQrCode
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable

private val QrFrameShape = RoundedCornerShape(12.dp)
private val QrChipShape = RoundedCornerShape(10.dp)

@Composable
internal fun PhoneQrSection(
    expanded: Boolean,
    starting: Boolean,
    authState: DesktopAuthState,
    inviteUri: String?,
    errorMessage: String?,
    copied: Boolean,
    onToggleExpand: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
    onCopyUri: (String) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val headerInteraction = remember { MutableInteractionSource() }
    val headerHovered by headerInteraction.collectIsHoveredAsState()
    val headerFocused by headerInteraction.collectIsFocusedAsState()
    val showHeaderFocus = isKeyboardFocusVisible(headerFocused)
    var showConnectionDetails by remember { mutableStateOf(false) }

    val passQrState = authState as? DesktopAuthState.AwaitingPassQr
    val activeUri = passQrState?.inviteUri?.takeIf { it.isNotBlank() } ?: inviteUri
    val startingLabel = if (strings.isRussian) {
        "\u041F\u043E\u0434\u0433\u043E\u0442\u043E\u0432\u043A\u0430 \u043F\u043E\u0434\u043A\u043B\u044E\u0447\u0435\u043D\u0438\u044F..."
    } else {
        "Preparing phone pairing..."
    }
    val scanTitle = if (strings.isRussian) {
        "\u041E\u0442\u0441\u043A\u0430\u043D\u0438\u0440\u0443\u0439\u0442\u0435 \u0432 Revera \u043D\u0430 \u0442\u0435\u043B\u0435\u0444\u043E\u043D\u0435"
    } else {
        "Scan in Revera on your phone"
    }
    val wifiNote = if (strings.isRussian) {
        "\u041E\u0431\u0430 \u0443\u0441\u0442\u0440\u043E\u0439\u0441\u0442\u0432\u0430 \u0434\u043E\u043B\u0436\u043D\u044B \u0431\u044B\u0442\u044C \u0432 \u043E\u0434\u043D\u043E\u0439 \u0441\u0435\u0442\u0438 Wi-Fi."
    } else {
        "Keep both devices on the same Wi-Fi network while pairing."
    }
    val detailsToggleLabel = if (strings.isRussian) {
        "\u0414\u0435\u0442\u0430\u043B\u0438 \u043F\u043E\u0434\u043A\u043B\u044E\u0447\u0435\u043D\u0438\u044F"
    } else {
        "Connection details"
    }
    val copyLinkLabel = if (copied) {
        if (strings.isRussian) "\u0421\u043A\u043E\u043F\u0438\u0440\u043E\u0432\u0430\u043D\u043E" else "Copied"
    } else {
        strings.t("hero.copy_link")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(WelcomePanelShape)
            .background(palette.surface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(WelcomePanelShape)
                .background(if (headerHovered) palette.surfaceRaised else Color.Transparent)
                .then(
                    if (showHeaderFocus) Modifier.border(2.dp, palette.accent, WelcomePanelShape)
                    else Modifier,
                )
                .semantics {
                    contentDescription = strings.t("welcome.qr_btn")
                }
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(
                    interactionSource = headerInteraction,
                    indication = null,
                    role = Role.Button,
                    onClick = onToggleExpand,
                )
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = DesktopReveraIcons.QrCode,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(19.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = strings.t("welcome.qr_btn"),
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = strings.t("welcome.qr_sub"),
                    color = palette.textSecondary,
                    fontSize = 11.sp,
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
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when {
                    starting -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = palette.accent,
                            )
                            Text(
                                text = startingLabel,
                                color = palette.textSecondary,
                                fontSize = 12.sp,
                            )
                        }
                    }

                    !errorMessage.isNullOrBlank() -> {
                        Text(
                            text = errorMessage,
                            color = palette.destructive,
                            fontSize = 12.sp,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CompactActionChip(label = strings.t("common.retry"), icon = DesktopReveraIcons.Refresh, onClick = onRetry)
                            CompactActionChip(label = strings.t("common.cancel"), onClick = onCancel)
                        }
                    }

                    !activeUri.isNullOrBlank() -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(156.dp)
                                    .clip(QrFrameShape)
                                    .background(Color.White)
                                    .padding(10.dp),
                            ) {
                                DesktopQrCode(
                                    data = activeUri,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = scanTitle,
                                    color = palette.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = wifiNote,
                                    color = palette.textSecondary,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CompactActionChip(
                                        label = copyLinkLabel,
                                        icon = Icons.Rounded.ContentCopy,
                                        onClick = { onCopyUri(activeUri) },
                                    )
                                    CompactActionChip(
                                        label = strings.t("common.cancel"),
                                        onClick = onCancel,
                                    )
                                }
                            }
                        }

                        val detailsInteraction = remember { MutableInteractionSource() }
                        val detailsHovered by detailsInteraction.collectIsHoveredAsState()
                        var detailsFocused by remember { mutableStateOf(false) }
                        val showDetailsFocus = isKeyboardFocusVisible(detailsFocused)
                        Row(
                            modifier = Modifier
                                .clip(QrChipShape)
                                .background(if (detailsHovered) palette.surfaceRaised else Color.Transparent)
                                .then(if (showDetailsFocus) Modifier.border(2.dp, palette.accent, QrChipShape) else Modifier)
                                .hoverable(detailsInteraction)
                                .onFocusChanged { detailsFocused = it.isFocused }
                                .pointerHoverIcon(PointerIcon.Hand)
                                .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode) {
                                    showConnectionDetails = !showConnectionDetails
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = detailsToggleLabel,
                                color = palette.textSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Icon(
                                imageVector = if (showConnectionDetails) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                tint = palette.textSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                        }

                        if (showConnectionDetails) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(WelcomeCardShape)
                                    .background(palette.page)
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (passQrState != null && passQrState.hostAddress.isNotBlank()) {
                                    Text(
                                        text = "${passQrState.deviceName} (${passQrState.hostAddress})",
                                        color = palette.textMuted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                SelectionContainer {
                                    Text(
                                        text = activeUri,
                                        color = palette.textSecondary,
                                        fontSize = 11.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CompactActionChip(
    label: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    Row(
        modifier = Modifier
            .clip(QrChipShape)
            .background(if (hovered) palette.surfaceHover else palette.surfaceRaised)
            .then(if (showFocus) Modifier.border(2.dp, palette.accent, QrChipShape) else Modifier)
            .hoverable(interactionSource)
            .onFocusChanged { focused = it.isFocused }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.textPrimary,
                modifier = Modifier.size(14.dp),
            )
        }
        Text(
            text = label,
            color = palette.textPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
