/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.revera.desktop.audio.AutoEqCatalogLoader
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAutoEqProfile
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private const val MAX_VISIBLE_PROFILES = 60

@Composable
internal fun AutoEqBrowserSection(
    services: DesktopAppServices,
    activeProfileName: String?,
    onSelectProfile: (DesktopAutoEqProfile) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    var profiles by remember { mutableStateOf<List<DesktopAutoEqProfile>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var reloadNonce by remember { mutableStateOf(0) }
    val listState = rememberLazyListState()

    LaunchedEffect(reloadNonce) {
        loading = true
        loadError = null
        try {
            profiles = withContext(Dispatchers.IO) { services.autoEqCatalog() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = e.message ?: "Could not load headphone catalog."
        } finally {
            loading = false
        }
    }

    val filtered = remember(profiles, query) {
        AutoEqCatalogLoader.search(profiles, query)
    }
    val visible = remember(filtered) {
        if (filtered.size > MAX_VISIBLE_PROFILES) filtered.subList(0, MAX_VISIBLE_PROFILES) else filtered
    }

    val containerShape = RoundedCornerShape(8.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(containerShape)
            .background(palette.surfaceRaised)
            .border(1.dp, palette.border, containerShape)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DesktopTextInputBox(
            value = query,
            onValueChange = { query = it },
            placeholder = "Search headphone model or source...",
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = palette.textMuted,
                    modifier = Modifier.size(16.dp),
                )
            },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    DesktopIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "Clear search",
                        onClick = { query = "" },
                        size = 22.dp,
                        iconSize = 14.dp,
                    )
                }
            } else {
                null
            },
        )

        val currentError = loadError
        when {
            loading -> {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = palette.accent,
                        strokeWidth = 2.dp,
                        trackColor = palette.border,
                        gapSize = 0.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Loading AutoEQ catalog...", color = palette.textMuted, fontSize = 12.sp)
                }
            }

            currentError != null -> {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(currentError, color = palette.destructive, fontSize = 12.sp)
                    DesktopDspActionButton(
                        label = "Retry",
                        onClick = { reloadNonce += 1 },
                    )
                }
            }

            filtered.isEmpty() -> {
                Text(
                    text = if (profiles.isEmpty()) {
                        "No bundled headphone profiles available. Use Import GraphicEQ to load a custom profile."
                    } else {
                        "No headphone profiles match \"$query\"."
                    },
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 10.dp),
                )
            }

            else -> {
                Text(
                    text = if (filtered.size > MAX_VISIBLE_PROFILES) {
                        "Showing $MAX_VISIBLE_PROFILES of ${filtered.size} profiles. Narrow your search."
                    } else {
                        "${filtered.size} profiles"
                    },
                    color = palette.textMuted,
                    fontSize = 11.sp,
                )
                Box(modifier = Modifier.fillMaxWidth().height(200.dp)) {
                    LazyColumn(
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(
                            count = visible.size,
                            key = { idx -> "${visible[idx].name}|${visible[idx].source}|$idx" },
                        ) { idx ->
                            val profile = visible[idx]
                            val isSelected = profile.name.equals(activeProfileName, ignoreCase = true)
                            AutoEqProfileRow(
                                profile = profile,
                                selected = isSelected,
                                onClick = { onSelectProfile(profile) },
                            )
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
private fun AutoEqProfileRow(
    profile: DesktopAutoEqProfile,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(6.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                when {
                    selected -> palette.accent.copy(alpha = 0.14f)
                    hovered -> palette.surfaceHover
                    else -> Color.Transparent
                },
            )
            .hoverable(interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = profile.name,
                color = if (selected) palette.accent else palette.textPrimary,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = String.format(Locale.ROOT, "%s  |  Preamp %+.1f dB", profile.source, profile.preampDb),
                color = palette.textMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "Active profile",
                tint = palette.accent,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
internal fun DesktopGraphicEqImportDialog(
    services: DesktopAppServices,
    onDismiss: () -> Unit,
    onImport: (DesktopAutoEqProfile) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var rawText by remember { mutableStateOf("") }
    var fileError by remember { mutableStateOf<String?>(null) }

    val parsed = remember(name, rawText) {
        if (rawText.isBlank()) null else AutoEqCatalogLoader.parseGraphicEq(name, rawText)
    }

    Dialog(onDismissRequest = onDismiss) {
        val dialogShape = RoundedCornerShape(12.dp)
        Surface(
            color = palette.surface,
            shape = dialogShape,
            border = BorderStroke(1.dp, palette.border),
            modifier = Modifier.widthIn(min = 380.dp, max = 520.dp),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Import AutoEQ GraphicEQ",
                        color = palette.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    DesktopIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "Close dialog",
                        onClick = onDismiss,
                        size = 28.dp,
                        iconSize = 18.dp,
                    )
                }

                Text(
                    text = "Paste an AutoEQ GraphicEQ export or load a .txt file. Frequencies are interpolated onto the 10-band equalizer.",
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DesktopTextInputBox(
                        value = name,
                        onValueChange = { name = it },
                        placeholder = "Profile name (optional)",
                        modifier = Modifier.weight(1f),
                    )
                    Surface(
                        color = palette.surfaceRaised,
                        shape = RoundedCornerShape(7.dp),
                        border = BorderStroke(1.dp, palette.border),
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable(role = Role.Button) {
                                scope.launch {
                                    fileError = null
                                    try {
                                        val picked = withContext(Dispatchers.IO) {
                                            services.os.pickFile("Select GraphicEQ file", listOf("txt"))
                                        }
                                        if (picked != null && picked.isFile) {
                                            val content = withContext(Dispatchers.IO) {
                                                picked.readText(Charsets.UTF_8)
                                            }
                                            rawText = content
                                            if (name.isBlank()) {
                                                name = picked.nameWithoutExtension
                                            }
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        fileError = e.message ?: "Failed to read file."
                                    }
                                }
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                tint = palette.textSecondary,
                                modifier = Modifier.size(15.dp),
                            )
                            Text("Load File", color = palette.textPrimary, fontSize = 12.sp)
                        }
                    }
                }

                DesktopTextInputBox(
                    value = rawText,
                    onValueChange = {
                        rawText = it
                        fileError = null
                    },
                    placeholder = "Preamp: -4.2 dB\nGraphicEQ: 25 2.1; 40 1.8; 63 1.0; ...",
                    singleLine = false,
                    minHeightDp = 120,
                )

                val activeFileError = fileError
                if (activeFileError != null) {
                    Text(activeFileError, color = palette.destructive, fontSize = 12.sp)
                } else if (rawText.isNotBlank() && parsed == null) {
                    Text(
                        text = "Invalid GraphicEQ format. Expected a 'GraphicEQ: freq dB; ...' line with at least 2 distinct positive frequencies.",
                        color = palette.destructive,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                } else if (parsed != null) {
                    val bandsSummary = parsed.gainsDb.joinToString("  ") {
                        String.format(Locale.ROOT, "%+.1f", it)
                    }
                    Surface(
                        color = palette.surfaceRaised,
                        shape = RoundedCornerShape(7.dp),
                        border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = String.format(
                                    Locale.ROOT,
                                    "Ready: %s (Preamp %+.1f dB)",
                                    parsed.name,
                                    parsed.preampDb,
                                ),
                                color = palette.accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "10-band dB: $bandsSummary",
                                color = palette.textSecondary,
                                fontSize = 11.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DesktopDspActionButton(label = "Cancel", onClick = onDismiss)
                    Spacer(Modifier.width(8.dp))
                    if (parsed != null) {
                        DesktopDspActionButton(
                            label = "Apply Profile",
                            emphasized = true,
                            onClick = {
                                onImport(parsed)
                                onDismiss()
                            },
                        )
                    } else {
                        Surface(
                            color = palette.surfaceRaised,
                            shape = RoundedCornerShape(7.dp),
                            border = BorderStroke(1.dp, palette.border.copy(alpha = 0.5f)),
                        ) {
                            Text(
                                text = "Apply Profile",
                                color = palette.textMuted.copy(alpha = 0.55f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopTextInputBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    minHeightDp: Int = 34,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    val shape = RoundedCornerShape(7.dp)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(minHeightDp.dp)
            .clip(shape)
            .background(palette.page)
            .border(1.dp, palette.border, shape)
            .padding(horizontal = 10.dp, vertical = if (singleLine) 0.dp else 8.dp),
        verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (leadingIcon != null) {
            leadingIcon()
        }
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    maxLines = if (singleLine) 1 else 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                textStyle = TextStyle(
                    fontFamily = LocalTextStyle.current.fontFamily,
                    color = palette.textPrimary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                ),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (trailingIcon != null) {
            trailingIcon()
        }
    }
}
