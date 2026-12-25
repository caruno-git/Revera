/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraBrandLogo
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val StartupPillShape = RoundedCornerShape(999.dp)

/**
 * Full-window animated startup & session connection screen shown while Revera initializes the
 * background engine and verifies the user's streaming session, eliminating cold-start black voids.
 */
@Composable
internal fun DesktopStartupLoadingScreen(
    authState: DesktopAuthState,
    accountMode: DesktopAccountMode,
    onOpenWelcome: () -> Unit,
    onContinueOffline: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val lite = palette.liteGpuMode

    var elapsedStage by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        delay(1_100L)
        elapsedStage = 1
        delay(2_600L)
        elapsedStage = 2
    }

    val activeStep = when (authState) {
        is DesktopAuthState.Connected -> 2
        is DesktopAuthState.LaunchingBrowser -> maxOf(1, elapsedStage.coerceAtMost(2))
        else -> elapsedStage.coerceAtMost(1)
    }

    val stepLabels = listOf(
        strings.t("welcome.connecting_browser"),
        strings.t("welcome.connecting_session"),
        strings.t("welcome.connecting_ready"),
    )
    val currentLabel = stepLabels[activeStep.coerceIn(0, stepLabels.lastIndex)]
    val providerSubtitle = when (authState) {
        is DesktopAuthState.LaunchingBrowser -> authState.browserName.ifBlank { providerLabel(authState.mode, strings) }
        else -> providerLabel(accountMode, strings)
    }

    val pulseScale: Float
    val ringAlpha: Float
    val glowPhase: Float
    if (lite) {
        pulseScale = 1f
        ringAlpha = 0.22f
        glowPhase = 0f
    } else {
        val transition = rememberInfiniteTransition(label = "startupSplash")
        val s by transition.animateFloat(
            initialValue = 0.94f,
            targetValue = 1.06f,
            animationSpec = infiniteRepeatable(tween(1_250, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "startupLogoScale",
        )
        val r by transition.animateFloat(
            initialValue = 0.14f,
            targetValue = 0.34f,
            animationSpec = infiniteRepeatable(tween(1_250, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "startupRingAlpha",
        )
        val g by transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(14_000, easing = LinearEasing)),
            label = "startupGlowPhase",
        )
        pulseScale = s
        ringAlpha = r
        glowPhase = g
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF07070B)),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width * (0.5f + 0.08f * sin(glowPhase))
            val cy = size.height * (0.44f + 0.05f * cos(glowPhase))
            val radius = size.maxDimension * 0.56f
            drawRect(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to palette.accent.copy(alpha = 0.22f),
                        0.45f to palette.accent.copy(alpha = 0.07f),
                        1.0f to Color.Transparent,
                    ),
                    center = Offset(cx, cy),
                    radius = radius.coerceAtLeast(1f),
                ),
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(32.dp),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(104.dp)) {
                Box(
                    modifier = Modifier
                        .size(96.dp)
                        .graphicsLayer {
                            scaleX = pulseScale * 1.06f
                            scaleY = pulseScale * 1.06f
                        }
                        .clip(CircleShape)
                        .background(palette.accent.copy(alpha = ringAlpha * 0.45f))
                        .border(1.dp, palette.accent.copy(alpha = ringAlpha), CircleShape),
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(72.dp)
                        .graphicsLayer {
                            scaleX = pulseScale
                            scaleY = pulseScale
                        }
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xFF12131B))
                        .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(22.dp)),
                ) {
                    DesktopReveraBrandLogo(accent = palette.accent, modifier = Modifier.size(44.dp))
                }
            }

            Text(
                text = "Revera",
                color = Color.White,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.6).sp,
            )

            AnimatedContent(
                targetState = currentLabel,
                transitionSpec = {
                    if (lite) {
                        EnterTransition.None togetherWith ExitTransition.None
                    } else {
                        (slideInVertically(tween(240)) { it / 2 } + fadeIn(tween(220))) togetherWith
                            (slideOutVertically(tween(200)) { -it / 2 } + fadeOut(tween(180)))
                    }
                },
                label = "startupStepLabel",
            ) { label ->
                Text(
                    text = label,
                    color = palette.textSecondary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
            }

            Row(
                modifier = Modifier.width(216.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                repeat(3) { idx ->
                    val lit = idx <= activeStep
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(if (lit) palette.accent else Color.White.copy(alpha = 0.14f)),
                    )
                }
            }

            Text(
                text = providerSubtitle,
                color = palette.textMuted,
                fontSize = 12.sp,
            )

            Spacer(Modifier.height(14.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StartupActionPill(
                    label = strings.t("welcome.startup_open_login"),
                    emphasized = true,
                    onClick = onOpenWelcome,
                )
                StartupActionPill(
                    label = strings.t("welcome.startup_offline"),
                    emphasized = false,
                    onClick = onContinueOffline,
                )
            }
        }
    }
}

@Composable
private fun StartupActionPill(
    label: String,
    emphasized: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg = when {
        emphasized -> if (hovered) palette.surfaceHover else palette.surfaceRaised
        hovered -> Color.White.copy(alpha = 0.10f)
        else -> Color.Transparent
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(StartupPillShape)
            .background(bg)
            .border(1.dp, Color.White.copy(alpha = if (emphasized) 0.18f else 0.10f), StartupPillShape)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
    ) {
        Text(
            text = label,
            color = if (emphasized) palette.textPrimary else palette.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
