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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Lyrics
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopLyricsState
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
            .background(if (palette.isImmersive) Color.Transparent else palette.surface),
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

    val loadedLyrics = (lyricsState as? DesktopLyricsState.Loaded)?.lyrics
    val providers = when (val st = lyricsState) {
        is DesktopLyricsState.Loaded -> st.availableProviders.ifEmpty { services.lyrics.availableProviders() }
        else -> services.lyrics.availableProviders()
    }
    val activeProvider = loadedLyrics?.provider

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
            activeProvider = activeProvider,
            availableProviders = providers,
            syncBadge = when {
                loadedLyrics == null -> null
                loadedLyrics.wordSynced && settings.wordSyncedLyrics -> "Word-synced"
                loadedLyrics.synced -> "Synced"
                else -> "Plain"
            },
            translationEnabled = settings.showLyricsTranslation,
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
                    navigator?.showStatus("Copied lyrics to clipboard")
                } else {
                    navigator?.showStatus("Clipboard is unavailable on this display")
                }
            },
            onRefresh = {
                scope.launch {
                    services.playback.refreshLyrics(preferredProvider = activeProvider, force = true)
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
                LyricsStatusPlaceholder(
                    title = s.t("panel.lyrics_title"),
                    message = "Checking configured lyric providers...",
                    loading = true,
                    onRetry = null,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )
            }

            is DesktopLyricsState.Unavailable -> {
                LyricsStatusPlaceholder(
                    title = s.t("panel.lyrics_empty"),
                    message = st.reason.ifBlank { s.t("panel.lyrics_empty") },
                    loading = false,
                    onRetry = if (playbackState.currentTrack != null) {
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
    activeProvider: String?,
    availableProviders: List<String>,
    syncBadge: String?,
    translationEnabled: Boolean,
    canShare: Boolean,
    sharedRecently: Boolean,
    canRefresh: Boolean,
    transparent: Boolean,
    onSelectProvider: (String) -> Unit,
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
                    val shape = RoundedCornerShape(8.dp)
                    val pillSurface = Modifier
                        .clip(shape)
                        .background(if (transparent) Color.White.copy(alpha = 0.10f) else palette.surfaceRaised)
                        .border(1.dp, palette.border, shape)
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
                            text = activeProvider ?: "Auto provider",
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
                                contentDescription = "Select lyrics provider",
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
                        availableProviders.forEach { provider ->
                            val selected = provider.equals(activeProvider, ignoreCase = true)
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = provider,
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
                        shape = RoundedCornerShape(999.dp),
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
                DesktopIconButton(
                    icon = DesktopReveraIcons.TranslateLyrics,
                    contentDescription = if (translationEnabled) "Hide lyrics translation" else "Show lyrics translation",
                    onClick = onToggleTranslation,
                    active = translationEnabled,
                    size = 28.dp,
                    iconSize = 16.dp,
                )
                DesktopSwapIconButton(
                    targetState = sharedRecently,
                    iconFor = { copied -> if (copied) Icons.Rounded.Check else DesktopReveraIcons.Share },
                    contentDescriptionFor = { copied -> if (copied) "Lyrics copied" else "Share lyrics" },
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

@Composable
private fun LyricsStatusPlaceholder(
    title: String,
    message: String,
    loading: Boolean,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    Column(
        modifier = modifier.padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(28.dp),
                color = palette.accent,
                strokeWidth = 2.5.dp,
                trackColor = palette.border,
                gapSize = 0.dp,
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.Lyrics,
                contentDescription = null,
                tint = palette.textMuted,
                modifier = Modifier.size(34.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = title,
            color = palette.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = message,
            color = palette.textMuted,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
            lineHeight = 18.sp,
        )
        if (onRetry != null) {
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode, onClick = onRetry)
                    .clip(RoundedCornerShape(999.dp))
                    .background(palette.accent.copy(alpha = 0.14f))
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = s.t("common.retry"),
                    color = palette.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
