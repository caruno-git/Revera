package com.music.spotui.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.music.spotui.data.preferences.SolidNavBar
import com.music.spotui.di.Graph
import com.music.spotui.extensions.ExtensionLook
import com.music.spotui.ui.components.MiniPlayer
import com.music.spotui.ui.components.WindowSize
import com.music.spotui.ui.components.windowSize
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppShade
import com.music.spotui.ui.theme.AppText

@Composable
fun MainBottomNavigation(navController: NavHostController) {
    // Visibility follows the screen actually shown (not flags each screen sets,
    // which raced during transitions and left the mini player over the full one).
    val shownRoute = navController.currentBackStackEntryAsState().value?.destination?.route
    val fullScreen = shownRoute == Routes.Player.route || shownRoute == Routes.Queue.route
    val hasTrack = Graph.currentSongState.title.value.isNotBlank()
    val useRail = windowSize().navigationRail
    // No motion of its own: the bar sits above the pages, so sliding it while the
    // player rises (or collapses behind it) made one gesture look like two.
    AnimatedVisibility(
        visible = !fullScreen,
        enter = EnterTransition.None,
        exit = ExitTransition.None,
        content = {
            Box(
                contentAlignment = Alignment.BottomCenter,
                modifier = Modifier
                    .fillMaxWidth()
                    // Settings, Display: the fade over the list (the default), or solid black (from #15).
                    .then(
                        if (SolidNavBar.on) Modifier.background(AppShade)
                        // Like the official bar: clear above the mini player, near-opaque by the tab icons,
                        // so covers scrolling underneath never compete with the labels.
                        else Modifier.background(NavBarGradient),
                    ),
            ) {
                Column(modifier = Modifier.navigationBarsPadding()) {
                    AnimatedVisibility(
                        visible = hasTrack,
                        enter = slideInVertically(initialOffsetY = { it }),
                        exit = slideOutVertically(targetOffsetY = { it }),
                        content = {
                            // Beside the rail (large windows, a phone on its side): a capped, centred
                            // capsule, not a bar across a desktop window.
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Box(if (useRail) Modifier.widthIn(max = WindowSize.MaxMiniPlayerWidth) else Modifier) {
                                    MiniPlayer()
                                }
                            }
                        },
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    // Large windows and a phone on its side: the tabs are in the rail at the side (MainNavigationRail).
                    if (!useRail) {
                        val tabs = rememberTabNavigation(navController, shownRoute)
                        // Official bar proportions: a 58 dp strip (the gesture inset is added by
                        // navigationBarsPadding above), equal shares edge to edge, so the
                        // tabs spread over the full width instead of clustering in the middle.
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(NavBarHeight),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TabItems.forEach { item ->
                                NavBarTab(
                                    iconRes = item.icon,
                                    label = if (item.labelRes != 0) stringResource(item.labelRes) else item.label,
                                    selected = tabs.selected == item.route,
                                    onClick = { tabs.open(item) },
                                )
                            }
                        }
                    }
                }
            }
        },
    )
}

private val NavBarGradient = Brush.verticalGradient(
    0f to Color.Transparent,
    0.3f to AppShade.copy(alpha = 0.7f),
    0.6f to AppShade.copy(alpha = 0.92f),
    1f to AppShade,
)

private val DefaultTabItems = listOf(Routes.Home, Routes.Search, Routes.Library)
private val TabsByKey = mapOf("home" to Routes.Home, "search" to Routes.Search, "library" to Routes.Library)
private val TabRoutes = setOf(Routes.Home.route, Routes.Search.route, Routes.Library.route)

// Friend activity opens from Home's header (as in Spotify), not from a tab.
/** The tabs, in the order an extension's look sets (`ui.order.nav`) or the app's own. */
private val TabItems: List<Routes>
    get() = ExtensionLook.navOrder
        ?.mapNotNull { TabsByKey[it] }
        ?.takeIf { it.size == TabsByKey.size }
        ?: DefaultTabItems

/** The tab shown (also on its sub-pages) and what a tap on a tab does; shared by the bar and the rail. */
private class TabNavigation(
    private val navController: NavHostController,
    private val state: MutableState<String>,
    private val currentRoute: String?,
) {
    val selected: String get() = state.value

    fun open(item: Routes) {
        navigateBottomTab(navController, item, state.value, currentRoute) { state.value = it }
    }
}

@Composable
private fun rememberTabNavigation(navController: NavHostController, currentRoute: String?): TabNavigation {
    // The tab the user is in, even on one of its sub-pages (album, artist…).
    val selectedTab = rememberSaveable { mutableStateOf(Routes.Home.route) }
    if (currentRoute != null && currentRoute in TabRoutes) selectedTab.value = currentRoute
    return remember(navController, selectedTab, currentRoute) { TabNavigation(navController, selectedTab, currentRoute) }
}

/**
 * Large windows (tablets, foldables, DeX) and a phone on its side: the three tabs in a rail down
 * the left side instead of a phone bar stretched across the window (or, in landscape, eating a
 * third of its height). Hidden with the bar on the full-screen routes.
 */
@Composable
fun MainNavigationRail(navController: NavHostController) {
    val shownRoute = navController.currentBackStackEntryAsState().value?.destination?.route
    if (shownRoute == Routes.Player.route || shownRoute == Routes.Queue.route) return
    val tabs = rememberTabNavigation(navController, shownRoute)
    Column(
        modifier = Modifier
            .fillMaxHeight()
            .width(88.dp)
            .background(AppShade)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(top = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TabItems.forEach { item ->
            Row(Modifier.fillMaxWidth().height(72.dp)) {
                NavBarTab(
                    iconRes = item.icon,
                    label = if (item.labelRes != 0) stringResource(item.labelRes) else item.label,
                    selected = tabs.selected == item.route,
                    onClick = { tabs.open(item) },
                )
            }
        }
    }
}

// Official app metrics. Material3's NavigationBarItem measures its icon slot at a
// fixed 24 dp, so a 28 dp Icon there was clipped back down: the bar is drawn by hand.
private val NavBarHeight = 58.dp
private val NavIconSize = 28.dp
private val NavLabelAutoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 11.sp, stepSize = 0.5.sp)

/**
 * One tab of the bottom bar: a 28 dp glyph above an 11 sp medium label, the two
 * centred as a single block inside an equal third of the bar's width.
 */
@Composable
private fun RowScope.NavBarTab(
    iconRes: Int,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    // Spotify's idle grey, lighter than Color.Gray which read as "disabled".
    val tint = if (selected) AppText else AppMuted
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            // No ripple: the bar is a plain strip of tabs, and the tint is the feedback.
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = label,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                // The label right below already names the tab for TalkBack.
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(NavIconSize),
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = label,
                color = tint,
                fontSize = 11.sp,
                lineHeight = 12.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.2.sp,
                maxLines = 1,
                // Four tabs: a long label (Bibliothèque, with large text) shrinks a little instead of being cut.
                autoSize = NavLabelAutoSize,
            )
        }
    }
}
