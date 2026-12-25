/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopCategoryItem
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopSearchSnapshot
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.formatDurationMs
import kotlinx.coroutines.launch
import kotlin.math.abs

private val CATEGORY_FALLBACK_COLORS = listOf(
    Color(0xFFE8115B),
    Color(0xFF1E3264),
    Color(0xFF148A08),
    Color(0xFF8D67AB),
    Color(0xFFBC5900),
    Color(0xFF0D73EC),
    Color(0xFF503750),
    Color(0xFF27856A),
)

@Composable
internal fun SearchBrowseLanding(
    recentSearches: List<String>,
    categories: List<DesktopCategoryItem>,
    localTags: List<String>,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onSelectQuery: (String) -> Unit,
    onRemoveRecent: (String) -> Unit,
    onClearRecent: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val listState = rememberLazyListState()
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(end = 14.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (recentSearches.isNotEmpty()) {
                item(key = "sr-recents") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        DesktopSectionHeader(
                            title = "Recent Searches",
                            trailing = { DesktopSecondaryButton("Clear All", onClick = onClearRecent) },
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            recentSearches.forEach { term ->
                                DesktopFilterPill(
                                    label = term,
                                    selected = false,
                                    onClick = { onSelectQuery(term) },
                                    onRemove = { onRemoveRecent(term) },
                                )
                            }
                        }
                    }
                }
            }

            item(key = "sr-quick-nav") {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    QuickBrowseFeatureCard(
                        title = "Live Radio",
                        subtitle = "Stream worldwide stations",
                        icon = Icons.Rounded.Radio,
                        startColor = Color(0xFF1E3A8A),
                        endColor = Color(0xFF2563EB),
                        modifier = Modifier.weight(1f),
                    ) { navigator.navigate(DesktopRoute.LiveRadio) }
                    QuickBrowseFeatureCard(
                        title = "What's New",
                        subtitle = "Fresh drops from artists you follow",
                        icon = Icons.Rounded.NewReleases,
                        startColor = Color(0xFF7C2D12),
                        endColor = Color(0xFFEA580C),
                        modifier = Modifier.weight(1f),
                    ) { navigator.navigate(DesktopRoute.WhatsNew) }
                    QuickBrowseFeatureCard(
                        title = "Local Files",
                        subtitle = "Play lossless folders on disk",
                        icon = Icons.Rounded.Folder,
                        startColor = Color(0xFF064E3B),
                        endColor = Color(0xFF059669),
                        modifier = Modifier.weight(1f),
                    ) { navigator.navigate(DesktopRoute.LocalFiles) }
                }
            }

            if (categories.isNotEmpty()) {
                item(key = "sr-cat-hdr") { DesktopSectionHeader("Browse All") }
                val rows = categories.chunked(4)
                itemsIndexed(items = rows, key = { idx, _ -> "cat-row:$idx" }) { _, rowCats ->
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
                        rowCats.forEach { cat ->
                            BrowseCategoryTile(
                                category = cat,
                                services = services,
                                onClick = { navigator.navigate(DesktopRoute.Category(cat.uri, cat.title)) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(4 - rowCats.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            } else {
                item(key = "sr-offline-tags") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        DesktopSectionHeader("Quick Browse", subtitle = "Tap a tag to search your library and catalog")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            localTags.forEach { tag ->
                                DesktopFilterPill(label = tag, selected = false, onClick = { onSelectQuery(tag) })
                            }
                        }
                    }
                }
            }
        }
        VerticalScrollbar(
            adapter = rememberScrollbarAdapter(listState),
            style = desktopScrollbarStyle(palette),
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
        )
    }
}

@Composable
private fun QuickBrowseFeatureCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    startColor: Color,
    endColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val scale by animateFloatAsState(if (hovered) 1.02f else 1f, tween(140), label = "quickNavScale")
    Row(
        modifier = modifier
            .height(84.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(12.dp))
            .background(Brush.linearGradient(listOf(startColor, endColor)))
            .hoverable(interaction)
            .clickable(onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = Color.White.copy(alpha = 0.82f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun BrowseCategoryTile(
    category: DesktopCategoryItem,
    services: DesktopAppServices,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bgColor = remember(category.colorHex, category.uri) { parseCategoryColor(category.colorHex, category.uri) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val scale by animateFloatAsState(if (hovered) 1.025f else 1f, tween(140), label = "catTileScale")
    Box(
        modifier = modifier
            .height(112.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .hoverable(interaction)
            .clickable(onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand),
    ) {
        if (!category.imageUrl.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 12.dp, y = 10.dp)
                    .size(76.dp)
                    .graphicsLayer { rotationZ = 22f }
                    .shadow(8.dp, RoundedCornerShape(8.dp)),
            ) {
                DesktopArtworkBox(category.imageUrl, null, services, category.title, Modifier.fillMaxSize(), RoundedCornerShape(8.dp))
            }
        }
        Box(
            modifier = Modifier.matchParentSize().background(
                Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.25f), 0.75f to Color.Transparent),
            ),
        )
        Text(
            text = category.title,
            color = Color.White,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.TopStart).padding(14.dp).fillMaxWidth(0.75f),
        )
    }
}

@Composable
internal fun TopResultHeroCard(
    item: DesktopMediaItem,
    services: DesktopAppServices,
    onClick: () -> Unit,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(
        targetValue = if (hovered) palette.surfaceHover else palette.surface,
        animationSpec = tween(160),
        label = "topResultBg",
    )
    val fabProgress by animateFloatAsState(if (hovered) 1f else 0f, tween(170), label = "topResultFab")
    val artShape = if (item.kind == MediaKind.ARTIST) CircleShape else RoundedCornerShape(8.dp)

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        DesktopSectionHeader("Top Result")
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(228.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(bg)
                .hoverable(interaction)
                .clickable(onClick = onClick)
                .pointerHoverIcon(PointerIcon.Hand)
                .padding(20.dp),
        ) {
            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                DesktopArtworkBox(item.imageUrl, null, services, item.title, Modifier.size(92.dp).shadow(8.dp, artShape), artShape)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(item.title, color = palette.textPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DesktopStatusTag(mediaKindLabel(item.kind), palette.textPrimary)
                        item.subtitle?.takeIf { it.isNotBlank() }?.let { sub ->
                            Text(sub, color = palette.textSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            if (fabProgress > 0.02f) {
                Surface(
                    onClick = onPlay,
                    shape = CircleShape,
                    color = palette.accent,
                    shadowElevation = 8.dp,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(48.dp)
                        .graphicsLayer { alpha = fabProgress; translationY = (1f - fabProgress) * 10f }
                        .pointerHoverIcon(PointerIcon.Hand),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.PlayArrow, "Play ${item.title}", tint = Color.Black, modifier = Modifier.size(26.dp))
                    }
                }
            }
        }
    }
}

@Composable
internal fun CompactSearchSongRow(
    track: DesktopAudioTrack,
    services: DesktopAppServices,
    isCurrent: Boolean,
    onPlay: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (hovered) Color.White.copy(alpha = 0.08f) else Color.Transparent)
            .hoverable(interaction)
            .clickable(onClick = onPlay)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DesktopArtworkBox(track.coverUrl, track.localPath, services, track.title, Modifier.size(40.dp), RoundedCornerShape(6.dp))
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(track.title, color = if (isCurrent) palette.accent else palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artist, color = palette.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (track.durationMs > 0L) {
            Text(formatDurationMs(track.durationMs), color = palette.textSecondary, fontSize = 12.sp)
        }
    }
}

@Composable
internal fun SearchMediaCarousel(
    title: String,
    items: List<DesktopMediaItem>,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
) {
    val scope = rememberCoroutineScope()
    DesktopHorizontalShelf(title = title) {
        items(items = items, key = { "$title:${it.uri}" }) { item ->
            DesktopMediaCard(
                item = item,
                services = services,
                onClick = { scope.launch { openMediaItem(item, services, navigator) } },
                onPlay = { scope.launch { playMediaItem(item, services) } },
                modifier = Modifier.width(180.dp),
            )
        }
    }
}

internal fun selectTopResult(snapshot: DesktopSearchSnapshot): DesktopMediaItem? {
    val q = snapshot.query.trim()
    val candidates = buildList {
        snapshot.artists.firstOrNull()?.let { add(it) }
        snapshot.tracks.firstOrNull()?.let { tr ->
            add(DesktopMediaItem(tr.uri, MediaKind.TRACK, tr.title, tr.artist, tr.coverUrl, tr.durationMs, tr.source))
        }
        snapshot.albums.firstOrNull()?.let { add(it) }
        snapshot.playlists.firstOrNull()?.let { add(it) }
    }
    if (candidates.isEmpty()) return null
    return candidates.firstOrNull { it.title.equals(q, ignoreCase = true) }
        ?: candidates.firstOrNull { it.title.startsWith(q, ignoreCase = true) }
        ?: candidates.first()
}

private fun parseCategoryColor(hex: String?, fallbackKey: String): Color {
    val clean = hex?.trim()?.removePrefix("#").orEmpty()
    val parsed = when (clean.length) {
        6 -> clean.toLongOrNull(16)?.let { Color((0xFF000000L or it).toInt()) }
        8 -> clean.toLongOrNull(16)?.let { Color(it.toInt()) }
        else -> null
    }
    return parsed ?: CATEGORY_FALLBACK_COLORS[abs(fallbackKey.hashCode()) % CATEGORY_FALLBACK_COLORS.size]
}
