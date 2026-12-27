/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.NewReleases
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
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.formatDurationMs
import app.revera.desktop.ui.look.DesktopLiveRadioCover
import app.revera.desktop.ui.look.DesktopLocalFilesCover
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraHoverLift
import app.revera.desktop.ui.look.reveraPressable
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
    recentSearchItems: List<DesktopMediaItem>,
    categories: List<DesktopCategoryItem>,
    localTags: List<String>,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    onSelectQuery: (String) -> Unit,
    onRemoveRecent: (String) -> Unit,
    onClearRecent: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(end = 14.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (recentSearchItems.isNotEmpty() || recentSearches.isNotEmpty()) {
                item(key = "sr-recents") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        DesktopSectionHeader(
                            title = strings.t("search.recent"),
                            trailing = { DesktopSecondaryButton(strings.t("search.clear_recent"), onClick = onClearRecent) },
                        )
                        if (recentSearchItems.isNotEmpty()) {
                            DesktopHorizontalShelf(title = "") {
                                items(items = recentSearchItems, key = { "recent-item:${it.uri}" }) { item ->
                                    DesktopMediaCard(
                                        item = item,
                                        services = services,
                                        onClick = { scope.launch { openMediaItem(item, services, navigator) } },
                                        onPlay = { scope.launch { playMediaItem(item, services) } },
                                        modifier = Modifier.width(172.dp),
                                    )
                                }
                            }
                        }
                        if (recentSearches.isNotEmpty()) {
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
            }

            item(key = "sr-quick-nav") {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    QuickBrowseFeatureCard(
                        title = "Live Radio",
                        subtitle = "Stream worldwide stations",
                        startColor = Color(0xFF1E3A8A),
                        endColor = Color(0xFF2563EB),
                        leadingCover = { DesktopLiveRadioCover(size = 52.dp, shape = RoundedCornerShape(6.dp)) },
                        modifier = Modifier.weight(1f),
                        onClick = { navigator.navigate(DesktopRoute.LiveRadio) },
                    )
                    QuickBrowseFeatureCard(
                        title = "What's New",
                        subtitle = "Fresh drops from artists you follow",
                        startColor = Color(0xFF7C2D12),
                        endColor = Color(0xFFEA580C),
                        leadingCover = {
                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color.White.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.NewReleases, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
                            }
                        },
                        modifier = Modifier.weight(1f),
                        onClick = { navigator.navigate(DesktopRoute.WhatsNew) },
                    )
                    QuickBrowseFeatureCard(
                        title = "Local Files",
                        subtitle = "Play lossless folders on disk",
                        startColor = Color(0xFF064E3B),
                        endColor = Color(0xFF059669),
                        leadingCover = { DesktopLocalFilesCover(size = 52.dp, shape = RoundedCornerShape(6.dp)) },
                        modifier = Modifier.weight(1f),
                        onClick = { navigator.navigate(DesktopRoute.LocalFiles) },
                    )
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
    startColor: Color,
    endColor: Color,
    leadingCover: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(6.dp)
    val surfaceMod = Modifier.clip(shape).background(Brush.linearGradient(listOf(startColor, endColor)))
    Row(
        modifier = modifier
            .height(84.dp)
            .reveraHoverLift(hovered = hovered, hoverScale = 1.022f, liteGpuMode = palette.liteGpuMode)
            .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .then(surfaceMod)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        leadingCover()
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = Color.White.copy(alpha = 0.84f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    val palette = LocalReveraPalette.current
    val bgColor = remember(category.colorHex, category.uri) { parseCategoryColor(category.colorHex, category.uri) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        modifier = modifier
            .height(112.dp)
            .reveraHoverLift(hovered = hovered, hoverScale = 1.025f, liteGpuMode = palette.liteGpuMode)
            .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .clip(RoundedCornerShape(6.dp))
            .background(bgColor)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand),
    ) {
        if (!category.imageUrl.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 12.dp, y = 10.dp)
                    .size(76.dp)
                    .graphicsLayer { rotationZ = 22f }
                    .shadow(8.dp, RoundedCornerShape(4.dp)),
            ) {
                DesktopArtworkBox(category.imageUrl, null, services, category.title, Modifier.fillMaxSize(), RoundedCornerShape(4.dp))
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
    val fabProgress by animateFloatAsState(
        targetValue = if (hovered) 1f else 0f,
        animationSpec = if (palette.liteGpuMode) snap() else spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "topResultFab",
    )
    val artShape = if (item.kind == MediaKind.ARTIST) CircleShape else RoundedCornerShape(4.dp)
    val cardShape = RoundedCornerShape(6.dp)
    val surfaceMod = Modifier.clip(cardShape).background(bg)

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        DesktopSectionHeader("Top Result")
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(228.dp)
                .reveraHoverLift(hovered = hovered, hoverScale = 1.015f, liteGpuMode = palette.liteGpuMode)
                .reveraPressable(pressedScale = 0.98f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
                .then(surfaceMod)
                .hoverable(interaction)
                .pointerHoverIcon(PointerIcon.Hand)
                .padding(20.dp),
        ) {
            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                DesktopArtworkBox(item.imageUrl, null, services, item.title, Modifier.size(92.dp).shadow(8.dp, artShape), artShape, item.kind)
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
                    shape = CircleShape,
                    color = palette.accent,
                    shadowElevation = 8.dp,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(48.dp)
                        .graphicsLayer {
                            alpha = fabProgress.coerceIn(0f, 1f)
                            translationY = (1f - fabProgress) * 14f
                            val s = 0.84f + 0.16f * fabProgress
                            scaleX = s
                            scaleY = s
                        }
                        .reveraPressable(pressedScale = 0.92f, liteGpuMode = palette.liteGpuMode, onClick = onPlay)
                        .pointerHoverIcon(PointerIcon.Hand),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(DesktopReveraIcons.Play, "Play ${item.title}", tint = palette.onAccent, modifier = Modifier.size(24.dp))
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
            .reveraPressable(pressedScale = 0.985f, liteGpuMode = palette.liteGpuMode, onClick = onPlay)
            .clip(RoundedCornerShape(4.dp))
            .background(if (hovered) Color.White.copy(alpha = 0.08f) else Color.Transparent)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DesktopArtworkBox(track.coverUrl, track.localPath, services, track.title, Modifier.size(40.dp), RoundedCornerShape(4.dp), MediaKind.TRACK)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(track.title, color = if (isCurrent) palette.accent else palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artist, color = palette.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (hovered) {
            Icon(
                imageVector = DesktopReveraIcons.Play,
                contentDescription = "Play ${track.title}",
                tint = if (isCurrent) palette.accent else palette.textPrimary,
                modifier = Modifier.padding(end = 8.dp).size(16.dp),
            )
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
