/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import app.myspoti.api.MediaKind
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
    QUEUE("Queue"),
    LYRICS("Lyrics"),
    DSP("Audio & DSP"),
    STATS("Stats for Nerds"),
    DEVICES("Devices"),
}

sealed interface DesktopRoute {
    data object Home : DesktopRoute

    data class Search(val initialQuery: String = "") : DesktopRoute

    data class Library(val tab: DesktopLibraryTab = DesktopLibraryTab.PLAYLISTS) : DesktopRoute

    data object LocalFiles : DesktopRoute

    data object Downloads : DesktopRoute

    data object Extensions : DesktopRoute

    data object Settings : DesktopRoute

    data class ContextDetail(
        val uri: String,
        val kind: MediaKind,
        val titleHint: String = "",
    ) : DesktopRoute
}

@Immutable
data class DesktopUiPalette(
    val page: Color = Color(0xFF121212),
    val sidebar: Color = Color(0xFF0A0A0B),
    val surface: Color = Color(0xFF18181B),
    val surfaceRaised: Color = Color(0xFF222226),
    val surfaceHover: Color = Color(0xFF2B2B31),
    val border: Color = Color(0xFF2E2E35),
    val accent: Color = Color(0xFF1DB954),
    val onAccent: Color = Color(0xFF08080A),
    val textPrimary: Color = Color(0xFFFFFFFF),
    val textSecondary: Color = Color(0xFFB8B8C0),
    val textMuted: Color = Color(0xFF8E8E98),
    val destructive: Color = Color(0xFFF35B69),
    val warning: Color = Color(0xFFF5A623),
    val playerBar: Color = Color(0xFF101013),
    val isAmoled: Boolean = false,
    val isImmersive: Boolean = false,
    val liteGpuMode: Boolean = false,
)

val LocalReveraPalette = staticCompositionLocalOf { DesktopUiPalette() }

class DesktopNavigator(initialRoute: DesktopRoute = DesktopRoute.Home) {
    private val backStack = ArrayDeque<DesktopRoute>()
    private val forwardStack = ArrayDeque<DesktopRoute>()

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

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    fun navigate(route: DesktopRoute) {
        val current = _currentRoute.value
        if (current == route) return
        backStack.addLast(current)
        if (backStack.size > MAX_HISTORY) {
            backStack.removeFirst()
        }
        forwardStack.clear()
        _currentRoute.value = route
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

    fun showStatus(message: String) {
        _statusBanner.value = message
    }

    fun clearStatus() {
        _statusBanner.value = null
    }

    private fun publishHistoryFlags() {
        _canGoBack.value = backStack.isNotEmpty()
        _canGoForward.value = forwardStack.isNotEmpty()
    }

    companion object {
        private const val MAX_HISTORY = 40
    }
}
