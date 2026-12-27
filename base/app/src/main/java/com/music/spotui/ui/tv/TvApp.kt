/*
 * The shell, Home shelves and list page follow Apple Music TV
 * (https://github.com/JObersi10/apple-music-tv), GPL-3.0, android/app/src/main/java/com/applemusicktv/ui/
 * AppShell.kt, screens/HomeScreen.kt and screens/PlaylistDetailScreen.kt at 7e5c594.
 * Modified for Myspoti, 2026-11.
 *
 * Changes: Myspoti's own data (Home feed, Your Library, search, lists) and engine; one stack of
 * lists over the open tab instead of a navigation graph; no onboarding, video, radio, settings
 * or update checks (those stay on the phone).
 */
// Parts adapted from Android's Jetcaster sample (https://github.com/android/compose-samples), Copyright 2024 The Android Open Source Project, Apache License 2.0.
// Parts adapted from Android's JetStream sample (https://github.com/android/tv-samples), Copyright 2023 Google LLC, Apache License 2.0.
package com.music.spotui.ui.tv

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.myspoti.engine.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.delay

/**
 * Android TV: a version of the app made for the remote. A floating bar of tabs (Home, Your
 * Library, Search, Now Playing) over shelves of covers; a list opens over its tab and Back closes
 * it; a song played goes to the full-screen player. Extensions have their tab (the store, the
 * installed ones, their settings); settings and downloads stay on the phone; playback, extensions
 * and Connect are the same engine.
 */
object Tv {
    /** A TV (leanback) device, or a phone or tablet in TV mode. */
    fun isTv(context: Context): Boolean =
        (context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
}

@Composable
fun TvApp() {
    var tab by remember { mutableStateOf(TvTab.Home) }
    // The tab the player was opened from, for Back.
    var from by remember { mutableStateOf(TvTab.Home) }
    val pages = remember { mutableStateListOf<TvPage>() }
    var blackout by remember { mutableStateOf(false) }
    fun select(t: TvTab) {
        if (t == TvTab.NowPlaying && tab != TvTab.NowPlaying) from = tab
        pages.clear()
        tab = t
    }
    val open: (TvPage) -> Unit = { pages += it }
    val played: () -> Unit = { select(TvTab.NowPlaying) }

    BackHandler(enabled = blackout) { blackout = false }
    BackHandler(enabled = !blackout && pages.isNotEmpty()) { pages.removeAt(pages.lastIndex) }
    BackHandler(enabled = !blackout && pages.isEmpty() && tab == TvTab.NowPlaying) { tab = from }
    BackHandler(enabled = !blackout && pages.isEmpty() && (tab == TvTab.Library || tab == TvTab.Search || tab == TvTab.Extensions || tab == TvTab.Settings)) { tab = TvTab.Home }

    Box(Modifier.fillMaxSize()) {
        TvFrame(tab, ::select) {
            when {
                // The player's artist opens over the tab it was opened from.
                tab == TvTab.NowPlaying -> TvNowPlaying(
                    onArtist = { id, name -> tab = from; pages.clear(); pages += TvPage.Artist(id, name) },
                    onBlackout = { blackout = true },
                )
                pages.isNotEmpty() -> when (val p = pages.last()) {
                    is TvPage.Songs -> TvSongs(p.entry, played)
                    is TvPage.Artist -> TvArtist(p, open, played)
                    is TvPage.Show -> TvShow(p, played)
                }
                tab == TvTab.Home -> TvHome(open)
                tab == TvTab.Library -> TvLibrary(open)
                tab == TvTab.Extensions -> TvExtensions()
                tab == TvTab.Settings -> TvSettings(onBlackout = { blackout = true })
                else -> TvSearch(open, played)
            }
        }
        if (blackout) {
            val wakeFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { delay(50); wakeFocus.requestFocus() } }
            Box(
                Modifier.fillMaxSize()
                    .background(Color.Black)
                    .focusRequester(wakeFocus)
                    .focusable()
                    .onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown) { blackout = false; return@onPreviewKeyEvent true }
                        false
                    }
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { blackout = false },
            )
        }
    }
}

/** The page of [tab] under the floating bar of tabs. */
@Composable
internal fun TvFrame(tab: TvTab, onSelect: (TvTab) -> Unit, page: @Composable () -> Unit) {
    val homeLabel = stringResource(R.string.navigationbar_musicappitems_home_title)
    val libraryLabel = stringResource(R.string.aa_library)
    val searchLabel = stringResource(R.string.navigationbar_musicappitems_search_title)
    val extensionsLabel = stringResource(R.string.extensions_title)
    val nowPlayingLabel = stringResource(R.string.immersive_shell_now_playing)
    val settingsLabel = stringResource(R.string.tv_tab_settings)
    val labels = remember(homeLabel, libraryLabel, searchLabel, extensionsLabel, nowPlayingLabel, settingsLabel) {
        mapOf(
            TvTab.Home to homeLabel,
            TvTab.Library to libraryLabel,
            TvTab.Search to searchLabel,
            TvTab.Extensions to extensionsLabel,
            TvTab.NowPlaying to nowPlayingLabel,
            TvTab.Settings to settingsLabel,
        )
    }
    Box(Modifier.fillMaxSize().background(TvBg)) {
        // The player runs under the bar to the top of the screen; the other pages start below it.
        Box(Modifier.fillMaxSize().padding(top = if (tab == TvTab.NowPlaying) 0.dp else TvBarHeight)) { page() }
        TvTopBar(tab, labels, onSelect, Modifier.align(Alignment.TopCenter))
    }
}

internal val TvRowFocusSpec = tween<Float>(150)
private val TvButtonFillSpec = tween<Color>(150)
private val TvPillButtonShape = RoundedCornerShape(50)

/**
 * Play or Shuffle, as Jetcaster's ButtonWithIcon on tv-material's Button: a pill (Play in the
 * accent), light with dark words and a little larger when focused.
 */
@Composable
internal fun TvPillButton(icon: ImageVector, label: String, filled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val fState = animateFloatAsState(if (focused) 1f else 0f, TvRowFocusSpec, label = "buttonFocus")
    val containerState = animateColorAsState(when { focused -> TvOnSurface; filled -> TvAccent; else -> Color(0x29FFFFFF) }, TvButtonFillSpec, label = "buttonFill")
    val content = if (focused) TvInverseOnSurface else Color.White
    Row(
        modifier.graphicsLayer {
            val sc = 1f + 0.1f * fState.value
            scaleX = sc
            scaleY = sc
        }
            .clip(TvPillButtonShape)
            .drawBehind { drawRect(containerState.value) }
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(start = 16.dp, end = 20.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = content, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, style = TvType.titleSmall, color = content, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun TvRetry(onRetry: () -> Unit) {
    val focus = remember { FocusRequester() }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        TvPillButton(Icons.Default.Refresh, stringResource(R.string.retry_button), filled = false, modifier = Modifier.focusRequester(focus), onClick = onRetry)
    }
    LaunchedEffect(Unit) { runCatching { delay(80); focus.requestFocus() } }
}

internal const val TV_LIKED_URI = "spotify:collection:tracks"

internal fun formatMs(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val m = s / 60
    val sec = s % 60
    return if (sec < 10) "$m:0$sec" else "$m:$sec"
}

internal fun tvPlaySong(song: SongsModel, contextUri: String?, songs: List<SongsModel>) {
    SongPlayer.playSong(song.url, contextUri = contextUri, songs = songs)
    Graph.currentSongState.updateSongState(song.coverUri, song.title, song.singer, true, song.id, songs.indexOf(song).coerceAtLeast(0), song.album)
}
