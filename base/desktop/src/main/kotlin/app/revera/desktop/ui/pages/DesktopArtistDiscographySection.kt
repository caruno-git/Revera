/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items as lazyRowItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.ui.DesktopDiscographyFilter
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import kotlinx.coroutines.launch

private val MoreLinkShape = RoundedCornerShape(8.dp)
private const val ARTIST_SHELF_PREVIEW_LIMIT = 14

/**
 * Spotify-style Discography section on the Artist page: heading + "More / Show all" button
 * opening the full [DesktopRoute.ArtistDiscography] view, inline category filter pills, and
 * release cards displaying release year/latest status and release type.
 */
@Composable
internal fun ArtistDiscographySection(
    page: DesktopContextPage,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    horizontalStart: androidx.compose.ui.unit.Dp = 26.dp,
    horizontalEnd: androidx.compose.ui.unit.Dp = 32.dp,
) {
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val filters = remember(page.releases, page.popularReleases) {
        availableArtistShelfFilters(page.releases, page.popularReleases)
    }
    var selectedFilter by remember(page.uri) { mutableStateOf(DesktopDiscographyFilter.POPULAR) }
    val activeFilter = if (selectedFilter in filters) selectedFilter else DesktopDiscographyFilter.POPULAR
    val visibleReleases = remember(page.releases, page.popularReleases, activeFilter) {
        selectArtistShelfReleases(page.releases, page.popularReleases, activeFilter).take(ARTIST_SHELF_PREVIEW_LIMIT)
    }
    val latestReleaseUri = remember(page.releases) { findLatestReleaseUri(page.releases) }
    val openFullDiscography: () -> Unit = {
        val targetFilter = if (activeFilter == DesktopDiscographyFilter.POPULAR) {
            DesktopDiscographyFilter.ALL
        } else {
            activeFilter
        }
        navigator.navigate(
            DesktopRoute.ArtistDiscography(
                artistUri = page.uri,
                artistName = page.title,
                initialFilter = targetFilter,
            ),
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = horizontalStart, end = horizontalEnd, top = 26.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DesktopSectionHeader(
            title = strings.t("hero.discography"),
            trailing = {
                DiscographyMoreButton(
                    label = discographyMoreLabel(strings),
                    onClick = openFullDiscography,
                )
            },
        )

        if (filters.isNotEmpty()) {
            val filterScroll = rememberScrollState()
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(filterScroll),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                filters.forEach { filter ->
                    DesktopFilterPill(
                        label = formatDiscographyFilterLabel(filter, strings),
                        selected = activeFilter == filter,
                        onClick = { selectedFilter = filter },
                    )
                }
            }
        }

        DesktopHorizontalShelf(
            title = "",
            showHeader = false,
        ) {
            lazyRowItems(
                items = visibleReleases,
                key = { "discog:${activeFilter.name}:${it.uri}" },
            ) { release ->
                val isLatest = release.uri == latestReleaseUri && activeFilter == DesktopDiscographyFilter.POPULAR
                val displayItem = remember(release, isLatest, strings) {
                    release.copy(subtitle = formatShelfReleaseSubtitle(release, isLatest, strings))
                }
                DesktopMediaCard(
                    item = displayItem,
                    services = services,
                    onClick = { scope.launch { openMediaItem(release, services, navigator) } },
                    onPlay = { scope.launch { playMediaItem(release, services) } },
                    modifier = Modifier.width(180.dp),
                )
            }
        }
    }
}

@Composable
internal fun DiscographyMoreButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val textColor by animateColorAsState(
        targetValue = if (hovered || focused) palette.textPrimary else palette.textSecondary,
        animationSpec = if (palette.liteGpuMode) snap() else tween(140, easing = ReveraEaseOut),
        label = "discographyMoreText",
    )
    val bgColor by animateColorAsState(
        targetValue = if (hovered) palette.surfaceHover else Color.Transparent,
        animationSpec = if (palette.liteGpuMode) snap() else tween(140, easing = ReveraEaseOut),
        label = "discographyMoreBg",
    )
    Box(
        modifier = modifier
            .heightIn(min = 36.dp)
            .semantics { role = Role.Button }
            .onFocusChanged { focused = it.isFocused }
            .clip(MoreLinkShape)
            .background(bgColor)
            .then(if (isKeyboardFocusVisible(focused)) Modifier.border(2.dp, palette.accent, MoreLinkShape) else Modifier)
            .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            textDecoration = if (hovered) TextDecoration.Underline else TextDecoration.None,
            maxLines = 1,
        )
    }
}

@Composable
internal fun ArtistAppearsOnSection(
    page: DesktopContextPage,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
) {
    val strings = LocalReveraStrings.current
    val trailing: (@Composable () -> Unit)? = if (page.appearsOn.size > 4) {
        {
            DiscographyMoreButton(
                label = discographyMoreLabel(strings),
                onClick = {
                    navigator.navigate(
                        DesktopRoute.ArtistDiscography(
                            artistUri = page.uri,
                            artistName = page.title,
                            initialFilter = DesktopDiscographyFilter.APPEARS_ON,
                        ),
                    )
                },
            )
        }
    } else {
        null
    }
    ContextCarouselBlock(
        title = strings.t("hero.appears_on"),
        items = page.appearsOn,
        services = services,
        navigator = navigator,
        trailing = trailing,
    )
}
