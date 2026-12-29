/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopLyricsState
import app.revera.desktop.contracts.DesktopLyricsTranslateProvider
import app.revera.desktop.contracts.DesktopLyricsTranslationNotice
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.copyToDesktopClipboard
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.LocalDesktopWindowFocused
import app.revera.desktop.ui.look.LocalDesktopWindowVisible
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
fun DesktopLyricsPanel(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
    showCloseButton: Boolean = true,
) {
    val s = LocalReveraStrings.current
    val trackTitleFlow = remember(services.playback) {
        services.playback.playback.map { it.currentTrack?.title }.distinctUntilChanged()
    }
    val trackTitle by trackTitleFlow.collectAsState(initial = services.playback.playback.value.currentTrack?.title)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent),
    ) {
        DesktopDrawerHeader(
            title = s.t("panel.lyrics_title"),
            subtitle = trackTitle,
            showCloseButton = false,
            actions = {
                if (showCloseButton) {
                    DesktopIconButton(
                        icon = DesktopReveraIcons.Close,
                        contentDescription = s.t("panel.close"),
                        onClick = { navigator.closeRightPanel() },
                        size = 34.dp,
                        iconSize = 18.dp,
                    )
                }
            },
        )
        DesktopLyricsContent(
            services = services,
            largeTypography = false,
            navigator = navigator,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        )
    }
}

@Composable
fun DesktopLyricsContent(
    services: DesktopAppServices,
    largeTypography: Boolean = false,
    modifier: Modifier = Modifier,
    navigator: DesktopNavigator? = null,
    transparentHeader: Boolean = false,
    minimalFullscreenChrome: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val lyricsState by services.playback.lyrics.collectAsState()
    val playbackSlice by rememberPlayerUiPlaybackSlice(services.playback)
    val settings by services.settings.settings.collectAsState()

    val loadedState = lyricsState as? DesktopLyricsState.Loaded
    val loadedLyrics = loadedState?.lyrics
    val providers = when (val st = lyricsState) {
        is DesktopLyricsState.Loaded -> st.availableProviders.ifEmpty { services.lyrics.availableProviders() }
        else -> services.lyrics.availableProviders()
    }
    val selectedProvider = when (val st = lyricsState) {
        is DesktopLyricsState.Loading -> st.selectedProvider
        is DesktopLyricsState.Loaded -> st.selectedProvider
        is DesktopLyricsState.Unavailable -> st.selectedProvider
        DesktopLyricsState.Idle -> null
    }
    val loadedProviderId = loadedLyrics?.provider?.takeIf { it.isNotBlank() }
    val activeProviderLabel = when {
        selectedProvider != null -> lyricsProviderLabel(selectedProvider)
        loadedProviderId != null -> lyricsProviderLabel(loadedProviderId)
        else -> s.t("panel.lyrics_auto_provider")
    }
    val isTranslating = loadedState?.translating == true
    val translationNotice = loadedState?.translationNotice
    val hasAiConfig = settings.lyricsAiBaseUrl.isNotBlank() ||
        settings.lyricsAiModel.isNotBlank() ||
        settings.lyricsAiApiKey.isNotBlank()
    val aiTranslationActive = settings.lyricsTranslateProvider == DesktopLyricsTranslateProvider.AI ||
        (settings.lyricsTranslateProvider == DesktopLyricsTranslateProvider.AUTO && hasAiConfig)

    LaunchedEffect(translationNotice, loadedLyrics?.trackKey, settings.showLyricsTranslation) {
        if (!settings.showLyricsTranslation || translationNotice == null) return@LaunchedEffect
        val message = when (translationNotice) {
            DesktopLyricsTranslationNotice.UNCHANGED -> s.t("panel.lyrics_translate_unchanged")
            DesktopLyricsTranslationNotice.UNAVAILABLE -> s.t("panel.lyrics_translate_unavailable")
        }
        navigator?.showStatus(message)
    }

    var sharedRecently by remember(loadedLyrics?.trackKey) { mutableStateOf(false) }
    LaunchedEffect(sharedRecently) {
        if (sharedRecently) {
            delay(1_600L)
            sharedRecently = false
        }
    }

    // Interpolate playback position only when synced lyrics are actually displayed, without
    // recomposing DesktopLyricsContent or cancelling coroutines on every 200ms position tick.
    val windowVisible = LocalDesktopWindowVisible.current
    val windowFocused = LocalDesktopWindowFocused.current
    val lyricsSynced = loadedLyrics?.synced == true
    val wordSyncActive = lyricsSynced && loadedLyrics.wordSynced && settings.wordSyncedLyrics
    var displayPositionMs by remember { mutableLongStateOf(services.playback.playback.value.positionMs) }
    val posAnchor = remember {
        longArrayOf(services.playback.playback.value.positionMs, System.nanoTime() / 1_000_000L)
    }
    val speedFactor = playbackSlice.speedFactor.takeIf { it > 0.05f } ?: 1.0f
    val tickMs = when {
        !windowFocused -> 500L
        wordSyncActive -> if (palette.liteGpuMode || settings.liteGpuMode) 60L else 33L
        else -> 250L
    }
    LaunchedEffect(services.playback, lyricsSynced, playbackSlice.isPlaying, tickMs) {
        if (!lyricsSynced) return@LaunchedEffect
        var lastEmitWallMs = 0L
        services.playback.playback
            .map { it.positionMs }
            .distinctUntilChanged()
            .collect { pos ->
                val nowWallMs = System.nanoTime() / 1_000_000L
                posAnchor[0] = pos
                posAnchor[1] = nowWallMs
                val jumped = kotlin.math.abs(pos - displayPositionMs) >= 1_000L
                if (!playbackSlice.isPlaying || jumped || lastEmitWallMs == 0L || (nowWallMs - lastEmitWallMs) >= tickMs) {
                    displayPositionMs = pos
                    lastEmitWallMs = nowWallMs
                }
            }
    }
    val maxDurationMs = playbackSlice.durationMs.takeIf { it > 0L }
        ?: playbackSlice.currentTrack?.durationMs?.takeIf { it > 0L }
        ?: 0L
    LaunchedEffect(
        playbackSlice.currentTrack?.id,
        playbackSlice.isPlaying,
        playbackSlice.isBuffering,
        lyricsSynced,
        speedFactor,
        tickMs,
        maxDurationMs,
        windowVisible,
        windowFocused,
    ) {
        displayPositionMs = posAnchor[0]
        if (!lyricsSynced || !windowVisible || !playbackSlice.isPlaying || playbackSlice.isBuffering) {
            return@LaunchedEffect
        }
        while (true) {
            delay(tickMs)
            val elapsedWallMs = ((System.nanoTime() / 1_000_000L) - posAnchor[1]).coerceAtLeast(0L)
            val estimated = posAnchor[0] + (elapsedWallMs * speedFactor).toLong()
            displayPositionMs = if (maxDurationMs > 0L) estimated.coerceAtMost(maxDurationMs) else estimated
        }
    }

    val onSelectProviderAction: (String?) -> Unit = { provider ->
        scope.launch { services.playback.refreshLyrics(preferredProvider = provider, force = true) }
    }
    val onToggleWordSyncAction: () -> Unit = {
        scope.launch { services.settings.update { cur -> cur.copy(wordSyncedLyrics = !cur.wordSyncedLyrics) } }
    }
    val onToggleTranslationAction: () -> Unit = {
        scope.launch { services.settings.update { cur -> cur.copy(showLyricsTranslation = !cur.showLyricsTranslation) } }
    }
    val onToggleRomanizationAction: () -> Unit = {
        scope.launch { services.settings.update { cur -> cur.copy(showLyricsRomanization = !cur.showLyricsRomanization) } }
    }
    val onShareAction: () -> Unit = {
        val track = playbackSlice.currentTrack
        val body = loadedLyrics?.lines?.mapNotNull { it.text.takeIf(String::isNotBlank) }?.joinToString("\n").orEmpty()
        val header = listOfNotNull(
            track?.title?.takeIf(String::isNotBlank),
            track?.artist?.takeIf(String::isNotBlank),
        ).joinToString(" - ")
        val shareText = if (header.isNotEmpty()) "$header\n\n$body" else body
        if (copyToDesktopClipboard(shareText)) {
            sharedRecently = true
            navigator?.showStatus(s.t("panel.lyrics_copied"))
        } else {
            navigator?.showStatus(
                if (s.isRussian) "\u0411\u0443\u0444\u0435\u0440 \u043E\u0431\u043C\u0435\u043D\u0430 \u043D\u0435\u0434\u043E\u0441\u0442\u0443\u043F\u0435\u043D" else "Clipboard is unavailable",
            )
        }
    }
    val onRefreshAction: () -> Unit = {
        scope.launch { services.playback.refreshLyrics(preferredProvider = selectedProvider, force = true) }
    }
    val canShareLyrics = loadedLyrics != null && loadedLyrics.lines.isNotEmpty()
    val canRefreshLyrics = playbackSlice.currentTrack != null && lyricsState !is DesktopLyricsState.Loading
    val wordSyncAvailable = loadedLyrics?.wordSynced == true

    Box(modifier = modifier) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (!minimalFullscreenChrome) {
                LyricsControlHeader(
                    activeProviderLabel = activeProviderLabel,
                    selectedProvider = selectedProvider,
                    availableProviders = providers,
                    syncBadge = when {
                        loadedLyrics == null -> null
                        loadedLyrics.wordSynced && settings.wordSyncedLyrics -> s.t("panel.lyrics_badge_word")
                        loadedLyrics.synced -> s.t("panel.lyrics_badge_synced")
                        else -> s.t("panel.lyrics_badge_plain")
                    },
                    translationEnabled = settings.showLyricsTranslation,
                    translating = isTranslating,
                    canShare = canShareLyrics,
                    sharedRecently = sharedRecently,
                    canRefresh = canRefreshLyrics,
                    transparent = transparentHeader,
                    onSelectProvider = onSelectProviderAction,
                    onToggleTranslation = onToggleTranslationAction,
                    onShare = onShareAction,
                    onRefresh = onRefreshAction,
                    wordSyncEnabled = settings.wordSyncedLyrics,
                    wordSyncAvailable = wordSyncAvailable,
                    onToggleWordSync = onToggleWordSyncAction,
                    aiTranslationActive = aiTranslationActive,
                    romanizationEnabled = settings.showLyricsRomanization,
                    onToggleRomanization = onToggleRomanizationAction,
                )
            }

            when (val st = lyricsState) {
                DesktopLyricsState.Idle -> {
                    LyricsStatusPlaceholder(
                        title = s.t("panel.lyrics_empty"),
                        message = s.t("player.choose_track"),
                        loading = false,
                        onRetry = null,
                        largeTypography = largeTypography,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                }

                is DesktopLyricsState.Loading -> {
                    val loadingMessage = st.selectedProvider?.let {
                        s.tf("panel.lyrics_checking_provider", lyricsProviderLabel(it))
                    } ?: s.t("panel.lyrics_checking")
                    LyricsStatusPlaceholder(
                        title = s.t("panel.lyrics_title"),
                        message = loadingMessage,
                        loading = true,
                        onRetry = null,
                        largeTypography = largeTypography,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                }

                is DesktopLyricsState.Unavailable -> {
                    val pinned = st.selectedProvider
                    val unavailableMessage = if (pinned != null) {
                        s.tf("panel.lyrics_unavailable_provider", lyricsProviderLabel(pinned))
                    } else {
                        s.t("panel.lyrics_empty")
                    }
                    LyricsStatusPlaceholder(
                        title = s.t("panel.lyrics_empty"),
                        message = unavailableMessage,
                        loading = false,
                        onRetry = if (playbackSlice.currentTrack != null) {
                            { scope.launch { services.playback.refreshLyrics(preferredProvider = pinned, force = true) } }
                        } else {
                            null
                        },
                        secondaryActionLabel = if (pinned != null && playbackSlice.currentTrack != null) {
                            s.t("panel.lyrics_try_auto")
                        } else {
                            null
                        },
                        onSecondaryAction = if (pinned != null && playbackSlice.currentTrack != null) {
                            { scope.launch { services.playback.refreshLyrics(preferredProvider = null, force = true) } }
                        } else {
                            null
                        },
                        largeTypography = largeTypography,
                        isError = true,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                }

                is DesktopLyricsState.Loaded -> {
                    LyricsSyncedList(
                        lyrics = st.lyrics,
                        translatedLines = st.translatedLines,
                        wordSyncEnabled = settings.wordSyncedLyrics,
                        showTranslation = settings.showLyricsTranslation,
                        showRomanization = settings.showLyricsRomanization,
                        largeTypography = largeTypography,
                        onSeekTo = { targetMs -> scope.launch { services.playback.seekTo(targetMs) } },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        positionMsProvider = { displayPositionMs },
                    )
                }
            }
            if (minimalFullscreenChrome) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 2.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FullscreenLyricsFloatingControls(
                        activeProviderLabel = activeProviderLabel,
                        selectedProvider = selectedProvider,
                        availableProviders = providers,
                        translationEnabled = settings.showLyricsTranslation,
                        translating = isTranslating,
                        canShare = canShareLyrics,
                        sharedRecently = sharedRecently,
                        canRefresh = canRefreshLyrics,
                        onSelectProvider = onSelectProviderAction,
                        onToggleTranslation = onToggleTranslationAction,
                        onShare = onShareAction,
                        onRefresh = onRefreshAction,
                        wordSyncEnabled = settings.wordSyncedLyrics,
                        wordSyncAvailable = wordSyncAvailable,
                        onToggleWordSync = onToggleWordSyncAction,
                        aiTranslationActive = aiTranslationActive,
                        romanizationEnabled = settings.showLyricsRomanization,
                        onToggleRomanization = onToggleRomanizationAction,
                    )
                }
            }
        }
    }
}
