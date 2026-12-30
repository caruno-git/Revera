/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraLoadingSpinner
import app.revera.desktop.ui.look.ReveraStandardEasing
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.launch

private val FeedbackCardShape = RoundedCornerShape(14.dp)

@Composable
internal fun DesktopHorizontalShelf(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    showHeader: Boolean = true,
    contentSpacing: Dp = 14.dp,
    content: LazyListScope.() -> Unit,
) {
    val strings = LocalReveraStrings.current
    val rowState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val hoverInteraction = remember { MutableInteractionSource() }
    val shelfHovered by hoverInteraction.collectIsHoveredAsState()
    val canScrollBackward by remember(rowState) { derivedStateOf { rowState.canScrollBackward } }
    val canScrollForward by remember(rowState) { derivedStateOf { rowState.canScrollForward } }
    val palette = LocalReveraPalette.current
    val scrollBackward: () -> Unit = remember(scope, rowState, palette.liteGpuMode) {
        {
            scope.launch {
                val target = (rowState.firstVisibleItemIndex - 3).coerceAtLeast(0)
                if (palette.liteGpuMode) rowState.scrollToItem(target) else rowState.animateScrollToItem(target)
            }
        }
    }
    val scrollForward: () -> Unit = remember(scope, rowState, palette.liteGpuMode) {
        {
            scope.launch {
                val target = rowState.firstVisibleItemIndex + 3
                if (palette.liteGpuMode) rowState.scrollToItem(target) else rowState.animateScrollToItem(target)
            }
        }
    }
    val arrowEnter = if (palette.liteGpuMode) EnterTransition.None else fadeIn(tween(150, easing = ReveraEaseOut))
    val arrowExit = if (palette.liteGpuMode) ExitTransition.None else fadeOut(tween(120, easing = ReveraStandardEasing))

    Column(modifier = modifier.fillMaxWidth().hoverable(hoverInteraction), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (showHeader && (title.isNotBlank() || !subtitle.isNullOrBlank() || trailing != null)) {
            DesktopSectionHeader(title = title, subtitle = subtitle, trailing = trailing)
        }
        Box(modifier = Modifier.fillMaxWidth()) {
            LazyRow(
                state = rowState,
                horizontalArrangement = Arrangement.spacedBy(contentSpacing),
                contentPadding = PaddingValues(end = 8.dp),
                modifier = Modifier.fillMaxWidth(),
                content = content,
            )
            androidx.compose.animation.AnimatedVisibility(
                visible = shelfHovered && canScrollBackward,
                enter = arrowEnter,
                exit = arrowExit,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 4.dp),
            ) {
                ShelfScrollArrow(
                    icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                    contentDescription = if (strings.isRussian) "\u041F\u0440\u043E\u043A\u0440\u0443\u0442\u0438\u0442\u044C $title \u0432\u043B\u0435\u0432\u043E" else "Scroll $title left",
                    onClick = scrollBackward,
                )
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = shelfHovered && canScrollForward,
                enter = arrowEnter,
                exit = arrowExit,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 4.dp),
            ) {
                ShelfScrollArrow(
                    icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = if (strings.isRussian) "\u041F\u0440\u043E\u043A\u0440\u0443\u0442\u0438\u0442\u044C $title \u0432\u043F\u0440\u0430\u0432\u043E" else "Scroll $title right",
                    onClick = scrollForward,
                )
            }
        }
    }
}

@Composable
private fun ShelfScrollArrow(icon: ImageVector, contentDescription: String, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val baseMod = Modifier
        .size(36.dp)
        .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
        .then(if (palette.liteGpuMode) Modifier else Modifier.shadow(6.dp, CircleShape))
        .clip(CircleShape)
        .background(palette.surfaceRaised.copy(alpha = 0.94f))
        .pointerHoverIcon(PointerIcon.Hand)
    Box(modifier = baseMod, contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription, tint = palette.textPrimary, modifier = Modifier.size(22.dp))
    }
}

@Composable
fun DesktopEmptyState(
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    icon: ImageVector = Icons.Rounded.MusicNote,
) {
    val palette = LocalReveraPalette.current
    val cardMod = Modifier
        .clip(FeedbackCardShape)
        .background(if (palette.isImmersive) palette.surface.copy(alpha = 0.78f) else palette.surface)
        .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, FeedbackCardShape) else Modifier)
    Box(modifier = modifier.fillMaxWidth().padding(vertical = 36.dp, horizontal = 24.dp), contentAlignment = Alignment.Center) {
        Column(modifier = Modifier.widthIn(max = 460.dp).then(cardMod).padding(horizontal = 32.dp, vertical = 30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier.size(48.dp).clip(CircleShape).background(palette.surfaceRaised),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(24.dp))
            }
            Spacer(Modifier.height(14.dp))
            Text(title, color = palette.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            Text(detail, color = palette.textSecondary, fontSize = 13.sp, lineHeight = 20.sp, textAlign = TextAlign.Center)
            if ((actionLabel != null && onAction != null) || (secondaryActionLabel != null && onSecondaryAction != null)) {
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (actionLabel != null && onAction != null) DesktopPrimaryButton(label = actionLabel, onClick = onAction)
                    if (secondaryActionLabel != null && onSecondaryAction != null) DesktopSecondaryButton(label = secondaryActionLabel, onClick = onSecondaryAction)
                }
            }
        }
    }
}

@Composable
fun DesktopLoadingState(label: String, modifier: Modifier = Modifier, detail: String? = null) {
    val palette = LocalReveraPalette.current
    Box(modifier = modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ReveraLoadingSpinner(color = palette.accent, size = 28.dp, strokeWidth = 2.5.dp)
            Text(label, color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            if (!detail.isNullOrBlank()) Text(detail, color = palette.textSecondary, fontSize = 12.sp, textAlign = TextAlign.Center)
        }
    }
}

@Composable
fun DesktopErrorState(
    title: String,
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    retryLabel: String? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val resolvedRetry = retryLabel ?: strings.t("common.retry", "Retry")
    val fallbackMessage = if (strings.isRussian) {
        "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0432\u044B\u043F\u043E\u043B\u043D\u0438\u0442\u044C \u0437\u0430\u043F\u0440\u043E\u0441. \u041F\u0440\u043E\u0432\u0435\u0440\u044C\u0442\u0435 \u043F\u043E\u0434\u043A\u043B\u044E\u0447\u0435\u043D\u0438\u0435 \u0438 \u043F\u043E\u043F\u0440\u043E\u0431\u0443\u0439\u0442\u0435 \u0441\u043D\u043E\u0432\u0430."
    } else {
        "The request did not complete. Check your connection and try again."
    }
    Box(modifier = modifier.fillMaxWidth().padding(vertical = 36.dp, horizontal = 24.dp), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .widthIn(max = 500.dp)
                .clip(FeedbackCardShape)
                .background(palette.surface)
                .then(if (palette.isAmoled) Modifier.border(1.dp, palette.destructive.copy(alpha = 0.40f), FeedbackCardShape) else Modifier)
                .padding(horizontal = 32.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier.size(48.dp).clip(CircleShape).background(palette.destructive.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = palette.destructive, modifier = Modifier.size(24.dp))
            }
            Spacer(Modifier.height(14.dp))
            Text(title, color = palette.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            Text(
                text = message.ifBlank { fallbackMessage },
                color = palette.textSecondary,
                fontSize = 13.sp,
                lineHeight = 20.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                DesktopPrimaryButton(label = resolvedRetry, icon = Icons.Rounded.Refresh, onClick = onRetry)
                if (secondaryLabel != null && onSecondary != null) DesktopSecondaryButton(label = secondaryLabel, onClick = onSecondary)
            }
        }
    }
}
