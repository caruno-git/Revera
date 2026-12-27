/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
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
import app.revera.desktop.ui.look.reveraPressable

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
    if (collapsed) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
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
                sizeDp = 32,
                filled = true,
            )
        }
        return
    }

    val titleInteraction = remember { MutableInteractionSource() }
    val titleHovered by titleInteraction.collectIsHoveredAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .padding(start = 12.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(SidebarItemShape)
                .hoverable(titleInteraction)
                .pointerHoverIcon(PointerIcon.Hand)
                .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode, onClick = onOpenLibrary)
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (librarySelected) DesktopReveraIcons.LibraryFilled else DesktopReveraIcons.Library,
                contentDescription = null,
                tint = if (librarySelected || titleHovered) palette.textPrimary else palette.textSecondary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = strings.t("nav.your_library"),
                color = if (librarySelected || titleHovered) palette.textPrimary else palette.textSecondary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SidebarHeaderIconButton(
                icon = DesktopReveraIcons.Add,
                label = strings.t("nav.create_playlist"),
                onClick = onCreatePlaylist,
                sizeDp = 32,
            )
            SidebarHeaderIconButton(
                icon = DesktopReveraIcons.SidebarCollapse,
                label = strings.t("nav.collapse_sidebar"),
                onClick = onToggleCollapse,
                sizeDp = 32,
            )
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

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (collapsed) Arrangement.Center else Arrangement.SpaceBetween,
    ) {
        if (!collapsed) {
            Row(
                modifier = Modifier
                    .clip(SidebarItemShape)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onBrandClick)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                DesktopReveraBrandLogo(accent = palette.accent, modifier = Modifier.size(26.dp))
                Text(
                    text = "Revera",
                    color = palette.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp,
                    maxLines = 1,
                )
            }
        }
        SidebarHeaderIconButton(
            icon = if (collapsed) DesktopReveraIcons.SidebarExpand else DesktopReveraIcons.SidebarCollapse,
            label = toggleLabel,
            onClick = onToggleCollapse,
            sizeDp = 32,
        )
    }
}

@Composable
internal fun SidebarHeaderIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    sizeDp: Int = 32,
    filled: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

    val bg = when {
        hovered -> Color.White.copy(alpha = 0.12f)
        filled -> Color.White.copy(alpha = 0.07f)
        else -> Color.Transparent
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(bg)
            .then(if (focused) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.45f), CircleShape) else Modifier)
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
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
