/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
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

@Composable
internal fun SidebarFilterChipsRow(
    activeFilter: SidebarLibraryFilter,
    hasArtists: Boolean,
    hasAlbums: Boolean,
    hasPodcasts: Boolean,
    onSelectFilter: (SidebarLibraryFilter) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scrollState = rememberScrollState()

    val chips = buildList {
        add(SidebarLibraryFilter.PLAYLISTS to strings.t("library.tab_playlists"))
        if (hasArtists || activeFilter == SidebarLibraryFilter.ARTISTS) {
            add(SidebarLibraryFilter.ARTISTS to strings.t("library.tab_artists"))
        }
        if (hasAlbums || activeFilter == SidebarLibraryFilter.ALBUMS) {
            add(SidebarLibraryFilter.ALBUMS to strings.t("library.tab_albums"))
        }
        if (hasPodcasts || activeFilter == SidebarLibraryFilter.PODCASTS) {
            add(SidebarLibraryFilter.PODCASTS to strings.t("library.tab_podcasts"))
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                if (scrollState.canScrollForward) {
                    val fadeStart = (size.width - 28.dp.toPx()).coerceAtLeast(0f)
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(Color.Black, Color.Transparent),
                            startX = fadeStart,
                            endX = size.width,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                }
            }
            .horizontalScroll(scrollState)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (activeFilter != SidebarLibraryFilter.ALL) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.10f))
                    .pointerHoverIcon(PointerIcon.Hand)
                    .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode) {
                        onSelectFilter(SidebarLibraryFilter.ALL)
                    },
            ) {
                Icon(DesktopReveraIcons.Close, strings.t("common.clear_filter"), tint = palette.textPrimary, modifier = Modifier.size(13.dp))
            }
        }
        chips.forEach { (filter, label) ->
            val selected = activeFilter == filter
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            val bg by animateColorAsState(
                targetValue = when {
                    selected -> Color.White
                    hovered -> Color.White.copy(alpha = 0.14f)
                    else -> Color.White.copy(alpha = 0.08f)
                },
                animationSpec = tween(if (palette.liteGpuMode) 0 else 130),
                label = "sidebarChipBg",
            )
            val ink = if (selected) Color(0xFF0A0A0D) else palette.textPrimary
            Box(
                modifier = Modifier
                    .clip(SidebarChipShape)
                    .background(bg)
                    .hoverable(interaction)
                    .semantics { this.selected = selected }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode) {
                        onSelectFilter(filter)
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    text = label,
                    color = ink,
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun SidebarQuickFilterBar(
    query: String,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onQueryChange: (String) -> Unit,
    showDiscoverShortcuts: Boolean,
    settings: DesktopSettings,
    currentRoute: DesktopRoute,
    whatsNewUnseen: Int,
    navigator: DesktopNavigator,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        if (expanded) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(30.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(DesktopReveraIcons.Search, null, tint = palette.textSecondary, modifier = Modifier.size(14.dp))
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text(
                            text = strings.t("sidebar.filter_library"),
                            color = palette.textMuted,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = TextStyle(
                            fontFamily = LocalTextStyle.current.fontFamily,
                            color = palette.textPrimary,
                            fontSize = 12.sp,
                        ),
                        cursorBrush = SolidColor(palette.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .reveraPressable(pressedScale = 0.90f, liteGpuMode = palette.liteGpuMode, onClick = onToggleExpand),
                ) {
                    Icon(DesktopReveraIcons.Close, strings.t("common.clear_filter"), tint = palette.textSecondary, modifier = Modifier.size(12.dp))
                }
            }
        } else {
            SidebarHeaderIconButton(
                icon = DesktopReveraIcons.Search,
                label = strings.t("sidebar.filter_library"),
                onClick = onToggleExpand,
                sizeDp = 28,
            )
            if (showDiscoverShortcuts) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (settings.showSidebarLiveRadio) {
                        SidebarMiniShortcutButton(
                            icon = DesktopReveraIcons.Radio,
                            label = strings.t("nav.live_radio"),
                            selected = currentRoute is DesktopRoute.LiveRadio,
                            onClick = { navigator.navigate(DesktopRoute.LiveRadio) },
                        )
                    }
                    if (settings.showSidebarRecents) {
                        SidebarMiniShortcutButton(
                            icon = DesktopReveraIcons.Recents,
                            label = strings.t("nav.recents"),
                            selected = currentRoute is DesktopRoute.Recents,
                            onClick = { navigator.navigate(DesktopRoute.Recents) },
                        )
                    }
                    if (settings.showSidebarRecap) {
                        SidebarMiniShortcutButton(
                            icon = DesktopReveraIcons.Recap,
                            label = strings.t("nav.recap"),
                            selected = currentRoute is DesktopRoute.Recap,
                            onClick = { navigator.navigate(DesktopRoute.Recap) },
                        )
                    }
                    if (settings.showSidebarWhatsNew) {
                        SidebarMiniShortcutButton(
                            icon = DesktopReveraIcons.WhatsNew,
                            label = strings.t("nav.whats_new"),
                            selected = currentRoute is DesktopRoute.WhatsNew,
                            showDot = whatsNewUnseen > 0,
                            onClick = { navigator.navigate(DesktopRoute.WhatsNew) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SidebarMiniShortcutButton(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    showDot: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(if (selected) Color.White.copy(alpha = 0.14f) else if (hovered) Color.White.copy(alpha = 0.08f) else Color.Transparent)
            .hoverable(interaction)
            .semantics { contentDescription = label; this.selected = selected }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClick),
    ) {
        Icon(icon, null, tint = if (selected) palette.accent else if (hovered) palette.textPrimary else palette.textSecondary, modifier = Modifier.size(15.dp))
        if (showDot) {
            Box(Modifier.align(Alignment.TopEnd).padding(4.dp).size(5.dp).clip(CircleShape).background(palette.accent))
        }
    }
}

@Composable
internal fun SidebarDiscoverBlock(
    collapsed: Boolean,
    currentRoute: DesktopRoute,
    settings: DesktopSettings,
    whatsNewUnseen: Int,
    navigator: DesktopNavigator,
) {
    val strings = LocalReveraStrings.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Spacer(Modifier.height(if (collapsed) 2.dp else 4.dp))
        if (settings.showSidebarWhatsNew) {
            SidebarNavItem(
                label = strings.t("nav.whats_new"),
                icon = DesktopReveraIcons.WhatsNew,
                selected = currentRoute is DesktopRoute.WhatsNew,
                collapsed = collapsed,
                primary = false,
                showUnreadDot = whatsNewUnseen > 0,
                onClick = { navigator.navigate(DesktopRoute.WhatsNew) },
            )
        }
        if (settings.showSidebarLiveRadio) {
            SidebarNavItem(
                label = strings.t("nav.live_radio"),
                icon = DesktopReveraIcons.Radio,
                selected = currentRoute is DesktopRoute.LiveRadio,
                collapsed = collapsed,
                primary = false,
                onClick = { navigator.navigate(DesktopRoute.LiveRadio) },
            )
        }
        if (settings.showSidebarRecents) {
            SidebarNavItem(
                label = strings.t("nav.recents"),
                icon = DesktopReveraIcons.Recents,
                selected = currentRoute is DesktopRoute.Recents,
                collapsed = collapsed,
                primary = false,
                onClick = { navigator.navigate(DesktopRoute.Recents) },
            )
        }
        if (settings.showSidebarRecap) {
            SidebarNavItem(
                label = strings.t("nav.recap"),
                icon = DesktopReveraIcons.Recap,
                selected = currentRoute is DesktopRoute.Recap,
                collapsed = collapsed,
                primary = false,
                onClick = { navigator.navigate(DesktopRoute.Recap) },
            )
        }
    }
}
