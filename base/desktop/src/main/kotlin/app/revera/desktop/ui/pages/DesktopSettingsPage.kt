/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioQuality
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopThemeMode
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.launch

private enum class SettingsCategory(
    val label: String,
    val icon: ImageVector,
) {
    ACCOUNT("Account", Icons.Rounded.AccountCircle),
    APPEARANCE("Appearance", Icons.Rounded.Visibility),
    AUDIO("Audio & Playback", Icons.Rounded.GraphicEq),
    LYRICS("Lyrics", Icons.Rounded.Lyrics),
    STORAGE("Storage & Downloads", Icons.Rounded.Storage),
    SYSTEM("System & Diagnostics", Icons.Rounded.Settings),
}

@Composable
fun DesktopSettingsPage(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenWelcome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val settings by services.settings.settings.collectAsState()
    var activeCategory by remember { mutableStateOf(SettingsCategory.ACCOUNT) }
    val scrollState = rememberScrollState()

    LaunchedEffect(activeCategory) {
        scrollState.scrollTo(0)
    }

    Row(
        modifier = modifier
            .fillMaxSize()
            .background(palette.page),
    ) {
        Column(
            modifier = Modifier
                .width(232.dp)
                .fillMaxHeight()
                .background(palette.surface)
                .padding(horizontal = 14.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Settings",
                color = palette.textPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(8.dp))
            SettingsCategory.entries.forEach { category ->
                SettingsCategoryRailItem(
                    category = category,
                    selected = activeCategory == category,
                    onClick = { activeCategory = category },
                )
            }
        }

        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(palette.border),
        )

        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(start = 26.dp, end = 32.dp, top = 22.dp, bottom = 36.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Text(
                    text = activeCategory.label,
                    color = palette.textPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                )

                when (activeCategory) {
                    SettingsCategory.ACCOUNT -> AccountSettingsSection(
                        settings = settings,
                        services = services,
                        navigator = navigator,
                        onOpenWelcome = onOpenWelcome,
                    )

                    SettingsCategory.APPEARANCE -> AppearanceSettingsSection(
                        settings = settings,
                        services = services,
                    )

                    SettingsCategory.AUDIO -> AudioPlaybackSettingsSection(
                        settings = settings,
                        services = services,
                        navigator = navigator,
                    )

                    SettingsCategory.LYRICS -> LyricsSettingsSection(
                        settings = settings,
                        services = services,
                        navigator = navigator,
                    )

                    SettingsCategory.STORAGE -> StorageSettingsSection(
                        settings = settings,
                        services = services,
                        navigator = navigator,
                    )

                    SettingsCategory.SYSTEM -> SystemDiagnosticsSettingsSection(
                        settings = settings,
                        services = services,
                        navigator = navigator,
                    )
                }
            }

            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(scrollState),
                style = desktopScrollbarStyle(palette),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 3.dp),
            )
        }
    }
}

@Composable
private fun SettingsCategoryRailItem(
    category: SettingsCategory,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(
                when {
                    selected -> palette.accent.copy(alpha = 0.16f)
                    hovered -> palette.surfaceHover
                    else -> Color.Transparent
                },
            )
            .hoverable(interaction)
            .clickable(onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = category.icon,
            contentDescription = null,
            tint = if (selected) palette.accent else palette.textSecondary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = category.label,
            color = if (selected) palette.textPrimary else palette.textSecondary,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AppearanceSettingsSection(
    settings: DesktopSettings,
    services: DesktopAppServices,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()

    SettingsSectionCard(
        title = "Theme & Accent",
        subtitle = "Surface palette and accent color across all desktop panes.",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Theme Mode",
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DesktopThemeMode.entries.forEach { mode ->
                    DesktopFilterChip(
                        label = when (mode) {
                            DesktopThemeMode.DARK -> "Dark"
                            DesktopThemeMode.AMOLED -> "AMOLED Black"
                            DesktopThemeMode.IMMERSIVE -> "Immersive"
                        },
                        selected = settings.themeMode == mode,
                        onClick = {
                            scope.launch { services.settings.update { it.copy(themeMode = mode) } }
                        },
                    )
                }
            }
        }

        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Accent Color",
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DESKTOP_ACCENT_PRESETS.forEach { preset ->
                    AccentSwatchChip(
                        preset = preset,
                        selected = settings.accentArgb == preset.argb,
                        onClick = {
                            scope.launch { services.settings.update { it.copy(accentArgb = preset.argb) } }
                        },
                    )
                }
            }
        }

        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))

        SettingsToggleRow(
            title = "Lite GPU Mode",
            description = "Reduce heavy visual effects and dynamic backdrop compositing on low-power GPUs.",
            checked = settings.liteGpuMode,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(liteGpuMode = enabled) } }
            },
        )
    }
}

@Composable
private fun AudioPlaybackSettingsSection(
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()

    SettingsSectionCard(
        title = "Streaming & Playback",
        subtitle = "Quality selection, queue prefetching, and listen state sync.",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Audio Quality",
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DesktopAudioQuality.entries.forEach { quality ->
                    DesktopFilterChip(
                        label = when (quality) {
                            DesktopAudioQuality.AUTO -> "Auto"
                            DesktopAudioQuality.LOW -> "Low"
                            DesktopAudioQuality.NORMAL -> "Normal"
                            DesktopAudioQuality.HIGH -> "High"
                            DesktopAudioQuality.LOSSLESS -> "Lossless"
                        },
                        selected = settings.audioQuality == quality,
                        onClick = {
                            scope.launch { services.settings.update { it.copy(audioQuality = quality) } }
                        },
                    )
                }
            }
        }

        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))

        SettingsToggleRow(
            title = "Listen Sync",
            description = "Keep playback history and active device presence synchronized with your connected account.",
            checked = settings.listenSyncEnabled,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(listenSyncEnabled = enabled) } }
            },
        )

        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))

        SettingsToggleRow(
            title = "Data Saver",
            description = "Prefer lower bitrates and limit background pre-fetching on metered networks.",
            checked = settings.dataSaverEnabled,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(dataSaverEnabled = enabled) } }
            },
        )

        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Queue Prefetch Depth",
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = "Number of upcoming tracks resolved ahead for gapless transitions.",
                color = palette.textSecondary,
                fontSize = 12.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1, 2, 3).forEach { depth ->
                    DesktopFilterChip(
                        label = if (depth == 1) "1 track" else "$depth tracks",
                        selected = settings.prefetchDepth == depth,
                        onClick = {
                            scope.launch { services.settings.update { it.copy(prefetchDepth = depth) } }
                        },
                    )
                }
            }
        }

        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = "Equalizer, AutoEQ & DSP",
                    color = palette.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "Adjust 10-band EQ, AutoEQ headphone profiles, spatial width, reverb, speed, pitch, and normalization.",
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                )
            }
            DesktopPrimaryButton(
                label = "Open Audio & DSP Panel",
                icon = Icons.Rounded.Tune,
                onClick = { navigator.openRightPanel(DesktopRightPanel.DSP) },
            )
        }
    }
}
