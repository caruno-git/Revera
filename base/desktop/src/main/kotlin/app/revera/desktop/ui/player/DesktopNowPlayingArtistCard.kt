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
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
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
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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

    Surface(
        color = cardFill,
        shape = NowPlayingCardShape,
        border = BorderStroke(1.dp, cardBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            ArtistBannerHeader(
                artistName = artistName,
                photoBitmap = photoBitmap,
                onOpenArtist = onOpenArtist,
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = if (photoBitmap != null) 4.dp else 12.dp, bottom = 16.dp),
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
                        ArtistFollowPill(
                            followed = followed,
                            busy = followBusy,
                            onToggle = {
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
                            },
                        )
                    }
                }

                val bio = artistPage?.description?.trim().orEmpty()
                if (bio.isNotEmpty()) {
                    ArtistBioSection(artistUri = artistUri, bio = bio)
                }
            }
        }
    }
}

@Composable
private fun ArtistBannerHeader(
    artistName: String,
    photoBitmap: ImageBitmap?,
    onOpenArtist: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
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
}

@Composable
private fun ArtistFollowPill(
    followed: Boolean,
    busy: Boolean,
    onToggle: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pillBg = when {
        followed && hovered -> palette.accent.copy(alpha = 0.24f)
        followed -> palette.accent.copy(alpha = 0.16f)
        hovered -> Color.White.copy(alpha = 0.12f)
        else -> Color.Transparent
    }
    val pillStroke = when {
        followed -> palette.accent.copy(alpha = 0.72f)
        hovered -> Color.White.copy(alpha = 0.78f)
        else -> Color.White.copy(alpha = 0.34f)
    }
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(pillBg)
            .border(1.dp, pillStroke, CircleShape)
            .hoverable(interaction)
            .reveraPressable(pressedScale = 0.95f, enabled = !busy, liteGpuMode = palette.liteGpuMode, onClick = onToggle)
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

@Composable
private fun ArtistBioSection(
    artistUri: String?,
    bio: String,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    var expanded by remember(artistUri) { mutableStateOf(false) }
    var hasOverflow by remember(artistUri, bio) { mutableStateOf(false) }

    Text(
        text = bio,
        color = palette.textSecondary,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        maxLines = if (expanded) Int.MAX_VALUE else 3,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { layout -> if (!expanded) hasOverflow = layout.hasVisualOverflow },
    )
    if (hasOverflow || expanded) {
        Text(
            text = if (expanded) s.t("now_playing.show_less") else s.t("now_playing.show_more"),
            color = palette.textPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(role = Role.Button) { expanded = !expanded },
        )
    }
}
