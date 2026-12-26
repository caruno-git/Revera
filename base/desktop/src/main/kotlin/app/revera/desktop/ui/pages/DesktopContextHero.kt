/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.myspoti.api.PlaylistAccess
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.rememberDesktopArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val HeroMenuShape = RoundedCornerShape(10.dp)
private val HeroCoverShape = RoundedCornerShape(10.dp)
private val ISO_DATE_PATTERN = Regex("""\d{4}-\d{2}-\d{2}(?:T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:?\d{2})?)?""")

internal fun ReveraStrings.kindLabel(kind: MediaKind): String = when (kind) {
    MediaKind.TRACK -> t("kind.track")
    MediaKind.ALBUM -> t("kind.album")
    MediaKind.ARTIST -> t("kind.artist")
    MediaKind.PLAYLIST -> t("kind.playlist")
    MediaKind.COLLECTION -> t("kind.collection")
    MediaKind.SHOW -> t("kind.show")
    MediaKind.EPISODE -> t("kind.episode")
    MediaKind.AUDIOBOOK -> t("kind.audiobook")
    MediaKind.USER -> t("kind.user")
    else -> mediaKindLabel(kind)
}

private fun ReveraStrings.sanitizeReleaseDates(raw: String): String =
    ISO_DATE_PATTERN.replace(raw) { match -> formatReleaseDate(match.value) ?: match.value }

@Composable
internal fun DesktopContextHero(
    page: DesktopContextPage,
    services: DesktopAppServices,
    isPlayingContext: Boolean,
    shuffleActive: Boolean,
    savedState: Boolean,
    isPinned: Boolean,
    refreshing: Boolean,
    descriptionExpanded: Boolean,
    onToggleDescription: () -> Unit,
    onPlay: () -> Unit,
    onToggleShuffle: () -> Unit,
    onToggleFollow: () -> Unit,
    onDownloadAll: () -> Unit,
    onStartRadio: () -> Unit,
    onTogglePin: () -> Unit,
    onRenamePlaylist: (String) -> Unit,
    onDeletePlaylist: () -> Unit,
    onRefresh: () -> Unit,
    onOpenArtist: ((uri: String?, name: String) -> Unit)? = null,
    isPlaylistPublic: Boolean? = null,
    isPlaylistPublished: Boolean? = null,
    onShare: (() -> Unit)? = null,
    onTogglePublic: ((Boolean) -> Unit)? = null,
    onTogglePublished: ((Boolean) -> Unit)? = null,
    onInviteCollaborators: (() -> Unit)? = null,
    localCoverOverride: ImageBitmap? = null,
    onSetPlaylistCover: ((ByteArray?, ImageBitmap?) -> Unit)? = null,
    onUpdatePlaylistDetails: ((name: String, description: String, coverEdit: PlaylistCoverEdit) -> Unit)? = null,
    filterQuery: String = "",
    onFilterQueryChange: ((String) -> Unit)? = null,
    showFilterInput: Boolean = false,
    filteredCountLabel: String? = null,
    topInset: Dp = 0.dp,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val isLikedCollection = page.uri == LIKED_SONGS_URI || page.kind == MediaKind.COLLECTION
    val isOwnEditablePlaylist = page.editable && page.kind == MediaKind.PLAYLIST && !isLikedCollection
    val canEditCover = isOwnEditablePlaylist && onSetPlaylistCover != null
    val pickCoverDirectly: () -> Unit = {
        scope.launch {
            try {
                val picked = pickAndEncodePlaylistCover(services, strings.t("hero.change_cover"))
                if (picked != null) onSetPlaylistCover?.invoke(picked.first, picked.second)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Ignore canceled or unreadable image files.
            }
        }
    }
    val bitmap = localCoverOverride ?: if (isLikedCollection) {
        null
    } else {
        rememberDesktopArtwork(page.imageUrl ?: page.headerImageUrl, page.tracks.firstOrNull()?.localPath, services)
    }
    val dominant = remember(page.uri, bitmap, isLikedCollection, palette.surfaceRaised) {
        if (isLikedCollection) LIKED_SONGS_ACCENT else DesktopArtworkLoader.extractAccentColor(page.uri, bitmap) ?: palette.surfaceRaised
    }
    val heroTint by animateColorAsState(
        targetValue = DesktopArtworkLoader.headerTint(dominant, darkenAmount = 0.34f),
        animationSpec = if (palette.liteGpuMode) snap() else tween(durationMillis = 800),
        label = "contextHeroTint",
    )
    val totalDurationMs = remember(page.tracks) { page.tracks.sumOf { it.durationMs.coerceAtLeast(0L) } }
    val isUserProfile = page.kind == MediaKind.USER
    val isOwnProfile = isUserProfile && page.editable
    val artworkShape = if (page.kind == MediaKind.ARTIST || isUserProfile) CircleShape else HeroCoverShape
    var showRenameDialog by remember(page.uri) { mutableStateOf(false) }
    var showDeleteDialog by remember(page.uri) { mutableStateOf(false) }
    var overflowExpanded by remember(page.uri) { mutableStateOf(false) }

    val trackCountLabel = page.tracks.size.takeIf { it > 0 }?.let { count ->
        if (count == 1) strings.t("hero.track_one") else strings.tf("hero.track_many", count)
    }
    val supportsCreatorRow = !isLikedCollection &&
        (page.kind == MediaKind.ALBUM || page.kind == MediaKind.TRACK || page.kind == MediaKind.PLAYLIST)
    val creatorName = if (supportsCreatorRow) {
        page.primaryArtistName?.trim()?.takeIf { it.isNotEmpty() } ?: page.subtitle?.trim()?.takeIf { it.isNotEmpty() }
    } else null
    val displayTitle = if (isLikedCollection) strings.t("nav.liked_songs") else page.title.ifBlank { strings.t("hero.untitled") }
    val titleFontSize = when {
        displayTitle.length <= 14 -> 52.sp
        displayTitle.length <= 28 -> 42.sp
        else -> 34.sp
    }
    val titleLineHeight = when {
        displayTitle.length <= 14 -> 56.sp
        displayTitle.length <= 28 -> 46.sp
        else -> 40.sp
    }
    val titleLetterSpacing = when {
        displayTitle.length <= 14 -> (-1.6).sp
        displayTitle.length <= 28 -> (-1.1).sp
        else -> (-0.7).sp
    }
    val headerGradient = Brush.verticalGradient(
        0.00f to heroTint.copy(alpha = if (palette.isAmoled) 0.56f else if (palette.isImmersive) 0.68f else 0.80f),
        0.65f to heroTint.copy(alpha = if (palette.isAmoled) 0.20f else 0.30f),
        1.00f to Color.Transparent,
    )

    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(headerGradient)
                .padding(start = 28.dp, end = 32.dp, top = 28.dp + topInset, bottom = 22.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                val artMod = Modifier
                    .size(216.dp)
                    .shadow(
                        elevation = if (palette.liteGpuMode || palette.isAmoled) 0.dp else 24.dp,
                        shape = artworkShape,
                        clip = false,
                        ambientColor = Color.Black.copy(alpha = 0.65f),
                        spotColor = Color.Black.copy(alpha = 0.80f),
                    )
                if (isLikedCollection) {
                    DesktopLikedSongsCover(size = 216.dp, shape = artworkShape, modifier = artMod)
                } else {
                    DesktopHeroEditableCover(
                        imageUrl = page.imageUrl ?: page.headerImageUrl,
                        localPath = page.tracks.firstOrNull()?.localPath,
                        localCoverOverride = localCoverOverride,
                        services = services,
                        title = displayTitle,
                        shape = artworkShape,
                        kind = page.kind,
                        canEditCover = canEditCover,
                        onPickCover = pickCoverDirectly,
                        modifier = artMod,
                    )
                }
                Spacer(Modifier.width(26.dp))
                Column(modifier = Modifier.weight(1f).padding(bottom = 4.dp)) {
                    val eyebrowLabel = when {
                        page.kind == MediaKind.PLAYLIST && !isLikedCollection && page.playlistAccess == PlaylistAccess.COLLABORATIVE ->
                            strings.t("hero.playlist_collaborative")
                        page.kind == MediaKind.PLAYLIST && !isLikedCollection && isPlaylistPublic == false ->
                            strings.t("hero.playlist_private")
                        page.kind == MediaKind.PLAYLIST && !isLikedCollection && isPlaylistPublic == true ->
                            strings.t("hero.playlist_public")
                        else -> strings.kindLabel(page.kind)
                    }
                    Text(
                        text = eyebrowLabel.uppercase(strings.locale),
                        color = palette.textPrimary.copy(alpha = 0.74f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = displayTitle,
                        color = palette.textPrimary,
                        fontSize = titleFontSize,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = titleLetterSpacing,
                        lineHeight = titleLineHeight,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val desc = resolveHeroDescription(page, isLikedCollection, strings)
                    if (desc.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = desc,
                            color = palette.textSecondary,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            maxLines = if (descriptionExpanded) 10 else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (desc.length > 140) {
                            Text(
                                text = if (descriptionExpanded) strings.t("hero.show_less") else strings.t("hero.show_more"),
                                color = palette.accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .padding(top = 3.dp)
                                    .clickable(onClick = onToggleDescription)
                                    .pointerHoverIcon(PointerIcon.Hand),
                            )
                        }
                    }
                    if (creatorName != null) {
                        val trailingMeta = buildList {
                            page.followersCount?.takeIf { it > 0L }?.let { add(strings.tf("now_playing.followers", strings.formatGroupedNumber(it))) }
                            trackCountLabel?.let { add(it) }
                            if (totalDurationMs > 0L) add(formatDurationMs(totalDurationMs))
                        }
                        Spacer(Modifier.height(12.dp))
                        HeroCreatorRow(
                            avatarUrl = page.primaryArtistAvatarUrl,
                            creatorName = creatorName,
                            trailingMeta = trailingMeta,
                            services = services,
                            onClickCreator = if (onOpenArtist != null) ({ onOpenArtist(page.primaryArtistUri, creatorName) }) else null,
                        )
                    } else {
                        val metaParts = buildList {
                            if (!isLikedCollection) {
                                val hasListeners = (page.monthlyListeners ?: 0L) > 0L
                                page.subtitle?.trim()?.takeIf { it.isNotEmpty() && (!hasListeners || !it.contains("monthly", ignoreCase = true)) }?.let { add(it) }
                                page.monthlyListeners?.takeIf { it > 0L }?.let { add(strings.tf("now_playing.monthly_listeners", strings.formatGroupedNumber(it))) }
                                page.followersCount?.takeIf { it > 0L }?.let { add(strings.tf("now_playing.followers", strings.formatGroupedNumber(it))) }
                            }
                            trackCountLabel?.let { add(it) }
                            if (totalDurationMs > 0L) add(formatDurationMs(totalDurationMs))
                        }
                        if (metaParts.isNotEmpty()) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = metaParts.joinToString(" · "),
                                color = palette.textSecondary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        // Unified Action Bar with inline search field on the right.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 28.dp, end = 32.dp, top = 8.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (!isUserProfile || page.tracks.isNotEmpty()) {
                    HeroPlayButton(
                        isPlaying = isPlayingContext,
                        tooltip = if (isPlayingContext) strings.t("hero.pause") else strings.t("hero.play"),
                        onClick = onPlay,
                    )
                    Spacer(Modifier.width(4.dp))
                    HeroActionIconButton(
                        icon = DesktopReveraIcons.Shuffle,
                        contentDescription = strings.t("hero.shuffle"),
                        active = shuffleActive,
                        onClick = onToggleShuffle,
                        isToggle = true,
                        showActiveDot = true,
                    )
                }
                if (!isLikedCollection && !isOwnProfile && !isOwnEditablePlaylist) {
                    if (page.kind == MediaKind.ARTIST || isUserProfile) {
                        HeroFollowButton(
                            label = if (savedState) strings.t("hero.following") else strings.t("hero.follow"),
                            saved = savedState,
                            onClick = onToggleFollow,
                        )
                    } else {
                        val saveLabel = if (savedState) strings.t("hero.saved") else strings.t("hero.save")
                        HeroActionIconButton(
                            icon = if (savedState) DesktopReveraIcons.FavoriteFilled else DesktopReveraIcons.Favorite,
                            contentDescription = saveLabel,
                            active = savedState,
                            onClick = onToggleFollow,
                            isToggle = true,
                        )
                    }
                }
                if (page.tracks.isNotEmpty() && !isUserProfile) {
                    HeroActionIconButton(
                        icon = DesktopReveraIcons.Downloads,
                        contentDescription = strings.t("hero.download_all"),
                        active = false,
                        onClick = onDownloadAll,
                    )
                }
                if (onShare != null) {
                    HeroActionIconButton(
                        icon = Icons.Rounded.Share,
                        contentDescription = strings.t("hero.share"),
                        active = false,
                        onClick = onShare,
                        iconSize = 19.dp,
                    )
                }
                if (isOwnEditablePlaylist && onTogglePublic != null && isPlaylistPublic != null) {
                    val isPrivate = !isPlaylistPublic
                    HeroActionIconButton(
                        icon = if (isPrivate) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                        contentDescription = if (isPrivate) strings.t("hero.make_public") else strings.t("hero.make_private"),
                        active = isPrivate,
                        onClick = { onTogglePublic(!isPlaylistPublic) },
                        isToggle = true,
                        iconSize = 19.dp,
                    )
                }
                Box {
                    HeroActionIconButton(
                        icon = DesktopReveraIcons.More,
                        contentDescription = strings.t("hero.more"),
                        active = overflowExpanded,
                        onClick = { overflowExpanded = true },
                        accentWhenActive = false,
                        iconSize = 22.dp,
                    )
                    DropdownMenu(
                        expanded = overflowExpanded,
                        onDismissRequest = { overflowExpanded = false },
                        containerColor = palette.surfaceRaised,
                        shape = HeroMenuShape,
                        border = BorderStroke(1.dp, palette.border),
                    ) {
                        if (onShare != null) {
                            HeroMenuItem(strings.t("hero.copy_link"), Icons.Rounded.Share, { overflowExpanded = false; onShare() })
                        }
                        val canStartRadio = !isLikedCollection &&
                            (page.kind == MediaKind.ARTIST || page.kind == MediaKind.ALBUM || page.kind == MediaKind.PLAYLIST || page.kind == MediaKind.TRACK)
                        if (canStartRadio) {
                            HeroMenuItem(strings.t("hero.start_radio"), DesktopReveraIcons.Radio, { overflowExpanded = false; onStartRadio() })
                        }
                        if (page.kind == MediaKind.PLAYLIST && !isLikedCollection) {
                            HeroMenuItem(if (isPinned) strings.t("hero.unpin") else strings.t("hero.pin"), DesktopReveraIcons.Pin, { overflowExpanded = false; onTogglePin() })
                        }
                        HeroMenuItem(strings.t("hero.refresh"), DesktopReveraIcons.Refresh, { overflowExpanded = false; onRefresh() }, enabled = !refreshing)
                        if (page.editable && !isUserProfile) {
                            HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 4.dp))
                            if (isOwnEditablePlaylist && onTogglePublic != null && isPlaylistPublic != null) {
                                val nextPublic = !isPlaylistPublic
                                HeroMenuItem(
                                    label = if (nextPublic) strings.t("hero.make_public") else strings.t("hero.make_private"),
                                    icon = if (nextPublic) Icons.Rounded.LockOpen else Icons.Rounded.Lock,
                                    onClick = { overflowExpanded = false; onTogglePublic(nextPublic) },
                                )
                            }
                            if (isOwnEditablePlaylist && onTogglePublished != null && isPlaylistPublished != null && isPlaylistPublic != false) {
                                val nextPublished = !isPlaylistPublished
                                HeroMenuItem(
                                    label = if (nextPublished) strings.t("hero.add_to_profile") else strings.t("hero.remove_from_profile"),
                                    icon = if (nextPublished) Icons.Rounded.Public else Icons.Rounded.VisibilityOff,
                                    onClick = { overflowExpanded = false; onTogglePublished(nextPublished) },
                                )
                            }
                            if (isOwnEditablePlaylist && onInviteCollaborators != null) {
                                HeroMenuItem(strings.t("hero.invite_collaborators"), Icons.Rounded.PersonAdd, { overflowExpanded = false; onInviteCollaborators() })
                            }
                            if (canEditCover) {
                                HeroMenuItem(strings.t("hero.change_cover"), Icons.Rounded.PhotoCamera, { overflowExpanded = false; pickCoverDirectly() })
                                if (!page.imageUrl.isNullOrBlank() || localCoverOverride != null) {
                                    HeroMenuItem(strings.t("hero.remove_cover"), Icons.Rounded.DeleteOutline, { overflowExpanded = false; onSetPlaylistCover(null, null) })
                                }
                            }
                            HeroMenuItem(strings.t("hero.edit_details"), Icons.Rounded.Edit, { overflowExpanded = false; showRenameDialog = true })
                            HeroMenuItem(strings.t("hero.delete"), Icons.Rounded.DeleteOutline, { overflowExpanded = false; showDeleteDialog = true }, destructive = true)
                        }
                    }
                }
            }

            if (showFilterInput && onFilterQueryChange != null) {
                Spacer(Modifier.width(12.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (!filteredCountLabel.isNullOrBlank()) {
                        Text(
                            text = filteredCountLabel,
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                    HeroInlineFilterField(
                        value = filterQuery,
                        onValueChange = onFilterQueryChange,
                        placeholder = strings.t("hero.find_in_list"),
                        modifier = Modifier.width(216.dp),
                    )
                }
            }
        }
    }

    if (showRenameDialog) {
        EditPlaylistDetailsDialog(
            initialName = page.title,
            initialDescription = page.description.orEmpty(),
            initialImageUrl = page.imageUrl,
            services = services,
            canEditCover = canEditCover,
            onDismiss = { showRenameDialog = false },
            onConfirm = { nextName, nextDesc, coverEdit ->
                showRenameDialog = false
                if (onUpdatePlaylistDetails != null) {
                    onUpdatePlaylistDetails(nextName, nextDesc, coverEdit)
                } else {
                    onRenamePlaylist(nextName)
                }
            },
        )
    }
    if (showDeleteDialog) {
        DeletePlaylistDialog(page.title, onDismiss = { showDeleteDialog = false }, onConfirm = { showDeleteDialog = false; onDeletePlaylist() })
    }
}

private fun resolveHeroDescription(page: DesktopContextPage, isLikedCollection: Boolean, strings: ReveraStrings): String = when {
    page.kind == MediaKind.ARTIST || isLikedCollection -> ""
    page.kind == MediaKind.ALBUM -> {
        val formattedDate = strings.formatReleaseDate(page.releaseDate)
        val cleanLabel = page.label?.trim()?.takeIf { it.isNotEmpty() }
        listOfNotNull(formattedDate, cleanLabel).joinToString(" · ").ifBlank {
            page.description?.trim()?.takeIf { it.isNotEmpty() }?.let { strings.sanitizeReleaseDates(it) }.orEmpty()
        }
    }
    else -> page.description?.trim()?.takeIf { it.isNotEmpty() }?.let { strings.sanitizeReleaseDates(it) }.orEmpty()
}
