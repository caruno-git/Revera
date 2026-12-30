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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraBrandLogo
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.LocalDesktopWindowVisible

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
        is DesktopAuthState.AwaitingSpotifyDesktopAuth,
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
            val provider = providerLabel(authState.mode, strings)
            val errTitle = if (strings.isRussian) {
                "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0432\u043E\u0439\u0442\u0438 \u0432 $provider"
            } else {
                "Could not sign in to $provider"
            }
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
                                text = errTitle,
                                color = palette.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = strings.t("welcome.signin_failed"),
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
            val provider = providerLabel(authState.mode, strings)
            val accountName = authState.accountName.ifBlank { provider }
            val connectedLabel = if (strings.isRussian) {
                "\u0412\u044B\u043F\u043E\u043B\u043D\u0435\u043D \u0432\u0445\u043E\u0434: $accountName"
            } else {
                "Connected as $accountName"
            }
            val continueLabel = if (strings.isRussian) "\u041F\u0440\u043E\u0434\u043E\u043B\u0436\u0438\u0442\u044C" else "Continue"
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
                            text = connectedLabel,
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = provider,
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                        )
                    }
                    CompactActionChip(label = continueLabel, onClick = onContinue)
                    CompactActionChip(label = strings.t("topbar.menu_sign_out"), onClick = onSignOut)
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
    val windowVisible = LocalDesktopWindowVisible.current
    val animate = !palette.liteGpuMode && windowVisible
    val pulse = if (!animate) {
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
            .clip(WelcomePanelShape)
            .background(palette.surface)
            .border(1.dp, borderColor, WelcomePanelShape)
            .padding(14.dp),
    ) {
        content()
    }
}
