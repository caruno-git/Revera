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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Centered welcome headline with a rotating feature line, ported from mobile WelcomeScreen. */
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

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = strings.t("welcome.lead"),
            color = palette.textPrimary,
            fontSize = 30.sp,
            lineHeight = 36.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.6).sp,
            textAlign = TextAlign.Center,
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
                fontSize = 16.sp,
                lineHeight = 22.sp,
                maxLines = 1,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
