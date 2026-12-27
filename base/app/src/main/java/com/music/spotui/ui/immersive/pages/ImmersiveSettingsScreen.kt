package com.music.spotui.ui.immersive.pages

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.NavController
import app.myspoti.engine.R
import app.myspoti.extensions.Action
import com.music.spotui.data.preferences.CrossfadePref
import com.music.spotui.data.preferences.TransitionPref
import com.music.spotui.di.NativeAudio
import com.music.spotui.ui.components.switchAccountDetail
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveSearchField
import com.music.spotui.ui.immersive.motion.ImmersiveMotion
import com.music.spotui.ui.immersive.shell.ImmersiveBarAction
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.screens.LibrarySyncScreen
import com.music.spotui.ui.screens.SettingsSearch
import com.music.spotui.ui.screens.sourceLineSummary

/** Where the Immersive Settings are: the list of categories, one category, or a choice inside it. */
internal enum class SettingsPage {
    Root, Playback, Prefetch, Sources, Lyrics, StreamingWifi, StreamingCell, Crossfade,
    NormalizeVolume, Downloads, DownloadQuality, Storage, Data, Display, Look, Rotation,
    Language, LyricsLanguage, App, Accounts, Library, Wallpaper, Themes, LibraryBackup,
}

/**
 * Settings of the Immersive look, replacing the Classic `SettingsScreen`: the same preferences
 * and actions (every switch writes through the same stores) as iOS-style inset groups, one page
 * per category and one for each choice (quality, language, look...). A pushed page slides in on a
 * spring and back leaves it; with "reduce motion" they cross-fade.
 */
@Composable
fun ImmersiveSettingsScreen(navController: NavController) {
    val context = LocalContext.current
    var normalizationLevel by remember { mutableStateOf(NativeAudio.normalizationLevel) }
    // The pages pushed so far, so back pops one before it leaves Settings.
    // Saved by name, so a recreation (a language change, say) keeps the page the user is on.
    val stack = rememberSaveable(
        saver = listSaver(
            save = { list -> list.map { it.name } },
            restore = { names -> names.map { SettingsPage.valueOf(it) }.toMutableStateList() },
        ),
    ) { mutableStateListOf<SettingsPage>() }
    val page = stack.lastOrNull() ?: SettingsPage.Root
    val reduce = rememberReduceMotion()
    var pushing by remember { mutableStateOf(true) }
    val pop: () -> Unit = { pushing = false; stack.removeAt(stack.lastIndex) }
    BackHandler(enabled = stack.isNotEmpty(), onBack = pop)
    val open: (SettingsPage) -> Unit = { pushing = true; stack += it }
    val back: () -> Unit = { if (stack.isNotEmpty()) pop() else navController.popBackStack() }
    AnimatedContent(
        targetState = page,
        transitionSpec = {
            when {
                reduce -> fadeIn(tween(ImmersiveMotion.FADE_MS)) togetherWith fadeOut(tween(ImmersiveMotion.FADE_MS))
                !pushing ->
                    (slideInHorizontally(tween(ImmersiveMotion.MEDIUM_MS)) { -it / 3 } + fadeIn(tween(ImmersiveMotion.MEDIUM_MS))) togetherWith
                        (slideOutHorizontally(tween(ImmersiveMotion.MEDIUM_MS)) { it } + fadeOut(tween(160)))
                else ->
                    (slideInHorizontally(spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset(1, 1))) { it } + fadeIn(tween(160))) togetherWith
                        (slideOutHorizontally(tween(ImmersiveMotion.MEDIUM_MS)) { -it / 3 } + fadeOut(tween(ImmersiveMotion.MEDIUM_MS)))
            }
        },
        label = "settings pages",
    ) { p ->
        when (p) {
            SettingsPage.Root -> SettingsRoot(navController, open, back)
            SettingsPage.Playback -> PlaybackPage(navController, open, back, normalizationLevel)
            SettingsPage.Prefetch -> ImmersivePrefetchPage(back)
            SettingsPage.Sources -> SourcesPage(navController, back)
            SettingsPage.Lyrics -> LyricsPage(open, back)
            SettingsPage.StreamingWifi -> StreamingPage(cellular = false, back)
            SettingsPage.StreamingCell -> StreamingPage(cellular = true, back)
            SettingsPage.Crossfade -> CrossfadePage(back)
            SettingsPage.NormalizeVolume -> NormalizeVolumePage(normalizationLevel, back) {
                normalizationLevel = it
                NativeAudio.setNormalizationLevel(context, it)
            }
            SettingsPage.Downloads -> DownloadsPage(navController, open, back)
            SettingsPage.DownloadQuality -> DownloadQualityPage(back)
            SettingsPage.Storage -> StoragePage(back)
            SettingsPage.Data -> DataPage(back)
            SettingsPage.Display -> DisplayPage(open, back)
            SettingsPage.Look -> LookPage(back)
            SettingsPage.Rotation -> RotationPage(back)
            SettingsPage.Language -> LanguagePage(back)
            SettingsPage.LyricsLanguage -> LyricsLanguagePage(back)
            SettingsPage.App -> AppPage(back)
            SettingsPage.Accounts -> AccountsPage(open, back)
            SettingsPage.LibraryBackup -> LibrarySyncScreen(immersive = true, back = back)
            SettingsPage.Library -> LibraryPage(navController, back)
            SettingsPage.Wallpaper -> WallpaperPage(back)
            SettingsPage.Themes -> ThemesPage(back)
        }
    }
}

@Composable
private fun SettingsRoot(navController: NavController, open: (SettingsPage) -> Unit, back: () -> Unit) {
    val crossfade = CrossfadePref.seconds
    val audioLine = sourceLineSummary(Action.AUDIO_SOURCE)
    // The search button: a field over the page, the rows of every page it finds, a tap opens one.
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(enabled = query != null) { query = null }
    val ctx = LocalContext.current
    val focus = remember { FocusRequester() }
    ImmersivePage(
        title = stringResource(R.string.settings_title),
        onBack = back,
        actions = {
            ImmersiveBarAction(
                Icons.Rounded.Search,
                stringResource(R.string.settings_search),
                onClick = { query = if (query == null) "" else null },
            )
        },
    ) {
        query?.let { q ->
            immersiveBlock("search") {
                ImmersiveSearchField(
                    query = q,
                    onQueryChange = { query = it },
                    onSubmit = {},
                    focusRequester = focus,
                    placeholder = stringResource(R.string.settings_search_hint),
                )
                LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            }
            if (q.isNotBlank()) {
                val hits = SettingsSearch.search(SettingsSearch.immersive, q) { ctx.getString(it) }
                if (hits.isEmpty()) immersiveBlock("search:none") {
                    Text(stringResource(R.string.settings_search_empty), style = Immersive.Subhead)
                }
                immersiveGroup("search:hits") {
                    hits.forEach { h ->
                        row {
                            ImmersiveGroupRow(
                                stringResource(h.title),
                                detail = if (h.detail != 0) stringResource(h.detail) else null,
                                chevron = true,
                                onClick = {
                                    query = null
                                    if (h.title == R.string.extensions_title) navController.navigate(Routes.Extensions.route)
                                    else open(SettingsPage.valueOf(h.place))
                                },
                            )
                        }
                    }
                }
                return@ImmersivePage
            }
        }
        // Where the music comes from, first: the music account (the library, the recommendations)
        // and the sources that play and download; then how it is listened to; then the app itself.
        immersiveGroup("music", headerRes = R.string.settings_group_music_sources) {
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.accounts_title),
                    detail = switchAccountDetail(),
                    icon = Icons.Rounded.Person,
                    chevron = true,
                    onClick = { open(SettingsPage.Accounts) },
                )
            }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_sources_tab),
                    icon = Icons.Rounded.Tune,
                    chevron = true,
                    detail = audioLine ?: stringResource(R.string.settings_sources_detail),
                    onClick = { open(SettingsPage.Sources) },
                )
            }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.extensions_title),
                    detail = stringResource(R.string.extensions_row_detail),
                    icon = Icons.Rounded.Extension,
                    chevron = true,
                    onClick = { navController.navigate(Routes.Extensions.route) },
                )
            }
        }
        immersiveGroup("root", headerRes = R.string.settings_group_listening) {
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_section_playback),
                    icon = Icons.Rounded.PlayArrow,
                    chevron = true,
                    onClick = { open(SettingsPage.Playback) },
                )
            }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_transitions_title),
                    icon = Icons.Rounded.GraphicEq,
                    chevron = true,
                    value = transitionValue(crossfade),
                    onClick = { open(SettingsPage.Crossfade) },
                )
            }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_section_library),
                    icon = Icons.Rounded.LibraryMusic,
                    chevron = true,
                    onClick = { open(SettingsPage.Library) },
                )
            }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_section_downloads),
                    icon = Icons.Rounded.Download,
                    chevron = true,
                    onClick = { open(SettingsPage.Downloads) },
                )
            }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_section_lyrics),
                    icon = Icons.Rounded.Lyrics,
                    chevron = true,
                    onClick = { open(SettingsPage.Lyrics) },
                )
            }
        }
        immersiveGroup("more", headerRes = R.string.settings_section_app) {
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_section_display),
                    icon = Icons.Rounded.Palette,
                    chevron = true,
                    onClick = { open(SettingsPage.Display) },
                )
            }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_section_data),
                    icon = Icons.Rounded.SignalCellularAlt,
                    chevron = true,
                    onClick = { open(SettingsPage.Data) },
                )
            }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_section_storage),
                    icon = Icons.Rounded.Storage,
                    chevron = true,
                    onClick = { open(SettingsPage.Storage) },
                )
            }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_section_app),
                    icon = Icons.Rounded.Info,
                    chevron = true,
                    onClick = { open(SettingsPage.App) },
                )
            }
        }
    }
}

/** Off, a crossfade of N s or AutoMix: the value of the Transitions rows. */
@Composable
internal fun transitionValue(crossfade: Int): String = when (TransitionPref.mode) {
    TransitionPref.Mode.AUTOMIX -> stringResource(R.string.settings_automix_title)
    TransitionPref.Mode.CROSSFADE -> stringResource(R.string.settings_transition_crossfade_value, crossfade)
    TransitionPref.Mode.OFF -> stringResource(R.string.settings_crossfade_off)
}
