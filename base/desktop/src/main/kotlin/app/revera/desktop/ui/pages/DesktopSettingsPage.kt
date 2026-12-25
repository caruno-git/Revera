/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Image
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
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioQuality
import app.revera.desktop.contracts.DesktopFontChoice
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopThemeMode
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.rememberDesktopFileImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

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

private val LOOK_MODE_ORDER = listOf(
    DesktopThemeMode.DARK to "Classic (Spotify)",
    DesktopThemeMode.IMMERSIVE to "Immersive (Glass + Mesh)",
    DesktopThemeMode.AMOLED to "AMOLED True Black",
)

private val FONT_CHOICE_LABELS = listOf(
    DesktopFontChoice.MANROPE to "Manrope (Classic)",
    DesktopFontChoice.INTER to "Inter (Immersive)",
    DesktopFontChoice.SYSTEM to "System Default",
)

private const val MIN_WALLPAPER_DIM = 20
private const val MAX_WALLPAPER_DIM = 92
private const val MAX_WALLPAPER_BLUR_DP = 24

@Composable
fun DesktopSettingsPage(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenWelcome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val settings by services.settings.settings.collectAsState()
    var activeCategory by remember { mutableStateOf(SettingsCategory.APPEARANCE) }
    val scrollState = rememberScrollState()

    LaunchedEffect(activeCategory) { scrollState.scrollTo(0) }

    Row(modifier = modifier.fillMaxSize().background(palette.pageFill)) {
        Column(
            modifier = Modifier
                .width(236.dp)
                .fillMaxHeight()
                .background(if (palette.isImmersive) palette.glassFill.copy(alpha = 0.50f) else palette.surface)
                .padding(horizontal = 14.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Settings",
                color = palette.textPrimary,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(10.dp))
            SettingsCategory.entries.forEach { category ->
                SettingsCategoryRailItem(category, activeCategory == category) { activeCategory = category }
            }
        }

        Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(palette.separator))

        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(start = 28.dp, end = 34.dp, top = 24.dp, bottom = 40.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Text(
                    text = activeCategory.label,
                    color = palette.textPrimary,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.4).sp,
                )

                when (activeCategory) {
                    SettingsCategory.ACCOUNT -> AccountSettingsSection(settings, services, navigator, onOpenWelcome)
                    SettingsCategory.APPEARANCE -> AppearanceSettingsSection(settings, services, navigator)
                    SettingsCategory.AUDIO -> AudioPlaybackSettingsSection(settings, services, navigator)
                    SettingsCategory.LYRICS -> LyricsSettingsSection(settings, services, navigator)
                    SettingsCategory.STORAGE -> StorageSettingsSection(settings, services, navigator)
                    SettingsCategory.SYSTEM -> SystemDiagnosticsSettingsSection(settings, services, navigator)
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
            .clip(RoundedCornerShape(10.dp))
            .background(
                when {
                    selected -> palette.accent.copy(alpha = 0.16f)
                    hovered -> Color.White.copy(alpha = 0.08f)
                    else -> Color.Transparent
                },
            )
            .hoverable(interaction)
            .clickable(onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(category.icon, contentDescription = null, tint = if (selected) palette.accent else palette.textSecondary, modifier = Modifier.size(18.dp))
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
    navigator: DesktopNavigator,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val wallpaperBitmap = rememberDesktopFileImage(settings.wallpaperPath)

    var dimFraction by remember(settings.wallpaperDimPercent) {
        mutableFloatStateOf(((settings.wallpaperDimPercent - MIN_WALLPAPER_DIM).toFloat() / (MAX_WALLPAPER_DIM - MIN_WALLPAPER_DIM)).coerceIn(0f, 1f))
    }
    var blurFraction by remember(settings.wallpaperBlurDp) {
        mutableFloatStateOf((settings.wallpaperBlurDp.toFloat() / MAX_WALLPAPER_BLUR_DP).coerceIn(0f, 1f))
    }
    val dimPercentPreview = (MIN_WALLPAPER_DIM + dimFraction * (MAX_WALLPAPER_DIM - MIN_WALLPAPER_DIM)).roundToInt()
    val blurDpPreview = (blurFraction * MAX_WALLPAPER_BLUR_DP).roundToInt()

    SettingsSectionCard(
        title = "Look, Typography & Accent",
        subtitle = "Switch between Classic Spotify, Immersive Glass + Mesh, or AMOLED True Black.",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Look Mode", color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LOOK_MODE_ORDER.forEach { (mode, label) ->
                    DesktopFilterPill(
                        label = label,
                        selected = settings.themeMode == mode,
                        onClick = { scope.launch { services.settings.update { it.copy(themeMode = mode) } } },
                    )
                }
            }
        }

        HorizontalDivider(color = palette.separator)

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Font Family", color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FONT_CHOICE_LABELS.forEach { (choice, label) ->
                    DesktopFilterPill(
                        label = label,
                        selected = settings.fontChoice == choice,
                        onClick = { scope.launch { services.settings.update { it.copy(fontChoice = choice) } } },
                    )
                }
            }
        }

        HorizontalDivider(color = palette.separator)

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Accent Color", color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DESKTOP_ACCENT_PRESETS.forEach { preset ->
                    AccentSwatchChip(preset, selected = settings.accentArgb == preset.argb) {
                        scope.launch { services.settings.update { it.copy(accentArgb = preset.argb) } }
                    }
                }
            }
        }

        HorizontalDivider(color = palette.separator)

        SettingsToggleRow(
            title = "Lite GPU Mode",
            description = "Disable heavy Skia blurs and continuous animated mesh drift on low-power GPUs.",
            checked = settings.liteGpuMode,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(liteGpuMode = enabled) } }
            },
        )
    }

    SettingsSectionCard(
        title = "Custom Wallpaper",
        subtitle = "Set a personal background image with adjustable dim scrim and Skia blur.",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(width = 92.dp, height = 56.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.surfaceRaised),
                contentAlignment = Alignment.Center,
            ) {
                if (wallpaperBitmap != null) {
                    Image(wallpaperBitmap, contentDescription = "Custom wallpaper preview", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    Icon(Icons.Rounded.Image, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(22.dp))
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                val wpPath = settings.wallpaperPath?.takeIf { it.isNotBlank() }
                Text(
                    text = if (wpPath != null) File(wpPath).name else "No custom wallpaper selected",
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (wpPath != null) {
                    Text(wpPath, color = palette.textSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            DesktopPrimaryButton(
                label = "Pick Wallpaper Image",
                icon = Icons.Rounded.Image,
                onClick = {
                    scope.launch {
                        val chosen = withContext(Dispatchers.IO) {
                            services.os.pickFile("Choose Wallpaper", listOf("png", "jpg", "jpeg", "webp"))
                        }
                        if (chosen != null) {
                            services.settings.update { it.copy(wallpaperPath = chosen.absolutePath) }
                            navigator.showStatus("Wallpaper set to ${chosen.name}")
                        }
                    }
                },
            )
            if (!settings.wallpaperPath.isNullOrBlank()) {
                DesktopSecondaryButton(
                    label = "Clear",
                    icon = Icons.Rounded.Close,
                    onClick = {
                        scope.launch {
                            services.settings.update { it.copy(wallpaperPath = null) }
                            navigator.showStatus("Custom wallpaper cleared")
                        }
                    },
                )
            }
        }

        val hasWallpaper = !settings.wallpaperPath.isNullOrBlank()
        HorizontalDivider(color = palette.separator)
        SettingsSliderRow(
            title = "Wallpaper Dim",
            valueLabel = "$dimPercentPreview%",
            value = dimFraction,
            enabled = hasWallpaper,
            onValueChange = { dimFraction = it },
            onValueChangeFinished = {
                val target = (MIN_WALLPAPER_DIM + dimFraction * (MAX_WALLPAPER_DIM - MIN_WALLPAPER_DIM)).roundToInt()
                scope.launch { services.settings.update { it.copy(wallpaperDimPercent = target) } }
            },
        )
        SettingsSliderRow(
            title = "Wallpaper Blur",
            valueLabel = if (blurDpPreview == 0) "Off" else "$blurDpPreview dp",
            value = blurFraction,
            enabled = hasWallpaper && !settings.liteGpuMode,
            onValueChange = { blurFraction = it },
            onValueChangeFinished = {
                val target = (blurFraction * MAX_WALLPAPER_BLUR_DP).roundToInt()
                scope.launch { services.settings.update { it.copy(wallpaperBlurDp = target) } }
            },
        )
    }

    SettingsSectionCard(
        title = "Feed & Discovery",
        subtitle = "Customize which content categories appear on Home and Search.",
    ) {
        SettingsToggleRow(
            title = "Hide Podcasts",
            description = "Remove podcast shows, episodes, and podcast filter chips from your Home feed.",
            checked = settings.hidePodcasts,
            onCheckedChange = { enabled -> scope.launch { services.settings.update { it.copy(hidePodcasts = enabled) } } },
        )
        HorizontalDivider(color = palette.separator)
        SettingsToggleRow(
            title = "Hide Audiobooks",
            description = "Remove audiobook shelves and chips from your Home feed.",
            checked = settings.hideAudiobooks,
            onCheckedChange = { enabled -> scope.launch { services.settings.update { it.copy(hideAudiobooks = enabled) } } },
        )
        HorizontalDivider(color = palette.separator)
        SettingsToggleRow(
            title = "Hide Spotify AI DJ",
            description = "Hide the Spotify AI DJ card from Home shelves and shortcuts.",
            checked = settings.hideDj,
            onCheckedChange = { enabled -> scope.launch { services.settings.update { it.copy(hideDj = enabled) } } },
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
    val dsp by services.playback.dsp.collectAsState()

    SettingsSectionCard(
        title = "Streaming & Playback",
        subtitle = "Quality selection, AutoMix transitions, queue prefetching, and listen state sync.",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Audio Quality", color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DesktopAudioQuality.entries.forEach { quality ->
                    val label = when (quality) {
                        DesktopAudioQuality.AUTO -> "Auto"
                        DesktopAudioQuality.LOW -> "Low"
                        DesktopAudioQuality.NORMAL -> "Normal"
                        DesktopAudioQuality.HIGH -> "High"
                        DesktopAudioQuality.LOSSLESS -> "Lossless"
                    }
                    DesktopFilterPill(
                        label = label,
                        selected = settings.audioQuality == quality,
                        onClick = { scope.launch { services.settings.update { it.copy(audioQuality = quality) } } },
                    )
                }
            }
        }

        HorizontalDivider(color = palette.separator)
        SettingsToggleRow(
            title = "AutoMix Transitions",
            description = "Beat-match and blend consecutive tracks smoothly using Revera's AutoMix engine.",
            checked = dsp.autoMixEnabled,
            onCheckedChange = { enabled ->
                scope.launch { services.playback.updateDsp { it.copy(autoMixEnabled = enabled) } }
            },
        )
        HorizontalDivider(color = palette.separator)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Crossfade Duration", color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0, 3, 6, 9, 12).forEach { seconds ->
                    DesktopFilterPill(
                        label = if (seconds == 0) "Off" else "${seconds}s",
                        selected = dsp.crossfadeSeconds == seconds,
                        onClick = { scope.launch { services.playback.updateDsp { it.copy(crossfadeSeconds = seconds) } } },
                    )
                }
            }
        }
        HorizontalDivider(color = palette.separator)
        SettingsToggleRow(
            title = "Listen Sync",
            description = "Keep playback history and active device presence synchronized with your connected account.",
            checked = settings.listenSyncEnabled,
            onCheckedChange = { enabled -> scope.launch { services.settings.update { it.copy(listenSyncEnabled = enabled) } } },
        )
        HorizontalDivider(color = palette.separator)
        SettingsToggleRow(
            title = "Data Saver",
            description = "Prefer lower bitrates and limit background pre-fetching on metered networks.",
            checked = settings.dataSaverEnabled,
            onCheckedChange = { enabled -> scope.launch { services.settings.update { it.copy(dataSaverEnabled = enabled) } } },
        )
        HorizontalDivider(color = palette.separator)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Queue Prefetch Depth", color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text("Number of upcoming tracks resolved ahead for gapless transitions.", color = palette.textSecondary, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1, 2, 3).forEach { depth ->
                    DesktopFilterPill(
                        label = if (depth == 1) "1 track" else "$depth tracks",
                        selected = settings.prefetchDepth == depth,
                        onClick = { scope.launch { services.settings.update { it.copy(prefetchDepth = depth) } } },
                    )
                }
            }
        }
        HorizontalDivider(color = palette.separator)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Equalizer, AutoEQ & DSP", color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text("Adjust 10-band EQ, AutoEQ headphone profiles, spatial width, reverb, speed, pitch, and normalization.", color = palette.textSecondary, fontSize = 12.sp)
            }
            DesktopPrimaryButton("Open Audio & DSP Panel", icon = Icons.Rounded.Tune, onClick = { navigator.openRightPanel(DesktopRightPanel.DSP) })
        }
    }
}
