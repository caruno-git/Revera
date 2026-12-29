/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopFontChoice
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.look.LocalDesktopOverlayInsets
import app.revera.desktop.ui.look.ReveraEaseOut
import kotlinx.coroutines.launch

private val MasterDetailBreakpoint = 820.dp
private val DetailMaxWidth = 740.dp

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
    var searchQuery by remember { mutableStateOf("") }
    val scrollState = rememberScrollState()
    val overlayInsets = LocalDesktopOverlayInsets.current
    val layoutDir = LocalLayoutDirection.current
    val startInset = overlayInsets.calculateStartPadding(layoutDir)
    val endInset = overlayInsets.calculateEndPadding(layoutDir)

    LaunchedEffect(activeCategory, searchQuery) { scrollState.scrollTo(0) }

    val trimmedQuery = searchQuery.trim()
    val showEmbeddedExtensions = trimmedQuery.isEmpty() && activeCategory == SettingsCategory.EXTENSIONS
    val topPadding = 20.dp + overlayInsets.calculateTopPadding()
    val bottomPadding = 24.dp + overlayInsets.calculateBottomPadding()

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(palette.pageFill),
    ) {
        val isWide = maxWidth >= MasterDetailBreakpoint

        if (isWide) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = startInset, end = endInset),
            ) {
                SettingsMasterNavRail(
                    activeCategory = activeCategory,
                    searchQuery = searchQuery,
                    onSelectCategory = { category ->
                        searchQuery = ""
                        activeCategory = category
                    },
                    onSearchQueryChange = { searchQuery = it },
                    onClearSearch = { searchQuery = "" },
                    topPadding = topPadding,
                    bottomPadding = bottomPadding,
                )
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(0.5.dp)
                        .background(palette.separator),
                )
                SettingsDetailPane(
                    activeCategory = activeCategory,
                    trimmedQuery = trimmedQuery,
                    showEmbeddedExtensions = showEmbeddedExtensions,
                    settings = settings,
                    services = services,
                    navigator = navigator,
                    onOpenWelcome = onOpenWelcome,
                    onSelectExtensions = {
                        searchQuery = ""
                        activeCategory = SettingsCategory.EXTENSIONS
                    },
                    onClearSearch = { searchQuery = "" },
                    scrollState = scrollState,
                    topPadding = topPadding,
                    bottomPadding = bottomPadding,
                    horizontalPadding = 32.dp,
                    showCategoryHeader = true,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = startInset, end = endInset),
            ) {
                SettingsNarrowHeader(
                    activeCategory = activeCategory,
                    searchQuery = searchQuery,
                    onSelectCategory = { category ->
                        searchQuery = ""
                        activeCategory = category
                    },
                    onSearchQueryChange = { searchQuery = it },
                    onClearSearch = { searchQuery = "" },
                    topPadding = topPadding,
                )
                SettingsDetailPane(
                    activeCategory = activeCategory,
                    trimmedQuery = trimmedQuery,
                    showEmbeddedExtensions = showEmbeddedExtensions,
                    settings = settings,
                    services = services,
                    navigator = navigator,
                    onOpenWelcome = onOpenWelcome,
                    onSelectExtensions = {
                        searchQuery = ""
                        activeCategory = SettingsCategory.EXTENSIONS
                    },
                    onClearSearch = { searchQuery = "" },
                    scrollState = scrollState,
                    topPadding = 16.dp,
                    bottomPadding = bottomPadding,
                    horizontalPadding = 20.dp,
                    showCategoryHeader = false,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun SettingsDetailPane(
    activeCategory: SettingsCategory,
    trimmedQuery: String,
    showEmbeddedExtensions: Boolean,
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenWelcome: () -> Unit,
    onSelectExtensions: () -> Unit,
    onClearSearch: () -> Unit,
    scrollState: ScrollState,
    topPadding: Dp,
    bottomPadding: Dp,
    horizontalPadding: Dp,
    showCategoryHeader: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current

    if (showEmbeddedExtensions) {
        Box(
            modifier = modifier.padding(
                start = horizontalPadding,
                end = horizontalPadding,
                top = topPadding,
                bottom = bottomPadding,
            ),
            contentAlignment = Alignment.TopCenter,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = DetailMaxWidth)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(14.dp)),
            ) {
                DesktopExtensionsPage(
                    services = services,
                    navigator = navigator,
                    modifier = Modifier.fillMaxSize(),
                    embeddedInSettings = true,
                )
            }
        }
        return
    }

    Box(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(
                    start = horizontalPadding,
                    end = horizontalPadding,
                    top = topPadding,
                    bottom = bottomPadding,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = DetailMaxWidth),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                if (trimmedQuery.isEmpty()) {
                    if (showCategoryHeader) {
                        SettingsDetailHeader(title = activeCategory.label(strings))
                    }
                    AnimatedContent(
                        targetState = activeCategory,
                        transitionSpec = {
                            if (palette.liteGpuMode) {
                                EnterTransition.None togetherWith ExitTransition.None
                            } else {
                                fadeIn(tween(140, easing = ReveraEaseOut)) togetherWith fadeOut(tween(100, easing = ReveraEaseOut))
                            }
                        },
                        label = "settingsCategory",
                    ) { category ->
                        when (category) {
                            SettingsCategory.ACCOUNT ->
                                AccountSettingsSection(settings, services, navigator, onOpenWelcome)

                            SettingsCategory.APPEARANCE ->
                                AppearanceSettingsSection(settings, services, navigator)

                            SettingsCategory.PLAYBACK_AUDIO ->
                                AudioAndLyricsSettingsSection(
                                    settings = settings,
                                    services = services,
                                    navigator = navigator,
                                    showAudio = true,
                                    showLyrics = false,
                                    showAdvancedAudio = true,
                                )

                            SettingsCategory.LYRICS_TRANSLATION ->
                                AudioAndLyricsSettingsSection(
                                    settings = settings,
                                    services = services,
                                    navigator = navigator,
                                    showAudio = false,
                                    showLyrics = true,
                                    showAdvancedAudio = false,
                                )

                            SettingsCategory.LIBRARY_STORAGE ->
                                LibraryStorageSettingsSection(settings, services, navigator)

                            SettingsCategory.EXTENSIONS -> Unit

                            SettingsCategory.SYSTEM_ABOUT ->
                                AppSystemSettingsSection(settings, services, navigator)
                        }
                    }
                } else {
                    SettingsSearchResults(
                        query = trimmedQuery,
                        settings = settings,
                        services = services,
                        navigator = navigator,
                        onOpenWelcome = onOpenWelcome,
                        onOpenExtensions = onSelectExtensions,
                        onClear = onClearSearch,
                    )
                }
                Spacer(Modifier.height(20.dp))
            }
        }

        VerticalScrollbar(
            adapter = rememberScrollbarAdapter(scrollState),
            style = desktopScrollbarStyle(palette),
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 3.dp),
        )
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
    forceExpandControls: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()

    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (showLook) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = strings.t("settings.theme_heading"),
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 4.dp),
                )
                DesktopLookPreviewCards(
                    selectedMode = settings.themeMode,
                    accentColor = palette.accent,
                    onSelect = { mode ->
                        scope.launch { services.settings.update { it.copy(themeMode = mode) } }
                    },
                )
            }
        }

        if (showStyle) {
            SettingsGroup(title = strings.t("settings.style_group")) {
                AppearanceLanguageAndScaleRows(settings = settings, services = services)
                SettingsRowDivider()
                SettingsActionRow(
                    title = strings.t("settings.accent_title"),
                    description = strings.t("settings.accent_desc"),
                    icon = Icons.Rounded.Palette,
                    iconTint = palette.textSecondary,
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        DESKTOP_ACCENT_PRESETS.forEach { preset ->
                            CompactAccentDot(preset, settings.accentArgb == preset.argb) {
                                scope.launch { services.settings.update { it.copy(accentArgb = preset.argb) } }
                            }
                        }
                    }
                }
                SettingsRowDivider()
                SettingsActionRow(
                    title = strings.t("settings.font_title"),
                    description = strings.t("settings.font_desc"),
                    icon = Icons.Rounded.TextFields,
                    iconTint = palette.textSecondary,
                ) {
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
                SettingsRowDivider()
                AppearanceDisplayToggleRows(settings = settings, services = services)
            }
        }

        if (showControls) {
            AppearanceInterfaceControlsSection(
                settings = settings,
                services = services,
                forceExpandControls = forceExpandControls,
            )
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
