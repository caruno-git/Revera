/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.look

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Unified registry of custom Revera Desktop vector icons loaded from SVG resources under `icons/`
 * and cached in memory by [DesktopSvgIconLoader].
 */
object DesktopReveraIcons {

    val ReveraLogo: ImageVector by lazy { svg("revera_logo", "ReveraLogo") }
    val Home: ImageVector by lazy { svg("home", "Home") }
    val HomeFilled: ImageVector by lazy { svg("home_filled", "HomeFilled") }
    val Search: ImageVector by lazy { svg("search", "Search") }
    val SearchFilled: ImageVector by lazy { svg("search_filled", "SearchFilled") }
    val Library: ImageVector by lazy { svg("library", "Library") }
    val LibraryFilled: ImageVector by lazy { svg("library_filled", "LibraryFilled") }
    val Recents: ImageVector by lazy { svg("recents", "Recents") }
    val Downloads: ImageVector by lazy { svg("downloads", "Downloads") }
    val LocalFiles: ImageVector by lazy { svg("local_files", "LocalFiles") }
    val Radio: ImageVector by lazy { svg("radio", "Radio") }
    val WhatsNew: ImageVector by lazy { svg("whats_new", "WhatsNew") }
    val Recap: ImageVector by lazy { svg("recap", "Recap") }
    val Friends: ImageVector by lazy { svg("friends", "Friends") }
    val Playlists: ImageVector by lazy { svg("playlists", "Playlists") }
    val Albums: ImageVector by lazy { svg("albums", "Albums") }
    val Artists: ImageVector by lazy { svg("artists", "Artists") }
    val Podcasts: ImageVector by lazy { svg("podcasts", "Podcasts") }

    val Play: ImageVector by lazy { svg("play", "Play") }
    val Pause: ImageVector by lazy { svg("pause", "Pause") }
    val Next: ImageVector by lazy { svg("next", "Next") }
    val Previous: ImageVector by lazy { svg("previous", "Previous") }
    val Shuffle: ImageVector by lazy { svg("shuffle", "Shuffle") }
    val Repeat: ImageVector by lazy { svg("repeat", "Repeat") }
    val RepeatOne: ImageVector by lazy { svg("repeat_one", "RepeatOne") }
    val Favorite: ImageVector by lazy { svg("like", "Favorite") }
    val FavoriteFilled: ImageVector by lazy { svg("like_filled", "FavoriteFilled") }

    val VolumeMute: ImageVector by lazy { svg("volume_mute", "VolumeMute") }
    val VolumeLow: ImageVector by lazy { svg("volume_low", "VolumeLow") }
    val VolumeHigh: ImageVector by lazy { svg("volume_high", "VolumeHigh") }
    val Lyrics: ImageVector by lazy { svg("lyrics", "Lyrics") }
    val Queue: ImageVector by lazy { svg("queue", "Queue") }
    val Dsp: ImageVector by lazy { svg("dsp", "Dsp") }
    val Devices: ImageVector by lazy { svg("devices", "Devices") }
    val NowPlaying: ImageVector by lazy { svg("now_playing", "NowPlaying") }
    val FullscreenEnter: ImageVector by lazy { svg("fullscreen_enter", "FullscreenEnter") }
    val FullscreenExit: ImageVector by lazy { svg("fullscreen_exit", "FullscreenExit") }
    val Lossless: ImageVector by lazy { svg("lossless", "Lossless", defaultWidth = 15.dp, defaultHeight = 8.dp) }
    val TranslateLyrics: ImageVector by lazy { svg("translate_lyrics", "TranslateLyrics") }
    val SleepTimer: ImageVector by lazy { svg("sleep_timer", "SleepTimer") }
    val AbLoop: ImageVector by lazy { svg("ab_loop", "AbLoop") }
    val Info: ImageVector by lazy { svg("info", "Info") }

    val SidebarExpand: ImageVector by lazy { svg("sidebar_expand", "SidebarExpand") }
    val SidebarCollapse: ImageVector by lazy { svg("sidebar_collapse", "SidebarCollapse") }
    val Settings: ImageVector by lazy { svg("settings", "Settings") }
    val Add: ImageVector by lazy { svg("add", "Add") }
    val AddToPlaylist: ImageVector by lazy { svg("add_to_playlist", "AddToPlaylist") }
    val Back: ImageVector by lazy { svg("back", "Back") }
    val Forward: ImageVector by lazy { svg("forward", "Forward") }
    val More: ImageVector by lazy { svg("more", "More") }
    val External: ImageVector by lazy { svg("external", "External") }
    val Close: ImageVector by lazy { svg("close", "Close") }
    val Refresh: ImageVector by lazy { svg("refresh", "Refresh") }
    val Pin: ImageVector by lazy { svg("pin", "Pin") }
    val Share: ImageVector by lazy { svg("share", "Share") }
    val QrCode: ImageVector by lazy { svg("qr_code", "QrCode") }
    val Browser: ImageVector by lazy { svg("browser", "Browser") }
    val Update: ImageVector by lazy { svg("update", "Update") }

    private fun svg(
        fileName: String,
        name: String,
        defaultWidth: Dp = 24.dp,
        defaultHeight: Dp = 24.dp,
    ): ImageVector = DesktopSvgIconLoader.load(
        resourcePath = "icons/$fileName.svg",
        name = name,
        defaultWidth = defaultWidth,
        defaultHeight = defaultHeight,
    )
}
