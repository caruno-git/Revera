/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback
import java.util.Locale

private val SearchInputShape = RoundedCornerShape(10.dp)

internal data class SettingsSearchMatches(
    val look: Boolean,
    val style: Boolean,
    val controls: Boolean,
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
        get() = look || style || controls || feed || account || accountAdvanced || audio || lyrics ||
            audioAdvanced || downloads || localFolders || extensions || integration || diagnostics
}

internal fun matchSettingsQuery(
    rawQuery: String,
    strings: ReveraStrings? = null,
): SettingsSearchMatches {
    val q = rawQuery.trim().lowercase(Locale.ROOT)
    if (q.isEmpty()) {
        return SettingsSearchMatches(
            look = false, style = false, controls = false, feed = false,
            account = false, accountAdvanced = false, audio = false, lyrics = false,
            audioAdvanced = false, downloads = false, localFolders = false,
            extensions = false, integration = false, diagnostics = false,
        )
    }

    fun matchesAny(englishTerms: Array<String>, localizedKeys: Array<String>): Boolean {
        if (englishTerms.any { it.contains(q) || q.contains(it) }) return true
        if (strings == null) return false
        return localizedKeys.any { key ->
            val localized = strings.t(key, "").trim().lowercase(Locale.ROOT)
            localized.isNotEmpty() && (localized.contains(q) || (localized.length >= 3 && q.contains(localized)))
        }
    }

    return SettingsSearchMatches(
        look = matchesAny(
            arrayOf(
                "theme", "look", "classic", "immersive", "glass", "liquid", "mesh",
                "amoled", "oled", "black", "dark", "shader", "gpu", "lite", "skia",
            ),
            arrayOf(
                "settings.tab_appearance", "settings.theme_heading", "settings.look_classic",
                "settings.look_classic_sub", "settings.look_immersive", "settings.look_immersive_sub",
                "settings.amoled_title", "settings.amoled_desc",
            ),
        ),
        style = matchesAny(
            arrayOf(
                "language", "locale", "english", "scale", "zoom", "accent", "color",
                "font", "manrope", "inter", "typography", "wallpaper", "background", "dim", "blur",
                "canvas", "video", "videos", "loop", "visuals", "snowfall", "snow",
            ),
            arrayOf(
                "settings.style_group", "settings.language_title", "settings.language_desc",
                "settings.scale_title", "settings.scale_desc", "settings.accent_title", "settings.accent_desc",
                "settings.font_title", "settings.font_desc", "settings.wallpaper_title",
                "settings.wallpaper_dim", "settings.wallpaper_blur",
                "settings.canvas_title", "settings.canvas_desc",
            ),
        ),
        controls = matchesAny(
            arrayOf(
                "controls", "buttons", "topbar", "sidebar", "player", "friends", "updates", "equalizer",
                "dsp", "now playing", "lyrics", "queue", "devices", "radio", "recents", "recap",
            ),
            arrayOf(
                "settings.controls_group", "settings.controls_desc",
                "settings.ctrl_topbar_updates", "settings.ctrl_topbar_friends", "settings.ctrl_player_now_playing",
                "settings.ctrl_player_lyrics", "settings.ctrl_player_queue", "settings.ctrl_player_dsp",
                "settings.ctrl_player_devices", "settings.ctrl_sidebar_whats_new", "settings.ctrl_sidebar_live_radio",
                "settings.ctrl_sidebar_recents", "settings.ctrl_sidebar_recap",
            ),
        ),
        feed = matchesAny(
            arrayOf("feed", "home", "podcast", "audiobook", "dj", "hide", "discovery"),
            arrayOf(
                "settings.feed_group", "settings.hide_podcasts", "settings.hide_podcasts_desc",
                "settings.hide_audiobooks", "settings.hide_audiobooks_desc", "settings.hide_dj", "settings.hide_dj_desc",
            ),
        ),
        account = matchesAny(
            arrayOf("account", "sign", "login", "spotify", "youtube", "ytm", "qr", "phone", "reconnect", "logout"),
            arrayOf("settings.tab_account", "topbar.account", "topbar.menu_sign_out"),
        ),
        accountAdvanced = matchesAny(
            arrayOf(
                "cookie", "sp_dc", "sapisid", "https", "session", "token", "import", "browser",
                "librespot", "spotify tv", "tv", "vidaa", "chromium", "chrome", "slim", "128k", "aac", "pair", "engine",
            ),
            arrayOf("welcome.browser_connect"),
        ),
        audio = matchesAny(
            arrayOf(
                "audio", "playback", "quality", "lossless", "automix", "crossfade", "autoplay", "radio",
                "similar", "recommendations", "infinite", "sync", "dsp", "equalizer", "eq", "autoeq", "reverb",
                "data saver", "saver",
            ),
            arrayOf("panel.dsp_title", "settings.tab_audio_lyrics", "player.dsp"),
        ),
        lyrics = matchesAny(
            arrayOf(
                "lyric", "lyrics", "karaoke", "word", "translation", "translator", "romanization",
                "netease", "genius", "provider", "cache", "ai", "llm", "ollama",
                "groq", "openrouter", "deepseek", "gemini", "bing", "yandex", "google", "slang",
            ),
            arrayOf("panel.lyrics_title", "settings.lyrics_translate_lang_title", "settings.lyrics_translate_lang_desc"),
        ),
        audioAdvanced = matchesAny(
            arrayOf("bit-perfect", "bitperfect", "bypass", "prefetch", "queue", "pipeline", "advanced"),
            arrayOf("panel.dsp_title"),
        ),
        downloads = matchesAny(
            arrayOf("download", "offline", "bitrate", "320", "compact", "folder", "storage"),
            arrayOf("settings.tab_library_storage", "downloads.title", "nav.downloads"),
        ),
        localFolders = matchesAny(
            arrayOf("local", "folder", "directory", "scan", "music", "library", "files"),
            arrayOf("settings.tab_library_storage", "local.title", "nav.local_files"),
        ),
        extensions = matchesAny(
            arrayOf("extension", "extensions", "plugin", "provider", "source", "audio source", "zip"),
            arrayOf("settings.tab_extensions", "nav.extensions"),
        ),
        integration = matchesAny(
            arrayOf(
                "tray", "close", "minimize", "media", "smtc", "mpris", "keys", "os", "system", "desktop",
                "update", "updates", "version", "release", "about", "gpu", "lite", "skia", "shader", "snowfall",
                "window", "reset layout", "layout", "panel", "adblock", "ads", "ublock", "advert", "tracker",
            ),
            arrayOf(
                "settings.tab_app", "settings.updates_group", "settings.updates_title",
                "settings.updates_check", "keys.settings_group", "keys.settings_title",
            ),
        ),
        diagnostics = matchesAny(
            arrayOf(
                "diagnostic", "log", "logs", "export", "report", "debug", "bug", "advanced",
                "cache", "timer", "latency", "http", "hook", "inspector", "developer", "geometry",
            ),
            arrayOf("settings.tab_app"),
        ),
    )
}

@Composable
internal fun SettingsSearchResults(
    query: String,
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenWelcome: () -> Unit,
    onOpenExtensions: () -> Unit,
    onClear: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val matches = remember(query, strings) { matchSettingsQuery(query, strings) }
    if (!matches.anyMatch) {
        SettingsGroup {
            Column(
                modifier = Modifier.fillMaxWidth().padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = strings.tf("settings.no_matches", query),
                    color = palette.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = strings.t("settings.subtitle"),
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                )
                SettingsActionButton(
                    label = strings.t("settings.clear_search"),
                    onClick = onClear,
                )
            }
        }
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (matches.look || matches.style || matches.controls || matches.feed) {
            AppearanceSettingsSection(
                settings = settings,
                services = services,
                navigator = navigator,
                showLook = matches.look,
                showStyle = matches.style,
                showControls = matches.controls,
                showFeed = matches.feed,
                forceExpandControls = matches.controls,
            )
        }
        if (matches.account || matches.accountAdvanced) {
            AccountSettingsSection(
                settings = settings,
                services = services,
                navigator = navigator,
                onOpenWelcome = onOpenWelcome,
                forceExpandAdvanced = matches.accountAdvanced,
            )
        }
        if (matches.audio || matches.lyrics || matches.audioAdvanced) {
            AudioAndLyricsSettingsSection(
                settings = settings,
                services = services,
                navigator = navigator,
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
            AppSystemSettingsSection(
                settings = settings,
                services = services,
                navigator = navigator,
                showIntegration = matches.integration,
                showDiagnostics = matches.diagnostics,
                forceExpandAdvanced = matches.diagnostics,
            )
        }
    }
}

@Composable
private fun ExtensionsSettingsSummarySection(
    services: DesktopAppServices,
    onOpenExtensions: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    val extensions by services.extensions.extensions.collectAsState()
    val ready by services.extensions.ready.collectAsState()
    val enabledCount = remember(extensions) { extensions.count { it.enabled } }
    val description = when {
        !ready && extensions.isEmpty() -> if (ru) "\u0417\u0430\u0433\u0440\u0443\u0437\u043A\u0430 \u0440\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u0439\u2026" else "Loading extensions\u2026"
        extensions.isEmpty() -> if (ru) {
            "\u0420\u0430\u0441\u0448\u0438\u0440\u0435\u043D\u0438\u044F \u043D\u0435 \u0443\u0441\u0442\u0430\u043D\u043E\u0432\u043B\u0435\u043D\u044B. \u0414\u043E\u0431\u0430\u0432\u043B\u044F\u0439\u0442\u0435 \u043F\u0430\u043A\u0435\u0442\u044B .zip \u0438 \u043D\u0430\u0441\u0442\u0440\u0430\u0438\u0432\u0430\u0439\u0442\u0435 \u043F\u0440\u0438\u043E\u0440\u0438\u0442\u0435\u0442 \u0438\u0441\u0442\u043E\u0447\u043D\u0438\u043A\u043E\u0432."
        } else {
            "No extensions installed. Install .zip packages and manage source priority."
        }
        else -> if (ru) {
            "\u0412\u043A\u043B\u044E\u0447\u0435\u043D\u043E $enabledCount \u0438\u0437 ${extensions.size}. \u0423\u043F\u0440\u0430\u0432\u043B\u0435\u043D\u0438\u0435 \u043F\u0430\u043A\u0435\u0442\u0430\u043C\u0438 \u0438 \u043F\u0440\u0438\u043E\u0440\u0438\u0442\u0435\u0442\u043E\u043C \u0438\u0441\u0442\u043E\u0447\u043D\u0438\u043A\u043E\u0432."
        } else {
            "$enabledCount of ${extensions.size} enabled. Manage packages and source priority."
        }
    }
    SettingsGroup(title = strings.t("settings.tab_extensions")) {
        SettingsActionRow(
            title = strings.t("settings.tab_extensions"),
            description = description,
            icon = Icons.Rounded.Extension,
            iconTint = palette.textSecondary,
        ) {
            SettingsActionButton(
                label = strings.t("settings.tab_extensions"),
                icon = Icons.Rounded.Extension,
                onClick = onOpenExtensions,
            )
        }
    }
}

@Composable
internal fun SettingsSearchPill(
    query: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    var focused by remember { mutableStateOf(false) }
    val trackFocus = rememberDesktopTextInputFocusCallback { focused = it }
    val baseFill = when {
        focused -> palette.surfaceHover
        palette.isImmersive -> palette.surface.copy(alpha = 0.78f)
        else -> palette.surfaceRaised
    }

    Row(
        modifier = modifier
            .height(38.dp)
            .clip(SearchInputShape)
            .background(baseFill)
            .then(
                when {
                    focused -> Modifier.border(2.dp, palette.accent, SearchInputShape)
                    palette.isAmoled -> Modifier.border(1.dp, palette.border, SearchInputShape)
                    else -> Modifier
                },
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = DesktopReveraIcons.Search,
            contentDescription = null,
            tint = if (focused || query.isNotEmpty()) palette.textPrimary else palette.textMuted,
            modifier = Modifier.size(15.dp),
        )
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    text = strings.t("settings.search_placeholder"),
                    color = palette.textMuted,
                    fontSize = 13.sp,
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
                    fontSize = 13.sp,
                ),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = strings.t("settings.search_placeholder") }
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
            val clearInteraction = remember { MutableInteractionSource() }
            val clearHovered by clearInteraction.collectIsHoveredAsState()
            var clearFocused by remember { mutableStateOf(false) }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(if (clearHovered) palette.surfaceHover else Color.Transparent)
                    .then(if (isKeyboardFocusVisible(clearFocused)) Modifier.border(2.dp, palette.accent, CircleShape) else Modifier)
                    .hoverable(clearInteraction)
                    .onFocusChanged { clearFocused = it.isFocused }
                    .semantics { contentDescription = strings.t("settings.clear_search") }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onClear),
            ) {
                Icon(DesktopReveraIcons.Close, null, tint = palette.textSecondary, modifier = Modifier.size(14.dp))
            }
        }
    }
}
