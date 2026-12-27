/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons

private val HeroMenuShape = RoundedCornerShape(10.dp)

@Composable
internal fun ContextHeroActionBar(
    page: DesktopContextPage,
    isLikedCollection: Boolean,
    isUserProfile: Boolean,
    isOwnProfile: Boolean,
    isOwnEditablePlaylist: Boolean,
    canEditCover: Boolean,
    isPlayingContext: Boolean,
    shuffleActive: Boolean,
    savedState: Boolean,
    isPinned: Boolean,
    refreshing: Boolean,
    isPlaylistPublic: Boolean?,
    isPlaylistPublished: Boolean?,
    localCoverOverride: ImageBitmap?,
    overflowExpanded: Boolean,
    onOverflowExpandedChange: (Boolean) -> Unit,
    onPlay: () -> Unit,
    onToggleShuffle: () -> Unit,
    onToggleFollow: () -> Unit,
    onDownloadAll: () -> Unit,
    onStartRadio: () -> Unit,
    onTogglePin: () -> Unit,
    onRefresh: () -> Unit,
    onShare: (() -> Unit)?,
    onTogglePublic: ((Boolean) -> Unit)?,
    onTogglePublished: ((Boolean) -> Unit)?,
    onInviteCollaborators: (() -> Unit)?,
    onPickCoverDirectly: () -> Unit,
    onRemoveCover: (() -> Unit)?,
    onOpenRenameDialog: () -> Unit,
    onOpenDeleteDialog: () -> Unit,
    filterQuery: String,
    onFilterQueryChange: ((String) -> Unit)?,
    showFilterInput: Boolean,
    filteredCountLabel: String?,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current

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
                    onClick = { onOverflowExpandedChange(true) },
                    accentWhenActive = false,
                    iconSize = 22.dp,
                )
                ContextHeroOverflowMenu(
                    expanded = overflowExpanded,
                    onDismiss = { onOverflowExpandedChange(false) },
                    page = page,
                    isLikedCollection = isLikedCollection,
                    isUserProfile = isUserProfile,
                    isOwnEditablePlaylist = isOwnEditablePlaylist,
                    canEditCover = canEditCover,
                    isPinned = isPinned,
                    refreshing = refreshing,
                    isPlaylistPublic = isPlaylistPublic,
                    isPlaylistPublished = isPlaylistPublished,
                    localCoverOverride = localCoverOverride,
                    onShare = onShare,
                    onStartRadio = onStartRadio,
                    onTogglePin = onTogglePin,
                    onRefresh = onRefresh,
                    onTogglePublic = onTogglePublic,
                    onTogglePublished = onTogglePublished,
                    onInviteCollaborators = onInviteCollaborators,
                    onPickCoverDirectly = onPickCoverDirectly,
                    onRemoveCover = onRemoveCover,
                    onOpenRenameDialog = onOpenRenameDialog,
                    onOpenDeleteDialog = onOpenDeleteDialog,
                )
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

@Composable
private fun ContextHeroOverflowMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    page: DesktopContextPage,
    isLikedCollection: Boolean,
    isUserProfile: Boolean,
    isOwnEditablePlaylist: Boolean,
    canEditCover: Boolean,
    isPinned: Boolean,
    refreshing: Boolean,
    isPlaylistPublic: Boolean?,
    isPlaylistPublished: Boolean?,
    localCoverOverride: ImageBitmap?,
    onShare: (() -> Unit)?,
    onStartRadio: () -> Unit,
    onTogglePin: () -> Unit,
    onRefresh: () -> Unit,
    onTogglePublic: ((Boolean) -> Unit)?,
    onTogglePublished: ((Boolean) -> Unit)?,
    onInviteCollaborators: (() -> Unit)?,
    onPickCoverDirectly: () -> Unit,
    onRemoveCover: (() -> Unit)?,
    onOpenRenameDialog: () -> Unit,
    onOpenDeleteDialog: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceRaised,
        shape = HeroMenuShape,
        border = BorderStroke(1.dp, palette.border),
    ) {
        if (onShare != null) {
            HeroMenuItem(strings.t("hero.copy_link"), Icons.Rounded.Share, { onDismiss(); onShare() })
        }
        val canStartRadio = !isLikedCollection &&
            (page.kind == MediaKind.ARTIST || page.kind == MediaKind.ALBUM || page.kind == MediaKind.PLAYLIST || page.kind == MediaKind.TRACK)
        if (canStartRadio) {
            HeroMenuItem(strings.t("hero.start_radio"), DesktopReveraIcons.Radio, { onDismiss(); onStartRadio() })
        }
        if (page.kind == MediaKind.PLAYLIST && !isLikedCollection) {
            HeroMenuItem(if (isPinned) strings.t("hero.unpin") else strings.t("hero.pin"), DesktopReveraIcons.Pin, { onDismiss(); onTogglePin() })
        }
        HeroMenuItem(strings.t("hero.refresh"), DesktopReveraIcons.Refresh, { onDismiss(); onRefresh() }, enabled = !refreshing)
        if (page.editable && !isUserProfile) {
            HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 4.dp))
            if (isOwnEditablePlaylist && onTogglePublic != null && isPlaylistPublic != null) {
                val nextPublic = !isPlaylistPublic
                HeroMenuItem(
                    label = if (nextPublic) strings.t("hero.make_public") else strings.t("hero.make_private"),
                    icon = if (nextPublic) Icons.Rounded.LockOpen else Icons.Rounded.Lock,
                    onClick = { onDismiss(); onTogglePublic(nextPublic) },
                )
            }
            if (isOwnEditablePlaylist && onTogglePublished != null && isPlaylistPublished != null && isPlaylistPublic != false) {
                val nextPublished = !isPlaylistPublished
                HeroMenuItem(
                    label = if (nextPublished) strings.t("hero.add_to_profile") else strings.t("hero.remove_from_profile"),
                    icon = if (nextPublished) Icons.Rounded.Public else Icons.Rounded.VisibilityOff,
                    onClick = { onDismiss(); onTogglePublished(nextPublished) },
                )
            }
            if (isOwnEditablePlaylist && onInviteCollaborators != null) {
                HeroMenuItem(strings.t("hero.invite_collaborators"), Icons.Rounded.PersonAdd, { onDismiss(); onInviteCollaborators() })
            }
            if (canEditCover) {
                HeroMenuItem(strings.t("hero.change_cover"), Icons.Rounded.PhotoCamera, { onDismiss(); onPickCoverDirectly() })
                if ((!page.imageUrl.isNullOrBlank() || localCoverOverride != null) && onRemoveCover != null) {
                    HeroMenuItem(strings.t("hero.remove_cover"), Icons.Rounded.DeleteOutline, { onDismiss(); onRemoveCover() })
                }
            }
            HeroMenuItem(strings.t("hero.edit_details"), Icons.Rounded.Edit, { onDismiss(); onOpenRenameDialog() })
            HeroMenuItem(strings.t("hero.delete"), Icons.Rounded.DeleteOutline, { onDismiss(); onOpenDeleteDialog() }, destructive = true)
        }
    }
}
