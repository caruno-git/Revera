package com.music.spotui

import android.annotation.SuppressLint
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import com.music.spotui.data.api.UpdateChecker
import com.music.spotui.podcast.SponsorSkipUndo
import com.music.spotui.ui.components.HiddenSongUndo
import com.music.spotui.ui.components.WallpaperLayer
import com.music.spotui.ui.components.windowSize
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.player.ImmersiveMiniPlayer
import com.music.spotui.ui.immersive.player.ImmersivePlayerOverlay
import com.music.spotui.ui.immersive.shell.ImmersiveBottomChrome
import com.music.spotui.ui.immersive.shell.LocalImmersiveBackdrop
import com.music.spotui.ui.immersive.shell.LocalImmersiveChrome
import com.music.spotui.ui.immersive.shell.LocalImmersiveFrostPage
import com.music.spotui.ui.immersive.shell.LocalImmersiveHaze
import com.music.spotui.ui.immersive.shell.LocalLiteGlass
import com.music.spotui.ui.immersive.shell.rememberImmersiveBackdrop
import com.music.spotui.ui.immersive.shell.rememberImmersiveChromeState
import com.music.spotui.ui.immersive.shell.rememberImmersiveHazeState
import com.music.spotui.ui.immersive.shell.rememberLiquidGlassActive
import com.music.spotui.ui.immersive.shell.rememberLiteGlassActive
import com.music.spotui.ui.look.LocalReduceMotion
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.navigation.AppHostEffects
import com.music.spotui.ui.navigation.AppUpdatePrompt
import com.music.spotui.ui.navigation.MainBottomNavigation
import com.music.spotui.ui.navigation.MainNavigationRail
import com.music.spotui.ui.navigation.MyNavHost
import com.music.spotui.ui.navigation.PlayerOverlay
import com.music.spotui.ui.navigation.isImmersive
import com.music.spotui.ui.theme.PageFill

/**
 * The release the update card shows. The launch check fills it; so does the manual check in
 * Settings, which is why it stays top-level in [com.music.spotui].
 */
internal val updateRelease = mutableStateOf<UpdateChecker.Release?>(null)

@SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
@Composable
fun App() {
    val navController = rememberNavController()

    AppHostEffects(navController)
    AppUpdatePrompt(updateRelease)

    // The look (Settings > Display) switches the shell live. The nav host keeps one place in the
    // tree in both looks, so a switch keeps the back stack, the pages' state and the playback.
    val immersive = isImmersive()
    val liteGlass = immersive && rememberLiteGlassActive()
    val haze = if (immersive && !liteGlass) rememberImmersiveHazeState() else null
    // Liquid Glass (Settings > Display): the pages record themselves for the glass to refract.
    // Not provided while it is off, unsupported, or bypassed by Lite Glass.
    val liquidGlass = immersive && !liteGlass && rememberLiquidGlassActive(liteGlass = false)
    // Without it (Android 12+), the frost blurs the same recording, which follows page and tab
    // transitions frame by frame where Haze lagged behind.
    val frostPage = immersive && !liteGlass && !liquidGlass && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val glassPage = if (liquidGlass || frostPage) rememberImmersiveBackdrop() else null
    // The floating chrome's fold (iOS 26): pages scroll it through immersiveChromeScroll().
    val chrome = rememberImmersiveChromeState()
    CompositionLocalProvider(
        LocalReduceMotion provides rememberReduceMotion(),
        LocalLiteGlass provides liteGlass,
        LocalImmersiveHaze provides haze,
        LocalImmersiveBackdrop provides if (liquidGlass) glassPage else null,
        LocalImmersiveFrostPage provides if (frostPage) glassPage else null,
        LocalImmersiveChrome provides if (immersive) chrome else null,
    ) {
        // Large windows (tablets, foldables, DeX) and a phone on its side: Classic's tabs in a rail at
        // the side (at the bottom they took a third of a landscape phone's height); Immersive lays out
        // its own bar (ImmersiveBottomChrome). Portrait phones keep the bottom bars.
        val rail = windowSize().navigationRail
        Box(Modifier.fillMaxSize()) {
            // The wallpaper (Settings > Wallpaper): under the pages in both looks. In the Immersive look it
            // records itself into the glass and the frost like a page, so the bars show it through.
            WallpaperLayer()
            Row(Modifier.fillMaxSize()) {
                // Before the Scaffold, in a group of its own: the nav host keeps its place when the
                // window grows or shrinks past the threshold (back stack and pages kept).
                if (rail && !immersive) MainNavigationRail(navController)
                Scaffold(
                    modifier = Modifier.weight(1f),
                    // See-through while a wallpaper shows (the pages' fills are too).
                    containerColor = PageFill,
                    bottomBar = {
                        if (!immersive) MainBottomNavigation(navController)
                    },
                ) {
                    MyNavHost(
                        navHostController = navController,
                        // Immersive: each page marks its own list as what the glass bars blur (a source on
                        // the whole host would hold the pages' own top bars too).
                        modifier = if (immersive) Modifier.background(Immersive.PageFill) else Modifier,
                    )
                }
            }
            if (immersive) ImmersiveShell(navController)
            // Over the pages and the bottom bar: pulling it down shows them, already in place.
            else PlayerOverlay(navController)
            // "Not interested" and its Undo, over the pages and the players.
            HiddenSongUndo()
            // A sponsor read skipped in a podcast (SponsorBlock), and its Undo.
            SponsorSkipUndo()
        }
    }
}

/**
 * The Immersive look's floating chrome: the mini player capsule over the tab bar (both hidden
 * on the full-screen routes; folded into one row while a page scrolls down), and its player over
 * everything.
 */
@Composable
private fun ImmersiveShell(navController: NavHostController) {
    Box(Modifier.fillMaxSize()) {
        ImmersiveBottomChrome(
            navController,
            miniPlayer = { m -> ImmersiveMiniPlayer(m) },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
        ImmersivePlayerOverlay(navController)
    }
}
