/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopTrackCredits
import app.revera.desktop.runtime.buildDesktopShareUrl
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.copyToDesktopClipboard
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

private val EmptyEmblemShape = RoundedCornerShape(10.dp)

private class NowPlayingPanelCache private constructor() {
    companion object {
        private const val MAX_ENTRIES = 28
        private val artistPages = ConcurrentHashMap<String, DesktopContextPage>()
        private val trackCredits = ConcurrentHashMap<String, DesktopTrackCredits>()

        fun getArtist(uri: String): DesktopContextPage? = artistPages[uri]
        fun putArtist(uri: String, page: DesktopContextPage) {
            if (artistPages.size >= MAX_ENTRIES && !artistPages.containsKey(uri)) {
                artistPages.keys.firstOrNull()?.let(artistPages::remove)
            }
            artistPages[uri] = page
        }

        fun getCredits(uri: String): DesktopTrackCredits? = trackCredits[uri]
        fun putCredits(uri: String, credits: DesktopTrackCredits) {
            if (trackCredits.size >= MAX_ENTRIES && !trackCredits.containsKey(uri)) {
                trackCredits.keys.firstOrNull()?.let(trackCredits::remove)
            }
            trackCredits[uri] = credits
        }
    }
}

private data class NowPlayingPlaybackSlice(
    val track: DesktopAudioTrack?,
    val queue: List<DesktopAudioTrack>,
    val queueIndex: Int,
    val isPlaying: Boolean,
)

@Composable
fun DesktopNowPlayingPanel(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val settings by services.settings.settings.collectAsState()
    val playback by remember(services.playback) {
        services.playback.playback
            .map { NowPlayingPlaybackSlice(it.currentTrack, it.queue, it.queueIndex, it.isPlaying) }
            .distinctUntilChanged()
    }.collectAsState(
        initial = services.playback.playback.value.let {
            NowPlayingPlaybackSlice(it.currentTrack, it.queue, it.queueIndex, it.isPlaying)
        },
    )
    val likedTracks by services.library.likedTracks.collectAsState()
    val track = playback.track
    val playbackQueue = playback.queue
    val playbackQueueIndex = playback.queueIndex
    val isPlaying = playback.isPlaying
    val canvasEnabled = settings.showCanvasVideos && !settings.dataSaverEnabled

    var isLiked by remember(track?.uri) { mutableStateOf(track != null && likedTracks.any { it.uri == track.uri }) }
    LaunchedEffect(track?.uri, likedTracks) {
        if (track == null) { isLiked = false; return@LaunchedEffect }
        isLiked = likedTracks.any { it.uri == track.uri }
        try {
            isLiked = services.library.isLiked(track.uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.warn("NowPlayingPanel", "Could not query liked status: ${e.message}")
        }
    }

    val headerTitle = track?.album?.takeIf { it.isNotBlank() } ?: s.t("now_playing.title")
    val headerAlbumUri = track?.albumUri?.takeIf { it.isNotBlank() }

    if (track == null) {
        Box(modifier = modifier.fillMaxSize().background(Color.Transparent)) {
            FloatingNowPlayingHeader(
                title = headerTitle,
                albumUri = null,
                overMedia = false,
                scrolled = false,
                onOpenAlbum = null,
                onClose = { navigator.closeRightPanel() },
                modifier = Modifier.align(Alignment.TopCenter),
            )
            Column(
                modifier = Modifier.fillMaxSize().padding(28.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(EmptyEmblemShape)
                        .background(nowPlayingCardFill(palette))
                        .border(0.5.dp, nowPlayingCardHairline(palette), EmptyEmblemShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(DesktopReveraIcons.ReveraLogo, null, tint = palette.textMuted, modifier = Modifier.size(26.dp))
                }
                Spacer(Modifier.height(14.dp))
                Text(s.t("now_playing.empty_title"), color = palette.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text(s.t("now_playing.empty_detail"), color = palette.textSecondary, fontSize = 12.sp, textAlign = TextAlign.Center, lineHeight = 18.sp)
            }
        }
        return
    }

    val scrollState = rememberScrollState()
    val panelInteraction = remember { MutableInteractionSource() }
    val panelHovered by panelInteraction.collectIsHoveredAsState()
    val scrolledPastTop by remember { derivedStateOf { scrollState.value > 18 } }
    val coverBitmap = rememberDesktopArtwork(track.coverUrl, track.localPath, services)
    val coverAccent = remember(track.uri, coverBitmap) {
        DesktopArtworkLoader.extractAccentColor(track.uri, coverBitmap)
    }
    val artistUri = track.primaryArtistUri?.takeIf { it.isNotBlank() }
    var artistPage by remember(artistUri) { mutableStateOf(artistUri?.let(NowPlayingPanelCache::getArtist)) }
    LaunchedEffect(artistUri) {
        if (artistUri == null) { artistPage = null; return@LaunchedEffect }
        NowPlayingPanelCache.getArtist(artistUri)?.let { artistPage = it; return@LaunchedEffect }
        try {
            val loaded = services.library.loadContext(artistUri)
            if (loaded.error.isNullOrBlank()) NowPlayingPanelCache.putArtist(artistUri, loaded)
            artistPage = loaded
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.warn("NowPlayingPanel", "Could not load artist page: ${e.message}")
        }
    }

    val isSpotifyTrack = track.uri.startsWith("spotify:track:")
    var credits by remember(track.uri) { mutableStateOf(if (isSpotifyTrack) NowPlayingPanelCache.getCredits(track.uri) else null) }
    LaunchedEffect(track.uri, isSpotifyTrack) {
        if (!isSpotifyTrack) { credits = null; return@LaunchedEffect }
        NowPlayingPanelCache.getCredits(track.uri)?.let { credits = it; return@LaunchedEffect }
        try {
            val loaded = services.library.loadTrackCredits(track.uri)
            if (loaded != null) {
                NowPlayingPanelCache.putCredits(track.uri, loaded)
                credits = loaded
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Credits preview is optional; modal remains available on click.
        }
    }

    val openArtist: () -> Unit = {
        if (artistUri != null) navigator.navigate(DesktopRoute.ContextDetail(artistUri, MediaKind.ARTIST, track.artist))
        else if (track.artist.isNotBlank()) navigator.navigate(DesktopRoute.Search(track.artist))
    }
    val openAlbum: (() -> Unit)? = headerAlbumUri?.let { albumUri ->
        { navigator.navigate(DesktopRoute.ContextDetail(albumUri, MediaKind.ALBUM, headerTitle)) }
    }
    val nextIndex = playbackQueueIndex + 1
    val nextTrack = playbackQueue.getOrNull(nextIndex)?.takeIf { playbackQueueIndex >= 0 || it.id != track.id }
    val trackCanvas = rememberTrackCanvas(
        trackUri = track.uri,
        nextTrackUri = nextTrack?.uri,
        services = services,
        enabled = canvasEnabled,
    )
    var showCanvasVideo by remember(track.uri, canvasEnabled) { mutableStateOf(true) }
    val activeCanvas = trackCanvas?.takeIf { showCanvasVideo }

    val onToggleLikeAction: () -> Unit = {
        scope.launch {
            try { isLiked = services.library.toggleLike(track) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                services.logger.warn("NowPlayingPanel", "Could not toggle liked status: ${e.message}")
                navigator.showStatus(
                    if (s.isRussian) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043E\u0431\u043D\u043E\u0432\u0438\u0442\u044C «\u041B\u044E\u0431\u0438\u043C\u044B\u0435 \u0442\u0440\u0435\u043A\u0438»" else "Could not update liked songs",
                )
            }
        }
    }
    val onShareAction: () -> Unit = {
        val shareTarget = buildDesktopShareUrl(track.uri)
            ?: listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" - ").ifBlank { track.uri }
        if (copyToDesktopClipboard(shareTarget)) {
            navigator.showStatus(s.t("hero.link_copied"))
        } else {
            navigator.showStatus(shareTarget)
        }
    }

    val isLight = nowPlayingIsLightSurface(palette)
    val ambientTopWash = remember(coverAccent, palette.isAmoled, palette.isImmersive, isLight) {
        val seed = coverAccent ?: Color(0xFF2A2A34)
        val anchor = if (isLight) palette.sidebar else Color.Black
        val muted = lerp(seed, anchor, if (palette.isAmoled) 0.86f else 0.74f)
        val alpha = when {
            palette.isAmoled -> 0.16f
            palette.isImmersive -> 0.24f
            isLight -> 0.18f
            else -> 0.34f
        }
        muted.copy(alpha = alpha)
    }
    val panelBaseFade = when {
        palette.isImmersive -> Color(0xFF0E0E13)
        palette.isAmoled -> Color.Black
        else -> palette.sidebar
    }
    val scrollbarAlpha by animateFloatAsState(
        targetValue = if (panelHovered || scrollState.isScrollInProgress) 0.72f else 0f,
        animationSpec = tween(durationMillis = if (palette.liteGpuMode) 0 else 200),
        label = "nowPlayingScrollbarAlpha",
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .hoverable(panelInteraction),
    ) {
        if (activeCanvas == null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(340.dp)
                    .background(Brush.verticalGradient(0f to ambientTopWash, 1f to Color.Transparent)),
            )
        }

        Column(modifier = Modifier.fillMaxSize().verticalScroll(scrollState)) {
            if (activeCanvas != null) {
                NowPlayingCanvasHeroCard(
                    canvas = activeCanvas,
                    coverBitmap = coverBitmap,
                    title = track.title,
                    isPlaying = isPlaying,
                    onOpenFullscreen = { navigator.toggleImmersiveFullscreen() },
                    onSwitchToCover = { showCanvasVideo = false },
                    fullBleed = true,
                    bottomFadeColor = panelBaseFade,
                    topControlsPadding = FloatingHeaderHeight + 4.dp,
                ) {
                    NowPlayingTrackMetaRow(
                        track = track,
                        isLiked = isLiked,
                        onOpenAlbum = openAlbum,
                        onOpenArtist = if (artistUri != null || track.artist.isNotBlank()) openArtist else null,
                        onToggleLike = onToggleLikeAction,
                        onAddToPlaylist = { navigator.openAddToPlaylist(track) },
                        onShare = onShareAction,
                        onDarkCanvas = true,
                        services = services,
                        navigator = navigator,
                    )
                }
            } else {
                Spacer(Modifier.height(FloatingHeaderHeight + 4.dp))
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    NowPlayingCoverHero(
                        coverBitmap = coverBitmap,
                        title = track.title,
                        hasCanvasAvailable = trackCanvas != null,
                        onOpenFullscreen = { navigator.toggleImmersiveFullscreen() },
                        onShowCanvas = { showCanvasVideo = true },
                    )
                    NowPlayingTrackMetaRow(
                        track = track,
                        isLiked = isLiked,
                        onOpenAlbum = openAlbum,
                        onOpenArtist = if (artistUri != null || track.artist.isNotBlank()) openArtist else null,
                        onToggleLike = onToggleLikeAction,
                        onAddToPlaylist = { navigator.openAddToPlaylist(track) },
                        onShare = onShareAction,
                        services = services,
                        navigator = navigator,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = if (activeCanvas != null) 8.dp else 16.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                NowPlayingLyricsPreviewCard(
                    services = services,
                    coverAccent = coverAccent,
                    isPlaying = isPlaying,
                    onOpenLyrics = { navigator.openRightPanel(DesktopRightPanel.LYRICS) },
                )

                if (artistUri != null || track.artist.isNotBlank()) {
                    NowPlayingAboutArtistCard(
                        artistName = artistPage?.title?.takeIf { it.isNotBlank() } ?: track.artist,
                        artistUri = artistUri,
                        artistPage = artistPage,
                        services = services,
                        navigator = navigator,
                        onOpenArtist = openArtist,
                        onUpdatedPage = { updated ->
                            artistPage = updated
                            if (artistUri != null) NowPlayingPanelCache.putArtist(artistUri, updated)
                        },
                    )
                }

                if (isSpotifyTrack) {
                    NowPlayingCreditsCard(
                        credits = credits,
                        onOpenCredits = { navigator.openTrackCredits(track.uri, track.title) },
                    )
                }

                if (nextTrack != null) {
                    NowPlayingNextInQueueCard(
                        nextTrack = nextTrack,
                        services = services,
                        onOpenQueue = { navigator.openRightPanel(DesktopRightPanel.QUEUE) },
                        onSkipToNext = { scope.launch { services.playback.skipToQueueIndex(nextIndex) } },
                    )
                }
            }
        }

        FloatingNowPlayingHeader(
            title = headerTitle,
            albumUri = headerAlbumUri,
            overMedia = activeCanvas != null,
            scrolled = scrolledPastTop,
            onOpenAlbum = openAlbum,
            onClose = { navigator.closeRightPanel() },
            modifier = Modifier.align(Alignment.TopCenter),
        )

        VerticalScrollbar(
            adapter = rememberScrollbarAdapter(scrollState),
            style = ScrollbarStyle(
                minimalHeight = 28.dp,
                thickness = 4.dp,
                shape = CircleShape,
                hoverDurationMillis = 200,
                unhoverColor = if (isLight) Color.Black.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.22f),
                hoverColor = if (isLight) Color.Black.copy(alpha = 0.44f) else Color.White.copy(alpha = 0.48f),
            ),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .padding(top = FloatingHeaderHeight, bottom = 8.dp, end = 3.dp)
                .graphicsLayer { alpha = scrollbarAlpha },
        )
    }
}
