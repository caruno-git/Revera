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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback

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
    val clearLabel = strings.t("common.clear_filter")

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

    val fadeEdgeModifier = if (palette.liteGpuMode) {
        Modifier
    } else {
        Modifier
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                if (scrollState.canScrollForward) {
                    val fadeStart = (size.width - 36.dp.toPx()).coerceAtLeast(0f)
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
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(fadeEdgeModifier)
            .horizontalScroll(scrollState)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (activeFilter != SidebarLibraryFilter.ALL) {
            val clearInteraction = remember { MutableInteractionSource() }
            val clearHovered by clearInteraction.collectIsHoveredAsState()
            var clearFocused by remember { mutableStateOf(false) }
            val showClearFocus = isKeyboardFocusVisible(clearFocused)
            TopBarTooltip(text = clearLabel) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(if (clearHovered) palette.surfaceHover else palette.surfaceRaised)
                        .then(if (showClearFocus) Modifier.border(2.dp, palette.accent, CircleShape) else Modifier)
                        .hoverable(clearInteraction)
                        .onFocusChanged { clearFocused = it.isFocused }
                        .semantics { contentDescription = clearLabel }
                        .pointerHoverIcon(PointerIcon.Hand)
                        .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode) {
                            onSelectFilter(SidebarLibraryFilter.ALL)
                        },
                ) {
                    Icon(DesktopReveraIcons.Close, null, tint = palette.textPrimary, modifier = Modifier.size(14.dp))
                }
            }
        }
        chips.forEach { (filter, label) ->
            val selected = activeFilter == filter
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            var focused by remember { mutableStateOf(false) }
            val showFocus = isKeyboardFocusVisible(focused)
            val bg by animateColorAsState(
                targetValue = when {
                    selected -> Color.White
                    hovered -> palette.surfaceHover
                    else -> palette.surfaceRaised
                },
                animationSpec = tween(if (palette.liteGpuMode) 0 else 130, easing = ReveraEaseOut),
                label = "sidebarChipBg",
            )
            val ink = if (selected) Color(0xFF0A0A0D) else palette.textPrimary
            val borderMod = if (showFocus) {
                Modifier.border(2.dp, palette.accent, CircleShape)
            } else {
                Modifier
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .height(34.dp)
                    .clip(CircleShape)
                    .background(bg)
                    .then(borderMod)
                    .hoverable(interaction)
                    .onFocusChanged { focused = it.isFocused }
                    .semantics { this.selected = selected }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode) {
                        onSelectFilter(filter)
                    }
                    .padding(horizontal = 10.dp),
            ) {
                Text(
                    text = label,
                    color = ink,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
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
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val filterPlaceholder = strings.t("sidebar.filter_library")
    val clearLabel = strings.t("common.clear_filter")

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        if (expanded) {
            val focusRequester = remember { FocusRequester() }
            var inputFocused by remember { mutableStateOf(false) }
            val trackFocus = rememberDesktopTextInputFocusCallback { inputFocused = it }
            LaunchedEffect(Unit) {
                runCatching { focusRequester.requestFocus() }
            }
            val fieldBg = when {
                palette.isImmersive -> Color.White.copy(alpha = if (inputFocused) 0.11f else 0.08f)
                else -> palette.surfaceRaised
            }
            val fieldBorder = if (inputFocused) {
                Modifier.border(2.dp, palette.accent, SidebarChipShape)
            } else {
                Modifier
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .clip(SidebarChipShape)
                    .background(fieldBg)
                    .then(fieldBorder)
                    .padding(start = 10.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = DesktopReveraIcons.Search,
                    contentDescription = null,
                    tint = if (inputFocused || query.isNotEmpty()) palette.textPrimary else palette.textSecondary,
                    modifier = Modifier.size(15.dp),
                )
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text(
                            text = filterPlaceholder,
                            color = palette.textSecondary,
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                            .onFocusChanged { trackFocus(it.isFocused) }
                            .semantics { contentDescription = filterPlaceholder }
                            .onPreviewKeyEvent { event ->
                                if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                                    if (query.isNotEmpty()) onQueryChange("") else onToggleExpand()
                                    true
                                } else {
                                    false
                                }
                            },
                    )
                }
                val closeInteraction = remember { MutableInteractionSource() }
                val closeHovered by closeInteraction.collectIsHoveredAsState()
                var closeFocused by remember { mutableStateOf(false) }
                val showCloseFocus = isKeyboardFocusVisible(closeFocused)
                TopBarTooltip(text = clearLabel) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(if (closeHovered) palette.surfaceHover else Color.Transparent)
                            .then(if (showCloseFocus) Modifier.border(2.dp, palette.accent, CircleShape) else Modifier)
                            .hoverable(closeInteraction)
                            .onFocusChanged { closeFocused = it.isFocused }
                            .semantics { contentDescription = clearLabel }
                            .pointerHoverIcon(PointerIcon.Hand)
                            .reveraPressable(pressedScale = 0.90f, liteGpuMode = palette.liteGpuMode) {
                                if (query.isNotEmpty()) onQueryChange("") else onToggleExpand()
                            },
                    ) {
                        Icon(DesktopReveraIcons.Close, null, tint = palette.textSecondary, modifier = Modifier.size(14.dp))
                    }
                }
            }
        } else {
            val triggerInteraction = remember { MutableInteractionSource() }
            val triggerHovered by triggerInteraction.collectIsHoveredAsState()
            var triggerFocused by remember { mutableStateOf(false) }
            val showTriggerFocus = isKeyboardFocusVisible(triggerFocused)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .clip(SidebarChipShape)
                    .background(if (triggerHovered) palette.surfaceHover.copy(alpha = 0.72f) else Color.Transparent)
                    .then(if (showTriggerFocus) Modifier.border(2.dp, palette.accent, SidebarChipShape) else Modifier)
                    .hoverable(triggerInteraction)
                    .onFocusChanged { triggerFocused = it.isFocused }
                    .semantics { contentDescription = filterPlaceholder }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .reveraPressable(pressedScale = 0.98f, liteGpuMode = palette.liteGpuMode, onClick = onToggleExpand)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = DesktopReveraIcons.Search,
                    contentDescription = null,
                    tint = if (triggerHovered) palette.textPrimary else palette.textSecondary,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = filterPlaceholder,
                    color = if (triggerHovered) palette.textPrimary else palette.textMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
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
