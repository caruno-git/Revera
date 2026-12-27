/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.DesktopAppLanguage
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback
import java.util.Locale

private val PickerTriggerShape = RoundedCornerShape(6.dp)
private val PickerSearchShape = RoundedCornerShape(6.dp)
private val PickerItemShape = RoundedCornerShape(5.dp)

private data class LanguageEntry(
    val tag: String,
    val primaryLabel: String,
    val secondaryLabel: String?,
    val searchHaystack: String,
)

@Composable
internal fun DesktopLanguagePickerButton(
    selectedTag: String,
    systemSubtitle: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val normalizedSelected = remember(selectedTag) { DesktopAppLanguage.normalizeSetting(selectedTag) }
    var expanded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }

    val triggerInteraction = remember { MutableInteractionSource() }
    val triggerHovered by triggerInteraction.collectIsHoveredAsState()
    val systemLabel = strings.t("lang.system")
    val activeLabel = remember(normalizedSelected, systemLabel) {
        if (normalizedSelected == DesktopAppLanguage.SYSTEM) systemLabel else DesktopAppLanguage.nativeName(normalizedSelected)
    }

    val allEntries = remember(systemLabel, systemSubtitle) {
        DesktopAppLanguage.AVAILABLE.map { tag ->
            if (tag == DesktopAppLanguage.SYSTEM) {
                LanguageEntry(
                    tag = tag,
                    primaryLabel = systemLabel,
                    secondaryLabel = systemSubtitle,
                    searchHaystack = "$systemLabel $systemSubtitle system auto default".lowercase(Locale.ROOT),
                )
            } else {
                val native = DesktopAppLanguage.nativeName(tag)
                val english = DesktopAppLanguage.englishName(tag)
                val secondary = english.takeUnless { it.equals(native, ignoreCase = true) }
                LanguageEntry(
                    tag = tag,
                    primaryLabel = native,
                    secondaryLabel = secondary,
                    searchHaystack = "$native $english $tag".lowercase(Locale.ROOT),
                )
            }
        }
    }

    val trimmedQuery = query.trim().lowercase(Locale.ROOT)
    val filteredEntries = remember(allEntries, trimmedQuery) {
        if (trimmedQuery.isEmpty()) {
            allEntries
        } else {
            allEntries.filter { it.searchHaystack.contains(trimmedQuery) }
        }
    }

    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .widthIn(min = 148.dp, max = 230.dp)
                .height(34.dp)
                .clip(PickerTriggerShape)
                .background(if (triggerHovered || expanded) Color.White.copy(alpha = 0.13f) else Color.White.copy(alpha = 0.08f))
                .border(1.dp, if (expanded) palette.accent.copy(alpha = 0.65f) else palette.border, PickerTriggerShape)
                .hoverable(triggerInteraction)
                .pointerHoverIcon(PointerIcon.Hand)
                .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode) {
                    query = ""
                    expanded = true
                }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = activeLabel,
                color = palette.textPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(16.dp),
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = palette.surfaceRaised,
        ) {
            Column(
                modifier = Modifier
                    .width(296.dp)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LanguageSearchBox(
                    query = query,
                    placeholder = strings.t("settings.language_search"),
                    onQueryChange = { query = it },
                    onClear = { query = "" },
                )
                HorizontalDivider(color = palette.border.copy(alpha = 0.65f), thickness = 1.dp)

                val listState = rememberLazyListState()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(308.dp),
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(end = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        items(filteredEntries, key = { it.tag }) { entry ->
                            LanguagePickerRow(
                                entry = entry,
                                selected = entry.tag.equals(normalizedSelected, ignoreCase = true),
                                onClick = {
                                    expanded = false
                                    onSelect(entry.tag)
                                },
                            )
                            if (trimmedQuery.isEmpty() && entry.tag == DesktopAppLanguage.SYSTEM) {
                                HorizontalDivider(
                                    color = palette.border.copy(alpha = 0.5f),
                                    thickness = 1.dp,
                                    modifier = Modifier.padding(vertical = 4.dp, horizontal = 4.dp),
                                )
                            }
                        }
                    }
                    VerticalScrollbar(
                        adapter = rememberScrollbarAdapter(listState),
                        style = desktopScrollbarStyle(palette),
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .fillMaxHeight()
                            .padding(vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun LanguageSearchBox(
    query: String,
    placeholder: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val trackFocus = rememberDesktopTextInputFocusCallback()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp)
            .clip(PickerSearchShape)
            .background(Color.White.copy(alpha = 0.07f))
            .border(1.dp, palette.border.copy(alpha = 0.7f), PickerSearchShape)
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Rounded.Search, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(15.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(placeholder, color = palette.textMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(fontFamily = LocalTextStyle.current.fontFamily, color = palette.textPrimary, fontSize = 12.sp),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { trackFocus(it.isFocused) }
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key == Key.Escape && query.isNotEmpty()) {
                            onClear()
                            true
                        } else {
                            false
                        }
                    },
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(15.dp).pointerHoverIcon(PointerIcon.Hand).clickable(role = Role.Button, onClick = onClear),
            )
        }
    }
}

@Composable
private fun LanguagePickerRow(
    entry: LanguageEntry,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg = when {
        selected -> palette.accent.copy(alpha = 0.16f)
        hovered -> Color.White.copy(alpha = 0.08f)
        else -> Color.Transparent
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(PickerItemShape)
            .background(bg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.primaryLabel,
                color = if (selected) palette.accent else palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!entry.secondaryLabel.isNullOrBlank()) {
                Spacer(Modifier.height(1.dp))
                Text(
                    text = entry.secondaryLabel,
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
