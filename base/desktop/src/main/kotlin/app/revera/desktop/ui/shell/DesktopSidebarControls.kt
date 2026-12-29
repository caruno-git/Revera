/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraBrandLogo
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraGlyphSwap
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable

@Composable
internal fun SidebarImmersiveBrandBar(
    collapsed: Boolean,
    onBrandClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    Box(
        contentAlignment = if (collapsed) Alignment.Center else Alignment.CenterStart,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .padding(horizontal = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .clip(SidebarItemShape)
                .background(if (hovered) Color.White.copy(alpha = 0.08f) else Color.Transparent)
                .then(if (showFocus) Modifier.border(2.dp, palette.accent, SidebarItemShape) else Modifier)
                .hoverable(interaction)
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = "Revera" }
                .pointerHoverIcon(PointerIcon.Hand)
                .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onBrandClick)
                .padding(horizontal = if (collapsed) 8.dp else 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            DesktopReveraBrandLogo(accent = palette.accent, modifier = Modifier.size(24.dp))
            if (!collapsed) {
                Text(
                    text = "Revera",
                    color = palette.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.2).sp,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
internal fun ClassicLibraryCardHeader(
    collapsed: Boolean,
    librarySelected: Boolean,
    onOpenLibrary: () -> Unit,
    onToggleCollapse: () -> Unit,
    onCreatePlaylist: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val libraryLabel = strings.t("nav.your_library")

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val showCollapsed = collapsed || maxWidth < 168.dp
        if (showCollapsed) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SidebarHeaderIconButton(
                    icon = DesktopReveraIcons.SidebarExpand,
                    label = strings.t("nav.expand_sidebar"),
                    onClick = onToggleCollapse,
                    sizeDp = 36,
                )
                SidebarHeaderIconButton(
                    icon = DesktopReveraIcons.Add,
                    label = strings.t("nav.create_playlist"),
                    onClick = onCreatePlaylist,
                    sizeDp = 36,
                    filled = true,
                )
            }
            return@BoxWithConstraints
        }

        val ultraCompact = maxWidth < 236.dp
        val compact = maxWidth < 268.dp
        val titleFontSize = if (ultraCompact) 13.sp else 13.5.sp
        val titleInteraction = remember { MutableInteractionSource() }
        val titleHovered by titleInteraction.collectIsHoveredAsState()
        var titleFocused by remember { mutableStateOf(false) }
        val showTitleFocus = isKeyboardFocusVisible(titleFocused)
        val titleBg = when {
            librarySelected && titleHovered -> palette.surfaceHover
            librarySelected -> palette.surfaceRaised
            titleHovered -> palette.surfaceHover.copy(alpha = 0.72f)
            else -> Color.Transparent
        }
        val titleTint = if (librarySelected || titleHovered) palette.textPrimary else palette.textSecondary

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .padding(start = 8.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .clip(SidebarItemShape)
                    .background(titleBg)
                    .then(if (showTitleFocus) Modifier.border(2.dp, palette.accent, SidebarItemShape) else Modifier)
                    .hoverable(titleInteraction)
                    .onFocusChanged { titleFocused = it.isFocused }
                    .semantics {
                        contentDescription = libraryLabel
                        selected = librarySelected
                    }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode, onClick = onOpenLibrary)
                    .padding(horizontal = if (compact) 8.dp else 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!ultraCompact) {
                    Icon(
                        imageVector = if (librarySelected) DesktopReveraIcons.LibraryFilled else DesktopReveraIcons.Library,
                        contentDescription = null,
                        tint = if (librarySelected) palette.accent else titleTint,
                        modifier = Modifier.size(17.dp),
                    )
                }
                Text(
                    text = libraryLabel,
                    color = titleTint,
                    fontSize = titleFontSize,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                SidebarHeaderIconButton(
                    icon = DesktopReveraIcons.Add,
                    label = strings.t("nav.create_playlist"),
                    onClick = onCreatePlaylist,
                    sizeDp = 36,
                )
                SidebarHeaderIconButton(
                    icon = DesktopReveraIcons.SidebarCollapse,
                    label = strings.t("nav.collapse_sidebar"),
                    onClick = onToggleCollapse,
                    sizeDp = 36,
                )
            }
        }
    }
}

@Composable
internal fun ImmersiveSidebarHeader(
    collapsed: Boolean,
    onToggleCollapse: () -> Unit,
    onBrandClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val toggleLabel = if (collapsed) strings.t("nav.expand_sidebar") else strings.t("nav.collapse_sidebar")

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val showCollapsed = collapsed || maxWidth < 156.dp
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (showCollapsed) Arrangement.Center else Arrangement.SpaceBetween,
        ) {
            if (!showCollapsed) {
                val brandInteraction = remember { MutableInteractionSource() }
                val brandHovered by brandInteraction.collectIsHoveredAsState()
                var brandFocused by remember { mutableStateOf(false) }
                val showBrandFocus = isKeyboardFocusVisible(brandFocused)
                Row(
                    modifier = Modifier
                        .clip(SidebarItemShape)
                        .background(if (brandHovered) Color.White.copy(alpha = 0.08f) else Color.Transparent)
                        .then(if (showBrandFocus) Modifier.border(2.dp, palette.accent, SidebarItemShape) else Modifier)
                        .hoverable(brandInteraction)
                        .onFocusChanged { brandFocused = it.isFocused }
                        .semantics { contentDescription = "Revera" }
                        .pointerHoverIcon(PointerIcon.Hand)
                        .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onBrandClick)
                        .padding(horizontal = 6.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    DesktopReveraBrandLogo(accent = palette.accent, modifier = Modifier.size(24.dp))
                    Text(
                        text = "Revera",
                        color = palette.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.2).sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            SidebarHeaderIconButton(
                icon = if (showCollapsed) DesktopReveraIcons.SidebarExpand else DesktopReveraIcons.SidebarCollapse,
                label = toggleLabel,
                onClick = onToggleCollapse,
                sizeDp = 36,
            )
        }
    }
}

@Composable
internal fun SidebarHeaderIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    sizeDp: Int = 36,
    filled: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    val bg = when {
        hovered -> palette.surfaceHover
        filled -> palette.surfaceRaised
        else -> Color.Transparent
    }
    val glyphSize = if (sizeDp <= 30) 16.dp else 18.dp
    TopBarTooltip(text = label) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(SidebarIconButtonShape)
                .background(bg)
                .then(if (showFocus) Modifier.border(2.dp, palette.accent, SidebarIconButtonShape) else Modifier)
                .hoverable(interaction)
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = label }
                .pointerHoverIcon(PointerIcon.Hand)
                .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
        ) {
            ReveraGlyphSwap(targetState = icon, liteGpuMode = palette.liteGpuMode) { glyph ->
                Icon(
                    imageVector = glyph,
                    contentDescription = null,
                    tint = if (hovered) palette.textPrimary else palette.textSecondary,
                    modifier = Modifier.size(glyphSize),
                )
            }
        }
    }
}
