package com.music.spotui.ui.navigation

import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/**
 * What re-tapping the tab you are already on does in the official app: Home and Library
 * scroll their list back to the top without reloading anything, Search focuses its field.
 * The bar only sees the tap; the list state and the text field live inside the screens,
 * so the tap is published here and each screen collects its own event.
 */
object TabReselect {
    // replay = 0 + a one-slot buffer: a tap is never held back, and a tap that lands while
    // the screen is not composed is simply dropped rather than replayed on the next visit.
    private val _home = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val _library = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val _search = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    val home: SharedFlow<Unit> = _home
    val library: SharedFlow<Unit> = _library
    val search: SharedFlow<Unit> = _search

    fun emit(route: String) {
        when (route) {
            Routes.Home.route -> _home.tryEmit(Unit)
            Routes.Library.route -> _library.tryEmit(Unit)
            Routes.Search.route -> _search.tryEmit(Unit)
        }
    }
}

/**
 * Standard bottom-tab switching shared by Classic (`MainBottomNavigation` / `MainNavigationRail`)
 * and Immersive (`ImmersiveTabBar`): re-tapping the active tab root triggers [TabReselect],
 * tapping the active tab from a sub-page pops back to its root, and switching tabs preserves state.
 */
internal fun navigateBottomTab(
    navController: NavController,
    item: Routes,
    selectedTab: String,
    currentRoute: String?,
    onSelectTab: (String) -> Unit,
) {
    if (item.route == selectedTab) {
        if (currentRoute == item.route) {
            // Already on the tab's own page: nothing to reload, only the re-tap shortcut.
            TabReselect.emit(item.route)
        } else if (!navController.popBackStack(item.route, inclusive = false)) {
            // On one of its sub-pages: back to its root page first.
            navController.navigate(item.route) { launchSingleTop = true }
        }
    } else {
        onSelectTab(item.route)
        navController.navigate(item.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            // Home always opens Home itself (its scroll kept), not the page last left
            // open from it (a playlist, an artist...).
            restoreState = item.route != Routes.Home.route
        }
    }
}
