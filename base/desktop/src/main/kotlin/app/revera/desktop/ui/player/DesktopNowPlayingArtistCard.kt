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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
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
import androidx.compose.ui.focus.onFocusChanged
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
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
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
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val FollowButtonShape = RoundedCornerShape(6.dp)
private val BioToggleFocusShape = RoundedCornerShape(4.dp)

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
    val isLight = nowPlayingIsLightSurface(palette)
    val photoUrl = artistPage?.headerImageUrl?.takeIf { it.isNotBlank() } ?: artistPage?.imageUrl?.takeIf { it.isNotBlank() }
    val photoBitmap = rememberDesktopArtwork(photoUrl, null, services)
    var followed by remember(artistUri, artistPage?.saved) { mutableStateOf(artistPage?.saved == true) }
    var followBusy by remember(artistUri) { mutableStateOf(false) }

    Surface(
        color = cardFill,
        shape = NowPlayingCardShape,
        border = if (palette.isAmoled || palette.isImmersive) BorderStroke(0.5.dp, cardBorder) else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            ArtistBannerHeader(
                artistName = artistName,
                photoBitmap = photoBitmap,
                cardFill = cardFill,
                onOpenArtist = onOpenArtist,
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = if (photoBitmap != null) 4.dp else 10.dp, bottom = 16.dp),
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
                            fontSize = 16.sp,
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
                                style = TextStyle(
                                    fontSize = 12.5.sp,
                                    fontFeatureSettings = DesktopTabularNumsFeature,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (artistUri != null) {
                        ArtistFollowButton(
                            followed = followed,
                            busy = followBusy,
                            isLight = isLight,
                            onToggle = {
                                val wasFollowed = followed
                                val failMsg = if (s.isRussian) {
                                    "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0438\u0437\u043C\u0435\u043D\u0438\u0442\u044C \u043F\u043E\u0434\u043F\u0438\u0441\u043A\u0443 \u043D\u0430 $artistName"
                                } else {
                                    "Could not update subscription for $artistName"
                                }
                                scope.launch {
                                    followBusy = true
                                    try {
                                        val nextSaved = services.library.toggleFollowContext(artistUri, MediaKind.ARTIST)
                                        if (nextSaved == wasFollowed) {
                                            navigator.showStatus(failMsg)
                                            return@launch
                                        }
                                        followed = nextSaved
                                        artistPage?.let { onUpdatedPage(it.copy(saved = nextSaved)) }
                                        val statusText = if (nextSaved) {
                                            if (s.isRussian) {
                                                "\u0412\u044B \u043F\u043E\u0434\u043F\u0438\u0441\u0430\u043B\u0438\u0441\u044C \u043D\u0430 $artistName"
                                            } else {
                                                "Following $artistName"
                                            }
                                        } else {
                                            if (s.isRussian) {
                                                "\u0412\u044B \u043E\u0442\u043F\u0438\u0441\u0430\u043B\u0438\u0441\u044C \u043E\u0442 $artistName"
                                            } else {
                                                "Unfollowed $artistName"
                                            }
                                        }
                                        navigator.showStatus(statusText)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        services.logger.warn("NowPlayingArtistCard", "Could not toggle follow: ${e.message}")
                                        navigator.showStatus(failMsg)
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
    cardFill: Color,
    onOpenArtist: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    if (photoBitmap != null) {
        var bannerFocused by remember { mutableStateOf(false) }
        val showBannerFocus = isKeyboardFocusVisible(bannerFocused)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(188.dp)
                .then(if (showBannerFocus) Modifier.border(2.dp, palette.accent, NowPlayingCardShape) else Modifier)
                .onFocusChanged { bannerFocused = it.isFocused }
                .clickable(role = Role.Button, onClick = onOpenArtist)
                .pointerHoverIcon(PointerIcon.Hand),
        ) {
            val imageModifier = if (palette.liteGpuMode) {
                Modifier.fillMaxSize()
            } else {
                // Dissolve banner photo into the card surface without a hard seam.
                Modifier
                    .fillMaxSize()
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            brush = Brush.verticalGradient(
                                0.00f to Color.Black,
                                0.54f to Color.Black,
                                0.82f to Color.Black.copy(alpha = 0.34f),
                                1.00f to Color.Transparent,
                            ),
                            blendMode = BlendMode.DstIn,
                        )
                    }
            }
            Image(
                bitmap = photoBitmap,
                contentDescription = artistName,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.Medium,
                modifier = imageModifier,
            )
            val scrimBrush = if (palette.liteGpuMode) {
                Brush.verticalGradient(
                    0.00f to Color.Black.copy(alpha = 0.64f),
                    0.36f to Color.Transparent,
                    0.68f to Color.Transparent,
                    1.00f to cardFill,
                )
            } else {
                Brush.verticalGradient(
                    0.00f to Color.Black.copy(alpha = 0.64f),
                    0.38f to Color.Transparent,
                )
            }
            Box(modifier = Modifier.fillMaxSize().background(scrimBrush))
            Text(
                text = s.t("now_playing.about_artist"),
                color = Color.White,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.align(Alignment.TopStart).padding(horizontal = 16.dp, vertical = 14.dp),
            )
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(DesktopReveraIcons.Artists, null, tint = palette.textSecondary, modifier = Modifier.size(16.dp))
            Text(
                text = s.t("now_playing.about_artist"),
                color = palette.textSecondary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun ArtistFollowButton(
    followed: Boolean,
    busy: Boolean,
    isLight: Boolean,
    onToggle: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    val buttonBg = when {
        isLight && followed && hovered -> Color.Black.copy(alpha = 0.14f)
        isLight && followed -> Color.Black.copy(alpha = 0.10f)
        isLight && hovered -> Color.Black.copy(alpha = 0.09f)
        isLight -> Color.Black.copy(alpha = 0.05f)
        followed && hovered -> Color.White.copy(alpha = 0.18f)
        followed -> Color.White.copy(alpha = 0.12f)
        hovered -> Color.White.copy(alpha = 0.12f)
        else -> Color.White.copy(alpha = 0.07f)
    }
    Row(
        modifier = Modifier
            .clip(FollowButtonShape)
            .background(buttonBg)
            .then(if (showFocus) Modifier.border(2.dp, palette.accent, FollowButtonShape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .reveraPressable(pressedScale = 0.96f, enabled = !busy, liteGpuMode = palette.liteGpuMode, onClick = onToggle)
            .pointerHoverIcon(if (busy) PointerIcon.Default else PointerIcon.Hand)
            .semantics { role = Role.Button }
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (followed) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(13.dp),
            )
        }
        Text(
            text = if (followed) s.t("now_playing.following") else s.t("now_playing.follow"),
            color = palette.textPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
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
    var toggleFocused by remember { mutableStateOf(false) }
    val showToggleFocus = isKeyboardFocusVisible(toggleFocused)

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
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .then(if (showToggleFocus) Modifier.border(2.dp, palette.accent, BioToggleFocusShape).padding(horizontal = 3.dp, vertical = 1.dp) else Modifier)
                .onFocusChanged { toggleFocused = it.isFocused }
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(role = Role.Button) { expanded = !expanded },
        )
    }
}
