/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAudioTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class DesktopLibraryTab(val label: String) {
    PLAYLISTS("Playlists"),
    LIKED("Liked Songs"),
    ALBUMS("Albums"),
    ARTISTS("Artists"),
    PODCASTS("Podcasts"),
}

enum class DesktopRightPanel(val label: String) {
    NONE("None"),
    NOW_PLAYING("Now Playing"),
    QUEUE("Queue"),
    LYRICS("Lyrics"),
    DSP("Audio & DSP"),
    STATS("Stats for Nerds"),
    DEVICES("Devices & Jam"),
    FRIENDS("Friend Activity"),
    DEBUG("Debug Inspector"),
}

enum class DesktopDiscographyFilter {
    ALL,
    POPULAR,
    ALBUMS,
    SINGLES,
    COMPILATIONS,
    APPEARS_ON,
}

sealed interface DesktopRoute {
    data object Home : DesktopRoute
    data class Search(val initialQuery: String = "") : DesktopRoute
    data class Library(val tab: DesktopLibraryTab = DesktopLibraryTab.PLAYLISTS) : DesktopRoute
    data object WhatsNew : DesktopRoute
    data object LiveRadio : DesktopRoute
    data object Recents : DesktopRoute
    data object Recap : DesktopRoute
    data object LocalFiles : DesktopRoute
    data object Downloads : DesktopRoute
    data object Extensions : DesktopRoute
    data object Settings : DesktopRoute
    data class Category(val uri: String, val title: String) : DesktopRoute
    data class ContextDetail(val uri: String, val kind: MediaKind, val titleHint: String = "") : DesktopRoute
    data class ArtistDiscography(
        val artistUri: String,
        val artistName: String = "",
        val initialFilter: DesktopDiscographyFilter = DesktopDiscographyFilter.ALL,
    ) : DesktopRoute
}

@Immutable
data class DesktopUiPalette(
    val outerFrame: Color = Color(0xFF000000),
    val page: Color = Color(0xFF121212),
    val pageFill: Color = Color(0xFF121212),
    val sidebar: Color = Color(0xFF121212),
    val surface: Color = Color(0xFF181818),
    val surfaceRaised: Color = Color(0xFF242424),
    val surfaceHover: Color = Color(0xFF2A2A2A),
    val border: Color = Color(0xFF282828),
    val separator: Color = Color(0x1AFFFFFF),
    val glassFill: Color = Color(0xD8202026),
    val glassEdge: Color = Color(0x1FFFFFFF),
    val accent: Color = Color(0xFFFF4F7B),
    val onAccent: Color = Color.Black,
    val textPrimary: Color = Color(0xFFFFFFFF),
    val textSecondary: Color = Color(0xFFD2D2DE),
    val textMuted: Color = Color(0xFFB4B4C2),
    val destructive: Color = Color(0xFFF15E6C),
    val warning: Color = Color(0xFFF5A623),
    val playerBar: Color = Color(0xFF000000),
    val isAmoled: Boolean = false,
    val isImmersive: Boolean = false,
    val liteGpuMode: Boolean = false,
    val hasWallpaper: Boolean = false,
)

val LocalReveraPalette = staticCompositionLocalOf { DesktopUiPalette() }

class DesktopNavigator(initialRoute: DesktopRoute = DesktopRoute.Home) {
    private val backStack = ArrayDeque<DesktopRoute>()
    private val forwardStack = ArrayDeque<DesktopRoute>()
    private val textInputFocus = DesktopTextInputFocusTracker()

    val isTextInputFocused: Boolean
        get() = textInputFocus.isAnyFocused

    fun setTextInputFocused(token: Any, focused: Boolean) {
        textInputFocus.setFocused(token, focused)
    }

    private val _currentRoute = MutableStateFlow(initialRoute)
    val currentRoute: StateFlow<DesktopRoute> = _currentRoute.asStateFlow()

    private val _canGoBack = MutableStateFlow(false)
    val canGoBack: StateFlow<Boolean> = _canGoBack.asStateFlow()

    private val _canGoForward = MutableStateFlow(false)
    val canGoForward: StateFlow<Boolean> = _canGoForward.asStateFlow()

    private val _rightPanel = MutableStateFlow(DesktopRightPanel.NONE)
    val rightPanel: StateFlow<DesktopRightPanel> = _rightPanel.asStateFlow()

    private val _immersiveFullscreen = MutableStateFlow(false)
    val immersiveFullscreen: StateFlow<Boolean> = _immersiveFullscreen.asStateFlow()

    private val _searchFocusSignal = MutableStateFlow(0)
    val searchFocusSignal: StateFlow<Int> = _searchFocusSignal.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _addToPlaylistTrack = MutableStateFlow<DesktopAudioTrack?>(null)
    val addToPlaylistTrack: StateFlow<DesktopAudioTrack?> = _addToPlaylistTrack.asStateFlow()

    private val _createPlaylistDialogOpen = MutableStateFlow(false)
    val createPlaylistDialogOpen: StateFlow<Boolean> = _createPlaylistDialogOpen.asStateFlow()

    private val _trackCreditsTarget = MutableStateFlow<Pair<String, String>?>(null)
    val trackCreditsTarget: StateFlow<Pair<String, String>?> = _trackCreditsTarget.asStateFlow()

    private val _ambientTint = MutableStateFlow<Color?>(null)
    val ambientTint: StateFlow<Color?> = _ambientTint.asStateFlow()

    fun navigate(route: DesktopRoute) {
        val current = _currentRoute.value
        if (current == route) return
        backStack.addLast(current)
        if (backStack.size > MAX_HISTORY) {
            backStack.removeFirst()
        }
        forwardStack.clear()
        _currentRoute.value = route
        if (route !is DesktopRoute.Search) _searchQuery.value = ""
        publishHistoryFlags()
    }

    fun back(): Boolean {
        val prev = backStack.removeLastOrNull() ?: return false
        forwardStack.addLast(_currentRoute.value)
        _currentRoute.value = prev
        publishHistoryFlags()
        return true
    }

    fun forward(): Boolean {
        val next = forwardStack.removeLastOrNull() ?: return false
        backStack.addLast(_currentRoute.value)
        _currentRoute.value = next
        publishHistoryFlags()
        return true
    }

    fun openRightPanel(panel: DesktopRightPanel) {
        _rightPanel.value = panel
    }

    fun toggleRightPanel(panel: DesktopRightPanel) {
        _rightPanel.value = if (_rightPanel.value == panel) DesktopRightPanel.NONE else panel
    }

    fun closeRightPanel() {
        _rightPanel.value = DesktopRightPanel.NONE
    }

    fun setImmersiveFullscreen(enabled: Boolean) {
        _immersiveFullscreen.value = enabled
    }

    fun toggleImmersiveFullscreen() {
        _immersiveFullscreen.value = !_immersiveFullscreen.value
    }

    fun requestSearchFocus() {
        if (_currentRoute.value !is DesktopRoute.Search) {
            navigate(DesktopRoute.Search())
        }
        _searchFocusSignal.value += 1
    }

    /** Single shared live search text used by both the top bar field and the Search page. */
    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
        if (query.isNotBlank() && _currentRoute.value !is DesktopRoute.Search) {
            navigate(DesktopRoute.Search())
        }
    }

    fun showStatus(message: String) {
        _statusBanner.value = message
    }

    fun clearStatus() {
        _statusBanner.value = null
    }

    fun openAddToPlaylist(track: DesktopAudioTrack) {
        _addToPlaylistTrack.value = track
    }

    fun closeAddToPlaylist() {
        _addToPlaylistTrack.value = null
    }

    fun openCreatePlaylistDialog() {
        _createPlaylistDialogOpen.value = true
    }

    fun closeCreatePlaylistDialog() {
        _createPlaylistDialogOpen.value = false
    }

    fun openTrackCredits(trackUri: String, trackTitle: String) {
        _trackCreditsTarget.value = trackUri to trackTitle
    }

    fun closeTrackCredits() {
        _trackCreditsTarget.value = null
    }

    fun setAmbientTint(color: Color?) {
        _ambientTint.value = color
    }

    private fun publishHistoryFlags() {
        _canGoBack.value = backStack.isNotEmpty()
        _canGoForward.value = forwardStack.isNotEmpty()
    }

    companion object {
        private const val MAX_HISTORY = 40
    }
}
