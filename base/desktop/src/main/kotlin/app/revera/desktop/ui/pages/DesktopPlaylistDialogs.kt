/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.runtime.buildDesktopShareUrl
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.shell.copyTextToDesktopClipboard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun shareDesktopUri(uri: String, navigator: DesktopNavigator, strings: ReveraStrings) {
    val shareUrl = buildDesktopShareUrl(uri) ?: return
    val copied = copyTextToDesktopClipboard(shareUrl)
    navigator.showStatus(if (copied) strings.t("hero.link_copied") else shareUrl)
}

@Composable
internal fun EditPlaylistDetailsDialog(
    initialName: String,
    initialDescription: String,
    onDismiss: () -> Unit,
    onConfirm: (name: String, description: String) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    var name by remember(initialName) { mutableStateOf(initialName) }
    var description by remember(initialDescription) { mutableStateOf(initialDescription) }
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = palette.textPrimary,
        unfocusedTextColor = palette.textPrimary,
        focusedBorderColor = palette.accent,
        unfocusedBorderColor = palette.border,
        cursorColor = palette.accent,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceRaised,
        title = { Text(strings.t("hero.edit_details"), color = palette.textPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    placeholder = { Text(strings.t("kind.playlist"), color = palette.textMuted) },
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    minLines = 2,
                    maxLines = 4,
                    placeholder = { Text(strings.t("hero.description_label"), color = palette.textMuted) },
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            DesktopPrimaryButton(
                label = strings.t("common.save"),
                enabled = name.trim().isNotEmpty(),
                onClick = { onConfirm(name.trim(), description.trim()) },
            )
        },
        dismissButton = { DesktopSecondaryButton(strings.t("common.cancel"), onClick = onDismiss) },
    )
}

@Composable
internal fun DeletePlaylistDialog(playlistName: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceRaised,
        title = { Text(strings.t("hero.delete"), color = palette.textPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Text(
                text = strings.tf("hero.delete_confirm", playlistName),
                color = palette.textSecondary,
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )
        },
        confirmButton = { DesktopSecondaryButton(strings.t("common.delete"), destructive = true, onClick = onConfirm) },
        dismissButton = { DesktopSecondaryButton(strings.t("common.cancel"), onClick = onDismiss) },
    )
}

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
        } catch (e: Exception) {
            loadError = e.message ?: "Failed to load category."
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
            loading && currentPage == null -> DesktopLoadingState("${route.title}…")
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
                        val bannerMod = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Brush.horizontalGradient(listOf(heroTint.copy(alpha = 0.72f), palette.surface)))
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
                                fontSize = 36.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                            if (items.isNotEmpty()) {
                                Text("${items.size}", color = palette.textSecondary, fontSize = 13.sp)
                            }
                        }
                    }
                    if (items.isEmpty()) {
                        item(key = "cat-empty", span = { GridItemSpan(maxLineSpan) }) {
                            DesktopEmptyState(
                                route.title,
                                "Try refreshing or browse another category.",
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
) {
    val scope = rememberCoroutineScope()
    DesktopHorizontalShelf(
        title = title,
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
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 26.dp, end = 32.dp, top = 26.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (palette.isImmersive) palette.glassFill.copy(alpha = 0.55f) else palette.surface)
            .padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DesktopSectionHeader(strings.t("hero.about"))
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            page.monthlyListeners?.takeIf { it > 0L }?.let { ml ->
                Column {
                    Text(strings.formatGroupedNumber(ml), color = palette.textPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = strings.tf("now_playing.monthly_listeners", "").trim().replaceFirstChar { it.titlecase(strings.locale) },
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                    )
                }
            }
            page.followersCount?.takeIf { it > 0L }?.let { fl ->
                Column {
                    Text(strings.formatGroupedNumber(fl), color = palette.textPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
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
