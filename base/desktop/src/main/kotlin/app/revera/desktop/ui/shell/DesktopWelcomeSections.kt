/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.ui.DesktopQrCode
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraBrandLogo
import app.revera.desktop.ui.look.DesktopReveraIcons

private val QrFrameShape = RoundedCornerShape(6.dp)

@Composable
internal fun AuthProgressBanner(
    authState: DesktopAuthState,
    onRetry: (DesktopAccountMode) -> Unit,
    onContinue: () -> Unit,
    onSignOut: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    when (authState) {
        DesktopAuthState.SignedOut,
        is DesktopAuthState.AwaitingPassQr,
        is DesktopAuthState.AwaitingSpotifyTvPair,
        -> Unit

        is DesktopAuthState.LaunchingBrowser -> {
            WelcomeConnectingBanner(
                stepIndex = 0,
                headline = strings.t("welcome.connecting_title"),
                detail = authState.message.ifBlank { strings.t("welcome.connecting_browser") },
            )
        }

        is DesktopAuthState.AwaitingLogin -> {
            StatusCardContainer(borderColor = palette.accent.copy(alpha = 0.55f)) {
                Text(
                    text = strings.t("welcome.session_expired"),
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
            }
        }

        is DesktopAuthState.Error -> {
            StatusCardContainer(borderColor = palette.destructive) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = palette.destructive,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Could not sign in to ${providerLabel(authState.mode)}",
                                color = palette.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = authState.message,
                                color = palette.textSecondary,
                                fontSize = 12.sp,
                            )
                        }
                    }
                    if (authState.recoverable) {
                        CompactActionChip(
                            label = strings.t("common.retry"),
                            icon = DesktopReveraIcons.Refresh,
                            onClick = { onRetry(authState.mode) },
                        )
                    }
                }
            }
        }

        is DesktopAuthState.Connected -> {
            StatusCardContainer(borderColor = palette.accent.copy(alpha = 0.7f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Connected as ${authState.accountName.ifBlank { providerLabel(authState.mode) }}",
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = providerLabel(authState.mode),
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                        )
                    }
                    CompactActionChip(label = "Continue", onClick = onContinue)
                    CompactActionChip(label = "Sign Out", onClick = onSignOut)
                }
            }
        }
    }
}

@Composable
private fun WelcomeConnectingBanner(
    stepIndex: Int,
    headline: String,
    detail: String,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val pulse = if (palette.liteGpuMode) {
        1f
    } else {
        val transition = rememberInfiniteTransition(label = "welcomeConnectPulse")
        val value by transition.animateFloat(
            initialValue = 0.92f,
            targetValue = 1.08f,
            animationSpec = infiniteRepeatable(
                animation = tween(900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "welcomeConnectScale",
        )
        value
    }
    val steps = listOf(
        strings.t("welcome.connecting_browser"),
        strings.t("welcome.connecting_session"),
        strings.t("welcome.connecting_ready"),
    )

    StatusCardContainer(borderColor = palette.accent.copy(alpha = 0.65f)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .graphicsLayer { scaleX = pulse; scaleY = pulse }
                            .clip(CircleShape)
                            .background(palette.accent.copy(alpha = 0.16f)),
                    )
                    DesktopReveraBrandLogo(
                        accent = palette.accent,
                        modifier = Modifier
                            .size(26.dp)
                            .graphicsLayer { scaleX = pulse; scaleY = pulse },
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = headline,
                        color = palette.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = detail,
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                steps.forEachIndexed { idx, _ ->
                    val active = idx <= stepIndex
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(if (active) palette.accent else Color.White.copy(alpha = 0.12f)),
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusCardContainer(
    borderColor: Color,
    content: @Composable () -> Unit,
) {
    val palette = LocalReveraPalette.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(WelcomeCardShape)
            .background(palette.surface)
            .border(1.dp, borderColor, WelcomeCardShape)
            .padding(14.dp),
    ) {
        content()
    }
}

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

    val passQrState = authState as? DesktopAuthState.AwaitingPassQr
    val activeUri = passQrState?.inviteUri?.takeIf { it.isNotBlank() } ?: inviteUri

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(WelcomeCardShape)
            .background(palette.surface)
            .border(1.dp, palette.border, WelcomeCardShape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (headerHovered) palette.surfaceRaised else Color.Transparent)
                .then(
                    if (headerFocused) Modifier.border(1.5.dp, palette.accent, WelcomeCardShape)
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
                .padding(horizontal = 16.dp, vertical = 13.dp),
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
                                text = "Starting local pairing receiver...",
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
                                    .size(164.dp)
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
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "Scan in Revera on your phone",
                                    color = palette.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "Keep both devices on the same Wi-Fi or LAN while pairing.",
                                    color = palette.textSecondary,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                )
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
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(WelcomeButtonShape)
                                            .background(palette.surfaceRaised)
                                            .border(1.dp, palette.border, WelcomeButtonShape)
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CompactActionChip(
                                        label = if (copied) "Copied" else "Copy URI",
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
    val focused by interactionSource.collectIsFocusedAsState()

    Row(
        modifier = Modifier
            .clip(WelcomeButtonShape)
            .background(if (hovered) palette.surfaceHover else palette.surfaceRaised)
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) palette.accent else palette.border,
                shape = WelcomeButtonShape,
            )
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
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
