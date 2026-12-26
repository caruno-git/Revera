/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.SlowMotionVideo
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.runtime.buildDesktopShareUrl
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

private val CoverShape = RoundedCornerShape(6.dp)
private val CardShape = RoundedCornerShape(6.dp)
private val PillShape = RoundedCornerShape(8.dp)

private class NowPlayingArtistCache private constructor() {
    companion object {
        private const val MAX_ENTRIES = 24
        private val entries = ConcurrentHashMap<String, DesktopContextPage>()
        fun get(uri: String): DesktopContextPage? = entries[uri]
        fun put(uri: String, page: DesktopContextPage) {
            if (entries.size >= MAX_ENTRIES && !entries.containsKey(uri)) entries.keys.firstOrNull()?.let(entries::remove)
            entries[uri] = page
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

    Column(modifier = modifier.fillMaxSize().background(Color.Transparent)) {
        val headerTitle = track?.album?.takeIf { it.isNotBlank() } ?: s.t("now_playing.title")
        val headerAlbumUri = track?.albumUri?.takeIf { it.isNotBlank() }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HoverLinkText(
                text = headerTitle, color = palette.textPrimary, hoverColor = palette.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                accessibilityLabel = headerAlbumUri?.let { s.tf("player.open_album", headerTitle) },
                onClick = headerAlbumUri?.let { uri -> { navigator.navigate(DesktopRoute.ContextDetail(uri, MediaKind.ALBUM, headerTitle)) } },
                modifier = Modifier.weight(1f),
            )
            DesktopIconButton(Icons.Rounded.Close, s.t("panel.close"), { navigator.closeRightPanel() }, size = 30.dp, iconSize = 18.dp)
        }
        HorizontalDivider(color = if (palette.isImmersive) palette.glassEdge else palette.border, thickness = 1.dp)
        if (track == null) {
            Column(modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(DesktopReveraIcons.ReveraLogo, null, tint = palette.textMuted, modifier = Modifier.size(38.dp))
                Spacer(Modifier.height(12.dp))
                Text(s.t("now_playing.empty_title"), color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text(s.t("now_playing.empty_detail"), color = palette.textMuted, fontSize = 12.sp, textAlign = TextAlign.Center, lineHeight = 18.sp)
            }
        } else {
            val scrollState = rememberScrollState()
            val coverBitmap = rememberDesktopArtwork(track.coverUrl, track.localPath, services)
            val artistUri = track.primaryArtistUri?.takeIf { it.isNotBlank() }
            var artistPage by remember(artistUri) { mutableStateOf(artistUri?.let(NowPlayingArtistCache::get)) }
            LaunchedEffect(artistUri) {
                if (artistUri == null) { artistPage = null; return@LaunchedEffect }
                NowPlayingArtistCache.get(artistUri)?.let { artistPage = it; return@LaunchedEffect }
                try {
                    val loaded = services.library.loadContext(artistUri)
                    if (loaded.error.isNullOrBlank()) NowPlayingArtistCache.put(artistUri, loaded)
                    artistPage = loaded
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    services.logger.warn("NowPlayingPanel", "Could not load artist page: ${e.message}")
                }
            }

            val openArtist: () -> Unit = {
                if (artistUri != null) navigator.navigate(DesktopRoute.ContextDetail(artistUri, MediaKind.ARTIST, track.artist))
                else if (track.artist.isNotBlank()) navigator.navigate(DesktopRoute.Search(track.artist))
            }
            val openAlbum: (() -> Unit)? = track.albumUri?.takeIf { it.isNotBlank() }?.let { albumUri ->
                { navigator.navigate(DesktopRoute.ContextDetail(albumUri, MediaKind.ALBUM, track.album)) }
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
            val onToggleLikeAction: () -> Unit = {
                scope.launch {
                    try { isLiked = services.library.toggleLike(track) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { navigator.showStatus(e.message ?: s.t("player.like")) }
                }
            }
            val onShareAction: () -> Unit = {
                val shareTarget = buildDesktopShareUrl(track.uri)
                    ?: listOf(track.title, track.artist)
                        .filter { it.isNotBlank() }
                        .joinToString(" - ")
                        .ifBlank { track.uri }
                if (copyPlayerTextToClipboard(shareTarget)) {
                    navigator.showStatus(s.t("hero.link_copied"))
                } else {
                    navigator.showStatus(shareTarget)
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(scrollState).padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (trackCanvas != null && showCanvasVideo) {
                        NowPlayingCanvasHeroCard(
                            canvas = trackCanvas,
                            coverBitmap = coverBitmap,
                            title = track.title,
                            isPlaying = isPlaying,
                            onOpenFullscreen = { navigator.toggleImmersiveFullscreen() },
                            onSwitchToCover = { showCanvasVideo = false },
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
                            )
                        }
                    } else {
                        val coverBorder = if (palette.isImmersive) palette.glassEdge else palette.border.copy(alpha = 0.6f)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth().aspectRatio(1f)
                                .clip(CoverShape).background(palette.surfaceRaised).border(1.dp, coverBorder, CoverShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .reveraPressable(pressedScale = 0.98f, liteGpuMode = palette.liteGpuMode) { navigator.toggleImmersiveFullscreen() }
                                    .pointerHoverIcon(PointerIcon.Hand),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (coverBitmap != null) {
                                    Image(coverBitmap, track.title, contentScale = ContentScale.Crop, filterQuality = FilterQuality.Medium, modifier = Modifier.fillMaxSize())
                                } else {
                                    Icon(DesktopReveraIcons.ReveraLogo, track.title, tint = palette.textMuted, modifier = Modifier.size(56.dp))
                                }
                            }
                            if (trackCanvas != null) {
                                CanvasModeTogglePill(
                                    icon = Icons.Rounded.SlowMotionVideo,
                                    label = s.t("canvas.show_video"),
                                    onClick = { showCanvasVideo = true },
                                    modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
                                )
                            }
                        }

                        NowPlayingTrackMetaRow(
                            track = track, isLiked = isLiked, onOpenAlbum = openAlbum,
                            onOpenArtist = if (artistUri != null || track.artist.isNotBlank()) openArtist else null,
                            onToggleLike = onToggleLikeAction,
                            onAddToPlaylist = { navigator.openAddToPlaylist(track) },
                            onShare = onShareAction,
                        )
                    }

                    if (artistUri != null || track.artist.isNotBlank()) {
                        NowPlayingAboutArtistCard(
                            artistName = artistPage?.title?.takeIf { it.isNotBlank() } ?: track.artist,
                            artistUri = artistUri, artistPage = artistPage, services = services, navigator = navigator,
                            onOpenArtist = openArtist,
                            onUpdatedPage = { updated -> artistPage = updated; if (artistUri != null) NowPlayingArtistCache.put(artistUri, updated) },
                        )
                    }

                    if (track.uri.startsWith("spotify:track:")) {
                        Surface(color = palette.surface, shape = CardShape, border = BorderStroke(1.dp, palette.border), modifier = Modifier.fillMaxWidth()) {
                            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(s.t("now_playing.credits"), color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                HoverLinkText(s.t("now_playing.show_credits"), palette.textSecondary, palette.textPrimary, 12.sp, fontWeight = FontWeight.SemiBold, onClick = { navigator.openTrackCredits(track.uri, track.title) })
                            }
                        }
                    }

                    if (nextTrack != null) {
                        NowPlayingNextInQueueCard(
                            nextTrack = nextTrack, services = services,
                            onOpenQueue = { navigator.openRightPanel(DesktopRightPanel.QUEUE) },
                            onSkipToNext = { scope.launch { services.playback.skipToQueueIndex(nextIndex) } },
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                }

                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(scrollState),
                    style = desktopScrollbarStyle(palette),
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 8.dp, horizontal = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun NowPlayingTrackMetaRow(
    track: DesktopAudioTrack, isLiked: Boolean, onOpenAlbum: (() -> Unit)?,
    onOpenArtist: (() -> Unit)?, onToggleLike: () -> Unit, onAddToPlaylist: () -> Unit,
    onShare: () -> Unit,
    onDarkCanvas: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val primaryColor = if (onDarkCanvas) Color.White else palette.textPrimary
    val secondaryColor = if (onDarkCanvas) Color.White.copy(alpha = 0.80f) else palette.textSecondary
    val iconTint = if (onDarkCanvas) Color.White.copy(alpha = 0.90f) else null
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            HoverLinkText(
                text = track.title, color = primaryColor, hoverColor = primaryColor, fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, maxLines = 2,
                accessibilityLabel = if (onOpenAlbum != null && track.album.isNotBlank()) s.tf("player.open_album", track.album) else null,
                onClick = onOpenAlbum,
            )
            val artistLabel = track.artist.ifBlank { track.album }
            if (artistLabel.isNotBlank()) {
                HoverLinkText(
                    text = artistLabel, color = secondaryColor, hoverColor = primaryColor, fontSize = 13.sp,
                    accessibilityLabel = if (onOpenArtist != null) s.tf("player.open_artist", artistLabel) else null,
                    onClick = onOpenArtist,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            DesktopSwapIconButton(
                targetState = isLiked,
                iconFor = { liked -> if (liked) DesktopReveraIcons.FavoriteFilled else DesktopReveraIcons.Favorite },
                contentDescriptionFor = { liked -> if (liked) s.t("player.unlike") else s.t("player.like") },
                onClick = onToggleLike, active = isLiked, size = 32.dp, iconSize = 19.dp, tint = iconTint,
            )
            DesktopIconButton(Icons.AutoMirrored.Rounded.PlaylistAdd, s.t("player.add_to_playlist"), onAddToPlaylist, size = 32.dp, iconSize = 19.dp, tint = iconTint)
            DesktopIconButton(DesktopReveraIcons.Share, s.t("hero.share"), onShare, size = 32.dp, iconSize = 18.dp, tint = iconTint)
        }
    }
}

@Composable
private fun NowPlayingAboutArtistCard(
    artistName: String, artistUri: String?, artistPage: DesktopContextPage?,
    services: DesktopAppServices, navigator: DesktopNavigator,
    onOpenArtist: () -> Unit, onUpdatedPage: (DesktopContextPage) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val photoUrl = artistPage?.headerImageUrl?.takeIf { it.isNotBlank() } ?: artistPage?.imageUrl?.takeIf { it.isNotBlank() }
    val photoBitmap = rememberDesktopArtwork(photoUrl, null, services)
    var followed by remember(artistUri, artistPage?.saved) { mutableStateOf(artistPage?.saved == true) }
    var followBusy by remember(artistUri) { mutableStateOf(false) }
    var bioExpanded by remember(artistUri) { mutableStateOf(false) }
    var bioOverflow by remember(artistUri, artistPage?.description) { mutableStateOf(false) }
    val followInteraction = remember { MutableInteractionSource() }
    val followHovered by followInteraction.collectIsHoveredAsState()

    Surface(color = palette.surface, shape = CardShape, border = BorderStroke(1.dp, palette.border), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (photoBitmap != null) {
                Box(modifier = Modifier.fillMaxWidth().height(168.dp).clickable(role = Role.Button, onClick = onOpenArtist).pointerHoverIcon(PointerIcon.Hand)) {
                    Image(photoBitmap, artistName, contentScale = ContentScale.Crop, filterQuality = FilterQuality.Medium, modifier = Modifier.fillMaxSize())
                    Box(modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.42f), 0.45f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.72f))))
                    Surface(color = Color.Black.copy(alpha = 0.48f), shape = PillShape, modifier = Modifier.align(Alignment.TopStart).padding(12.dp)) {
                        Text(s.t("now_playing.about_artist"), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                    }
                }
            } else {
                Row(modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(modifier = Modifier.size(40.dp).clip(CircleShape).background(palette.surfaceRaised).border(1.dp, palette.border, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(DesktopReveraIcons.Artists, null, tint = palette.textMuted, modifier = Modifier.size(20.dp))
                    }
                    Text(s.t("now_playing.about_artist"), color = palette.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HoverLinkText(artistName, palette.textPrimary, palette.textPrimary, 16.sp, fontWeight = FontWeight.Bold, accessibilityLabel = s.tf("player.open_artist", artistName), onClick = onOpenArtist)
                val monthlyListeners = artistPage?.monthlyListeners
                val followersCount = artistPage?.followersCount
                val statsText = when {
                    monthlyListeners != null && monthlyListeners > 0L -> s.tf("now_playing.monthly_listeners", s.formatGroupedNumber(monthlyListeners))
                    followersCount != null && followersCount > 0L -> s.tf("now_playing.followers", s.formatGroupedNumber(followersCount))
                    else -> null
                }
                if (statsText != null || artistUri != null) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        if (statsText != null) {
                            Text(statsText, color = palette.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 8.dp))
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                        if (artistUri != null) {
                            val pillBg = when {
                                followed && followHovered -> palette.accent.copy(alpha = 0.22f)
                                followed -> palette.accent.copy(alpha = 0.14f)
                                followHovered -> palette.surfaceHover
                                else -> Color.Transparent
                            }
                            Box(
                                modifier = Modifier
                                    .clip(PillShape).background(pillBg).border(1.dp, if (followed) palette.accent.copy(alpha = 0.70f) else palette.border, PillShape)
                                    .hoverable(followInteraction)
                                    .reveraPressable(pressedScale = 0.95f, enabled = !followBusy, liteGpuMode = palette.liteGpuMode) {
                                        scope.launch {
                                            followBusy = true
                                            try {
                                                val nextSaved = services.library.toggleFollowContext(artistUri, MediaKind.ARTIST)
                                                followed = nextSaved
                                                artistPage?.let { onUpdatedPage(it.copy(saved = nextSaved)) }
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                navigator.showStatus(e.message ?: s.t("now_playing.follow"))
                                            } finally {
                                                followBusy = false
                                            }
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(if (followed) s.t("now_playing.following") else s.t("now_playing.follow"), color = if (followed) palette.accent else palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                        }
                    }
                }
                val bio = artistPage?.description?.trim().orEmpty()
                if (bio.isNotEmpty()) {
                    Text(
                        text = bio, color = palette.textSecondary, fontSize = 12.sp, lineHeight = 18.sp,
                        maxLines = if (bioExpanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
                        onTextLayout = { layout -> if (!bioExpanded) bioOverflow = layout.hasVisualOverflow },
                    )
                    if (bioOverflow || bioExpanded) {
                        Text(
                            text = if (bioExpanded) s.t("now_playing.show_less") else s.t("now_playing.show_more"),
                            color = palette.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand).clickable(role = Role.Button) { bioExpanded = !bioExpanded },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NowPlayingNextInQueueCard(
    nextTrack: DesktopAudioTrack, services: DesktopAppServices,
    onOpenQueue: () -> Unit, onSkipToNext: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val rowInteraction = remember { MutableInteractionSource() }
    val rowHovered by rowInteraction.collectIsHoveredAsState()
    Surface(color = palette.surface, shape = CardShape, border = BorderStroke(1.dp, palette.border), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(s.t("now_playing.next_in_queue"), color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                HoverLinkText(s.t("now_playing.open_queue"), palette.textSecondary, palette.textPrimary, 12.sp, fontWeight = FontWeight.SemiBold, onClick = onOpenQueue)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .reveraPressable(pressedScale = 0.98f, liteGpuMode = palette.liteGpuMode, onClick = onSkipToNext)
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (rowHovered) palette.surfaceHover else Color.Transparent)
                    .hoverable(rowInteraction).padding(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DesktopTrackArtwork(nextTrack.coverUrl, nextTrack.localPath, services, size = 40.dp, cornerRadius = 6.dp, contentDescription = nextTrack.title)
                Column(modifier = Modifier.weight(1f)) {
                    Text(nextTrack.title, color = if (rowHovered) palette.accent else palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(nextTrack.artist.ifBlank { nextTrack.album }, color = palette.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun HoverLinkText(
    text: String, color: Color, hoverColor: Color, fontSize: TextUnit,
    modifier: Modifier = Modifier, lineHeight: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight = FontWeight.Normal, maxLines: Int = 1,
    accessibilityLabel: String? = null, onClick: (() -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val interactiveMod = if (onClick != null) {
        modifier.hoverable(interaction).pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .let { base -> if (accessibilityLabel != null) base.semantics { contentDescription = accessibilityLabel } else base }
    } else modifier
    Text(
        text = text, color = if (onClick != null && hovered) hoverColor else color, fontSize = fontSize, lineHeight = lineHeight,
        fontWeight = fontWeight, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        textDecoration = if (onClick != null && hovered) TextDecoration.Underline else TextDecoration.None, modifier = interactiveMod,
    )
}
