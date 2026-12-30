/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items as lazyRowItems
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.desktopScrollbarStyle
import app.revera.desktop.ui.look.DesktopCardGridSkeleton
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun DesktopCategoryPage(
    route: DesktopRoute.Category,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    var page by remember(route.uri) { mutableStateOf<DesktopContextPage?>(null) }
    var loading by remember(route.uri) { mutableStateOf(true) }
    var loadError by remember(route.uri) { mutableStateOf<String?>(null) }
    var refreshNonce by remember(route.uri) { mutableIntStateOf(0) }

    LaunchedEffect(route.uri, refreshNonce) {
        loading = true
        loadError = null
        try {
            val loaded = services.library.loadCategory(route.uri, route.title)
            page = loaded
            loadError = loaded.error
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            loadError = if (strings.isRussian) "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0437\u0430\u0433\u0440\u0443\u0437\u0438\u0442\u044C \u043A\u0430\u0442\u0435\u0433\u043E\u0440\u0438\u044E." else "Failed to load category."
        } finally {
            loading = false
        }
    }

    val currentPage = page
    val items = currentPage?.relatedItems.orEmpty()
    val gridState = rememberLazyGridState()
    val heroTint by animateColorAsState(
        targetValue = DesktopArtworkLoader.headerTint(palette.accent, 0.35f),
        animationSpec = if (palette.liteGpuMode) snap() else tween(800),
        label = "categoryHeroTint",
    )

    Box(modifier = modifier.fillMaxSize().background(palette.pageFill)) {
        when {
            loading && currentPage == null -> DesktopCardGridSkeleton(
                rows = 3,
                modifier = Modifier.padding(horizontal = 26.dp, vertical = 24.dp),
            )
            loadError != null && items.isEmpty() -> DesktopErrorState(
                route.title,
                loadError.orEmpty(),
                onRetry = { refreshNonce += 1 },
                retryLabel = strings.t("common.retry"),
            )
            else -> {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(180.dp),
                    contentPadding = PaddingValues(start = 26.dp, end = 32.dp, top = 0.dp, bottom = 36.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item(key = "cat-hero", span = { GridItemSpan(maxLineSpan) }) {
                        val bannerShape = RoundedCornerShape(14.dp)
                        val bannerMod = Modifier
                            .clip(bannerShape)
                            .background(Brush.horizontalGradient(listOf(heroTint.copy(alpha = 0.60f), palette.surface)))
                            .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, bannerShape) else Modifier)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 24.dp, bottom = 10.dp)
                                .then(bannerMod)
                                .padding(horizontal = 28.dp, vertical = 28.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = strings.t("kind.category").uppercase(strings.locale),
                                color = palette.textPrimary.copy(alpha = 0.78f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.2.sp,
                            )
                            Text(
                                text = currentPage?.title?.ifBlank { route.title } ?: route.title,
                                color = palette.textPrimary,
                                fontSize = 34.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                            if (items.isNotEmpty()) {
                                val countLabel = when {
                                    strings.isRussian -> "${items.size} \u044D\u043B."
                                    items.size == 1 -> "1 item"
                                    else -> "${items.size} items"
                                }
                                Text(
                                    text = countLabel,
                                    color = palette.textSecondary,
                                    fontSize = 13.sp,
                                    style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                                )
                            }
                        }
                    }
                    if (items.isEmpty()) {
                        item(key = "cat-empty", span = { GridItemSpan(maxLineSpan) }) {
                            DesktopEmptyState(
                                title = route.title,
                                detail = if (strings.isRussian) "\u041F\u043E\u043F\u0440\u043E\u0431\u0443\u0439\u0442\u0435 \u043E\u0431\u043D\u043E\u0432\u0438\u0442\u044C \u0438\u043B\u0438 \u0432\u044B\u0431\u0440\u0430\u0442\u044C \u0434\u0440\u0443\u0433\u0443\u044E \u043A\u0430\u0442\u0435\u0433\u043E\u0440\u0438\u044E." else "Try refreshing or browse another category.",
                                actionLabel = strings.t("common.refresh"),
                                onAction = { refreshNonce += 1 },
                            )
                        }
                    } else {
                        items(items = items, key = { "cat-item:${it.uri}" }) { item ->
                            DesktopMediaCard(
                                item = item,
                                services = services,
                                onClick = { scope.launch { openMediaItem(item, services, navigator) } },
                                onPlay = { scope.launch { playMediaItem(item, services) } },
                            )
                        }
                    }
                }
                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(gridState),
                    style = desktopScrollbarStyle(palette),
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 3.dp),
                )
            }
        }
    }
}

@Composable
internal fun ContextCarouselBlock(
    title: String,
    items: List<DesktopMediaItem>,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    trailing: (@Composable () -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    DesktopHorizontalShelf(
        title = title,
        trailing = trailing,
        modifier = Modifier.padding(start = 26.dp, end = 32.dp, top = 26.dp),
    ) {
        lazyRowItems(items = items, key = { "$title:${it.uri}" }) { relItem ->
            DesktopMediaCard(
                item = relItem,
                services = services,
                onClick = { scope.launch { openMediaItem(relItem, services, navigator) } },
                onPlay = { scope.launch { playMediaItem(relItem, services) } },
                modifier = Modifier.width(180.dp),
            )
        }
    }
}

@Composable
internal fun ArtistAboutCard(page: DesktopContextPage) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val cardShape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 26.dp, end = 32.dp, top = 26.dp)
            .clip(cardShape)
            .background(if (palette.isImmersive) palette.surface.copy(alpha = 0.78f) else palette.surface)
            .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, cardShape) else Modifier)
            .padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DesktopSectionHeader(strings.t("hero.about"))
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            page.monthlyListeners?.takeIf { it > 0L }?.let { ml ->
                Column {
                    Text(
                        text = strings.formatGroupedNumber(ml),
                        color = palette.textPrimary,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                    )
                    Text(
                        text = strings.tf("now_playing.monthly_listeners", "").trim().replaceFirstChar { it.titlecase(strings.locale) },
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                    )
                }
            }
            page.followersCount?.takeIf { it > 0L }?.let { fl ->
                Column {
                    Text(
                        text = strings.formatGroupedNumber(fl),
                        color = palette.textPrimary,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                    )
                    Text(
                        text = strings.tf("now_playing.followers", "").trim().replaceFirstChar { it.titlecase(strings.locale) },
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                    )
                }
            }
        }
        Text(
            text = page.description.orEmpty().trim(),
            color = palette.textSecondary,
            fontSize = 13.sp,
            lineHeight = 20.sp,
        )
    }
}
