/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopLyricsState
import app.revera.desktop.contracts.DesktopLyricsTranslationNotice
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.LocalDesktopWindowVisible
import app.revera.desktop.ui.look.reveraPressable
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

    Column(modifier = modifier) {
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
            canShare = loadedLyrics != null && loadedLyrics.lines.isNotEmpty(),
            sharedRecently = sharedRecently,
            canRefresh = playbackState.currentTrack != null && lyricsState !is DesktopLyricsState.Loading,
            transparent = transparentHeader,
            onSelectProvider = { provider ->
                scope.launch {
                    services.playback.refreshLyrics(preferredProvider = provider, force = true)
                }
            },
            onToggleTranslation = {
                scope.launch {
                    services.settings.update { cur -> cur.copy(showLyricsTranslation = !cur.showLyricsTranslation) }
                }
            },
            onShare = {
                val track = playbackState.currentTrack
                val body = loadedLyrics?.lines
                    ?.mapNotNull { it.text.takeIf(String::isNotBlank) }
                    ?.joinToString("\n")
                    .orEmpty()
                val header = listOfNotNull(
                    track?.title?.takeIf(String::isNotBlank),
                    track?.artist?.takeIf(String::isNotBlank),
                ).joinToString(" - ")
                val shareText = if (header.isNotEmpty()) "$header\n\n$body" else body
                if (copyPlayerTextToClipboard(shareText)) {
                    sharedRecently = true
                    navigator?.showStatus(s.t("panel.lyrics_copied"))
                } else {
                    navigator?.showStatus("Clipboard is unavailable on this display")
                }
            },
            onRefresh = {
                scope.launch {
                    services.playback.refreshLyrics(preferredProvider = selectedProvider, force = true)
                }
            },
        )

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
                        {
                            scope.launch {
                                services.playback.refreshLyrics(preferredProvider = pinned, force = true)
                            }
                        }
                    } else {
                        null
                    },
                    secondaryActionLabel = if (pinned != null && playbackState.currentTrack != null) {
                        s.t("panel.lyrics_try_auto")
                    } else {
                        null
                    },
                    onSecondaryAction = if (pinned != null && playbackState.currentTrack != null) {
                        {
                            scope.launch {
                                services.playback.refreshLyrics(preferredProvider = null, force = true)
                            }
                        }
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
                    onSeekTo = { targetMs ->
                        scope.launch { services.playback.seekTo(targetMs) }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    positionMsProvider = { displayPositionMs },
                )
            }
        }
    }
}

@Composable
private fun LyricsControlHeader(
    activeProviderLabel: String,
    selectedProvider: String?,
    availableProviders: List<String>,
    syncBadge: String?,
    translationEnabled: Boolean,
    translating: Boolean,
    canShare: Boolean,
    sharedRecently: Boolean,
    canRefresh: Boolean,
    transparent: Boolean,
    onSelectProvider: (String?) -> Unit,
    onToggleTranslation: () -> Unit,
    onShare: () -> Unit,
    onRefresh: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    var menuExpanded by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(modifier = Modifier.weight(1f, fill = false)) {
                    val shape = RoundedCornerShape(4.dp)
                    val pillSurface = Modifier
                        .clip(shape)
                        .background(if (transparent) Color.White.copy(alpha = 0.10f) else palette.surfaceRaised)
                        .border(1.dp, if (selectedProvider != null) palette.accent.copy(alpha = 0.45f) else palette.border, shape)
                    Row(
                        modifier = Modifier
                            .reveraPressable(
                                pressedScale = 0.96f,
                                enabled = availableProviders.isNotEmpty(),
                                liteGpuMode = palette.liteGpuMode,
                            ) { menuExpanded = true }
                            .then(pillSurface)
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = activeProviderLabel,
                            color = palette.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (availableProviders.isNotEmpty()) {
                            Icon(
                                imageVector = Icons.Rounded.ExpandMore,
                                contentDescription = s.t("panel.lyrics_auto_provider"),
                                tint = palette.textSecondary,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        containerColor = palette.surfaceRaised,
                    ) {
                        val isAuto = selectedProvider == null
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = s.t("panel.lyrics_auto_provider"),
                                    color = if (isAuto) palette.accent else palette.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = if (isAuto) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            },
                            trailingIcon = if (isAuto) {
                                {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = palette.accent,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            } else {
                                null
                            },
                            onClick = {
                                menuExpanded = false
                                onSelectProvider(null)
                            },
                        )
                        HorizontalDivider(color = palette.border.copy(alpha = 0.6f), thickness = 1.dp)
                        availableProviders.forEach { provider ->
                            val selected = selectedProvider != null && provider.equals(selectedProvider, ignoreCase = true)
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = lyricsProviderLabel(provider),
                                        color = if (selected) palette.accent else palette.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                },
                                trailingIcon = if (selected) {
                                    {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = palette.accent,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                } else {
                                    null
                                },
                                onClick = {
                                    menuExpanded = false
                                    onSelectProvider(provider)
                                },
                            )
                        }
                    }
                }

                if (syncBadge != null) {
                    Surface(
                        color = Color.White.copy(alpha = 0.07f),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(
                            text = syncBadge,
                            color = palette.textSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (translating) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(28.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            color = palette.accent,
                            strokeWidth = 2.dp,
                            trackColor = palette.border,
                            gapSize = 0.dp,
                        )
                    }
                } else {
                    DesktopIconButton(
                        icon = DesktopReveraIcons.TranslateLyrics,
                        contentDescription = if (translationEnabled) s.t("panel.lyrics_translate_hide") else s.t("panel.lyrics_translate_show"),
                        onClick = onToggleTranslation,
                        active = translationEnabled,
                        size = 28.dp,
                        iconSize = 16.dp,
                    )
                }
                DesktopSwapIconButton(
                    targetState = sharedRecently,
                    iconFor = { copied -> if (copied) Icons.Rounded.Check else DesktopReveraIcons.Share },
                    contentDescriptionFor = { copied -> if (copied) s.t("panel.lyrics_copied") else s.t("hero.share") },
                    onClick = onShare,
                    active = sharedRecently,
                    enabled = canShare,
                    size = 28.dp,
                    iconSize = 15.dp,
                )
                DesktopIconButton(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = s.t("panel.lyrics_refresh"),
                    onClick = onRefresh,
                    enabled = canRefresh,
                    size = 28.dp,
                    iconSize = 16.dp,
                )
            }
        }
        HorizontalDivider(
            color = if (transparent) Color.White.copy(alpha = 0.10f) else palette.border.copy(alpha = 0.7f),
            thickness = 1.dp,
        )
    }
}
