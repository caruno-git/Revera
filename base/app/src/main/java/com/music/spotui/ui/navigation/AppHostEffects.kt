package com.music.spotui.ui.navigation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.cli.CliReceiver
import com.music.spotui.data.api.GeniusMeaning
import com.music.spotui.data.api.InviteLinks
import com.music.spotui.data.api.PagePrefetch
import com.music.spotui.data.preferences.WallpaperPref
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.CommunityAnnouncement
import com.music.spotui.ui.components.DownloadAsk
import com.music.spotui.ui.components.SpotifyCode
import com.music.spotui.ui.components.SpotifyCodeSheet
import com.music.spotui.ui.components.readerLanguage
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.look.rememberArtworkColors
import com.music.spotui.ui.screens.BlendInviteSheet
import com.music.spotui.ui.screens.Setup
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

private val DefaultTrackAccent = Color(0xFFFF4F7B)

/**
 * App-wide launch, deep-link, invite, prefetch, and live track-accent effects hosted alongside
 * the root navigation controller in [com.music.spotui.App].
 */
@Composable
internal fun AppHostEffects(navController: NavHostController) {
    // Debug and beta builds: `myspoti-cli nav <route>` (see CliReceiver).
    LaunchedEffect(Unit) { CliReceiver.nav.collect { r -> runCatching { navController.navigate(r) } } }
    // A page the onboarding asked for ("See the extensions").
    LaunchedEffect(Unit) {
        Setup.openAfter?.let { r -> Setup.openAfter = null; runCatching { navController.navigate(r) } }
    }
    // "See the extensions" in the dialog a download shows when no download extension is installed.
    LaunchedEffect(Unit) { DownloadAsk.openRoute.collect { r -> runCatching { navController.navigateSingleTop(r) } } }

    CommunityAnnouncement()
    // The playlists at the top of the library, fetched ahead on Wi-Fi (see PagePrefetch).
    LaunchedEffect(Unit) { PagePrefetch.start() }

    // Colours that follow the wallpaper: made again when what was kept is not for the wallpaper that is set.
    val appContext = LocalContext.current.applicationContext
    LaunchedEffect(Unit) { WallpaperPref.start(appContext) }

    // A collaborative-playlist invitation was opened (see InviteLinks): its playlist page offers "Join".
    val invite by InviteLinks.pending.collectAsState()
    LaunchedEffect(invite) {
        val i = invite?.takeIf { !it.opened } ?: return@LaunchedEffect
        MyspotiRuntime.api.ready.first { it }
        i.opened = true
        navController.navigateSingleTop(playlistRoute(i.playlistId))
    }

    // A Blend invitation was opened (see InviteLinks): who invites, and "Join", over the app.
    val blendLink by InviteLinks.blend.collectAsState()
    blendLink?.let { link ->
        BlendInviteSheet(link, navController) {
            if (InviteLinks.blend.value === link) InviteLinks.blend.value = null
        }
    }

    // Genius's explanations of the song playing, read while it starts: ready when the lyrics open.
    val geniusLang = readerLanguage()
    val playingUri = SongPlayer.nowPlaying.value.uri
    val playingCover = Graph.currentSongState.coverUri.value
    val liveCoverPalette = rememberArtworkColors(playingCover.takeIf { it.isNotBlank() })
    val targetTrackAccent = remember(liveCoverPalette, playingCover) {
        if (playingCover.isBlank()) null else Immersive.accentFromPalette(liveCoverPalette.colors)
    }
    val animatedTrackAccent by animateColorAsState(
        targetValue = targetTrackAccent ?: DefaultTrackAccent,
        animationSpec = tween(750),
        label = "appTrackAccent",
    )
    Immersive.trackAccent = if (targetTrackAccent != null) animatedTrackAccent else null
    LaunchedEffect(playingUri) {
        if (!playingUri.startsWith("spotify:track:")) return@LaunchedEffect
        delay(2_000) // the song's own loads first
        val st = Graph.currentSongState
        GeniusMeaning.prefetch(playingUri.substringAfterLast(':'), st.title.value, st.singer.value, geniusLang)
    }

    // A shared link to a list / artist / podcast: its page, over whatever was open.
    val pageLink by InviteLinks.page.collectAsState()
    LaunchedEffect(pageLink) {
        val uri = pageLink ?: return@LaunchedEffect
        InviteLinks.page.value = null
        val id = uri.substringAfterLast(':')
        PlayerSheet.close()
        runCatching {
            navController.navigateSingleTop(
                when (uri.split(':')[1]) {
                    "playlist" -> playlistRoute(id)
                    "album" -> albumRoute("", "", id)
                    "artist" -> artistRoute("artist", id)
                    else -> showRoute(uri)
                },
            )
        }
    }

    val shareTarget by SpotifyCode.request.collectAsState()
    shareTarget?.let { t -> SpotifyCodeSheet(t) { SpotifyCode.request.value = null } }
}
