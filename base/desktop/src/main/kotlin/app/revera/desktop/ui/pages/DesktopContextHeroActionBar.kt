/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature

private val HeroMenuShape = RoundedCornerShape(10.dp)
private val HeroMenuBorderColor = Color.White.copy(alpha = 0.09f)

@Composable
internal fun ContextHeroActionBar(
    page: DesktopContextPage,
    isLikedCollection: Boolean,
    isUserProfile: Boolean,
    isOwnProfile: Boolean,
    isOwnEditablePlaylist: Boolean,
    canEditCover: Boolean,
    isPlayingContext: Boolean,
    isBufferingContext: Boolean = false,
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
    sortState: DesktopTrackSortState? = null,
    onSortColumn: ((DesktopTrackSortColumn) -> Unit)? = null,
    showAlbumSort: Boolean = false,
    showAddedAtSort: Boolean = false,
    showSourceSort: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    var sortMenuExpanded by remember(page.uri) { mutableStateOf(false) }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val compact = maxWidth < 700.dp
        val hasTextFollowButton = !isLikedCollection && !isOwnProfile && !isOwnEditablePlaylist &&
            (page.kind == MediaKind.ARTIST || isUserProfile)
        val stackTools = maxWidth < if (hasTextFollowButton) 600.dp else 520.dp
        val startPad = if (maxWidth < 680.dp) 20.dp else 28.dp
        val endPad = if (maxWidth < 680.dp) 20.dp else 32.dp
        val actionGap = if (compact) 4.dp else 6.dp
        val filterWidth = if (compact) 168.dp else 210.dp
        val hasFilterTools = (showFilterInput && onFilterQueryChange != null) || (sortState != null && onSortColumn != null)

        val actionsCluster: @Composable () -> Unit = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(actionGap),
            ) {
                if (!isUserProfile || page.tracks.isNotEmpty()) {
                    HeroPlayButton(
                        isPlaying = isPlayingContext,
                        isBuffering = isBufferingContext,
                        tooltip = if (isPlayingContext) strings.t("hero.pause") else strings.t("hero.play"),
                        onClick = onPlay,
                    )
                    Spacer(Modifier.width(if (compact) 4.dp else 6.dp))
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
                Box {
                    HeroActionIconButton(
                        icon = DesktopReveraIcons.More,
                        contentDescription = strings.t("hero.more"),
                        active = overflowExpanded,
                        onClick = { onOverflowExpandedChange(true) },
                        accentWhenActive = false,
                        iconSize = 20.dp,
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
        }

        val toolsCluster: @Composable (Boolean) -> Unit = { fillWidth ->
            Row(
                modifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
            ) {
                if (!compact && !filteredCountLabel.isNullOrBlank()) {
                    Text(
                        text = filteredCountLabel,
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = DesktopTabularNumsFeature),
                        maxLines = 1,
                    )
                }
                if (sortState != null && onSortColumn != null) {
                    val customSorted = sortState.column != DesktopTrackSortColumn.INDEX || !sortState.ascending
                    Box {
                        HeroActionIconButton(
                            icon = Icons.Rounded.SwapVert,
                            contentDescription = strings.t("hero.sort", "Sort"),
                            active = customSorted || sortMenuExpanded,
                            onClick = { sortMenuExpanded = true },
                            isToggle = false,
                            accentWhenActive = customSorted,
                            showActiveDot = customSorted,
                            iconSize = 19.dp,
                        )
                        ContextHeroSortMenu(
                            expanded = sortMenuExpanded,
                            onDismiss = { sortMenuExpanded = false },
                            sortState = sortState,
                            showAlbum = showAlbumSort,
                            showAddedAt = showAddedAtSort,
                            showSource = showSourceSort,
                            onSelectColumn = { col ->
                                sortMenuExpanded = false
                                onSortColumn(col)
                            },
                        )
                    }
                }
                if (showFilterInput && onFilterQueryChange != null) {
                    HeroInlineFilterField(
                        value = filterQuery,
                        onValueChange = onFilterQueryChange,
                        placeholder = strings.t("hero.find_in_list"),
                        modifier = if (fillWidth) Modifier.weight(1f) else Modifier.width(filterWidth),
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = startPad, end = endPad, top = 6.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (stackTools && hasFilterTools) {
                actionsCluster()
                toolsCluster(true)
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    actionsCluster()
                    if (hasFilterTools) {
                        Spacer(Modifier.width(10.dp))
                        toolsCluster(false)
                    }
                }
            }
            if (compact && !filteredCountLabel.isNullOrBlank()) {
                Text(
                    text = filteredCountLabel,
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ContextHeroSortMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    sortState: DesktopTrackSortState,
    showAlbum: Boolean,
    showAddedAt: Boolean,
    showSource: Boolean,
    onSelectColumn: (DesktopTrackSortColumn) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val options = buildList {
        add(DesktopTrackSortColumn.INDEX to strings.t("hero.sort_default", "Default order"))
        add(DesktopTrackSortColumn.TITLE to strings.t("table.title"))
        if (showAlbum) add(DesktopTrackSortColumn.ALBUM to strings.t("table.album"))
        if (showAddedAt) add(DesktopTrackSortColumn.ADDED_AT to strings.t("table.date_added"))
        if (showSource) add(DesktopTrackSortColumn.QUALITY to strings.t("table.quality"))
        add(DesktopTrackSortColumn.DURATION to strings.t("table.duration"))
    }
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceRaised,
        shape = HeroMenuShape,
        border = BorderStroke(0.5.dp, HeroMenuBorderColor),
    ) {
        options.forEach { (column, label) ->
            val selected = sortState.column == column
            val itemColors = MenuDefaults.itemColors(
                textColor = if (selected) palette.accent else palette.textPrimary,
                trailingIconColor = palette.accent,
            )
            DropdownMenuItem(
                text = {
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                },
                trailingIcon = if (selected) ({
                    Icon(
                        imageVector = if (sortState.ascending) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                        contentDescription = if (sortState.ascending) "Sorted ascending" else "Sorted descending",
                        tint = palette.accent,
                        modifier = Modifier.size(16.dp),
                    )
                }) else null,
                colors = itemColors,
                onClick = { onSelectColumn(column) },
            )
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
        border = BorderStroke(0.5.dp, HeroMenuBorderColor),
    ) {
        if (onShare != null) {
            HeroMenuItem(strings.t("hero.copy_link"), DesktopReveraIcons.Share, { onDismiss(); onShare() })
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
