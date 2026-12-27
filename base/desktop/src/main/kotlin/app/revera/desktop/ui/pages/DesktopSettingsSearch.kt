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
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback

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

internal fun matchSettingsQuery(rawQuery: String): SettingsSearchMatches {
    val q = rawQuery.trim().lowercase()
    fun has(vararg terms: String): Boolean = terms.any { it.contains(q) || q.contains(it) }
    return SettingsSearchMatches(
        look = has("theme", "look", "classic", "immersive", "glass", "liquid", "mesh", "amoled", "oled", "black", "dark"),
        style = has("language", "locale", "russian", "english", "scale", "zoom", "accent", "color", "font", "manrope", "inter", "typography", "wallpaper", "background", "dim", "blur"),
        controls = has(
            "controls", "buttons", "topbar", "sidebar", "player", "friends", "updates", "equalizer",
            "dsp", "now playing", "lyrics", "queue", "devices", "radio", "recents", "recap",
            "canvas", "video", "videos", "loop", "visuals",
        ),
        feed = has("feed", "home", "podcast", "audiobook", "dj", "hide", "discovery"),
        account = has("account", "sign", "login", "spotify", "tv", "vidaa", "pair", "youtube", "ytm", "qr", "phone", "reconnect", "sync", "logout"),
        accountAdvanced = has("cookie", "sp_dc", "sapisid", "https", "session", "token", "import", "browser"),
        audio = has("audio", "playback", "quality", "lossless", "automix", "crossfade", "autoplay", "radio", "similar", "recommendations", "infinite", "chromium", "chrome", "browser", "slim", "tv", "vidaa", "128k", "aac", "free", "cookie", "widevine", "sync", "dsp", "equalizer", "eq", "autoeq", "reverb"),
        lyrics = has(
            "lyric", "karaoke", "word", "translation", "translator", "romanization",
            "netease", "genius", "provider", "cache", "ai", "llm", "ollama",
            "groq", "openrouter", "deepseek", "gemini", "bing", "yandex", "google", "slang",
        ),
        audioAdvanced = has("bit-perfect", "bitperfect", "bypass", "data saver", "prefetch", "queue", "advanced"),
        downloads = has("download", "offline", "bitrate", "320", "compact", "folder", "storage"),
        localFolders = has("local", "folder", "directory", "scan", "music", "library", "files"),
        extensions = has("extension", "extensions", "plugin", "provider", "source", "audio source", "zip"),
        integration = has("tray", "close", "minimize", "media", "smtc", "mpris", "keys", "os", "system", "desktop", "update", "updates", "version", "release"),
        diagnostics = has(
            "diagnostic", "log", "export", "report", "debug", "bug", "advanced",
            "adblock", "ads", "ublock", "advert", "tracker", "cache", "timer",
            "latency", "http", "hook", "inspector", "developer",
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
    val matches = remember(query) { matchSettingsQuery(query) }
    if (!matches.anyMatch) {
        SettingsGroup {
            Column(
                modifier = Modifier.fillMaxWidth().padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(strings.tf("settings.no_matches", query), color = palette.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(strings.t("settings.subtitle"), color = palette.textSecondary, fontSize = 12.sp)
                DesktopSecondaryButton(label = strings.t("settings.clear_search"), onClick = onClear)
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
            )
        }
        if (matches.account || matches.accountAdvanced) {
            AccountSettingsSection(settings, services, navigator, onOpenWelcome, forceExpandAdvanced = matches.accountAdvanced)
        }
        if (matches.audio || matches.lyrics || matches.audioAdvanced) {
            AudioAndLyricsSettingsSection(
                settings,
                services,
                navigator,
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
    val strings = LocalReveraStrings.current
    val extensions by services.extensions.extensions.collectAsState()
    val ready by services.extensions.ready.collectAsState()
    val enabledCount = remember(extensions) { extensions.count { it.enabled } }
    val description = when {
        !ready && extensions.isEmpty() -> "Initializing extension host\u2026"
        extensions.isEmpty() -> "No extensions installed. Install .zip packages and manage source priority."
        else -> "$enabledCount of ${extensions.size} enabled. Manage .zip packages, source order, and logs."
    }
    SettingsGroup(title = strings.t("settings.tab_extensions")) {
        SettingsActionRow(
            title = strings.t("settings.tab_extensions"),
            description = description,
            icon = Icons.Rounded.Extension,
            iconTint = palette.accent,
        ) {
            DesktopSecondaryButton(label = strings.t("settings.tab_extensions"), icon = Icons.Rounded.Extension, onClick = onOpenExtensions)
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
    val searchShape = RoundedCornerShape(6.dp)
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
            if (query.isEmpty()) Text(strings.t("settings.search_placeholder"), color = palette.textMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(if (clearHovered) Color.White.copy(alpha = 0.14f) else Color.Transparent)
                    .hoverable(clearInteraction)
                    .semantics { contentDescription = strings.t("settings.clear_search") }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .reveraPressable(pressedScale = 0.90f, onClick = onClear),
            ) {
                Icon(DesktopReveraIcons.Close, null, tint = palette.textSecondary, modifier = Modifier.size(14.dp))
            }
        }
    }
}
