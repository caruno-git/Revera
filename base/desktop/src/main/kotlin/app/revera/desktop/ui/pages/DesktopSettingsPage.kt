/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.VerticalScrollbar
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.TextFields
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopFontChoice
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopGlassTabRow
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.LocalDesktopOverlayInsets
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopFileImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

private enum class SettingsTab(val label: String) {
    APPEARANCE("Appearance"),
    ACCOUNT("Account"),
    AUDIO_LYRICS("Audio & Lyrics"),
    LIBRARY_STORAGE("Library & Storage"),
    EXTENSIONS("Extensions"),
    APP("App"),
}

private const val MIN_WALLPAPER_DIM = 20
private const val MAX_WALLPAPER_DIM = 92
private const val MAX_WALLPAPER_BLUR_DP = 24

private data class SettingsSearchMatches(
    val look: Boolean,
    val style: Boolean,
    val feed: Boolean,
    val account: Boolean,
    val accountAdvanced: Boolean,
    val audio: Boolean,
    val lyrics: Boolean,
    val audioAdvanced: Boolean,
    val downloads: Boolean,
    val localFolders: Boolean,
    val extensions: Boolean,
    val integration: Boolean,
    val diagnostics: Boolean,
) {
    val anyMatch: Boolean
        get() = look || style || feed || account || accountAdvanced || audio || lyrics ||
            audioAdvanced || downloads || localFolders || extensions || integration || diagnostics
}

private fun matchSettingsQuery(rawQuery: String): SettingsSearchMatches {
    val q = rawQuery.trim().lowercase()
    fun has(vararg terms: String): Boolean = terms.any { it.contains(q) || q.contains(it) }
    return SettingsSearchMatches(
        look = has("theme", "look", "classic", "immersive", "glass", "liquid", "mesh", "amoled", "black", "dark"),
        style = has("accent", "color", "font", "manrope", "inter", "typography", "wallpaper", "background", "dim", "blur", "gpu", "lite"),
        feed = has("feed", "home", "podcast", "audiobook", "dj", "hide", "discovery"),
        account = has("account", "sign", "login", "spotify", "youtube", "ytm", "qr", "phone", "reconnect", "sync", "logout"),
        accountAdvanced = has("browser", "chromium", "chrome", "edge", "cdp", "executable", "host"),
        audio = has("audio", "playback", "quality", "lossless", "automix", "crossfade", "sync", "dsp", "equalizer", "eq", "autoeq", "reverb"),
        lyrics = has("lyric", "karaoke", "word", "translation", "romanization", "netease", "genius", "provider", "cache"),
        audioAdvanced = has("bit-perfect", "bitperfect", "bypass", "data saver", "prefetch", "queue", "advanced"),
        downloads = has("download", "offline", "bitrate", "320", "compact", "folder", "storage"),
        localFolders = has("local", "folder", "directory", "scan", "music", "library", "files"),
        extensions = has("extension", "extensions", "plugin", "provider", "source", "audio source", "zip"),
        integration = has("tray", "close", "minimize", "media", "smtc", "mpris", "keys", "os", "system", "desktop"),
        diagnostics = has("diagnostic", "log", "export", "report", "debug", "bug", "advanced"),
    )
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
    var activeTab by remember { mutableStateOf(SettingsTab.APPEARANCE) }
    var searchQuery by remember { mutableStateOf("") }
    val scrollState = rememberScrollState()
    val overlayInsets = LocalDesktopOverlayInsets.current

    LaunchedEffect(activeTab, searchQuery) { scrollState.scrollTo(0) }

    val trimmedQuery = searchQuery.trim()
    val showEmbeddedExtensions = trimmedQuery.isEmpty() && activeTab == SettingsTab.EXTENSIONS
    val topPadding = 20.dp + overlayInsets.calculateTopPadding()
    val bottomPadding = 24.dp + overlayInsets.calculateBottomPadding()

    Box(modifier = modifier.fillMaxSize().background(palette.pageFill)) {
        Column(modifier = Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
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
                        Text("Settings", color = palette.textPrimary, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
                        Text(
                            text = "Personalize look, audio, library, extensions, and desktop behavior.",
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
                        labelOf = { it.label },
                        onSelect = { activeTab = it },
                        liteGpuMode = palette.liteGpuMode,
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
                        .clip(RoundedCornerShape(14.dp)),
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
                                    transitionSpec = {
                                        val dur = if (palette.liteGpuMode) 0 else 160
                                        fadeIn(tween(dur)) togetherWith fadeOut(tween(dur))
                                    },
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
private fun SettingsSearchResults(
    query: String,
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenWelcome: () -> Unit,
    onOpenExtensions: () -> Unit,
    onClear: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val matches = remember(query) { matchSettingsQuery(query) }
    if (!matches.anyMatch) {
        SettingsGroup {
            Column(
                modifier = Modifier.fillMaxWidth().padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("No settings match \"$query\"", color = palette.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("Try searching for theme, glass, wallpaper, crossfade, lyrics, extensions, tray, or downloads.", color = palette.textSecondary, fontSize = 12.sp)
                DesktopSecondaryButton(label = "Clear Search", onClick = onClear)
            }
        }
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (matches.look || matches.style || matches.feed) {
            AppearanceSettingsSection(settings, services, navigator, matches.look, matches.style, matches.feed)
        }
        if (matches.account || matches.accountAdvanced) {
            AccountSettingsSection(settings, services, navigator, onOpenWelcome, forceExpandAdvanced = matches.accountAdvanced)
        }
        if (matches.audio || matches.lyrics || matches.audioAdvanced) {
            AudioAndLyricsSettingsSection(
                settings, services, navigator,
                showAudio = matches.audio,
                showLyrics = matches.lyrics,
                showAdvancedAudio = matches.audioAdvanced,
                forceExpandAdvanced = matches.audioAdvanced,
            )
        }
        if (matches.downloads || matches.localFolders) {
            LibraryStorageSettingsSection(settings, services, navigator, matches.downloads, matches.localFolders)
        }
        if (matches.extensions) {
            ExtensionsSettingsSummarySection(services, onOpenExtensions)
        }
        if (matches.integration || matches.diagnostics) {
            AppSystemSettingsSection(settings, services, navigator, matches.integration, matches.diagnostics, forceExpandAdvanced = matches.diagnostics)
        }
    }
}

@Composable
private fun ExtensionsSettingsSummarySection(
    services: DesktopAppServices,
    onOpenExtensions: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val extensions by services.extensions.extensions.collectAsState()
    val ready by services.extensions.ready.collectAsState()
    val enabledCount = remember(extensions) { extensions.count { it.enabled } }
    val description = when {
        !ready && extensions.isEmpty() -> "Initializing extension host…"
        extensions.isEmpty() -> "No extensions installed. Install .zip packages and manage source priority."
        else -> "$enabledCount of ${extensions.size} enabled. Manage .zip packages, source order, and logs."
    }
    SettingsGroup(title = "Extensions & Providers") {
        SettingsActionRow(
            title = "Extensions",
            description = description,
            icon = Icons.Rounded.Extension,
            iconTint = palette.accent,
        ) {
            DesktopSecondaryButton(label = "Open Extensions", icon = Icons.Rounded.Extension, onClick = onOpenExtensions)
        }
    }
}

@Composable
private fun SettingsSearchPill(
    query: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    var focused by remember { mutableStateOf(false) }
    val searchShape = RoundedCornerShape(10.dp)
    val surfaceModifier = Modifier
        .clip(searchShape)
        .background(if (focused) palette.surfaceHover else palette.surfaceRaised)
        .border(
            width = if (focused) 1.5.dp else 1.dp,
            color = if (focused) Color.White.copy(alpha = 0.65f) else palette.border,
            shape = searchShape,
        )

    Row(
        modifier = modifier
            .height(38.dp)
            .then(surfaceModifier)
            .padding(horizontal = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(DesktopReveraIcons.Search, null, tint = if (focused || query.isNotEmpty()) palette.textPrimary else palette.textSecondary, modifier = Modifier.size(16.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) Text("Search settings…", color = palette.textMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(color = palette.textPrimary, fontSize = 13.sp),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "Search settings" }
                    .onFocusChanged { focused = it.isFocused }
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
            val clearInteraction = remember { MutableInteractionSource() }
            val clearHovered by clearInteraction.collectIsHoveredAsState()
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(if (clearHovered) Color.White.copy(alpha = 0.14f) else Color.Transparent)
                    .hoverable(clearInteraction)
                    .semantics { contentDescription = "Clear settings search" }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .reveraPressable(pressedScale = 0.90f, liteGpuMode = palette.liteGpuMode, onClick = onClear),
            ) {
                Icon(Icons.Rounded.Close, null, tint = palette.textSecondary, modifier = Modifier.size(14.dp))
            }
        }
    }
}

@Composable
private fun AppearanceSettingsSection(
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    showLook: Boolean = true,
    showStyle: Boolean = true,
    showFeed: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val scope = rememberCoroutineScope()
    val wallpaperBitmap = rememberDesktopFileImage(settings.wallpaperPath)
    val hasWallpaper = !settings.wallpaperPath.isNullOrBlank()

    var dimFraction by remember(settings.wallpaperDimPercent) {
        mutableFloatStateOf(((settings.wallpaperDimPercent - MIN_WALLPAPER_DIM).toFloat() / (MAX_WALLPAPER_DIM - MIN_WALLPAPER_DIM)).coerceIn(0f, 1f))
    }
    var blurFraction by remember(settings.wallpaperBlurDp) {
        mutableFloatStateOf((settings.wallpaperBlurDp.toFloat() / MAX_WALLPAPER_BLUR_DP).coerceIn(0f, 1f))
    }
    val dimPercentPreview = (MIN_WALLPAPER_DIM + dimFraction * (MAX_WALLPAPER_DIM - MIN_WALLPAPER_DIM)).roundToInt()
    val blurDpPreview = (blurFraction * MAX_WALLPAPER_BLUR_DP).roundToInt()

    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (showLook) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Theme and look", color = palette.textMuted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 6.dp))
                DesktopLookPreviewCards(
                    selectedMode = settings.themeMode,
                    accentColor = palette.accent,
                    liteGpuMode = palette.liteGpuMode,
                    onSelect = { mode -> scope.launch { services.settings.update { it.copy(themeMode = mode) } } },
                )
            }
        }

        if (showStyle) {
            SettingsGroup(title = "Style & Display") {
                SettingsActionRow("Accent Color", "Applied to buttons, tabs, and active highlights.", Icons.Rounded.Palette, palette.accent) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        DESKTOP_ACCENT_PRESETS.forEach { preset ->
                            CompactAccentDot(preset, settings.accentArgb == preset.argb) {
                                scope.launch { services.settings.update { it.copy(accentArgb = preset.argb) } }
                            }
                        }
                    }
                }
                SettingsRowDivider()
                SettingsActionRow("Font", "Typeface used across navigation and lists.", Icons.Rounded.TextFields, Color(0xFF3B82F6)) {
                    SettingsSegmentedPills(
                        options = DesktopFontChoice.entries,
                        selected = settings.fontChoice,
                        labelOf = ::fontChoiceShortLabel,
                        onSelect = { choice ->
                            scope.launch { services.settings.update { it.copy(fontChoice = choice) } }
                        },
                    )
                }
                SettingsRowDivider()
                SettingsActionRow(
                    title = "Custom Wallpaper",
                    description = settings.wallpaperPath?.takeIf { it.isNotBlank() }?.let { File(it).name } ?: "None selected",
                    icon = Icons.Rounded.Image,
                    iconTint = Color(0xFFEC4899),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (wallpaperBitmap != null) {
                            Image(wallpaperBitmap, "Wallpaper preview", contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp, 30.dp).clip(RoundedCornerShape(6.dp)))
                        }
                        DesktopSecondaryButton(if (hasWallpaper) "Change" else "Pick Image", icon = Icons.Rounded.Image, onClick = {
                            scope.launch {
                                val chosen = withContext(Dispatchers.IO) { services.os.pickFile("Choose Wallpaper", listOf("png", "jpg", "jpeg", "webp")) }
                                if (chosen != null) {
                                    services.settings.update { it.copy(wallpaperPath = chosen.absolutePath) }
                                    navigator.showStatus("Wallpaper set to ${chosen.name}")
                                }
                            }
                        })
                        if (hasWallpaper) {
                            DesktopSecondaryButton("Clear", icon = Icons.Rounded.Close, onClick = {
                                scope.launch {
                                    services.settings.update { it.copy(wallpaperPath = null) }
                                    navigator.showStatus("Custom wallpaper cleared")
                                }
                            })
                        }
                    }
                }

                AnimatedVisibility(
                    visible = hasWallpaper,
                    enter = if (palette.liteGpuMode) fadeIn(tween(0)) else expandVertically(tween(180)) + fadeIn(tween(160)),
                    exit = if (palette.liteGpuMode) fadeOut(tween(0)) else shrinkVertically(tween(150)) + fadeOut(tween(120)),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SettingsRowDivider()
                        SettingsSliderRow("Wallpaper Dim", "$dimPercentPreview%", dimFraction, onValueChange = { dimFraction = it }, onValueChangeFinished = {
                            val target = (MIN_WALLPAPER_DIM + dimFraction * (MAX_WALLPAPER_DIM - MIN_WALLPAPER_DIM)).roundToInt()
                            scope.launch { services.settings.update { it.copy(wallpaperDimPercent = target) } }
                        })
                        SettingsSliderRow(
                            title = "Wallpaper Blur",
                            valueLabel = if (blurDpPreview == 0) "Off" else "$blurDpPreview dp",
                            value = blurFraction,
                            enabled = !settings.liteGpuMode,
                            onValueChange = { blurFraction = it },
                            onValueChangeFinished = {
                                val target = (blurFraction * MAX_WALLPAPER_BLUR_DP).roundToInt()
                                scope.launch { services.settings.update { it.copy(wallpaperBlurDp = target) } }
                            },
                        )
                    }
                }

                SettingsRowDivider()
                SettingsToggleRow(
                    title = "Lite GPU Mode",
                    description = "Disable heavy blurs and continuous mesh motion on low-power GPUs.",
                    icon = Icons.Rounded.Memory,
                    iconTint = palette.warning,
                    checked = settings.liteGpuMode,
                    onCheckedChange = { enabled -> scope.launch { services.settings.update { it.copy(liteGpuMode = enabled) } } },
                )
            }
        }

        if (showFeed) {
            SettingsGroup(title = "Home Feed") {
                SettingsToggleRow("Hide Podcasts", "Remove podcast shows and episodes from Home.", settings.hidePodcasts, { enabled ->
                    scope.launch { services.settings.update { it.copy(hidePodcasts = enabled) } }
                }, Icons.Rounded.Podcasts, Color(0xFF14B8A6))
                SettingsRowDivider()
                SettingsToggleRow("Hide Audiobooks", "Remove audiobook shelves and chips from Home.", settings.hideAudiobooks, { enabled ->
                    scope.launch { services.settings.update { it.copy(hideAudiobooks = enabled) } }
                }, Icons.Rounded.AutoStories, Color(0xFF8B5CF6))
                SettingsRowDivider()
                SettingsToggleRow("Hide Spotify AI DJ", "Hide the AI DJ card from Home shortcuts.", settings.hideDj, { enabled ->
                    scope.launch { services.settings.update { it.copy(hideDj = enabled) } }
                }, Icons.Rounded.SmartToy, Color(0xFFF59E0B))
            }
        }
    }
}

private fun fontChoiceShortLabel(choice: DesktopFontChoice): String = when (choice) {
    DesktopFontChoice.MANROPE -> "Manrope"
    DesktopFontChoice.INTER -> "Inter"
    DesktopFontChoice.SYSTEM -> "System"
}
