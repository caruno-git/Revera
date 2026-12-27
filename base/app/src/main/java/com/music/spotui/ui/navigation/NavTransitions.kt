package com.music.spotui.ui.navigation

import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.music.spotui.data.preferences.Look
import com.music.spotui.data.preferences.WallpaperPref
import com.music.spotui.ui.components.WindowSize
import com.music.spotui.ui.components.windowSize
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.motion.ImmersiveMotion.PageFade as IFade
import com.music.spotui.ui.immersive.shell.backdrop.backdrops.LocalBackdropSourceAlpha
import com.music.spotui.ui.look.LocalLook
import com.music.spotui.ui.theme.AppBackground

private val tabRoutes = setOf(Routes.Home.route, Routes.Search.route, Routes.Library.route)
// Full-height sheets over the current page (the official player / queue).
private val sheetRoutes = setOf(Routes.Player.route, Routes.Queue.route)

private fun isTabSwitch(from: NavBackStackEntry, to: NavBackStackEntry) =
    from.destination.route in tabRoutes && to.destination.route in tabRoutes

private fun NavBackStackEntry.isSheet() = destination.route in sheetRoutes

// Material 3 emphasized curves: quick start, long soft landing (and the reverse to leave).
internal val Decelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
internal val Accelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
private const val PAGE_MS = 300
private const val TAB_MS = 150
internal const val SHEET_IN_MS = 340
internal const val SHEET_OUT_MS = 240

// Pages: Material's shared axis with a fade-through. The page leaving fades out over the first
// 90 ms while it moves a step aside; the page coming in moves the same short step and fades in
// over the rest. Two opaque pages sliding across the whole screen (as before) read as a heavy
// block with a hard edge running over the content; a short shift and a fade at the hand-over
// read as the official apps' quick page change. Tabs: the new one fades in, nothing moves.
private const val SHIFT = 0.08f
private const val FADE_OUT_MS = 90
private val Standard = CubicBezierEasing(0.2f, 0f, 0f, 1f)

private fun pageIn(fromRight: Boolean): EnterTransition =
    slideInHorizontally(tween(PAGE_MS, easing = Standard)) { (it * SHIFT).toInt() * if (fromRight) 1 else -1 } +
        fadeIn(tween(PAGE_MS - FADE_OUT_MS, delayMillis = FADE_OUT_MS, easing = Decelerate))

private fun pageOut(toLeft: Boolean): ExitTransition =
    slideOutHorizontally(tween(PAGE_MS, easing = Standard)) { (it * SHIFT).toInt() * if (toLeft) -1 else 1 } +
        fadeOut(tween(FADE_OUT_MS, easing = Accelerate))

private val TabFadeIn: EnterTransition = fadeIn(tween(TAB_MS, easing = Decelerate))
private val SheetEnter: EnterTransition = slideInVertically(tween(SHEET_IN_MS, easing = Decelerate)) { it }
private val SheetExit: ExitTransition = fadeOut(tween(durationMillis = 1, delayMillis = SHEET_IN_MS))
private val SheetPopExit: ExitTransition = slideOutVertically(tween(SHEET_OUT_MS, easing = Accelerate)) { it }
private val PageEnterFromRight: EnterTransition = pageIn(fromRight = true)
private val PageEnterFromLeft: EnterTransition = pageIn(fromRight = false)
private val PageExitToLeft: ExitTransition = pageOut(toLeft = true)
private val PageExitToRight: ExitTransition = pageOut(toLeft = false)

internal fun navEnter(from: NavBackStackEntry, to: NavBackStackEntry): EnterTransition = when {
    isTabSwitch(from, to) -> TabFadeIn
    to.isSheet() -> SheetEnter
    else -> PageEnterFromRight
}

internal fun navExit(from: NavBackStackEntry, to: NavBackStackEntry): ExitTransition = when {
    isTabSwitch(from, to) -> ExitTransition.None
    // The page stays still under the rising sheet until it covers it.
    to.isSheet() -> SheetExit
    else -> PageExitToLeft
}

internal fun navPopEnter(from: NavBackStackEntry, to: NavBackStackEntry): EnterTransition = when {
    isTabSwitch(from, to) -> TabFadeIn
    from.isSheet() -> EnterTransition.None
    else -> PageEnterFromLeft
}

internal fun navPopExit(from: NavBackStackEntry, to: NavBackStackEntry): ExitTransition = when {
    isTabSwitch(from, to) -> ExitTransition.None
    from.isSheet() -> SheetPopExit
    else -> PageExitToRight
}

/** A destination on an opaque background, so sliding pages never show through each other. */
internal fun NavGraphBuilder.page(
    route: String,
    arguments: List<NamedNavArgument> = emptyList(),
    content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit,
) = composable(route, arguments = arguments) { entry ->
    val scope = this
    val settled = remember {
        derivedStateOf {
            scope.transition.currentState == scope.transition.targetState
        }
    }
    val immersive = isImmersive()
    // Immersive: the page runs its own fade (ImmersiveMotion.PageFade) and hands it to the Liquid
    // Glass recording it, which then fades with it on every frame of the transition.
    val fade = if (!immersive) null else scope.transition.animateFloat(
        transitionSpec = {
            val ms = if (targetState == EnterExitState.Visible) IFade.enterMs else IFade.exitMs
            tween(ms)
        },
        label = "pageFade",
    ) { if (it == EnterExitState.Visible) 1f else 0f }
    val alpha = remember(fade) { { fade?.value ?: 1f } }
    CompositionLocalProvider(
        LocalPageSettled provides settled,
        LocalBackdropSourceAlpha provides alpha,
    ) {
        // Large windows: detail pages (album, playlist, artist, settings…) keep a readable width,
        // centred, instead of rows 2000 px wide; the tab pages and grids use the whole width
        // (more columns). The inner box is always there, so a resize never rebuilds the page.
        val routeBase = remember(entry.destination.route) {
            entry.destination.route?.substringBefore('/')?.substringBefore('?')
        }
        val capped = windowSize().large && routeBase !in FullWidthRoutes
        // Every page sits on its page colour (Immersive: its black, Classic fallbacks too). With a
        // wallpaper the colour is only there while the page moves (sliding pages never show through
        // each other) and fades away once it has settled, so the wallpaper is behind it.
        val pageCover = if (immersive) Immersive.Page else AppBackground
        val wallpaperActive = WallpaperPref.active
        val coverAlphaState = if (wallpaperActive) {
            animateFloatAsState(
                targetValue = if (settled.value) 0f else 1f,
                animationSpec = WallpaperCoverSpec,
                label = "wallpaperCover",
            )
        } else null
        val bgModifier = if (coverAlphaState != null) {
            Modifier.drawBehind {
                val a = coverAlphaState.value
                if (a > 0f) drawRect(pageCover.copy(alpha = a))
            }
        } else {
            Modifier.background(pageCover)
        }
        Box(
            Modifier.fillMaxSize()
                .then(if (fade == null) Modifier else Modifier.graphicsLayer { this.alpha = fade.value })
                .then(bgModifier),
        ) {
            Box(
                Modifier.fillMaxHeight().then(
                    if (capped) Modifier.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally)
                        .widthIn(max = WindowSize.MaxPageWidth)
                    else Modifier.fillMaxWidth(),
                ),
            ) { scope.content(entry) }
        }
    }
}

private val WallpaperCoverSpec = tween<Float>(180)

/** Pages that use a large window's whole width (grids, the tabs' own pages, the player). */
private val FullWidthRoutes = setOf(
    Routes.Home.route,
    Routes.Search.route,
    Routes.Library.route,
    Routes.Player.route,
    Routes.Queue.route,
    Routes.Category.route,
    Routes.NewReleases.route,
)

/**
 * false while this page is sliding in or out. Heavy views (video players, surfaces)
 * wait for it: built in the first frame, they stalled it and the motion jumped.
 */
val LocalPageSettled = staticCompositionLocalOf<State<Boolean>> {
    mutableStateOf(true)
}

/** The Immersive look is on (Settings > Display, or the onboarding's look step). */
@Composable
internal fun isImmersive(): Boolean =
    LocalLook.current == Look.IMMERSIVE
