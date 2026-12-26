/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyricsState
import app.revera.desktop.contracts.DesktopTrackCredits
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.LocalDesktopWindowVisible
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private val NowPlayingCardShape = RoundedCornerShape(14.dp)
private val QueueRowShape = RoundedCornerShape(10.dp)
private const val LYRICS_PREVIEW_POLL_MS = 350L
private const val LYRICS_PREVIEW_MAX_LINES = 4
private const val CREDITS_PREVIEW_MAX_ROWS = 3

internal fun nowPlayingCardFill(palette: DesktopUiPalette): Color = when {
    palette.isImmersive -> Color(0xA616161D)
    palette.isAmoled -> Color(0xFF101014)
    else -> Color(0xFF1C1C20)
}

internal fun nowPlayingCardHairline(palette: DesktopUiPalette): Color = when {
    palette.isImmersive -> Color.White.copy(alpha = 0.08f)
    palette.isAmoled -> Color.White.copy(alpha = 0.07f)
    else -> Color.White.copy(alpha = 0.045f)
}

@Composable
internal fun NowPlayingLyricsPreviewCard(
    services: DesktopAppServices,
    coverAccent: Color?,
    isPlaying: Boolean,
    onOpenLyrics: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val windowVisible = LocalDesktopWindowVisible.current
    val lyricsState by services.playback.lyrics.collectAsState()
    val lyrics = (lyricsState as? DesktopLyricsState.Loaded)?.lyrics ?: return
    val nonBlankLines = remember(lyrics) {
        lyrics.lines.filter { it.text.isNotBlank() }
    }
    if (nonBlankLines.isEmpty()) return

    var activeIdx by remember(lyrics.trackKey) { mutableIntStateOf(0) }
    LaunchedEffect(lyrics.trackKey, lyrics.synced, isPlaying, windowVisible) {
        if (!lyrics.synced) {
            activeIdx = 0
            return@LaunchedEffect
        }
        fun computeIdx(): Int {
            val posMs = services.playback.playback.value.positionMs
            return resolveActivePreviewLineIndex(nonBlankLines, posMs)
        }
        activeIdx = computeIdx()
        if (!isPlaying || !windowVisible) return@LaunchedEffect
        while (isActive) {
            delay(LYRICS_PREVIEW_POLL_MS)
            val next = computeIdx()
            if (next != activeIdx) activeIdx = next
        }
    }

    val previewLines = remember(nonBlankLines, activeIdx) {
        val start = activeIdx.coerceIn(0, (nonBlankLines.size - 1).coerceAtLeast(0))
        nonBlankLines.subList(start, minOf(nonBlankLines.size, start + LYRICS_PREVIEW_MAX_LINES))
    }
    val cardInteraction = remember { MutableInteractionSource() }
    val cardHovered by cardInteraction.collectIsHoveredAsState()
    // Darkened cover tint guarantees WCAG AA (>= 4.5:1) contrast for crisp white lyric lines.
    val baseFill = remember(coverAccent, palette.accent, palette.isAmoled) {
        val seed = coverAccent ?: palette.accent
        val darkTarget = if (palette.isAmoled) Color(0xFF101014) else Color(0xFF16161C)
        lerp(seed, darkTarget, 0.72f)
    }
    val topHighlight = remember(baseFill) { lerp(baseFill, Color.White, 0.08f) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(NowPlayingCardShape)
            .background(Brush.verticalGradient(0f to topHighlight, 1f to baseFill))
            .border(1.dp, Color.White.copy(alpha = if (cardHovered) 0.14f else 0.06f), NowPlayingCardShape)
            .hoverable(cardInteraction)
            .reveraPressable(pressedScale = 0.99f, liteGpuMode = palette.liteGpuMode, onClick = onOpenLyrics)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(16.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = s.t("now_playing.lyrics_preview"),
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = if (cardHovered) 0.44f else 0.28f))
                        .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                        .padding(horizontal = 11.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = s.t("now_playing.show_lyrics"),
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }

            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                previewLines.forEachIndexed { idx, line ->
                    val isCurrent = idx == 0 && lyrics.synced
                    Text(
                        text = line.text,
                        color = when {
                            isCurrent -> Color.White
                            idx == 0 -> Color.White.copy(alpha = 0.94f)
                            idx == 1 -> Color.White.copy(alpha = 0.76f)
                            idx == 2 -> Color.White.copy(alpha = 0.58f)
                            else -> Color.White.copy(alpha = 0.46f)
                        },
                        fontSize = if (isCurrent) 16.sp else 15.sp,
                        lineHeight = 22.sp,
                        fontWeight = if (idx <= 1) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun NowPlayingAboutArtistCard(
    artistName: String,
    artistUri: String?,
    artistPage: DesktopContextPage?,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onOpenArtist: () -> Unit,
    onUpdatedPage: (DesktopContextPage) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val cardFill = nowPlayingCardFill(palette)
    val cardBorder = nowPlayingCardHairline(palette)
    val photoUrl = artistPage?.headerImageUrl?.takeIf { it.isNotBlank() } ?: artistPage?.imageUrl?.takeIf { it.isNotBlank() }
    val photoBitmap = rememberDesktopArtwork(photoUrl, null, services)
    var followed by remember(artistUri, artistPage?.saved) { mutableStateOf(artistPage?.saved == true) }
    var followBusy by remember(artistUri) { mutableStateOf(false) }
    var bioExpanded by remember(artistUri) { mutableStateOf(false) }
    var bioOverflow by remember(artistUri, artistPage?.description) { mutableStateOf(false) }
    val followInteraction = remember { MutableInteractionSource() }
    val followHovered by followInteraction.collectIsHoveredAsState()

    Surface(
        color = cardFill,
        shape = NowPlayingCardShape,
        border = BorderStroke(1.dp, cardBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (photoBitmap != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(194.dp)
                        .clickable(role = Role.Button, onClick = onOpenArtist)
                        .pointerHoverIcon(PointerIcon.Hand),
                ) {
                    // Offscreen alpha mask dissolves the banner photo cleanly into any solid or glass card fill.
                    Image(
                        bitmap = photoBitmap,
                        contentDescription = artistName,
                        contentScale = ContentScale.Crop,
                        filterQuality = FilterQuality.Medium,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                            .drawWithContent {
                                drawContent()
                                drawRect(
                                    brush = Brush.verticalGradient(
                                        0.00f to Color.Black,
                                        0.52f to Color.Black,
                                        0.80f to Color.Black.copy(alpha = 0.35f),
                                        1.00f to Color.Transparent,
                                    ),
                                    blendMode = BlendMode.DstIn,
                                )
                            },
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    0.00f to Color.Black.copy(alpha = 0.50f),
                                    0.34f to Color.Transparent,
                                ),
                            ),
                    )
                    Text(
                        text = s.t("now_playing.about_artist"),
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.TopStart).padding(horizontal = 16.dp, vertical = 14.dp),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier.size(38.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(DesktopReveraIcons.Artists, null, tint = palette.textSecondary, modifier = Modifier.size(18.dp))
                    }
                    Text(
                        text = s.t("now_playing.about_artist"),
                        color = palette.textSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = if (photoBitmap != null) 4.dp else 12.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        HoverLinkText(
                            text = artistName,
                            color = palette.textPrimary,
                            hoverColor = palette.textPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            accessibilityLabel = s.tf("player.open_artist", artistName),
                            onClick = onOpenArtist,
                        )
                        val monthlyListeners = artistPage?.monthlyListeners
                        val followersCount = artistPage?.followersCount
                        val statsText = when {
                            monthlyListeners != null && monthlyListeners > 0L -> s.tf("now_playing.monthly_listeners", s.formatGroupedNumber(monthlyListeners))
                            followersCount != null && followersCount > 0L -> s.tf("now_playing.followers", s.formatGroupedNumber(followersCount))
                            else -> null
                        }
                        if (statsText != null) {
                            Text(
                                text = statsText,
                                color = palette.textSecondary,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (artistUri != null) {
                        val pillBg = when {
                            followed && followHovered -> palette.accent.copy(alpha = 0.24f)
                            followed -> palette.accent.copy(alpha = 0.16f)
                            followHovered -> Color.White.copy(alpha = 0.12f)
                            else -> Color.Transparent
                        }
                        val pillStroke = when {
                            followed -> palette.accent.copy(alpha = 0.72f)
                            followHovered -> Color.White.copy(alpha = 0.78f)
                            else -> Color.White.copy(alpha = 0.34f)
                        }
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(pillBg)
                                .border(1.dp, pillStroke, CircleShape)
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
                                .padding(horizontal = 15.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (followed) s.t("now_playing.following") else s.t("now_playing.follow"),
                                color = if (followed) palette.accent else palette.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                            )
                        }
                    }
                }

                val bio = artistPage?.description?.trim().orEmpty()
                if (bio.isNotEmpty()) {
                    Text(
                        text = bio,
                        color = palette.textSecondary,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        maxLines = if (bioExpanded) Int.MAX_VALUE else 3,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { layout -> if (!bioExpanded) bioOverflow = layout.hasVisualOverflow },
                    )
                    if (bioOverflow || bioExpanded) {
                        Text(
                            text = if (bioExpanded) s.t("now_playing.show_less") else s.t("now_playing.show_more"),
                            color = palette.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(role = Role.Button) { bioExpanded = !bioExpanded },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun NowPlayingCreditsCard(
    credits: DesktopTrackCredits?,
    onOpenCredits: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val previewEntries = remember(credits) {
        credits?.roles.orEmpty()
            .flatMap { (role, names) -> names.map { name -> name to role } }
            .distinctBy { it.first.lowercase() }
            .take(CREDITS_PREVIEW_MAX_ROWS)
    }

    Surface(
        color = nowPlayingCardFill(palette),
        shape = NowPlayingCardShape,
        border = BorderStroke(1.dp, nowPlayingCardHairline(palette)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(s.t("now_playing.credits"), color = palette.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                HoverLinkText(
                    text = s.t("now_playing.show_credits"),
                    color = palette.textSecondary,
                    hoverColor = palette.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    onClick = onOpenCredits,
                )
            }
            if (previewEntries.isNotEmpty()) {
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    previewEntries.forEach { (person, role) ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = person,
                                color = palette.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = role,
                                color = palette.textSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun NowPlayingNextInQueueCard(
    nextTrack: DesktopAudioTrack,
    services: DesktopAppServices,
    onOpenQueue: () -> Unit,
    onSkipToNext: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val rowInteraction = remember { MutableInteractionSource() }
    val rowHovered by rowInteraction.collectIsHoveredAsState()
    val nextCover = rememberDesktopArtwork(nextTrack.coverUrl, nextTrack.localPath, services, maxDimensionPx = 128)

    Surface(
        color = nowPlayingCardFill(palette),
        shape = NowPlayingCardShape,
        border = BorderStroke(1.dp, nowPlayingCardHairline(palette)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(s.t("now_playing.next_in_queue"), color = palette.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                HoverLinkText(
                    text = s.t("now_playing.open_queue"),
                    color = palette.textSecondary,
                    hoverColor = palette.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    onClick = onOpenQueue,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(QueueRowShape)
                    .background(if (rowHovered) Color.White.copy(alpha = 0.08f) else Color.Transparent)
                    .hoverable(rowInteraction)
                    .reveraPressable(pressedScale = 0.98f, liteGpuMode = palette.liteGpuMode, onClick = onSkipToNext)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .padding(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(palette.surfaceRaised),
                    contentAlignment = Alignment.Center,
                ) {
                    if (nextCover != null) {
                        Image(
                            bitmap = nextCover,
                            contentDescription = nextTrack.title,
                            contentScale = ContentScale.Crop,
                            filterQuality = FilterQuality.Medium,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(DesktopReveraIcons.ReveraLogo, nextTrack.title, tint = palette.textMuted, modifier = Modifier.size(20.dp))
                    }
                    if (rowHovered) {
                        Box(
                            modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.52f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(DesktopReveraIcons.Play, s.t("player.play"), tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                    }
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = nextTrack.title,
                        color = if (rowHovered) palette.accent else palette.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = nextTrack.artist.ifBlank { nextTrack.album },
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

internal fun resolveActivePreviewLineIndex(lines: List<DesktopLyricLine>, positionMs: Long): Int {
    if (lines.isEmpty()) return 0
    var active = 0
    for (i in lines.indices) {
        if (lines[i].startMs <= positionMs + 120L) {
            active = i
        } else {
            break
        }
    }
    return active
}
