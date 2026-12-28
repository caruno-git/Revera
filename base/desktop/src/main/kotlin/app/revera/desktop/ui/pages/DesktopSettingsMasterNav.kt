/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Tune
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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable

private val NavItemShape = RoundedCornerShape(10.dp)

internal enum class SettingsCategory(val labelKey: String) {
    ACCOUNT("settings.tab_account"),
    APPEARANCE("settings.tab_appearance"),
    PLAYBACK_AUDIO("panel.dsp_title"),
    LYRICS_TRANSLATION("panel.lyrics_title"),
    LIBRARY_STORAGE("settings.tab_library_storage"),
    EXTENSIONS("settings.tab_extensions"),
    SYSTEM_ABOUT("settings.tab_app"),
}

internal fun SettingsCategory.label(strings: ReveraStrings): String = when (this) {
    SettingsCategory.PLAYBACK_AUDIO -> if (strings.isRussian) "\u0417\u0432\u0443\u043A \u0438 \u043F\u043B\u0435\u0435\u0440" else "Playback & Audio"
    SettingsCategory.LYRICS_TRANSLATION -> if (strings.isRussian) "\u0422\u0435\u043A\u0441\u0442\u044B \u043F\u0435\u0441\u0435\u043D" else "Lyrics & Translation"
    SettingsCategory.SYSTEM_ABOUT -> if (strings.isRussian) "\u0421\u0438\u0441\u0442\u0435\u043C\u0430" else "System & About"
    else -> strings.t(labelKey)
}

internal fun SettingsCategory.icon(): ImageVector = when (this) {
    SettingsCategory.ACCOUNT -> Icons.Rounded.Person
    SettingsCategory.APPEARANCE -> Icons.Rounded.Palette
    SettingsCategory.PLAYBACK_AUDIO -> Icons.Rounded.GraphicEq
    SettingsCategory.LYRICS_TRANSLATION -> DesktopReveraIcons.Lyrics
    SettingsCategory.LIBRARY_STORAGE -> Icons.Rounded.FolderOpen
    SettingsCategory.EXTENSIONS -> Icons.Rounded.Extension
    SettingsCategory.SYSTEM_ABOUT -> Icons.Rounded.Tune
}

@Composable
internal fun SettingsMasterNavRail(
    activeCategory: SettingsCategory,
    searchQuery: String,
    onSelectCategory: (SettingsCategory) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    topPadding: Dp,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val railScroll = rememberScrollState()
    val searchActive = searchQuery.isNotBlank()

    Column(
        modifier = modifier
            .width(248.dp)
            .fillMaxHeight()
            .verticalScroll(railScroll)
            .padding(start = 16.dp, end = 14.dp, top = topPadding, bottom = bottomPadding),
    ) {
        Text(
            text = strings.t("settings.title"),
            color = palette.textPrimary,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.4).sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        Spacer(Modifier.height(12.dp))
        SettingsSearchPill(
            query = searchQuery,
            onQueryChange = onSearchQueryChange,
            onClear = onClearSearch,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(14.dp))
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            SettingsCategory.entries.forEach { category ->
                SettingsRailNavItem(
                    label = category.label(strings),
                    icon = category.icon(),
                    selected = !searchActive && category == activeCategory,
                    onClick = { onSelectCategory(category) },
                )
            }
        }
    }
}

@Composable
private fun SettingsRailNavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

    val bgColor by animateColorAsState(
        targetValue = when {
            selected -> palette.surfaceRaised
            hovered -> palette.surfaceHover.copy(alpha = 0.55f)
            else -> Color.Transparent
        },
        animationSpec = if (palette.liteGpuMode) snap() else tween(120, easing = ReveraEaseOut),
        label = "railNavBg",
    )
    val contentColor = when {
        selected -> palette.textPrimary
        hovered -> palette.textPrimary
        else -> palette.textSecondary
    }
    val iconColor = when {
        selected -> palette.accent
        hovered -> palette.textPrimary
        else -> palette.textMuted
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .clip(NavItemShape)
            .background(bgColor)
            .then(if (isKeyboardFocusVisible(focused)) Modifier.border(2.dp, palette.accent, NavItemShape) else Modifier)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .semantics { this.selected = selected }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.99f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconColor,
            modifier = Modifier.size(17.dp),
        )
        Text(
            text = label,
            color = contentColor,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun SettingsNarrowHeader(
    activeCategory: SettingsCategory,
    searchQuery: String,
    onSelectCategory: (SettingsCategory) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    topPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val searchActive = searchQuery.isNotBlank()

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = topPadding, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = strings.t("settings.title"),
                color = palette.textPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.4).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            SettingsSearchPill(
                query = searchQuery,
                onQueryChange = onSearchQueryChange,
                onClear = onClearSearch,
                modifier = Modifier.widthIn(min = 176.dp, max = 256.dp),
            )
        }

        if (!searchActive) {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SettingsCategory.entries.forEach { category ->
                    SettingsNarrowTab(
                        label = category.label(strings),
                        selected = category == activeCategory,
                        onClick = { onSelectCategory(category) },
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(palette.separator),
        )
    }
}

@Composable
private fun SettingsNarrowTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }

    val bgColor by animateColorAsState(
        targetValue = when {
            selected -> palette.surfaceHover
            hovered -> palette.surfaceRaised
            else -> palette.surface
        },
        animationSpec = if (palette.liteGpuMode) snap() else tween(120, easing = ReveraEaseOut),
        label = "narrowTabBg",
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(NavItemShape)
            .background(bgColor)
            .then(
                when {
                    isKeyboardFocusVisible(focused) -> Modifier.border(2.dp, palette.accent, NavItemShape)
                    palette.isAmoled -> Modifier.border(1.dp, palette.border, NavItemShape)
                    else -> Modifier
                },
            )
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .semantics { this.selected = selected }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 7.dp),
    ) {
        Text(
            text = label,
            color = if (selected) palette.textPrimary else palette.textSecondary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            softWrap = false,
            maxLines = 1,
        )
    }
}

@Composable
internal fun SettingsDetailHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    Text(
        text = title,
        color = palette.textPrimary,
        fontSize = 20.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.3).sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(start = 4.dp, bottom = 2.dp),
    )
}
