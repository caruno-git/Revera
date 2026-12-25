/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.ContentCopy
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
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopLyricsState
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun DesktopLyricsPanel(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
    showCloseButton: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val playbackState by services.playback.playback.collectAsState()
    val trackTitle = playbackState.currentTrack?.title

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.surface),
    ) {
        DesktopDrawerHeader(
            title = "Lyrics",
            subtitle = trackTitle,
            showCloseButton = showCloseButton,
            onClose = { navigator.closeRightPanel() },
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

    var copiedRecently by remember(loadedLyrics?.trackKey) { mutableStateOf(false) }
    LaunchedEffect(copiedRecently) {
        if (copiedRecently) {
            delay(1_600L)
            copiedRecently = false
        }
    }

    // Interpolate playback position smoothly between engine ticks for the karaoke wavefront.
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
    ) {
        displayPositionMs = playbackState.positionMs
        if (!playbackState.isPlaying || playbackState.isBuffering) return@LaunchedEffect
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
            canCopy = loadedLyrics != null && loadedLyrics.lines.isNotEmpty(),
            copiedRecently = copiedRecently,
            canRefresh = playbackState.currentTrack != null && lyricsState !is DesktopLyricsState.Loading,
            transparent = transparentHeader,
            onSelectProvider = { provider ->
                scope.launch {
                    services.playback.refreshLyrics(preferredProvider = provider, force = true)
                }
            },
            onCopy = {
                val lyricsText = loadedLyrics?.lines
                    ?.mapNotNull { it.text.takeIf(String::isNotBlank) }
                    ?.joinToString("\n")
                    .orEmpty()
                if (copyPlayerTextToClipboard(lyricsText)) {
                    copiedRecently = true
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
                    title = "No lyrics loaded",
                    message = "Start playing a track to resolve synchronized lyrics.",
                    loading = false,
                    onRetry = null,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )
            }

            is DesktopLyricsState.Loading -> {
                LyricsStatusPlaceholder(
                    title = "Loading lyrics",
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
                    title = "Lyrics unavailable",
                    message = st.reason.ifBlank { "No matching lyrics found for this track." },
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
                    positionMs = displayPositionMs,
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
    canCopy: Boolean,
    copiedRecently: Boolean,
    canRefresh: Boolean,
    transparent: Boolean,
    onSelectProvider: (String) -> Unit,
    onCopy: () -> Unit,
    onRefresh: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    var menuExpanded by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box {
                val shape = RoundedCornerShape(8.dp)
                Surface(
                    color = if (transparent) Color.White.copy(alpha = 0.09f) else palette.surfaceRaised,
                    shape = shape,
                    border = BorderStroke(
                        1.dp,
                        if (transparent) Color.White.copy(alpha = 0.14f) else palette.border,
                    ),
                    modifier = Modifier
                        .clip(shape)
                        .let { if (availableProviders.isNotEmpty()) it.pointerHoverIcon(PointerIcon.Hand) else it }
                        .clickable(enabled = availableProviders.isNotEmpty(), role = Role.DropdownList) {
                            menuExpanded = true
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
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
                        )
                        if (availableProviders.isNotEmpty()) {
                            Icon(
                                imageVector = Icons.Rounded.ExpandMore,
                                contentDescription = "Select lyrics provider",
                                tint = palette.textSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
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
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            DesktopIconButton(
                icon = if (copiedRecently) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                contentDescription = "Copy lyrics",
                onClick = onCopy,
                active = copiedRecently,
                enabled = canCopy,
                size = 30.dp,
                iconSize = 16.dp,
            )
            DesktopIconButton(
                icon = Icons.Rounded.Refresh,
                contentDescription = "Reload lyrics",
                onClick = onRefresh,
                enabled = canRefresh,
                size = 30.dp,
                iconSize = 17.dp,
            )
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
            Spacer(Modifier.height(10.dp))
            TextButton(
                onClick = onRetry,
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Retry",
                    color = palette.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
