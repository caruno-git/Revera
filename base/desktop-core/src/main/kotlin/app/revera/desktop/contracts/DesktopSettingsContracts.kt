/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.contracts

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
enum class DesktopThemeMode {
    DARK,
    AMOLED,
    IMMERSIVE,
}

@Serializable
enum class DesktopFontChoice {
    MANROPE,
    INTER,
    SYSTEM,
}

@Serializable
enum class DesktopAccountMode {
    NONE,
    SPOTIFY,
    YTMUSIC,
}

@Serializable
enum class DesktopAudioQuality {
    AUTO,
    LOW,
    NORMAL,
    HIGH,
    LOSSLESS,
}

@Serializable
enum class DesktopDownloadQuality {
    BEST,
    LOSSLESS_ONLY,
    HIGH_320,
    COMPACT,
}

@Serializable
enum class DesktopLyricsTranslateProvider {
    AUTO,
    AI,
    BING,
    YANDEX,
    GOOGLE,
}

@Serializable
data class DesktopWindowBounds(
    val x: Int? = null,
    val y: Int? = null,
    val width: Int = 1280,
    val height: Int = 820,
    val maximized: Boolean = false,
)

@Serializable
data class DesktopDspSettings(
    val eqEnabled: Boolean = false,
    val eqPresetName: String = "FLAT",
    val customBandGainsDb: List<Float> = List(10) { 0f },
    val customPreampDb: Float = 0f,
    val autoEqEnabled: Boolean = false,
    val autoEqName: String? = null,
    val autoEqGainsDb: List<Float> = List(10) { 0f },
    val autoEqPreampDb: Float = 0f,
    val autoEqFixedBands: Boolean = true,
    val spatialEnabled: Boolean = false,
    val spatialWidth: Float = 1.6f,
    val reverbEnabled: Boolean = false,
    val reverbPresetName: String = "OFF",
    val reverbMix: Float = 0.22f,
    val reverbRoomSize: Float = 0.42f,
    val reverbDamping: Float = 0.45f,
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    val linkPitchToSpeed: Boolean = false,
    val normalizeVolume: Boolean = false,
    val normalizeTargetLufs: Float = -14.0f,
    val crossfadeSeconds: Int = 0,
    val autoMixEnabled: Boolean = false,
    val bitPerfectBypass: Boolean = true,
)

@Serializable
data class DesktopSettings(
    val accountMode: DesktopAccountMode = DesktopAccountMode.NONE,
    val themeMode: DesktopThemeMode = DesktopThemeMode.DARK,
    val accentArgb: Long = 0xFFFF4F7BL,
    val liteGpuMode: Boolean = false,
    val closeToTray: Boolean = true,
    val minimizeToTray: Boolean = false,
    val enableMediaKeys: Boolean = true,
    val enableOsMediaControls: Boolean = true,
    val audioQuality: DesktopAudioQuality = DesktopAudioQuality.AUTO,
    val downloadQuality: DesktopDownloadQuality = DesktopDownloadQuality.BEST,
    val downloadDirectory: String = "",
    val localMusicDirectories: List<String> = emptyList(),
    val excludedLocalFolders: Set<String> = emptySet(),
    val lyricsOrder: List<String> = listOf(
        "spotify",
        "amll",
        "betterlyrics",
        "lyricsplus",
        "lrcred",
        "kugou",
        "lrclib",
        "netease",
        "genius",
    ),
    val audioSourceOrder: List<String> = emptyList(),
    val downloadSourceOrder: List<String> = emptyList(),
    val perTrackSourceOverrides: Map<String, String> = emptyMap(),
    val extensionRepositories: List<String> = emptyList(),
    val wordSyncedLyrics: Boolean = true,
    val showLyricsTranslation: Boolean = true,
    val lyricsTranslateLanguage: String = "system",
    val lyricsTranslateProvider: DesktopLyricsTranslateProvider = DesktopLyricsTranslateProvider.AUTO,
    val lyricsAiBaseUrl: String = "",
    val lyricsAiModel: String = "",
    val lyricsAiApiKey: String = "",
    val lyricsAllowUncensoredSlang: Boolean = true,
    val showLyricsRomanization: Boolean = false,
    val lyricsExtraSources: Boolean = false,
    val listenSyncEnabled: Boolean = true,
    val dataSaverEnabled: Boolean = false,
    val prefetchDepth: Int = 2,
    val browserExecutableOverride: String? = null,
    val windowBounds: DesktopWindowBounds = DesktopWindowBounds(),
    val dsp: DesktopDspSettings = DesktopDspSettings(),
    val pinnedPlaylistUris: List<String> = emptyList(),
    val recentSearches: List<String> = emptyList(),
    val sidebarCollapsed: Boolean = false,
    val onboardingCompleted: Boolean = false,
    val fontChoice: DesktopFontChoice = DesktopFontChoice.MANROPE,
    val wallpaperPath: String? = null,
    val wallpaperDimPercent: Int = 72,
    val wallpaperBlurDp: Int = 0,
    val hidePodcasts: Boolean = false,
    val hideAudiobooks: Boolean = false,
    val hideDj: Boolean = false,
    val sleepTimerFadeSeconds: Int = 8,
    val hiddenTrackUris: Set<String> = emptySet(),
    val language: String = "system",
    val uiScale: Float = 1.0f,
    val sidebarWidthDp: Int = 248,
    val rightPanelWidthDp: Int = 356,
    val playlistsSectionCollapsed: Boolean = false,
    val showTopBarUpdates: Boolean = false,
    val showTopBarFriends: Boolean = false,
    val showPlayerNowPlayingButton: Boolean = true,
    val showPlayerLyricsButton: Boolean = true,
    val showPlayerQueueButton: Boolean = true,
    val showPlayerDspButton: Boolean = false,
    val showPlayerDevicesButton: Boolean = true,
    val showSidebarWhatsNew: Boolean = false,
    val showSidebarLiveRadio: Boolean = false,
    val showSidebarRecents: Boolean = true,
    val showSidebarRecap: Boolean = false,
    val adBlockEnabled: Boolean = true,
    val debugModeEnabled: Boolean = false,
    val showCanvasVideos: Boolean = true,
    val snowfallEnabled: Boolean = true,
    val autoplayEnabled: Boolean = true,
    val slimChromiumSpotifyAudio: Boolean = false,
)

interface DesktopSettingsStore {
    val settings: StateFlow<DesktopSettings>

    fun current(): DesktopSettings

    suspend fun update(transform: (DesktopSettings) -> DesktopSettings): DesktopSettings

    suspend fun reload(): DesktopSettings

    suspend fun reset(): DesktopSettings
}

data class DesktopPaths(
    val configDir: File,
    val dataDir: File,
    val cacheDir: File,
    val logsDir: File,
    val extensionsDir: File,
    val downloadsDir: File,
    val browserProfileDir: File,
    val lyricsCacheDir: File,
    val streamCacheDir: File,
) {
    fun ensureDirectories() {
        listOf(
            configDir,
            dataDir,
            cacheDir,
            logsDir,
            extensionsDir,
            downloadsDir,
            browserProfileDir,
            lyricsCacheDir,
            streamCacheDir,
        ).forEach { dir ->
            if (!dir.exists()) {
                dir.mkdirs()
            }
        }
    }
}
