/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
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
import app.revera.desktop.contracts.DesktopLyricsTranslationNotice
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.copyToDesktopClipboard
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
    val palette = LocalReveraPalette.current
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
                        icon = Icons.Rounded.Close,
                        contentDescription = s.t("panel.close"),
                        onClick = { navigator.closeRightPanel() },
                        size = 30.dp,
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
    val playbackState by services.playback.playback.collectAsState()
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
    val activeProviderLabel = when {
        selectedProvider != null -> lyricsProviderLabel(selectedProvider)
        !loadedLyrics?.provider.isNullOrBlank() -> loadedLyrics.provider
        else -> s.t("panel.lyrics_auto_provider")
    }
    val isTranslating = loadedState?.translating == true
    val translationNotice = loadedState?.translationNotice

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

    // Interpolate playback position smoothly between engine ticks for the karaoke wavefront.
    val windowVisible = LocalDesktopWindowVisible.current
    var displayPositionMs by remember { mutableLongStateOf(playbackState.positionMs) }
    val speedFactor = playbackState.stats.speedFactor.takeIf { it > 0.05f } ?: 1.0f
    val tickMs = if (palette.liteGpuMode || settings.liteGpuMode) 60L else 16L
    LaunchedEffect(
        playbackState.currentTrack?.id,
        playbackState.positionMs,
        playbackState.isPlaying,
        playbackState.isBuffering,
        speedFactor,
        tickMs,
        windowVisible,
    ) {
        displayPositionMs = playbackState.positionMs
        if (!windowVisible || !playbackState.isPlaying || playbackState.isBuffering) return@LaunchedEffect
        val anchorWallMs = System.nanoTime() / 1_000_000L
        val anchorPosMs = playbackState.positionMs
        val maxDurationMs = playbackState.durationMs.takeIf { it > 0L }
            ?: playbackState.currentTrack?.durationMs?.takeIf { it > 0L }
            ?: 0L
        while (true) {
            delay(tickMs)
            val elapsedWallMs = (System.nanoTime() / 1_000_000L) - anchorWallMs
            val estimated = anchorPosMs + (elapsedWallMs * speedFactor).toLong()
            displayPositionMs = if (maxDurationMs > 0L) {
                estimated.coerceAtMost(maxDurationMs)
            } else {
                estimated
            }
        }
    }

    val onSelectProviderAction: (String?) -> Unit = { provider ->
        scope.launch { services.playback.refreshLyrics(preferredProvider = provider, force = true) }
    }
    val onToggleTranslationAction: () -> Unit = {
        scope.launch { services.settings.update { cur -> cur.copy(showLyricsTranslation = !cur.showLyricsTranslation) } }
    }
    val onShareAction: () -> Unit = {
        val track = playbackState.currentTrack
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
            navigator?.showStatus("Clipboard is unavailable on this display")
        }
    }
    val onRefreshAction: () -> Unit = {
        scope.launch { services.playback.refreshLyrics(preferredProvider = selectedProvider, force = true) }
    }
    val canShareLyrics = loadedLyrics != null && loadedLyrics.lines.isNotEmpty()
    val canRefreshLyrics = playbackState.currentTrack != null && lyricsState !is DesktopLyricsState.Loading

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
                )
            }

            when (val st = lyricsState) {
                DesktopLyricsState.Idle -> {
                    LyricsStatusPlaceholder(
                        title = s.t("panel.lyrics_empty"),
                        message = s.t("player.choose_track"),
                        loading = false,
                        onRetry = null,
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
                        onRetry = if (playbackState.currentTrack != null) {
                            { scope.launch { services.playback.refreshLyrics(preferredProvider = pinned, force = true) } }
                        } else {
                            null
                        },
                        secondaryActionLabel = if (pinned != null && playbackState.currentTrack != null) s.t("panel.lyrics_try_auto") else null,
                        onSecondaryAction = if (pinned != null && playbackState.currentTrack != null) {
                            { scope.launch { services.playback.refreshLyrics(preferredProvider = null, force = true) } }
                        } else {
                            null
                        },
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
        }

        if (minimalFullscreenChrome) {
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
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 14.dp, bottom = 10.dp),
            )
        }
    }
}
