/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraPressable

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
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    var menuExpanded by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pillAlpha by animateFloatAsState(
        targetValue = if (hovered || menuExpanded || translating || sharedRecently) 1f else 0.42f,
        animationSpec = tween(durationMillis = if (palette.liteGpuMode) 0 else 180),
        label = "fullscreenLyricsControlsAlpha",
    )

    Row(
        modifier = modifier
            .graphicsLayer { alpha = pillAlpha }
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.42f))
            .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
            .hoverable(interaction)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .reveraPressable(pressedScale = 0.95f, enabled = availableProviders.isNotEmpty(), liteGpuMode = palette.liteGpuMode) {
                        menuExpanded = true
                    }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = activeProviderLabel,
                    color = Color.White.copy(alpha = 0.90f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                if (availableProviders.isNotEmpty()) {
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = s.t("panel.lyrics_auto_provider"),
                        tint = Color.White.copy(alpha = 0.72f),
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            LyricsProviderDropdown(
                expanded = menuExpanded,
                selectedProvider = selectedProvider,
                availableProviders = availableProviders,
                onDismiss = { menuExpanded = false },
                onSelectProvider = onSelectProvider,
            )
        }
        if (translating) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(28.dp)) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    color = palette.accent,
                    strokeWidth = 2.dp,
                    trackColor = palette.border,
                    gapSize = 0.dp,
                )
            }
        } else {
            FullscreenPillIconButton(
                icon = DesktopReveraIcons.TranslateLyrics,
                contentDescription = if (translationEnabled) s.t("panel.lyrics_translate_hide") else s.t("panel.lyrics_translate_show"),
                active = translationEnabled,
                enabled = true,
                onClick = onToggleTranslation,
                iconSize = 16.dp,
            )
        }
        FullscreenPillIconButton(
            icon = if (sharedRecently) Icons.Rounded.Check else DesktopReveraIcons.Share,
            contentDescription = if (sharedRecently) s.t("panel.lyrics_copied") else s.t("hero.share"),
            active = sharedRecently,
            enabled = canShare,
            onClick = onShare,
            iconSize = 15.dp,
        )
        FullscreenPillIconButton(
            icon = Icons.Rounded.Refresh,
            contentDescription = s.t("panel.lyrics_refresh"),
            active = false,
            enabled = canRefresh,
            onClick = onRefresh,
            iconSize = 16.dp,
        )
    }
}

@Composable
private fun FullscreenPillIconButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    iconSize: Dp,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val tint = when {
        !enabled -> Color.White.copy(alpha = 0.30f)
        active -> palette.accent
        hovered -> Color.White
        else -> Color.White.copy(alpha = 0.84f)
    }
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(if (hovered && enabled) Color.White.copy(alpha = 0.14f) else Color.Transparent)
            .hoverable(interaction)
            .reveraPressable(pressedScale = 0.90f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default),
        contentAlignment = Alignment.Center,
    ) {
        Icon(imageVector = icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(iconSize))
    }
}

@Composable
internal fun LyricsControlHeader(
    activeProviderLabel: String,
    selectedProvider: String?,
    availableProviders: List<String>,
    syncBadge: String?,
    translationEnabled: Boolean,
    translating: Boolean,
    canShare: Boolean,
    sharedRecently: Boolean,
    canRefresh: Boolean,
    transparent: Boolean,
    onSelectProvider: (String?) -> Unit,
    onToggleTranslation: () -> Unit,
    onShare: () -> Unit,
    onRefresh: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    var menuExpanded by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(modifier = Modifier.weight(1f, fill = false)) {
                    val shape = RoundedCornerShape(6.dp)
                    val pillSurface = Modifier
                        .clip(shape)
                        .background(if (transparent) Color.White.copy(alpha = 0.10f) else palette.surfaceRaised)
                        .border(1.dp, if (selectedProvider != null) palette.accent.copy(alpha = 0.45f) else palette.border, shape)
                    Row(
                        modifier = Modifier
                            .reveraPressable(
                                pressedScale = 0.96f,
                                enabled = availableProviders.isNotEmpty(),
                                liteGpuMode = palette.liteGpuMode,
                            ) { menuExpanded = true }
                            .then(pillSurface)
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = activeProviderLabel,
                            color = palette.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (availableProviders.isNotEmpty()) {
                            Icon(
                                imageVector = Icons.Rounded.ExpandMore,
                                contentDescription = s.t("panel.lyrics_auto_provider"),
                                tint = palette.textSecondary,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                    LyricsProviderDropdown(
                        expanded = menuExpanded,
                        selectedProvider = selectedProvider,
                        availableProviders = availableProviders,
                        onDismiss = { menuExpanded = false },
                        onSelectProvider = onSelectProvider,
                    )
                }

                if (syncBadge != null) {
                    Surface(
                        color = Color.White.copy(alpha = 0.07f),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(
                            text = syncBadge,
                            color = palette.textSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (translating) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(28.dp)) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            color = palette.accent,
                            strokeWidth = 2.dp,
                            trackColor = palette.border,
                            gapSize = 0.dp,
                        )
                    }
                } else {
                    DesktopIconButton(
                        icon = DesktopReveraIcons.TranslateLyrics,
                        contentDescription = if (translationEnabled) s.t("panel.lyrics_translate_hide") else s.t("panel.lyrics_translate_show"),
                        onClick = onToggleTranslation,
                        active = translationEnabled,
                        size = 28.dp,
                        iconSize = 16.dp,
                    )
                }
                DesktopSwapIconButton(
                    targetState = sharedRecently,
                    iconFor = { copied -> if (copied) Icons.Rounded.Check else DesktopReveraIcons.Share },
                    contentDescriptionFor = { copied -> if (copied) s.t("panel.lyrics_copied") else s.t("hero.share") },
                    onClick = onShare,
                    active = sharedRecently,
                    enabled = canShare,
                    size = 28.dp,
                    iconSize = 15.dp,
                )
                DesktopIconButton(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = s.t("panel.lyrics_refresh"),
                    onClick = onRefresh,
                    enabled = canRefresh,
                    size = 28.dp,
                    iconSize = 16.dp,
                )
            }
        }
        HorizontalDivider(
            color = if (transparent) Color.White.copy(alpha = 0.10f) else palette.border.copy(alpha = 0.7f),
            thickness = 1.dp,
        )
    }
}

@Composable
private fun LyricsProviderDropdown(
    expanded: Boolean,
    selectedProvider: String?,
    availableProviders: List<String>,
    onDismiss: () -> Unit,
    onSelectProvider: (String?) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceRaised,
    ) {
        val isAuto = selectedProvider == null
        DropdownMenuItem(
            text = {
                Text(
                    text = s.t("panel.lyrics_auto_provider"),
                    color = if (isAuto) palette.accent else palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = if (isAuto) FontWeight.SemiBold else FontWeight.Normal,
                )
            },
            trailingIcon = if (isAuto) {
                { Icon(Icons.Rounded.Check, null, tint = palette.accent, modifier = Modifier.size(16.dp)) }
            } else null,
            onClick = { onDismiss(); onSelectProvider(null) },
        )
        HorizontalDivider(color = palette.border.copy(alpha = 0.6f), thickness = 1.dp)
        availableProviders.forEach { provider ->
            val selected = selectedProvider != null && provider.equals(selectedProvider, ignoreCase = true)
            DropdownMenuItem(
                text = {
                    Text(
                        text = lyricsProviderLabel(provider),
                        color = if (selected) palette.accent else palette.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                },
                trailingIcon = if (selected) {
                    { Icon(Icons.Rounded.Check, null, tint = palette.accent, modifier = Modifier.size(16.dp)) }
                } else null,
                onClick = { onDismiss(); onSelectProvider(provider) },
            )
        }
    }
}
