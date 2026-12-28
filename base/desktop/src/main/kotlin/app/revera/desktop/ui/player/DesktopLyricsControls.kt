/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraGlyphSwap
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable

private val FloatingClusterShape = RoundedCornerShape(10.dp)
private val TonalButtonShape = RoundedCornerShape(8.dp)
private val TooltipCardShape = RoundedCornerShape(8.dp)
private const val LYRICS_TOOLTIP_DELAY_MS = 350

@Composable
internal fun FullscreenLyricsFloatingControls(
    activeProviderLabel: String,
    selectedProvider: String?,
    availableProviders: List<String>,
    translationEnabled: Boolean,
    translating: Boolean,
    canShare: Boolean,
    sharedRecently: Boolean,
    canRefresh: Boolean,
    onSelectProvider: (String?) -> Unit,
    onToggleTranslation: () -> Unit,
    onShare: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    wordSyncEnabled: Boolean = true,
    wordSyncAvailable: Boolean = true,
    onToggleWordSync: (() -> Unit)? = null,
    aiTranslationActive: Boolean = false,
    romanizationEnabled: Boolean = false,
    onToggleRomanization: (() -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    var menuExpanded by remember { mutableStateOf(false) }
    var clusterFocused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    val showClusterFocus = isKeyboardFocusVisible(clusterFocused)
    val isEngaged = hovered || showClusterFocus || menuExpanded || translating || sharedRecently
    val clusterAlpha by animateFloatAsState(
        targetValue = if (isEngaged) 1f else 0.62f,
        animationSpec = tween(durationMillis = if (palette.liteGpuMode) 0 else 180, easing = ReveraEaseOut),
        label = "fullscreenLyricsControlsAlpha",
    )
    val surfaceColor = Color.White.copy(alpha = if (isEngaged) 0.10f else 0.05f)
    val rimColor = Color.White.copy(alpha = if (isEngaged) 0.16f else 0.09f)

    val wordSyncBase = if (s.isRussian) "\u041F\u043E\u0441\u043B\u043E\u0432\u043D\u0430\u044F \u0441\u0438\u043D\u0445\u0440\u043E\u043D\u0438\u0437\u0430\u0446\u0438\u044F" else "Word-by-word sync"
    val wordSyncTooltip = if (wordSyncAvailable) {
        s.t("panel.lyrics_word_sync", default = wordSyncBase)
    } else {
        s.t("panel.lyrics_word_sync", default = wordSyncBase) +
            " (" + s.t("panel.lyrics_badge_plain", default = if (s.isRussian) "\u0422\u0435\u043A\u0441\u0442" else "Plain") + ")"
    }
    val translateTooltip = if (translationEnabled) {
        s.t("panel.lyrics_translate_hide")
    } else {
        s.t("panel.lyrics_translate_show")
    }
    val romanizationTooltip = s.t(
        "panel.lyrics_romanization",
        default = if (s.isRussian) "\u0422\u0440\u0430\u043D\u0441\u043B\u0438\u0442\u0435\u0440\u0430\u0446\u0438\u044F" else "Romanization",
    )
    val copyTooltip = if (sharedRecently) {
        s.t("panel.lyrics_copied")
    } else {
        s.t("panel.lyrics_copy", default = if (s.isRussian) "\u0421\u043A\u043E\u043F\u0438\u0440\u043E\u0432\u0430\u0442\u044C \u0442\u0435\u043A\u0441\u0442" else "Copy lyrics")
    }

    Row(
        modifier = modifier
            .graphicsLayer { alpha = clusterAlpha }
            .clip(FloatingClusterShape)
            .background(surfaceColor)
            .border(0.5.dp, rimColor, FloatingClusterShape)
            .onFocusChanged { clusterFocused = it.hasFocus }
            .hoverable(interaction)
            .padding(horizontal = 6.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box {
            LyricsProviderTriggerButton(
                label = activeProviderLabel,
                expanded = menuExpanded,
                pinned = selectedProvider != null,
                enabled = availableProviders.isNotEmpty(),
                monochrome = true,
                contentDescription = s.t("panel.lyrics_auto_provider"),
                controlSize = 34.dp,
                onClick = { menuExpanded = true },
                modifier = Modifier.widthIn(max = 196.dp),
            )
            LyricsProviderDropdown(
                expanded = menuExpanded,
                selectedProvider = selectedProvider,
                availableProviders = availableProviders,
                onDismiss = { menuExpanded = false },
                onSelectProvider = onSelectProvider,
            )
        }

        LyricsControlDivider(monochrome = true)

        if (onToggleWordSync != null) {
            LyricsTonalActionButton(
                tooltip = wordSyncTooltip,
                active = wordSyncEnabled,
                enabled = true,
                monochrome = true,
                controlSize = 34.dp,
                onClick = onToggleWordSync,
            ) { tint ->
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        LyricsTonalActionButton(
            tooltip = translateTooltip,
            active = translationEnabled,
            enabled = true,
            loading = translating,
            monochrome = true,
            trailingLabel = if (aiTranslationActive) "AI" else null,
            controlSize = 34.dp,
            onClick = onToggleTranslation,
        ) { tint ->
            Icon(
                imageVector = DesktopReveraIcons.TranslateLyrics,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(16.dp),
            )
        }

        if (onToggleRomanization != null) {
            LyricsTonalActionButton(
                tooltip = romanizationTooltip,
                active = romanizationEnabled,
                enabled = true,
                monochrome = true,
                controlSize = 34.dp,
                onClick = onToggleRomanization,
            ) { tint ->
                Text(
                    text = "\u0100",
                    color = tint,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }

        LyricsControlDivider(monochrome = true)

        LyricsTonalActionButton(
            tooltip = copyTooltip,
            active = sharedRecently,
            enabled = canShare,
            monochrome = true,
            controlSize = 34.dp,
            onClick = onShare,
        ) { tint ->
            ReveraGlyphSwap(targetState = sharedRecently, liteGpuMode = palette.liteGpuMode) { copied ->
                Icon(
                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(15.dp),
                )
            }
        }

        LyricsTonalActionButton(
            tooltip = s.t("panel.lyrics_refresh"),
            active = false,
            enabled = canRefresh,
            monochrome = true,
            controlSize = 34.dp,
            onClick = onRefresh,
        ) { tint ->
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
internal fun LyricsProviderTriggerButton(
    label: String,
    expanded: Boolean,
    pinned: Boolean,
    enabled: Boolean,
    monochrome: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    controlSize: Dp = 32.dp,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    val bgColor = when {
        !enabled -> Color.Transparent
        monochrome && (hovered || expanded) -> Color.White.copy(alpha = 0.12f)
        monochrome && pinned -> Color.White.copy(alpha = 0.08f)
        monochrome -> Color.Transparent
        hovered || expanded -> palette.surfaceHover
        pinned -> palette.surfaceRaised
        else -> Color.Transparent
    }
    val textColor = when {
        !enabled -> palette.textMuted.copy(alpha = 0.55f)
        monochrome -> Color.White.copy(alpha = if (hovered || expanded || pinned) 0.96f else 0.88f)
        else -> palette.textPrimary
    }
    val chevronColor = if (monochrome) Color.White.copy(alpha = 0.72f) else palette.textSecondary

    Row(
        modifier = modifier
            .height(controlSize)
            .clip(TonalButtonShape)
            .background(bgColor)
            .let { m -> if (showFocus) m.border(2.dp, palette.accent, TonalButtonShape) else m }
            .semantics { this.contentDescription = "$contentDescription: $label" }
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction, enabled = enabled)
            .reveraPressable(pressedScale = 0.96f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 12.sp,
            fontWeight = if (pinned) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (enabled) {
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = chevronColor,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LyricsTonalActionButton(
    tooltip: String,
    active: Boolean,
    enabled: Boolean,
    monochrome: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    trailingLabel: String? = null,
    controlSize: Dp = 32.dp,
    content: @Composable (Color) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    val bgColor = when {
        !enabled -> Color.Transparent
        monochrome && active -> Color.White.copy(alpha = if (hovered) 0.18f else 0.14f)
        monochrome && hovered -> Color.White.copy(alpha = 0.10f)
        monochrome -> Color.Transparent
        active -> if (hovered) palette.surfaceHover else palette.surfaceRaised
        hovered -> palette.surfaceHover
        else -> Color.Transparent
    }
    val inkColor = when {
        !enabled -> palette.textMuted.copy(alpha = 0.42f)
        monochrome && (active || hovered) -> Color.White
        monochrome -> Color.White.copy(alpha = 0.72f)
        active || hovered -> palette.textPrimary
        else -> palette.textSecondary
    }
    val cleanTrailing = trailingLabel?.trim()?.takeIf { it.isNotEmpty() }
    val sizeModifier = if (cleanTrailing != null) {
        Modifier.height(controlSize).padding(horizontal = 8.dp)
    } else {
        Modifier.size(controlSize)
    }

    val buttonContent: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .clip(TonalButtonShape)
                .background(bgColor)
                .let { m -> if (showFocus) m.border(2.dp, palette.accent, TonalButtonShape) else m }
                .semantics { this.contentDescription = tooltip }
                .onFocusChanged { focused = it.isFocused }
                .hoverable(interaction, enabled = enabled)
                .reveraPressable(pressedScale = 0.94f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
                .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
                .then(sizeModifier),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        color = if (monochrome) Color.White.copy(alpha = 0.88f) else palette.accent,
                        strokeWidth = 1.8.dp,
                        trackColor = Color.White.copy(alpha = 0.14f),
                        gapSize = 0.dp,
                    )
                } else {
                    content(inkColor)
                }
                if (cleanTrailing != null) {
                    Text(
                        text = cleanTrailing,
                        color = inkColor.copy(alpha = if (active) 0.94f else 0.76f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
    }

    TooltipArea(
        tooltip = { LyricsControlTooltipCard(text = tooltip) },
        modifier = modifier,
        delayMillis = LYRICS_TOOLTIP_DELAY_MS,
        tooltipPlacement = TooltipPlacement.ComponentRect(
            anchor = Alignment.TopCenter,
            alignment = Alignment.TopCenter,
            offset = DpOffset(0.dp, (-6).dp),
        ),
        content = buttonContent,
    )
}

@Composable
internal fun LyricsControlDivider(monochrome: Boolean) {
    val palette = LocalReveraPalette.current
    Box(
        modifier = Modifier
            .padding(horizontal = 2.dp)
            .width(1.dp)
            .height(16.dp)
            .background(if (monochrome) Color.White.copy(alpha = 0.14f) else palette.separator),
    )
}

@Composable
private fun LyricsControlTooltipCard(text: String) {
    val palette = LocalReveraPalette.current
    Surface(
        color = if (palette.isImmersive) palette.glassFill.copy(alpha = 0.94f) else palette.surfaceRaised,
        shape = TooltipCardShape,
        border = BorderStroke(0.5.dp, if (palette.isImmersive) palette.glassEdge else palette.border),
        shadowElevation = if (palette.liteGpuMode) 0.dp else 6.dp,
    ) {
        Text(
            text = text,
            color = palette.textPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .widthIn(max = 260.dp)
                .padding(horizontal = 9.dp, vertical = 5.dp),
        )
    }
}
