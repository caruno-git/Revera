/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Radio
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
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
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraHoverLift
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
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
                        title = strings.t("nav.live_radio", "Live Radio"),
                        subtitle = if (strings.isRussian) "\u0421\u0442\u0430\u043D\u0446\u0438\u0438 \u0441\u043E \u0432\u0441\u0435\u0433\u043E \u043C\u0438\u0440\u0430" else "Stream worldwide stations",
                        accentColor = Color(0xFF3B82F6),
                        leadingCover = { DesktopLiveRadioCover(size = 52.dp, shape = RoundedCornerShape(10.dp)) },
                        modifier = Modifier.weight(1f),
                        onClick = { navigator.navigate(DesktopRoute.LiveRadio) },
                    )
                    QuickBrowseFeatureCard(
                        title = strings.t("nav.whats_new", "What's New"),
                        subtitle = if (strings.isRussian) "\u041D\u043E\u0432\u0438\u043D\u043A\u0438 \u043E\u0442 \u043B\u044E\u0431\u0438\u043C\u044B\u0445 \u0430\u0440\u0442\u0438\u0441\u0442\u043E\u0432" else "Fresh releases from followed artists",
                        accentColor = Color(0xFFF97316),
                        leadingCover = {
                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFFF97316).copy(alpha = 0.20f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.NewReleases, contentDescription = null, tint = Color(0xFFFFB47B), modifier = Modifier.size(26.dp))
                            }
                        },
                        modifier = Modifier.weight(1f),
                        onClick = { navigator.navigate(DesktopRoute.WhatsNew) },
                    )
                    QuickBrowseFeatureCard(
                        title = strings.t("nav.local_files", "Local Files"),
                        subtitle = if (strings.isRussian) "\u041C\u0443\u0437\u044B\u043A\u0430 \u0438 FLAC \u043D\u0430 \u0432\u0430\u0448\u0435\u043C \u0434\u0438\u0441\u043A\u0435" else "Play lossless folders on disk",
                        accentColor = Color(0xFF10B981),
                        leadingCover = { DesktopLocalFilesCover(size = 52.dp, shape = RoundedCornerShape(10.dp)) },
                        modifier = Modifier.weight(1f),
                        onClick = { navigator.navigate(DesktopRoute.LocalFiles) },
                    )
                }
            }

            if (categories.isNotEmpty()) {
                item(key = "sr-cat-hdr") { DesktopSectionHeader(strings.t("search.browse_categories", "Browse All")) }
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
                        DesktopSectionHeader(
                            title = if (strings.isRussian) "\u0411\u044B\u0441\u0442\u0440\u044B\u0439 \u043E\u0431\u0437\u043E\u0440" else "Quick Browse",
                            subtitle = if (strings.isRussian) "\u0412\u044B\u0431\u0435\u0440\u0438\u0442\u0435 \u0436\u0430\u043D\u0440 \u0438\u043B\u0438 \u0442\u0435\u0433 \u0434\u043B\u044F \u043F\u043E\u0438\u0441\u043A\u0430" else "Pick a tag to search your library and catalog",
                        )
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
    accentColor: Color,
    leadingCover: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    val baseBg by animateColorAsState(
        targetValue = if (hovered) palette.surfaceHover else palette.surface,
        animationSpec = if (palette.liteGpuMode) snap() else tween(160, easing = ReveraEaseOut),
        label = "quickBrowseBg",
    )
    val washBrush = remember(accentColor, hovered) {
        Brush.linearGradient(
            listOf(
                accentColor.copy(alpha = if (hovered) 0.28f else 0.20f),
                accentColor.copy(alpha = if (hovered) 0.10f else 0.06f),
                Color.Transparent,
            ),
        )
    }
    val borderMod = when {
        isKeyboardFocusVisible(focused) -> Modifier.border(2.dp, palette.accent, shape)
        palette.isAmoled -> Modifier.border(1.dp, palette.border, shape)
        else -> Modifier
    }
    Row(
        modifier = modifier
            .height(84.dp)
            .reveraHoverLift(hovered = hovered, hoverScale = 1.015f, liteGpuMode = palette.liteGpuMode)
            .onFocusChanged { focused = it.isFocused }
            .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .clip(shape)
            .background(baseBg)
            .background(washBrush)
            .then(borderMod)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        leadingCover()
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = palette.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = palette.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    val accentColor = remember(category.colorHex, category.uri) { parseCategoryColor(category.colorHex, category.uri) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    val baseBg by animateColorAsState(
        targetValue = if (hovered) palette.surfaceHover else palette.surface,
        animationSpec = if (palette.liteGpuMode) snap() else tween(160, easing = ReveraEaseOut),
        label = "categoryTileBg",
    )
    val washBrush = remember(accentColor, hovered) {
        Brush.linearGradient(
            listOf(
                accentColor.copy(alpha = if (hovered) 0.42f else 0.30f),
                accentColor.copy(alpha = if (hovered) 0.16f else 0.10f),
                Color.Transparent,
            ),
        )
    }
    val emblemIcon = remember(category.title, category.uri) {
        val key = (category.title + " " + category.uri).lowercase()
        when {
            key.contains("electronic") || key.contains("synth") || key.contains("dance") -> Icons.Rounded.Equalizer
            key.contains("focus") || key.contains("chill") || key.contains("ambient") -> Icons.Rounded.Headphones
            key.contains("rock") || key.contains("indie") || key.contains("metal") -> Icons.Rounded.Album
            key.contains("radio") || key.contains("podcast") -> Icons.Rounded.Radio
            key.contains("hip") || key.contains("rap") -> Icons.Rounded.AutoAwesome
            else -> Icons.Rounded.MusicNote
        }
    }
    val borderMod = when {
        isKeyboardFocusVisible(focused) -> Modifier.border(2.dp, palette.accent, shape)
        palette.isAmoled -> Modifier.border(1.dp, palette.border, shape)
        else -> Modifier
    }
    Box(
        modifier = modifier
            .height(112.dp)
            .reveraHoverLift(hovered = hovered, hoverScale = 1.018f, liteGpuMode = palette.liteGpuMode)
            .onFocusChanged { focused = it.isFocused }
            .reveraPressable(pressedScale = 0.97f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .clip(shape)
            .background(baseBg)
            .background(washBrush)
            .then(borderMod)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand),
    ) {
        if (!category.imageUrl.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 10.dp, y = 10.dp)
                    .size(76.dp)
                    .graphicsLayer { rotationZ = 18f }
                    .then(if (palette.liteGpuMode) Modifier else Modifier.shadow(8.dp, RoundedCornerShape(10.dp))),
            ) {
                DesktopArtworkBox(category.imageUrl, null, services, category.title, Modifier.fillMaxSize(), RoundedCornerShape(10.dp))
            }
        } else {
            val emblemShape = RoundedCornerShape(12.dp)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 8.dp, y = 12.dp)
                    .size(74.dp)
                    .graphicsLayer { rotationZ = 14f }
                    .clip(emblemShape)
                    .background(accentColor.copy(alpha = if (hovered) 0.34f else 0.24f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.10f), emblemShape),
            ) {
                Icon(
                    imageVector = emblemIcon,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.72f),
                    modifier = Modifier.size(30.dp),
                )
            }
        }
        Text(
            text = category.title,
            color = palette.textPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 20.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.TopStart).padding(16.dp).fillMaxWidth(0.74f),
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
    val strings = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(
        targetValue = if (hovered) palette.surfaceHover else palette.surface,
        animationSpec = if (palette.liteGpuMode) snap() else tween(160, easing = ReveraEaseOut),
        label = "topResultBg",
    )
    val fabProgress by animateFloatAsState(
        targetValue = if (hovered) 1f else 0f,
        animationSpec = if (palette.liteGpuMode) snap() else tween(180, easing = ReveraEaseOut),
        label = "topResultFab",
    )
    val artShape = if (item.kind == MediaKind.ARTIST) CircleShape else RoundedCornerShape(10.dp)
    val cardShape = RoundedCornerShape(14.dp)
    val surfaceMod = Modifier
        .clip(cardShape)
        .background(bg)
        .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, cardShape) else Modifier)

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        DesktopSectionHeader(if (strings.isRussian) "\u041B\u0443\u0447\u0448\u0438\u0439 \u0440\u0435\u0437\u0443\u043B\u044C\u0442\u0430\u0442" else "Top Result")
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(228.dp)
                .reveraHoverLift(hovered = hovered, hoverScale = 1.012f, liteGpuMode = palette.liteGpuMode)
                .reveraPressable(pressedScale = 0.98f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
                .then(surfaceMod)
                .hoverable(interaction)
                .pointerHoverIcon(PointerIcon.Hand)
                .padding(20.dp),
        ) {
            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                DesktopArtworkBox(
                    item.imageUrl,
                    null,
                    services,
                    item.title,
                    Modifier.size(92.dp).then(if (palette.liteGpuMode) Modifier else Modifier.shadow(8.dp, artShape)),
                    artShape,
                    item.kind,
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(item.title, color = palette.textPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DesktopStatusTag(strings.kindLabel(item.kind), palette.textPrimary)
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
                    shadowElevation = if (palette.liteGpuMode) 0.dp else 8.dp,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(44.dp)
                        .graphicsLayer {
                            alpha = fabProgress.coerceIn(0f, 1f)
                            if (!palette.liteGpuMode) {
                                translationY = (1f - fabProgress) * 10f
                                val s = 0.88f + 0.12f * fabProgress
                                scaleX = s
                                scaleY = s
                            }
                        }
                        .reveraPressable(pressedScale = 0.95f, liteGpuMode = palette.liteGpuMode, onClick = onPlay)
                        .pointerHoverIcon(PointerIcon.Hand),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(DesktopReveraIcons.Play, "${strings.t("hero.play", "Play")} ${item.title}", tint = palette.onAccent, modifier = Modifier.size(21.dp))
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
    val strings = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .reveraPressable(pressedScale = 0.985f, liteGpuMode = palette.liteGpuMode, onClick = onPlay)
            .clip(RoundedCornerShape(10.dp))
            .background(if (hovered) palette.surfaceHover else Color.Transparent)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(42.dp).clip(RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            DesktopArtworkBox(track.coverUrl, track.localPath, services, track.title, Modifier.fillMaxSize(), RoundedCornerShape(8.dp), MediaKind.TRACK)
            if (hovered) {
                Box(
                    modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.54f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = DesktopReveraIcons.Play,
                        contentDescription = "${strings.t("hero.play", "Play")} ${track.title}",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(track.title, color = if (isCurrent) palette.accent else palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artist, color = palette.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (track.durationMs > 0L) {
            Text(
                text = formatDurationMs(track.durationMs),
                color = palette.textSecondary,
                fontSize = 12.sp,
                style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
            )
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
