package com.music.spotui.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.di.NativeAudio
import com.music.spotui.pass.PassReceiveDialog
import com.music.spotui.pass.PassSendFlow
import com.music.spotui.ui.components.NormalizeVolumeOptions
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.PageFill
import com.music.spotui.ui.theme.tone

internal const val SUB_TRANSITIONS = "transitions"
internal const val SUB_NORMALIZE_VOLUME = "normalizeVolume"
internal const val SUB_WALLPAPER = "wallpaper"
internal const val SUB_THEMES = "themes"

private const val TAB_PLAYBACK = 0
private const val TAB_SOURCES = 1
private const val TAB_LYRICS = 2
private const val TAB_DOWNLOADS = 3
private const val TAB_LOOK = 4
private const val TAB_ABOUT = 5
private const val TAB_ACCOUNT = 6
private const val TAB_LIBRARY = 7

/** The tabs as shown, by their index: the music account, the sources, playback, library, lyrics, downloads, appearance, about. */
private val TAB_ORDER = listOf(TAB_ACCOUNT, TAB_SOURCES, TAB_PLAYBACK, TAB_LIBRARY, TAB_LYRICS, TAB_DOWNLOADS, TAB_LOOK, TAB_ABOUT)

/**
 * Settings, on one page: sound quality (streaming and downloads), the download source,
 * data and battery, display, language, and the player's own repair tools.
 */
@Composable
fun SettingsScreen(navController: NavController) {
    val ctx = LocalContext.current
    var passSend by remember { mutableStateOf(false) }
    var passReceive by remember { mutableStateOf(false) }
    if (passSend) PassSendFlow { passSend = false }
    if (passReceive) PassReceiveDialog { passReceive = false }
    var normalizationLevel by remember { mutableStateOf(NativeAudio.normalizationLevel) }
    var sub by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(enabled = sub != null) { sub = null }
    var tab by rememberSaveable { mutableIntStateOf(TAB_PLAYBACK) }
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(enabled = query != null) { query = null }

    Column(Modifier.fillMaxSize().background(PageFill).statusBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(4.dp)) {
            IconButton(onClick = { if (sub != null) sub = null else navController.popBackStack() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.accessibility_navigate_back), tint = AppText)
            }
            Text(
                stringResource(
                    when (sub) {
                        "library-backup" -> R.string.library_sync_title
                        SUB_TRANSITIONS -> R.string.settings_transitions_title
                        SUB_NORMALIZE_VOLUME -> R.string.settings_normalize_volume_title
                        SUB_WALLPAPER -> R.string.wallpaper_title
                        SUB_THEMES -> R.string.themes_title
                        else -> R.string.settings_title
                    },
                ),
                color = AppText,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            if (sub == null) IconButton(onClick = { query = if (query == null) "" else null }) {
                Icon(Icons.Default.Search, contentDescription = stringResource(R.string.settings_search), tint = AppText)
            }
        }

        query?.let { q ->
            val focus = remember { FocusRequester() }
            OutlinedTextField(
                value = q,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.settings_search_hint), color = AppMuted) },
                leadingIcon = { Icon(Icons.Default.Search, null, tint = AppMuted) },
                shape = RoundedCornerShape(24.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = AppText,
                    unfocusedTextColor = AppText,
                    focusedBorderColor = AppAccent,
                    unfocusedBorderColor = tone(0xFF3E3E3E),
                    cursorColor = AppAccent,
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).focusRequester(focus),
            )
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            if (q.isNotBlank()) {
                val hits = SettingsSearch.search(SettingsSearch.classic, q) { ctx.getString(it) }
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
                    if (hits.isEmpty()) Text(
                        stringResource(R.string.settings_search_empty),
                        color = AppMuted,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                    )
                    hits.forEach { h ->
                        Column(
                            Modifier.fillMaxWidth().clickable {
                                query = null
                                when (h.place) {
                                    SUB_TRANSITIONS, SUB_NORMALIZE_VOLUME, SUB_WALLPAPER, SUB_THEMES -> sub = h.place
                                    else -> tab = h.place.toInt()
                                }
                            }.padding(horizontal = 20.dp, vertical = 10.dp),
                        ) {
                            Text(stringResource(h.title), color = AppText, fontSize = 16.sp)
                            if (h.detail != 0) Text(stringResource(h.detail), color = AppMuted, fontSize = 12.sp)
                        }
                    }
                }
                return@Column
            }
        }

        if (sub == "library-backup") {
            LibrarySyncScreen(back = { sub = null })
            return@Column
        }
        if (sub == SUB_TRANSITIONS || sub == SUB_NORMALIZE_VOLUME || sub == SUB_THEMES || sub == SUB_WALLPAPER) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
                when (sub) {
                    SUB_TRANSITIONS -> TransitionsRow()
                    SUB_NORMALIZE_VOLUME -> NormalizeVolumeOptions(normalizationLevel) {
                        normalizationLevel = it
                        NativeAudio.setNormalizationLevel(ctx, it)
                    }
                    SUB_THEMES -> ThemesPage()
                    SUB_WALLPAPER -> WallpaperPage()
                }
                Spacer(Modifier.height(bottomBarsSpace()))
            }
            return@Column
        }

        val tabs = listOf(
            R.string.settings_section_playback,
            R.string.settings_sources_tab,
            R.string.settings_section_lyrics,
            R.string.settings_section_downloads,
            R.string.settings_tab_appearance,
            R.string.settings_tab_about,
            R.string.accounts_title,
            R.string.settings_section_library,
        )
        ScrollableTabRow(
            selectedTabIndex = TAB_ORDER.indexOf(tab).coerceAtLeast(0),
            containerColor = Color.Transparent,
            contentColor = AppText,
            edgePadding = 12.dp,
            indicator = { positions ->
                TabRowDefaults.SecondaryIndicator(
                    Modifier.tabIndicatorOffset(positions[TAB_ORDER.indexOf(tab).coerceAtLeast(0)]),
                    color = AppAccent,
                )
            },
            divider = { HorizontalDivider(color = tone(0xFF2A2A2A)) },
        ) {
            TAB_ORDER.forEach { i ->
                Tab(
                    selected = tab == i,
                    onClick = { tab = i },
                    text = { Text(stringResource(tabs[i]), fontSize = 14.sp, fontWeight = if (tab == i) FontWeight.Bold else FontWeight.Normal) },
                    selectedContentColor = AppText,
                    unselectedContentColor = AppMuted,
                )
            }
        }

        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            when (tab) {
                TAB_PLAYBACK -> SettingsPlaybackTab(
                    navController = navController,
                    normalizationLevel = normalizationLevel,
                    onOpenSub = { sub = it },
                )
                TAB_LIBRARY -> SettingsLibraryTab(navController = navController)
                TAB_LYRICS -> SettingsLyricsTab()
                TAB_DOWNLOADS -> SettingsDownloadsTab(
                    navController = navController,
                    onOpenSourcesTab = { tab = TAB_SOURCES },
                )
                TAB_LOOK -> SettingsAppearanceTab(onOpenSub = { sub = it })
                TAB_SOURCES -> SettingsSourcesTab(navController = navController)
                TAB_ABOUT -> SettingsAboutTab()
                TAB_ACCOUNT -> SettingsAccountTab(
                    onOpenBackup = { sub = "library-backup" },
                    onOpenPassSend = { passSend = true },
                    onOpenPassReceive = { passReceive = true },
                )
            }
            Spacer(Modifier.height(bottomBarsSpace()))
        }
    }
}

@Composable
internal fun Section(title: Int) {
    Text(
        stringResource(title).uppercase(),
        color = AppAccent,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.sp,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp),
    )
}

@Composable
internal fun SettingsDivider() = HorizontalDivider(color = tone(0xFF2A2A2A), modifier = Modifier.padding(top = 8.dp))

@Composable
internal fun PlaybackSettingsLink(
    title: String,
    detail: String,
    value: String,
    valueColor: Color = AppMuted,
    onOpen: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = AppText, fontSize = 16.sp)
            Text(detail, color = AppMuted, fontSize = 12.sp)
        }
        Text(value, color = valueColor, fontSize = 14.sp, modifier = Modifier.padding(start = 12.dp))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = AppMuted)
    }
}

@Composable
internal fun OptionRow(
    label: String,
    detail: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChecked: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChecked)
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = AppText, fontSize = 16.sp)
            Text(detail, color = AppMuted, fontSize = 12.sp)
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = null)
    }
}
