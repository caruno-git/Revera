/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.TextFields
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopFontChoice
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopThemeMode
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.look.DesktopGlassTabRow
import app.revera.desktop.ui.look.LocalDesktopOverlayInsets
import kotlinx.coroutines.launch

private enum class SettingsTab(val labelKey: String) {
    APPEARANCE("settings.tab_appearance"),
    ACCOUNT("settings.tab_account"),
    AUDIO_LYRICS("settings.tab_audio_lyrics"),
    LIBRARY_STORAGE("settings.tab_library_storage"),
    EXTENSIONS("settings.tab_extensions"),
    APP("settings.tab_app"),
}

@Composable
fun DesktopSettingsPage(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenWelcome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val settings by services.settings.settings.collectAsState()
    var activeTab by remember { mutableStateOf(SettingsTab.APPEARANCE) }
    var searchQuery by remember { mutableStateOf("") }
    val scrollState = rememberScrollState()
    val overlayInsets = LocalDesktopOverlayInsets.current
    val layoutDir = LocalLayoutDirection.current
    val startInset = overlayInsets.calculateStartPadding(layoutDir)
    val endInset = overlayInsets.calculateEndPadding(layoutDir)

    LaunchedEffect(activeTab, searchQuery) { scrollState.scrollTo(0) }

    val trimmedQuery = searchQuery.trim()
    val showEmbeddedExtensions = trimmedQuery.isEmpty() && activeTab == SettingsTab.EXTENSIONS
    val topPadding = 20.dp + overlayInsets.calculateTopPadding()
    val bottomPadding = 24.dp + overlayInsets.calculateBottomPadding()

    Box(modifier = modifier.fillMaxSize().background(palette.pageFill)) {
        Column(
            modifier = Modifier.fillMaxSize().padding(start = startInset, end = endInset),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .padding(start = 28.dp, end = 28.dp, top = topPadding)
                    .widthIn(max = 860.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                        Text(
                            text = strings.t("settings.title"),
                            color = palette.textPrimary,
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.5).sp,
                        )
                        Text(
                            text = strings.t("settings.subtitle"),
                            color = palette.textSecondary,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SettingsSearchPill(
                        query = searchQuery,
                        onQueryChange = { searchQuery = it },
                        onClear = { searchQuery = "" },
                        modifier = Modifier.width(248.dp),
                    )
                }

                if (trimmedQuery.isEmpty()) {
                    DesktopGlassTabRow(
                        items = SettingsTab.entries,
                        selected = activeTab,
                        labelOf = { strings.t(it.labelKey) },
                        onSelect = { activeTab = it },
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            if (showEmbeddedExtensions) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 28.dp, end = 28.dp, bottom = bottomPadding)
                        .widthIn(max = 860.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp)),
                ) {
                    DesktopExtensionsPage(
                        services = services,
                        navigator = navigator,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            } else {
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(scrollState)
                            .padding(start = 28.dp, end = 28.dp, bottom = bottomPadding),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().widthIn(max = 860.dp),
                            verticalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            if (trimmedQuery.isEmpty()) {
                                AnimatedContent(
                                    targetState = activeTab,
                                    transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(160)) },
                                    label = "settingsTab",
                                ) { tab ->
                                    when (tab) {
                                        SettingsTab.APPEARANCE -> AppearanceSettingsSection(settings, services, navigator)
                                        SettingsTab.ACCOUNT -> AccountSettingsSection(settings, services, navigator, onOpenWelcome)
                                        SettingsTab.AUDIO_LYRICS -> AudioAndLyricsSettingsSection(settings, services, navigator)
                                        SettingsTab.LIBRARY_STORAGE -> LibraryStorageSettingsSection(settings, services, navigator)
                                        SettingsTab.EXTENSIONS -> Unit
                                        SettingsTab.APP -> AppSystemSettingsSection(settings, services, navigator)
                                    }
                                }
                            } else {
                                SettingsSearchResults(
                                    query = trimmedQuery,
                                    settings = settings,
                                    services = services,
                                    navigator = navigator,
                                    onOpenWelcome = onOpenWelcome,
                                    onOpenExtensions = {
                                        searchQuery = ""
                                        activeTab = SettingsTab.EXTENSIONS
                                    },
                                    onClear = { searchQuery = "" },
                                )
                            }
                            Spacer(Modifier.height(24.dp))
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
    }
}

@Composable
internal fun AppearanceSettingsSection(
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    showLook: Boolean = true,
    showStyle: Boolean = true,
    showControls: Boolean = true,
    showFeed: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()

    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (showLook) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = strings.t("settings.theme_heading"),
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 6.dp),
                )
                DesktopLookPreviewCards(
                    selectedMode = settings.themeMode,
                    accentColor = palette.accent,
                    onSelect = { mode -> scope.launch { services.settings.update { it.copy(themeMode = mode) } } },
                )
                val isImmersive = settings.themeMode == DesktopThemeMode.IMMERSIVE
                SettingsGroup {
                    SettingsToggleRow(
                        title = strings.t("settings.amoled_title"),
                        description = if (isImmersive) strings.t("settings.amoled_immersive_note") else strings.t("settings.amoled_desc"),
                        checked = settings.themeMode == DesktopThemeMode.AMOLED,
                        enabled = !isImmersive,
                        icon = Icons.Rounded.Bedtime,
                        iconTint = palette.accent,
                        onCheckedChange = { enabled ->
                            val target = if (enabled) DesktopThemeMode.AMOLED else DesktopThemeMode.DARK
                            scope.launch { services.settings.update { it.copy(themeMode = target) } }
                        },
                    )
                }
            }
        }

        if (showStyle) {
            SettingsGroup(title = strings.t("settings.style_group")) {
                AppearanceLanguageAndScaleRows(settings = settings, services = services)
                SettingsRowDivider()
                SettingsActionRow(strings.t("settings.accent_title"), strings.t("settings.accent_desc"), Icons.Rounded.Palette, palette.accent) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        DESKTOP_ACCENT_PRESETS.forEach { preset ->
                            CompactAccentDot(preset, settings.accentArgb == preset.argb) {
                                scope.launch { services.settings.update { it.copy(accentArgb = preset.argb) } }
                            }
                        }
                    }
                }
                SettingsRowDivider()
                SettingsActionRow(strings.t("settings.font_title"), strings.t("settings.font_desc"), Icons.Rounded.TextFields, Color(0xFF3B82F6)) {
                    SettingsSegmentedPills(
                        options = DesktopFontChoice.entries,
                        selected = settings.fontChoice,
                        labelOf = { choice -> fontChoiceShortLabel(choice, strings) },
                        onSelect = { choice ->
                            scope.launch { services.settings.update { it.copy(fontChoice = choice) } }
                        },
                    )
                }
                SettingsRowDivider()
                AppearanceWallpaperRows(settings = settings, services = services, navigator = navigator)
            }
        }

        if (showControls) {
            AppearanceInterfaceControlsSection(settings = settings, services = services)
        }

        if (showFeed) {
            AppearanceHomeFeedSection(settings = settings, services = services)
        }
    }
}

private fun fontChoiceShortLabel(choice: DesktopFontChoice, strings: ReveraStrings): String = when (choice) {
    DesktopFontChoice.MANROPE -> "Manrope"
    DesktopFontChoice.INTER -> "Inter"
    DesktopFontChoice.SYSTEM -> strings.t("lang.system")
}
